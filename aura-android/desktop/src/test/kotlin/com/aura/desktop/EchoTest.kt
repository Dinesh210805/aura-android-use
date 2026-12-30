package com.aura.desktop

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** The canceller on made-up sound, with no microphone or speaker. */
class EchoTest {
    private val random = Random(7)

    /** Noise that swells and fades about four times a second, as speech does. */
    private fun speech(seconds: Int, rate: Int, seed: Int): DoubleArray {
        val noise = Random(seed)
        var smooth = 0.0
        return DoubleArray(seconds * rate) { i ->
            smooth = 0.7 * smooth + 0.3 * (noise.nextDouble() * 2 - 1)
            smooth * maxOf(0.0, sin(2 * PI * 4 * i / rate)) * 0.6
        }
    }

    private fun frame(all: DoubleArray, at: Int, size: Int) = ByteArray(size * 2).also { out ->
        for (i in 0 until size) {
            val v = (all[at * size + i].coerceIn(-1.0, 1.0) * 32767).toInt()
            out[2 * i] = v.toByte(); out[2 * i + 1] = (v shr 8).toByte()
        }
    }

    private fun power(frames: List<ByteArray>) = frames.sumOf { f -> (0 until f.size / 2).sumOf { val s = ((f[2 * it].toInt() and 0xff) or (f[2 * it + 1].toInt() shl 8)) / 32768.0; s * s } }
    private fun db(ratio: Double) = 10 * log10(ratio)

    /** What the mic hears and what is left of it over the last [measured] seconds of [seconds]. */
    private fun run(seconds: Int, measured: Int, person: DoubleArray?): Pair<Double, Double> {
        val canceller = EchoCanceller.create()
        assumeNotNull(canceller)
        val far48 = speech(seconds, 48_000, seed = 1)
        val far = DoubleArray(seconds * 24_000) { far48[2 * it] }
        val delay = 16 * 90 // 90 ms from the speaker's buffer to the mic
        val near = DoubleArray(seconds * 16_000) { i ->
            val echo = if (i >= delay) far48[3 * (i - delay)] * 0.4 else 0.0
            echo + (person?.get(i) ?: 0.0) + (random.nextDouble() - 0.5) * 0.0005
        }
        val before = mutableListOf<ByteArray>()
        val after = mutableListOf<ByteArray>()
        canceller!!.use {
            for (at in 0 until seconds * 100) {
                it.playing(frame(far, at, 240))
                val heard = frame(near, at, 160)
                val left = it.heard(heard)
                if (at >= (seconds - measured) * 100) { before += heard; after += left }
            }
        }
        return power(before) to power(after)
    }

    @Test fun `AURA's own voice is taken out of what the mic hears`() {
        val (before, after) = run(seconds = 8, measured = 3, person = null)
        assertTrue("only ${db(before / after)} dB quieter", db(before / after) >= 20)
    }

    @Test fun `a person talking over AURA is still heard`() {
        val person = speech(8, 16_000, seed = 2).mapIndexed { i, v -> if (i >= 5 * 16_000) v else 0.0 }.toDoubleArray()
        val spoken = (0 until 300).map { frame(person, 500 + it, 160) }
        val (_, after) = run(seconds = 8, measured = 3, person = person)
        assertTrue("${db(after / power(spoken))} dB of the person is left", db(after / power(spoken)) >= -10)
    }
}
