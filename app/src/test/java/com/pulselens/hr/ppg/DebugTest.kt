package com.pulselens.hr.ppg

import org.junit.Test
import java.util.Random

class DebugTest {
    @Test
    fun debug() {
        val fs = 30.0
        fun synth(bpm: Double, noise: Double): List<HeartRateAnalyzer.Sample> {
            val rnd = Random(42)
            val f0 = bpm / 60.0
            val amp = 0.05
            val out = ArrayList<HeartRateAnalyzer.Sample>()
            var t = 0.0
            while (t < 20.0) {
                val ph = 2 * Math.PI * f0 * t
                val pulse = amp * (Math.sin(ph) + 0.35 * Math.sin(2 * ph + 0.6) + 0.10 * Math.sin(3 * ph + 1.1))
                val dc = 1.0 + 0.15 * Math.sin(2 * Math.PI * 0.06 * t)
                val v = dc + pulse + noise * rnd.nextGaussian()
                out.add(HeartRateAnalyzer.Sample(t, v))
                t += (1.0 / fs) * (1.0 + 0.25 * (rnd.nextDouble() - 0.5))
            }
            return out
        }
        for ((bpm, noise) in listOf(72.0 to 0.06, 80.0 to 0.25, 80.0 to 0.5, 165.0 to 0.06, 45.0 to 0.06)) {
            val a = HeartRateAnalyzer().analyze(synth(bpm, noise))
            println("bpm=$bpm noise=$noise -> est=${a.bpm} q=${a.quality} S=${a.spectralBpm} A=${a.acfBpm} beats=${a.beats} reasons=${a.reasons}")
        }
    }
}
