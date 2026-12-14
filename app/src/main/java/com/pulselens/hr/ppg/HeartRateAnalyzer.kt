package com.pulselens.hr.ppg

import kotlin.math.abs
import kotlin.math.max

/**
 * High-level heart-rate analysis on an irregularly-timestamped PPG stream. (v1.1.0)
 *
 * Pipeline:
 *  1. Resample the (t, value) stream onto a uniform 30 Hz grid (cubic Hermite interpolation).
 *  2. Remove linear trend; zero-phase band-pass FIR 0.5–4.0 Hz (30–240 bpm).
 *  3. Spectral estimate S: dominant frequency (zero-padded DFT + parabolic refinement).
 *  4. Autocorrelation estimate A: robust time-domain period (fused with S, octave-safe).
 *  5. Liveness features: perfusion index (AC/DC), skewness SQI, beat-template correlation.
 *  6. Quality = periodic power × perfusion plausibility × template coherence.
 *  7. physiological = AND-gate of all evidence (see RESEARCH_ROUND2.md §3).
 */
class HeartRateAnalyzer(
    private val fsHz: Double = 30.0,
    private val minBpm: Double = 42.0,
    private val maxBpm: Double = 210.0,
) {
    data class Analysis(
        val bpm: Double?,
        val quality: Double,          // 0..1
        val spectralBpm: Double?,
        val acfBpm: Double?,
        val beats: Int,
        val perfusionPct: Double = 0.0,   // (p95 - p5) / DC * 100
        val skewness: Double = 0.0,       // |skew| of band-passed signal
        val templateR: Double = 0.0,      // beat-to-template correlation 0..1
        val physiological: Boolean = false,
        val reasons: List<String> = emptyList(),
    )

    data class Sample(val tSec: Double, val value: Double)

    companion object {
        const val MIN_BEATS = 6
        const val MIN_PERFUSION_PCT = 0.20     // below: no pulsatile blood (object/noise)
        const val MAX_PERFUSION_PCT = 40.0     // above: motion / exposure artefact
        const val MIN_SKEW = 0.05
        const val MIN_TEMPLATE_R = 0.40
    }

    /** Cubic Hermite (Fritsch–Carlson tangents) resampling of irregular data onto a uniform grid. */
    fun resample(samples: List<Sample>): DoubleArray? {
        if (samples.size < 8) return null
        val t0 = samples.first().tSec
        val t1 = samples.last().tSec
        val span = t1 - t0
        if (span < 3.0) return null
        val n = (span * fsHz).toInt() + 1
        if (n < 16) return null

        val m = samples.size
        val ts = DoubleArray(m) { samples[it].tSec }
        val ys = DoubleArray(m) { samples[it].value }

        val h = DoubleArray(m - 1) { ts[it + 1] - ts[it] }
        val delta = DoubleArray(m - 1) { (ys[it + 1] - ys[it]) / h[it] }

        val tangent = DoubleArray(m)
        tangent[0] = delta[0]
        tangent[m - 1] = delta[m - 2]
        for (i in 1 until m - 1) {
            tangent[i] = if (delta[i - 1] * delta[i] <= 0) 0.0 else (delta[i - 1] + delta[i]) / 2.0
        }

        val out = DoubleArray(n)
        var seg = 0
        for (k in 0 until n) {
            val t = t0 + k / fsHz
            while (seg < m - 2 && t > ts[seg + 1]) seg++
            val dt = ts[seg + 1] - ts[seg]
            val s = ((t - ts[seg]) / dt).coerceIn(0.0, 1.0)
            val s2 = s * s
            val s3 = s2 * s
            val h00 = 2 * s3 - 3 * s2 + 1
            val h10 = s3 - 2 * s2 + s
            val h01 = -2 * s3 + 3 * s2
            val h11 = s3 - s2
            out[k] = h00 * ys[seg] + h10 * dt * tangent[seg] + h01 * ys[seg + 1] + h11 * dt * tangent[seg + 1]
        }
        return out
    }

    fun analyze(samples: List<Sample>): Analysis {
        val uni = resample(samples) ?: return Analysis(null, 0.0, null, null, 0, reasons = listOf("not_enough_data"))
        val n = uni.size
        val dcMean = SignalProcessor.mean(uni).coerceAtLeast(1e-6)
        removeLinearTrendInPlace(uni)

        // 0.5–4.0 Hz passband: 30–240 bpm (supports low resting rates better than the old 0.7 Hz edge)
        val y = SignalProcessor.bandpass(uni, fsHz, lowHz = 0.5, highHz = 4.0, numTaps = 129)

        // Polarity: with a fingertip over torch + camera, systole ABSORBS more light, so the
        // physiological pulse is a sharp DOWNWARD dip in luminance (negative skew). Flip the
        // signal when needed so that the sharp systolic extrema are maxima — peak detection,
        // beat segmentation and template correlation then align on the true pulse feature.
        if (SignalProcessor.skewness(y) < 0) {
            for (i in y.indices) y[i] = -y[i]
        }

        // ---- frequency-domain estimate ----
        val spectral = SignalProcessor.dominantFrequencyBpm(y, fsHz, minBpm, maxBpm)
        val acf = SignalProcessor.acfBpm(y, fsHz, minBpm, maxBpm)
        val peaks = SignalProcessor.detectPeaks(y, fsHz, minBpm = 45.0, maxBpm = 200.0)

        // ---- liveness features ----
        val p5 = SignalProcessor.percentile(y, 5.0)
        val p95 = SignalProcessor.percentile(y, 95.0)
        val perfusionPct = ((p95 - p5) / dcMean * 100.0)
        val skew = abs(SignalProcessor.skewness(y))
        val templateR = SignalProcessor.templateCorrelation(y, peaks)

        val reasons = ArrayList<String>()
        var bpm: Double? = null
        var quality = 0.0

        if (spectral != null) {
            val powerS = SignalProcessor.periodicityPower(y, fsHz, spectral)
            if (acf != null) {
                val diff = abs(spectral - acf)
                val tol = max(6.0, 0.06 * spectral)
                if (diff <= tol) {
                    bpm = spectral
                    quality = powerS * (1.0 - (diff / 24.0).coerceIn(0.0, 0.35))
                    reasons.add("spectral+acf agree (Δ=${"%.1f".format(diff)})")
                } else {
                    val powerA = SignalProcessor.periodicityPower(y, fsHz, acf)
                    val octaveRelated = (abs(acf - spectral / 2) <= 0.03 * spectral) ||
                        (abs(acf - 2 * spectral) <= 0.06 * spectral)
                    if (octaveRelated && powerS >= 0.12) {
                        bpm = spectral
                        quality = powerS * 0.8
                        reasons.add("octave-related disagreement -> spectral kept")
                    } else if (powerA > powerS * 1.35 && powerA >= 0.12) {
                        bpm = acf
                        quality = powerA * 0.75
                        reasons.add("acf clearly stronger than spectral")
                    } else {
                        bpm = spectral
                        quality = powerS * 0.65
                        reasons.add("disagreement -> spectral kept, quality reduced")
                    }
                }
            } else {
                bpm = spectral
                quality = powerS * 0.85
                reasons.add("spectral only (no acf peak)")
            }
        } else if (acf != null) {
            val powerA = SignalProcessor.periodicityPower(y, fsHz, acf)
            bpm = acf
            quality = powerA * 0.7
            reasons.add("acf only")
        } else {
            reasons.add("no periodic component found")
        }

        if (bpm != null && (bpm < minBpm - 5 || bpm > maxBpm + 5)) {
            reasons.add("out_of_range")
            bpm = null
            quality = 0.0
        }

        // ---- liveness weighting ----
        val piScore = perfusionScore(perfusionPct)
        val tmplScore = ((templateR - 0.15) / 0.55).coerceIn(0.0, 1.0) // r 0.15..0.70 -> 0..1
        quality = quality * (0.30 + 0.70 * piScore) * (0.40 + 0.60 * tmplScore)

        // ---- physiological AND-gate ----
        val physiological = bpm != null &&
            peaks.size >= MIN_BEATS &&
            perfusionPct in MIN_PERFUSION_PCT..MAX_PERFUSION_PCT &&
            skew >= MIN_SKEW &&
            templateR >= MIN_TEMPLATE_R &&
            quality >= 0.40

        if (bpm != null && !physiological) {
            if (perfusionPct < MIN_PERFUSION_PCT) reasons.add("perfusion too low (no pulsatile blood)")
            if (perfusionPct > MAX_PERFUSION_PCT) reasons.add("perfusion implausibly high (artefact)")
            if (skew < MIN_SKEW) reasons.add("skewness too low (noise-like)")
            if (templateR < MIN_TEMPLATE_R) reasons.add("beats not shape-coherent (template r=${"%.2f".format(templateR)})")
            if (peaks.size < MIN_BEATS) reasons.add("too few beats (${peaks.size})")
            if (quality < 0.40) reasons.add("quality below gate")
        }
        if (bpm == null) quality = quality.coerceAtMost(0.15)

        return Analysis(
            bpm = if (physiological) bpm else null,
            quality = quality.coerceIn(0.0, 1.0),
            spectralBpm = spectral,
            acfBpm = acf,
            beats = peaks.size,
            perfusionPct = perfusionPct,
            skewness = skew,
            templateR = templateR,
            physiological = physiological,
            reasons = reasons,
        )
    }

    /** Map perfusion index (%) to a 0..1 plausibility score. */
    private fun perfusionScore(pi: Double): Double = when {
        pi <= MIN_PERFUSION_PCT -> 0.0
        pi < 0.5 -> (pi - MIN_PERFUSION_PCT) / (0.5 - MIN_PERFUSION_PCT)
        pi <= 30.0 -> 1.0
        pi <= MAX_PERFUSION_PCT -> 1.0 - (pi - 30.0) / (MAX_PERFUSION_PCT - 30.0)
        else -> 0.0
    }

    private fun removeLinearTrendInPlace(a: DoubleArray) {
        val n = a.size
        if (n < 2) return
        val xm = (n - 1) / 2.0
        var ym = 0.0
        for (v in a) ym += v
        ym /= n
        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dx = i - xm
            num += dx * (a[i] - ym)
            den += dx * dx
        }
        val slope = if (den == 0.0) 0.0 else num / den
        for (i in 0 until n) {
            a[i] = a[i] - (ym + slope * (i - xm))
        }
    }
}
