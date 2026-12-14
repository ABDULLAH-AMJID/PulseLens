package com.pulselens.hr.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * JVM-side validation of the DSP pipeline with synthetic PPG-like signals (v1.1.0).
 *
 * Real fingertip PPG: strong DC + pulsatile component (fundamental + harmonics) that,
 * with torch-on contact mode, appears as sharp DOWNWARD dips in luminance; plus slow
 * drift and noise, sampled irregularly at 15–30 fps.
 *
 * The analyzer now has a physiological (liveness) gate: perfusion index, skewness,
 * beat-template correlation, beats count and quality must all pass. Tests below cover
 * both the BPM accuracy and the rejection behaviour.
 */
class HeartRateAnalyzerTest {

    private fun synthPpg(
        bpm: Double,
        durationSec: Double = 20.0,
        fs: Double = 30.0,
        noise: Double = 0.06,
        drift: Double = 0.15,
        jitter: Double = 0.25,
        seed: Long = 42,
        polarity: Double = 1.0, // +1 = upward pulses (synthetic), -1 = downward dips (real torch-on finger)
    ): List<HeartRateAnalyzer.Sample> {
        val rnd = Random(seed)
        val f0 = bpm / 60.0
        val amp = 0.05
        val out = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < durationSec) {
            val ph = 2 * Math.PI * f0 * t
            val pulse = polarity * amp * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6) + 0.10 * Math.sin(3 * ph + 1.1))
            val dc = 1.0 + drift * Math.sin(2 * Math.PI * 0.06 * t)
            val v = dc + pulse + noise * rnd.nextGaussian()
            out.add(HeartRateAnalyzer.Sample(t, v))
            t += (1.0 / fs) * (1.0 + jitter * (rnd.nextDouble() - 0.5))
        }
        return out
    }

    // ------------------------------------------------------------------ BPM accuracy

    @Test
    fun `clean 72 bpm signal within 1 bpm and physiological`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(72.0))
        assertTrue("should be physiological, reasons=${a.reasons}", a.physiological)
        assertNotNull(a.bpm)
        assertEquals(72.0, a.bpm!!, 1.0)
        assertTrue("quality should be decent, got ${a.quality}", a.quality > 0.35)
    }

    @Test
    fun `clean 55 bpm resting signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(55.0))
        assertTrue(a.physiological)
        assertEquals(55.0, a.bpm!!, 1.5)
    }

    @Test
    fun `clean 120 bpm signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(120.0))
        assertTrue(a.physiological)
        assertEquals(120.0, a.bpm!!, 1.5)
    }

    @Test
    fun `clean 165 bpm exercise signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(165.0))
        assertTrue(a.physiological)
        assertEquals(165.0, a.bpm!!, 2.5)
    }

    @Test
    fun `inverted polarity (downward dips like real torch-on fingertip) is accepted`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(76.0, polarity = -1.0))
        assertTrue("physiological expected, reasons=${a.reasons}", a.physiological)
        assertEquals(76.0, a.bpm!!, 1.5)
    }

    @Test
    fun `different sampling rate 15 hz`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(90.0, fs = 15.0))
        assertTrue(a.physiological)
        assertEquals(90.0, a.bpm!!, 2.0)
    }

    @Test
    fun `too short input returns null bpm`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(70.0, durationSec = 2.0))
        assertNull(a.bpm)
        assertFalse(a.physiological)
    }

    // ------------------------------------------------------------------ liveness / rejection

    @Test
    fun `white noise is not physiological`() {
        val rnd = Random(7)
        val s = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < 20.0) {
            s.add(HeartRateAnalyzer.Sample(t, 1.0 + 0.05 * rnd.nextGaussian()))
            t += 1.0 / 30.0
        }
        val a = HeartRateAnalyzer().analyze(s)
        assertFalse("white noise must be rejected, reasons=${a.reasons}", a.physiological)
        assertNull(a.bpm)
        assertTrue("quality should be low: ${a.quality}", a.quality < 0.45)
    }

    /**
     * Auto-exposure "hunting": the camera's AE control loop oscillates around its target,
     * producing a quasi-sinusoidal brightness wave inside the heart-rate band. It is
     * spectrally concentrated (periodicity power high) — exactly what fooled v1.0.0 —
     * but it is symmetric (skewness ~ 0) and has no pulse shape, so the v1.1.0 gate
     * must reject it.
     */
    @Test
    fun `AE-hunting oscillation is rejected even though it is periodic`() {
        val rnd = Random(11)
        val s = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < 20.0) {
            // quasi-sinusoidal 1.25 Hz "exposure wobble" (75 bpm) + tiny noise
            val v = 1.0 + 0.06 * Math.sin(2 * Math.PI * 1.25 * t + 0.3) + 0.004 * rnd.nextGaussian()
            s.add(HeartRateAnalyzer.Sample(t, v))
            t += 1.0 / 30.0
        }
        val a = HeartRateAnalyzer().analyze(s)
        assertFalse("sinusoidal AE artefact must be rejected, reasons=${a.reasons}", a.physiological)
        assertNull("no BPM should be published", a.bpm)
        assertTrue("skewness should be near zero: ${a.skewness}", a.skewness < 0.10)
    }

    @Test
    fun `pure sinusoid at heart-rate frequency is rejected (no pulse shape)`() {
        val s = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < 20.0) {
            s.add(HeartRateAnalyzer.Sample(t, 1.0 + 0.06 * Math.sin(2 * Math.PI * 1.2 * t)))
            t += 1.0 / 30.0
        }
        val a = HeartRateAnalyzer().analyze(s)
        assertFalse(a.physiological)
    }

    @Test
    fun `moderate noise is either accurate or rejected - never a confident wrong number`() {
        // noise 0.25 vs pulse RMS ~0.04 -> about -8 dB in-band SNR, a hard real-world case
        val a = HeartRateAnalyzer().analyze(synthPpg(80.0, noise = 0.25))
        if (a.physiological) {
            assertEquals(80.0, a.bpm!!, 4.0)
        } else {
            assertNull(a.bpm) // gate correctly refuses to publish
        }
    }

    @Test
    fun `extreme noise is rejected`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(80.0, noise = 0.5))
        assertFalse(a.physiological)
        assertTrue("quality must be low, got ${a.quality}", a.quality < 0.35)
    }

    // ------------------------------------------------------------------ feature-level tests

    @Test
    fun `perfusion index is physiological for clean pulse and small for noise`() {
        val fs = 30.0
        val n = 600
        // realistic fingertip AC amplitude: ~3 % of the DC level
        val acAmp = 0.03
        val clean = DoubleArray(n) { i ->
            val ph = 2 * Math.PI * 1.2 * i / fs
            acAmp * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6))
        }
        val dc = 1.0
        val pi = (SignalProcessor.percentile(clean, 95.0) - SignalProcessor.percentile(clean, 5.0)) / dc * 100.0
        assertTrue("PI should be in a plausible range, got $pi", pi > 0.2 && pi < 40.0)

        // no pulsatile content: a flat signal with sub-LSB noise -> PI below the 0.20 % gate
        val rnd = Random(3)
        val flat = DoubleArray(n) { rnd.nextGaussian() * 0.0003 }
        val piFlat = (SignalProcessor.percentile(flat, 95.0) - SignalProcessor.percentile(flat, 5.0)) / dc * 100.0
        assertTrue("flat signal PI should be below the gate, got $piFlat", piFlat < 0.2)
    }

    @Test
    fun `skewness separates pulsatile shape from sinusoid and noise`() {
        val fs = 30.0
        val n = 600
        val pulse = DoubleArray(n) { i ->
            val ph = 2 * Math.PI * 1.2 * i / fs
            Math.sin(ph) + 0.4 * Math.sin(2 * ph + 0.6) + 0.12 * Math.sin(3 * ph + 1.1)
        }
        val skewPulse = SignalProcessor.skewness(pulse)
        assertTrue("pulse skewness should be meaningful, got $skewPulse", Math.abs(skewPulse) >= 0.10)

        val sine = DoubleArray(n) { i -> Math.sin(2 * Math.PI * 1.2 * i / fs) }
        assertTrue("sinusoid skewness should be ~0, got ${SignalProcessor.skewness(sine)}", Math.abs(SignalProcessor.skewness(sine)) < 0.05)

        val rnd = Random(5)
        val noise = DoubleArray(n) { rnd.nextGaussian() }
        assertTrue("noise skewness should be small, got ${SignalProcessor.skewness(noise)}", Math.abs(SignalProcessor.skewness(noise)) < 0.25)
    }

    @Test
    fun `beat template correlation is high for clean beats and low for noise`() {
        val fs = 30.0
        val n = 900
        val pulse = DoubleArray(n) { i ->
            val ph = 2 * Math.PI * 1.3 * i / fs
            Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6)
        }
        val peaks = SignalProcessor.detectPeaks(pulse, fs)
        assertTrue("peaks found: ${peaks.size}", peaks.size >= 6)
        val r = SignalProcessor.templateCorrelation(pulse, peaks)
        assertTrue("clean template r should be high, got $r", r > 0.85)

        val rnd = Random(9)
        val noise = DoubleArray(n) { rnd.nextGaussian() }
        val peaksNoise = SignalProcessor.detectPeaks(noise, fs)
        val rNoise = SignalProcessor.templateCorrelation(noise, peaksNoise)
        assertTrue("noise template r should be low, got $rNoise", rNoise < 0.6)
    }

    @Test
    fun `periodicity power is high for clean pulse and low for noise`() {
        val fs = 30.0
        val n = 600
        val clean = DoubleArray(n) { Math.sin(2 * Math.PI * 1.2 * it / fs) }
        val pClean = SignalProcessor.periodicityPower(clean, fs, 72.0)
        assertTrue("pClean=$pClean", pClean > 0.9)
        val rnd = Random(3)
        val noisy = DoubleArray(n) { rnd.nextGaussian() }
        val pNoise = SignalProcessor.periodicityPower(noisy, fs, 72.0)
        assertTrue("pNoise=$pNoise", pNoise < 0.25)
    }

    @Test
    fun `bandpass filter has unity gain in passband and rejects DC and high frequencies`() {
        val fs = 30.0
        val n = 900
        fun ampAt(f: Double): Double {
            val x = DoubleArray(n) { Math.sin(2 * Math.PI * f * it / fs) }
            val y = SignalProcessor.bandpass(x, fs, 0.5, 4.0, 129)
            var s = 0.0
            var c = 0
            for (i in 200 until n - 200) { s += y[i] * y[i]; c++ }
            return Math.sqrt(s / c) * Math.sqrt(2.0)
        }
        val gMid = ampAt(1.41) // geometric centre of 0.5–4 Hz
        assertEquals(1.0, gMid, 0.08)
        assertTrue("DC should be rejected, got ${ampAt(0.05)}", ampAt(0.05) < 0.05)
        assertTrue("5 Hz should be rejected, got ${ampAt(5.0)}", ampAt(5.0) < 0.1)
    }

    @Test
    fun `acf recovers period of clean sinusoid`() {
        val fs = 30.0
        val y = DoubleArray(600) { Math.sin(2 * Math.PI * 1.3 * it / fs) } // 78 bpm
        val bpm = SignalProcessor.acfBpm(y, fs)
        assertEquals(78.0, bpm!!, 1.0)
    }

    @Test
    fun `peak bpm from synthetic peaks`() {
        val fs = 30.0
        val peaks = IntArray(20) { (it * 0.8 * fs).toInt() }
        val bpm = SignalProcessor.bpmFromPeaks(peaks, fs)
        assertEquals(75.0, bpm!!, 1.0)
    }
}
