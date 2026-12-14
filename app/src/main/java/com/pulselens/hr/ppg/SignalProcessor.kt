package com.pulselens.hr.ppg

import kotlin.math.PI
import kotlin.math.sqrt

/**
 * Pure-Kotlin signal conditioning for photoplethysmography (PPG) time series.
 * No Android dependencies -> unit-testable on the JVM.
 */
object SignalProcessor {

    /**
     * Zero-phase band-pass FIR (windowed-sinc, Blackman window) applied with "reflect" padding.
     * The filter is normalised to unity gain at the geometric centre of the passband.
     * Intended for a roughly uniformly-sampled signal (the pipeline resamples to a uniform grid first).
     *
     * @param x         input samples (uniformly sampled)
     * @param fsHz      sampling rate of x in Hz
     * @param lowHz     lower cutoff (passband edge), e.g. 0.7 Hz (~42 bpm)
     * @param highHz    upper cutoff (passband edge), e.g. 4.0 Hz (~240 bpm)
     * @param numTaps   FIR length (odd), e.g. 129
     */
    fun bandpass(x: DoubleArray, fsHz: Double, lowHz: Double, highHz: Double, numTaps: Int = 129): DoubleArray {
        require(numTaps % 2 == 1) { "numTaps must be odd" }
        require(highHz < fsHz / 2.0) { "highHz must be below Nyquist" }
        val m = (numTaps - 1) / 2
        val h = DoubleArray(numTaps)
        val f1 = lowHz / fsHz
        val f2 = highHz / fsHz
        for (i in 0 until numTaps) {
            val n = i - m
            val ideal = if (n == 0) {
                2.0 * (f2 - f1)
            } else {
                (sin(2.0 * PI * f2 * n) - sin(2.0 * PI * f1 * n)) / (PI * n)
            }
            // Blackman window
            val w = 0.42 - 0.5 * cos(2.0 * PI * i / (numTaps - 1)) + 0.08 * cos(4.0 * PI * i / (numTaps - 1))
            h[i] = ideal * w
        }
        // normalise: unity gain at the geometric centre of the passband
        val fc = sqrt(lowHz * highHz)
        var re = 0.0
        var im = 0.0
        for (i in 0 until numTaps) {
            val a = 2.0 * PI * fc * i / fsHz
            re += h[i] * cos(a)
            im -= h[i] * sin(a)
        }
        val gain = sqrt(re * re + im * im).coerceAtLeast(1e-9)
        for (i in h.indices) h[i] /= gain

        // reflect padding
        val n = x.size
        val ext = DoubleArray(n + 2 * m)
        for (i in 0 until n + 2 * m) {
            var j = i - m
            // reflect without repeating the edge sample
            while (j < 0 || j >= n) {
                j = if (j < 0) -j else 2 * (n - 1) - j
            }
            ext[i] = x[j]
        }
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var acc = 0.0
            for (k in 0 until numTaps) acc += h[k] * ext[i + k]
            y[i] = acc
        }
        return y
    }

    /** Mean of an array. */
    fun mean(x: DoubleArray): Double {
        if (x.isEmpty()) return 0.0
        var s = 0.0
        for (v in x) s += v
        return s / x.size
    }

    /** Standard deviation (population). */
    fun std(x: DoubleArray): Double {
        if (x.size < 2) return 0.0
        val mu = mean(x)
        var s = 0.0
        for (v in x) {
            val d = v - mu
            s += d * d
        }
        return sqrt(s / x.size)
    }

    /**
     * Estimate the dominant periodic component in the physiological band using a
     * magnitude-squared spectrum (DFT of the Hann-windowed signal), then refine the
     * peak with parabolic interpolation on the log-magnitude spectrum.
     *
     * Deliberately a direct DFT over only the candidate bins (0.7..3.5 Hz) rather than an
     * FFT: the signal is short (4-30 s) and this gives exact control of the frequency grid.
     * Zero-padding refines the grid to ~0.05 bpm.
     *
     * @param y          band-limited, zero-mean signal at fsHz
     * @param fsHz       sampling rate
     * @param minBpm     lowest candidate heart rate
     * @param maxBpm     highest candidate heart rate
     * @return best BPM estimate, or null if input too short or no clear peak
     */
    fun dominantFrequencyBpm(y: DoubleArray, fsHz: Double, minBpm: Double = 60.0, maxBpm: Double = 210.0): Double? {
        val n = y.size
        if (n < (fsHz * 4).toInt()) return null // want at least ~4 s of data

        // Hann window
        val w = DoubleArray(n) { i -> 0.5 - 0.5 * cos(2.0 * PI * i / (n - 1)) }
        val xw = DoubleArray(n) { i -> y[i] * w[i] }

        val pad = 4 * n // 4x zero padding -> fine frequency grid
        val fMin = minBpm / 60.0
        val fMax = maxBpm / 60.0
        val stepHz = fsHz / pad
        val kMin = (fMin / stepHz).toInt()
        val kMax = (fMax / stepHz).toInt()

        val power = DoubleArray(kMax - kMin + 1)
        for (k in kMin..kMax) {
            val w0 = 2.0 * PI * k / pad
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val a = w0 * i
                re += xw[i] * cos(a)
                im -= xw[i] * sin(a)
            }
            power[k - kMin] = re * re + im * im
        }

        var best = 1
        for (i in 1 until power.size - 1) {
            if (power[i] > power[best]) best = i
        }
        if (best <= 0 || best >= power.size - 1) {
            // peak pinned to band edge -> likely no clear periodic signal
            return null
        }
        // parabolic interpolation on log power
        val a = Math.log(power[best - 1] + 1e-12)
        val b = Math.log(power[best] + 1e-12)
        val c = Math.log(power[best + 1] + 1e-12)
        val denom = a - 2 * b + c
        val delta = if (kotlin.math.abs(denom) < 1e-12) 0.0 else 0.5 * (a - c) / denom
        val kRef = best + delta.coerceIn(-0.5, 0.5)
        val fRef = (kMin + kRef) * stepHz
        return fRef * 60.0
    }

    /**
     * Normalised autocorrelation (biased) of a zero-mean signal at a given lag.
     * r[lag] = sum_i (y[i]-mu)(y[i+lag]-mu) / ((n-lag) * var)
     */
    private fun acfAt(y: DoubleArray, mu: Double, variance: Double, lag: Int): Double {
        val n = y.size
        if (lag < 1 || lag >= n) return 0.0
        var s = 0.0
        for (i in 0 until n - lag) s += (y[i] - mu) * (y[i + lag] - mu)
        return s / ((n - lag) * variance)
    }

    /**
     * Autocorrelation-domain period estimate. Robust against pulse-shape artefacts
     * (dicrotic notch / secondary systolic peaks) that break naive peak counting.
     *
     * Picks the shortest lag whose ACF (local max) reaches >= 92% of the best peak in
     * the physiological range (avoids octave-down errors), then refines with parabolic
     * interpolation. Returns null when no meaningful periodicity exists.
     */
    fun acfBpm(y: DoubleArray, fsHz: Double, minBpm: Double = 42.0, maxBpm: Double = 210.0): Double? {
        val n = y.size
        if (n < 60) return null
        val mu = mean(y)
        var variance = 0.0
        for (v in y) variance += (v - mu) * (v - mu)
        variance /= n
        if (variance <= 1e-14) return null

        val lagMin = kotlin.math.floor(fsHz * 60.0 / maxBpm).toInt().coerceAtLeast(2)
        val lagMax = kotlin.math.ceil(fsHz * 60.0 / minBpm).toInt().coerceAtMost(n / 2)
        if (lagMax <= lagMin + 2) return null

        val r = DoubleArray(lagMax + 2)
        for (lag in 1..lagMax + 1) r[lag] = acfAt(y, mu, variance, lag)

        // local maxima inside the physiological lag range
        data class Peak(val lag: Int, val value: Double)
        val peaks = ArrayList<Peak>()
        for (lag in lagMin..lagMax) {
            if (r[lag] > r[lag - 1] && r[lag] >= r[lag + 1]) peaks.add(Peak(lag, r[lag]))
        }
        if (peaks.isEmpty()) return null
        val bestVal = peaks.maxOf { it.value }
        if (bestVal < 0.12) return null // no meaningful periodicity

        // shortest lag that reaches 92% of the best peak -> the fundamental period
        var chosen = peaks.last()
        for (p in peaks) {
            if (p.value >= 0.92 * bestVal) {
                chosen = p
                break
            }
        }
        val l = chosen.lag
        // parabolic refinement
        val a = r[l - 1]
        val b = r[l]
        val c = r[l + 1]
        val denom = a - 2 * b + c
        val delta = if (kotlin.math.abs(denom) < 1e-12) 0.0 else 0.5 * (a - c) / denom
        val refinedLag = l + delta.coerceIn(-0.5, 0.5)
        val bpm = 60.0 * fsHz / refinedLag
        return if (bpm in (minBpm * 0.9)..(maxBpm * 1.1)) bpm else null
    }

    /**
     * Signal "periodicity power fraction": fraction of the band-limited signal's
     * variance that is explained by the dominant frequency + its first harmonic
     * (2nd harmonic helps keep the estimate locked on a clean pulse shape).
     * Range ~0..1. Used as a quality indicator.
     */
    fun periodicityPower(y: DoubleArray, fsHz: Double, bpm: Double): Double {
        val n = y.size
        if (n < 8) return 0.0
        var total = 0.0
        val mu = mean(y)
        for (v in y) total += (v - mu) * (v - mu)
        if (total <= 1e-12) return 0.0

        fun ampAt(freqHz: Double): Double {
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val a = 2.0 * PI * freqHz * i / fsHz
                re += (y[i] - mu) * cos(a)
                im -= (y[i] - mu) * sin(a)
            }
            return sqrt(re * re + im * im) * 2.0 / n // sinusoid amplitude
        }

        val f0 = bpm / 60.0
        val a1 = ampAt(f0)
        val a2 = ampAt(2.0 * f0)
        // variance of a sinusoid with amplitude A is A^2/2
        val explained = (a1 * a1 + a2 * a2) / 2.0
        return (explained / (total / n)).coerceIn(0.0, 1.0)
    }

    /**
     * Beat-peak detection on the band-limited signal: adaptive-threshold peak picking
     * with a refractory hold-off. Used for beat counting (informational).
     * Returns peak positions (indices into y).
     */
    fun detectPeaks(y: DoubleArray, fsHz: Double, minBpm: Double = 45.0, maxBpm: Double = 200.0): IntArray {
        val n = y.size
        if (n < 3) return IntArray(0)
        val sd = std(y)
        if (sd <= 1e-12) return IntArray(0)
        val holdoff = (60.0 / maxBpm * fsHz).toInt().coerceAtLeast(1)
        val localWindow = (fsHz * 1.5).toInt().coerceAtLeast(3)

        val peaks = ArrayList<Int>()
        var i = 1
        while (i < n - 1) {
            if (y[i] > y[i - 1] && y[i] >= y[i + 1]) {
                // local adaptive threshold: 35% of the local RMS around the candidate
                val a = (i - localWindow).coerceAtLeast(0)
                val b = (i + localWindow).coerceAtMost(n - 1)
                var s = 0.0
                var cnt = 0
                for (j in a..b) {
                    s += y[j] * y[j]
                    cnt++
                }
                val localRms = sqrt(s / cnt)
                if (y[i] > 0.35 * localRms) {
                    if (peaks.isEmpty() || i - peaks.last() >= holdoff) {
                        peaks.add(i)
                    } else if (y[i] > y[peaks.last()]) {
                        peaks[peaks.size - 1] = i
                    }
                }
            }
            i++
        }
        return peaks.toIntArray()
    }

    /**
     * Median-filter the inter-beat (RR) series to reject obvious outliers, then
     * return BPM = 60 / median(RR). Peaks closer than minDistFrac*median RR are merged out.
     */
    fun bpmFromPeaks(peaks: IntArray, fsHz: Double): Double? {
        if (peaks.size < 4) return null
        val rr = DoubleArray(peaks.size - 1) { (peaks[it + 1] - peaks[it]) / fsHz }
        val med = median(rr)
        if (med <= 0) return null
        // filter out physiologically implausible intervals (> 40% off the median)
        val kept = rr.filter { it > 0.6 * med && it < 1.5 * med }
        if (kept.size < 2) return null
        val rrMed = median(kept.toDoubleArray())
        val bpm = 60.0 / rrMed
        return if (bpm in 35.0..220.0) bpm else null
    }

    fun median(x: DoubleArray): Double {
        if (x.isEmpty()) return 0.0
        val s = x.sortedArray()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else 0.5 * (s[mid - 1] + s[mid])
    }

    private fun sin(x: Double) = kotlin.math.sin(x)
    private fun cos(x: Double) = kotlin.math.cos(x)
}
