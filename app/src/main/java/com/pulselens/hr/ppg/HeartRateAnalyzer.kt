package com.pulselens.hr.ppg

import kotlin.math.abs
import kotlin.math.max

/**
 * High-level heart-rate analysis on an irregularly-timestamped PPG stream.
 *
 * Pipeline:
 *  1. Resample the (t, value) stream onto a uniform 30 Hz grid (cubic Hermite interpolation).
 *  2. Remove linear trend; zero-phase band-pass FIR 0.7–4.0 Hz (42–240 bpm).
 *  3. Spectral estimate S: dominant frequency (zero-padded DFT + parabolic refinement).
 *  4. Autocorrelation estimate A: robust time-domain period (fused with S, resolves
 *     octave errors and validates the spectral lock).
 *  5. Quality from periodicity power × estimator agreement.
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
        val reasons: List<String> = emptyList(),
    )

    data class Sample(val tSec: Double, val value: Double)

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

        // compute slopes between samples
        val h = DoubleArray(m - 1) { ts[it + 1] - ts[it] }
        val delta = DoubleArray(m - 1) { (ys[it + 1] - ys[it]) / h[it] }

        // tangents (Fritsch-Carlson monotone-ish scheme, robust with irregular dt)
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
        val uni = resample(samples) ?: return Analysis(null, 0.0, null, null, 0, listOf("not_enough_data"))
        val n = uni.size
        // remove linear trend (finger warm-up, camera auto-exposure drift)
        removeLinearTrendInPlace(uni)

        val y = SignalProcessor.bandpass(uni, fsHz, lowHz = 0.7, highHz = 4.0, numTaps = 129)

        val spectral = SignalProcessor.dominantFrequencyBpm(y, fsHz, minBpm, maxBpm)
        val acf = SignalProcessor.acfBpm(y, fsHz, minBpm, maxBpm)

        val peaks = SignalProcessor.detectPeaks(y, fsHz, minBpm = 45.0, maxBpm = 200.0)

        val reasons = ArrayList<String>()
        var bpm: Double? = null
        var quality = 0.0

        if (spectral != null) {
            val powerS = SignalProcessor.periodicityPower(y, fsHz, spectral)
            if (acf != null) {
                val diff = abs(spectral - acf)
                val tol = max(6.0, 0.06 * spectral)
                if (diff <= tol) {
                    // strong agreement -> spectral is the precise estimator, ACF validates it
                    bpm = spectral
                    quality = powerS * (1.0 - (diff / 24.0).coerceIn(0.0, 0.35))
                    reasons.add("spectral+acf agree (Δ=${"%.1f".format(diff)})")
                } else {
                    // disagreement: could be an octave error. Compare periodic evidence.
                    val powerA = SignalProcessor.periodicityPower(y, fsHz, acf)
                    val octaveRelated = (abs(acf - spectral / 2) <= 0.03 * spectral) ||
                        (abs(acf - 2 * spectral) <= 0.06 * spectral)
                    if (octaveRelated && powerS >= 0.12) {
                        // ACF landed on a harmonic/subharmonic; the DFT peak is at the fundamental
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
        if (bpm == null) quality = quality.coerceAtMost(0.15)

        return Analysis(
            bpm = bpm,
            quality = quality.coerceIn(0.0, 1.0),
            spectralBpm = spectral,
            acfBpm = acf,
            beats = peaks.size,
            reasons = reasons,
        )
    }

    private fun removeLinearTrendInPlace(a: DoubleArray) {
        val n = a.size
        if (n < 2) return
        // least squares line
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
