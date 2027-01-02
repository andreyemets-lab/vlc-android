// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.sin

class SpeechMeterTest {

    private fun tone(frequency: Int, rate: Int, channels: Int, seconds: Double, volume: Int = 8_000) = ShortArray((seconds * rate).toInt() * channels) {
        (volume * sin(2 * PI * frequency * (it / channels) / rate)).toInt().toShort()
    }

    private fun measure(rate: Int, channels: Int, vararg sounds: ShortArray): FloatArray {
        val meter = SpeechMeter(rate, channels)
        sounds.forEach { meter.add(ShortBuffer.wrap(it)) }
        assertEquals(sounds.sumOf { it.size } / channels * 50 / rate, meter.size)
        return meter.levels
    }

    @Test
    fun theVoicesStandOutOfTheOtherSounds() {
        fun level(frequency: Int) = measure(44_100, 2, tone(frequency, 44_100, 2, 1.0))[25]
        assertTrue(level(1_000) > 70)
        assertTrue(level(1_000) - level(50) > 25)
        assertTrue(level(1_000) - level(12_000) > 15)
        assertTrue(measure(44_100, 2, ShortArray(88_200)).all { it == 0f })
    }

    @Test
    fun eachStepIsAtItsPlace() {
        // 48 000 and 44 100 samples don't give the same number of samples for each step
        for (rate in listOf(22_050, 44_100, 48_000)) {
            val levels = measure(rate, 1, ShortArray(rate * 3), tone(800, rate, 1, 0.5), ShortArray(rate * 2))
            assertEquals(150, levels.indexOfFirst { it > 40 })
            assertTrue(levels.indexOfLast { it > 40 } in 174..177)
        }
    }

    @Test
    fun theSoundComesInPartsOfAnySize() {
        val sound = tone(500, 44_100, 6, 2.0)
        val meter = SpeechMeter(44_100, 6)
        sound.toList().chunked(6 * 1_024).forEach { meter.add(ShortBuffer.wrap(it.toShortArray())) }
        assertTrue(measure(44_100, 6, sound).contentEquals(meter.levels))
    }

    @Test
    fun thereIsNoLimit() {
        val meter = SpeechMeter(8_000, 1)
        repeat(700) { meter.add(ShortBuffer.wrap(ShortArray(8_000))) }
        assertEquals(35_000, meter.levels.size)
    }
}
