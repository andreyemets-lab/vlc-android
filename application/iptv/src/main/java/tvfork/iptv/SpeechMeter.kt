// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Measures a sound in the range of the voices, 50 times per second: it's enough to see when someone speaks, see [SubtitleSync].
 *
 * @param rate samples per second and per channel
 */
class SpeechMeter(val rate: Int, val channels: Int) {

    private val lowest = Filter.highPass(300.0 / rate)
    private val highest = Filter.lowPass(3_000.0 / rate)

    private var values = FloatArray(10 * 60 * STEPS_PER_SECOND)

    /** How many steps have been measured */
    var size = 0
        private set

    /** In decibels */
    val levels: FloatArray get() = values.copyOf(size)

    private var samples = 0L
    private var energy = 0.0
    private var count = 0

    /** @param sound its channels are interleaved */
    fun add(sound: ShortBuffer) {
        while (sound.remaining() >= channels) {
            var sample = 0
            repeat(channels) { sample += sound.get() }
            val voice = highest.apply(lowest.apply(sample.toDouble() / channels))
            energy += voice * voice
            count++
            if (++samples * STEPS_PER_SECOND >= (size + 1L) * rate) endStep()
        }
    }

    private fun endStep() {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = (10 * log10(energy / count + 1)).toFloat()
        energy = 0.0
        count = 0
    }

    /** Of the second order, from the "Audio EQ Cookbook" of Robert Bristow-Johnson */
    private class Filter(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun apply(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }

        companion object {
            /** @param frequency a part of the rate */
            fun lowPass(frequency: Double) = create(frequency) { (1 - it) / 2 to 1 - it }

            fun highPass(frequency: Double) = create(frequency) { (1 + it) / 2 to -(1 + it) }

            private fun create(frequency: Double, gains: (Double) -> Pair<Double, Double>): Filter {
                val angle = 2 * PI * frequency
                val width = sin(angle) / sqrt(2.0)
                val (side, middle) = gains(cos(angle))
                val total = 1 + width
                return Filter(side / total, middle / total, side / total, -2 * cos(angle) / total, (1 - width) / total)
            }
        }
    }

    companion object {
        const val STEPS_PER_SECOND = 50
    }
}
