package com.pulselens.hr.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * JVM-side validation of the DSP pipeline with synthetic PPG-like signals.
 * A real fingertip PPG is roughly: strong DC + a pulsatile component at the heart
 * rate (fundamental + 2nd/3rd harmonic, creating a dicrotic-notch-like double peak)
 * + slow baseline drift + noise, sampled irregularly at 15–30 Hz (camera frame rate).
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
    ): List<HeartRateAnalyzer.Sample> {
        val rnd = Random(seed)
        val f0 = bpm / 60.0
        val amp = 0.05 // pulsatile amplitude relative to DC=1.0 (realistic ~1-8% modulation)
        val out = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < durationSec) {
            // pulse shape: fundamental + 2nd harmonic + small 3rd
            val ph = 2 * Math.PI * f0 * t
            val pulse = amp * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6) + 0.10 * Math.sin(3 * ph + 1.1))
            val dc = 1.0 + drift * Math.sin(2 * Math.PI * 0.06 * t) // slow breathing/thermal drift
            val v = dc + pulse + noise * rnd.nextGaussian()
            out.add(HeartRateAnalyzer.Sample(t, v))
            // irregular frame timing: 1/fs ± jitter
            t += (1.0 / fs) * (1.0 + jitter * (rnd.nextDouble() - 0.5))
        }
        return out
    }

    @Test
    fun `clean 72 bpm signal within 1 bpm`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(72.0))
        assertNotNull(a.bpm)
        assertEquals(72.0, a.bpm!!, 1.0)
        assertTrue("quality should be decent, got ${a.quality}", a.quality > 0.35)
    }

    @Test
    fun `clean 55 bpm resting signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(55.0))
        assertEquals(55.0, a.bpm!!, 1.5)
    }

    @Test
    fun `clean 120 bpm signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(120.0))
        assertEquals(120.0, a.bpm!!, 1.5)
    }

    @Test
    fun `clean 165 bpm exercise signal`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(165.0))
        assertEquals(165.0, a.bpm!!, 2.5)
    }

    @Test
    fun `moderate noise still recovers rate`() {
        // noise 0.25 vs pulse RMS ~0.04 -> about -8 dB in-band SNR, a hard real-world case
        val a = HeartRateAnalyzer().analyze(synthPpg(80.0, noise = 0.25))
        assertNotNull(a.bpm)
        assertEquals(80.0, a.bpm!!, 3.0)
    }

    @Test
    fun `extreme noise is flagged by low quality rather than trusted`() {
        // At this noise level (in-band SNR below -14 dB) no optical estimate is reliable;
        // the contract is that quality drops so the UI will not present a confident reading.
        val a = HeartRateAnalyzer().analyze(synthPpg(80.0, noise = 0.5))
        assertTrue("quality must be low, got ${a.quality}", a.quality < 0.35)
    }

    @Test
    fun `different sampling rate 15 hz`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(90.0, fs = 15.0))
        assertEquals(90.0, a.bpm!!, 2.0)
    }

    @Test
    fun `white noise gives low quality`() {
        val rnd = Random(7)
        val s = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < 20.0) {
            s.add(HeartRateAnalyzer.Sample(t, 1.0 + 0.05 * rnd.nextGaussian()))
            t += 1.0 / 30.0
        }
        val a = HeartRateAnalyzer().analyze(s)
        assertTrue("white noise should not have high quality: ${a.quality}", a.quality < 0.45)
    }

    @Test
    fun `too short input returns null bpm`() {
        val a = HeartRateAnalyzer().analyze(synthPpg(70.0, durationSec = 2.0))
        assertEquals(null, a.bpm)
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
            val y = SignalProcessor.bandpass(x, fs, 0.7, 4.0, 129)
            var s = 0.0
            var c = 0
            for (i in 200 until n - 200) { s += y[i] * y[i]; c++ }
            return Math.sqrt(s / c) * Math.sqrt(2.0)
        }
        val gMid = ampAt(1.67) // geometric centre
        assertEquals(1.0, gMid, 0.05)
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
        // peaks every 0.8 s -> 75 bpm
        val peaks = IntArray(20) { (it * 0.8 * fs).toInt() }
        val bpm = SignalProcessor.bpmFromPeaks(peaks, fs)
        assertEquals(75.0, bpm!!, 1.0)
    }
}
