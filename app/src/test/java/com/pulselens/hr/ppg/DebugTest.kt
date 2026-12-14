package com.pulselens.hr.ppg

import org.junit.Test
import java.util.Random

class DebugTest {
    private fun synth(bpm: Double, noise: Double, polarity: Double = 1.0): List<HeartRateAnalyzer.Sample> {
        val rnd = Random(42)
        val f0 = bpm / 60.0
        val amp = 0.05
        val out = ArrayList<HeartRateAnalyzer.Sample>()
        var t = 0.0
        while (t < 20.0) {
            val ph = 2 * Math.PI * f0 * t
            val pulse = polarity * amp * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6) + 0.10 * Math.sin(3 * ph + 1.1))
            val dc = 1.0 + 0.15 * Math.sin(2 * Math.PI * 0.06 * t)
            val v = dc + pulse + noise * rnd.nextGaussian()
            out.add(HeartRateAnalyzer.Sample(t, v))
            t += (1.0 / 30.0) * (1.0 + 0.25 * (rnd.nextDouble() - 0.5))
        }
        return out
    }

    @Test
    fun debug() {
        for ((bpm, pol) in listOf(72.0 to 1.0, 55.0 to 1.0, 120.0 to 1.0, 165.0 to 1.0, 76.0 to -1.0, 45.0 to 1.0)) {
            val a = HeartRateAnalyzer().analyze(synth(bpm, 0.06, pol))
            println("bpm=$bpm pol=$pol -> phys=${a.physiological} est=${a.bpm} q=${"%.3f".format(a.quality)} PI=${"%.2f".format(a.perfusionPct)} skew=${"%.3f".format(a.skewness)} tmpl=${"%.3f".format(a.templateR)} beats=${a.beats} reasons=${a.reasons}")
        }
    }
}
