// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class SubtitleSyncTest {

    private val steps = SpeechMeter.STEPS_PER_SECOND

    /** What is said in an episode, in seconds */
    private fun phrases(seed: Long, length: Int = 1_200): List<ClosedFloatingPointRange<Double>> {
        val random = Random(seed)
        val phrases = ArrayList<ClosedFloatingPointRange<Double>>()
        var time = 3.0
        while (time < length) {
            val end = time + 0.6 + 2.4 * random.nextDouble()
            phrases.add(time..end)
            // The scenes are separated
            time = end + 0.1 + if (random.nextInt(8) == 0) 12 * random.nextDouble() else 1.5 * random.nextDouble()
        }
        return phrases
    }

    /** Its sound: words over a noise, and some music */
    private fun soundOf(phrases: List<ClosedFloatingPointRange<Double>>, minutes: Int, seed: Long = 1): FloatArray {
        val random = Random(seed)
        val levels = FloatArray(minutes * 60 * steps) { 30 + 10 * random.nextFloat() }
        for (i in levels.indices) if (i / steps % 90 in 60..75) levels[i] += 15f
        for (phrase in phrases) for (i in (phrase.start * steps).toInt() until (phrase.endInclusive * steps).toInt())
            if (i in levels.indices && i % 20 < 16) levels[i] = levels[i].coerceAtLeast(45 + 15 * random.nextFloat())
        return levels
    }

    /** They are never exactly at the same time as the words, and some aren't there */
    private fun subtitlesOf(phrases: List<ClosedFloatingPointRange<Double>>, scale: Double, delay: Double, seed: Long = 2): List<SubtitleText.Cue> {
        val random = Random(seed)
        return phrases.filter { random.nextInt(10) != 0 }.map {
            SubtitleText.Cue((it.start - 0.1 * random.nextDouble() - delay) / scale, (it.endInclusive + 0.5 * random.nextDouble() - delay) / scale)
        }
    }

    @Test
    fun theSubtitlesAreMovedToTheWords() {
        val phrases = phrases(1)
        for (delay in listOf(-4.8, 0.0, 2.25, 31.0)) {
            val fit = SubtitleSync(subtitlesOf(phrases, 1.0, delay)).find(soundOf(phrases, 4))!!
            assertEquals(1.0, fit.scale, 0.0)
            assertEquals(delay, fit.delay, 0.15)
            assertTrue(fit.likeness > 0.45)
        }
    }

    @Test
    fun theVideoCanBeFaster() {
        val phrases = phrases(2)
        for (scale in listOf(25 / 23.976, 23.976 / 25)) {
            val fit = SubtitleSync(subtitlesOf(phrases, scale, 1.5)).find(soundOf(phrases, 4))!!
            assertEquals(scale, fit.scale, 0.0)
            assertEquals(1.5, fit.delay, 0.15)
        }
    }

    @Test
    fun theSubtitlesOfAnotherEpisodeFitNowhere() {
        for (seed in 3L..8L) {
            val sync = SubtitleSync(subtitlesOf(phrases(seed), 1.0, 0.0))
            for (minutes in 3..6) assertNull(sync.find(soundOf(phrases(seed + 10), minutes)))
        }
    }

    @Test
    fun moreThanAFewWordsAreNeeded() {
        val phrases = phrases(1)
        assertNull(SubtitleSync(subtitlesOf(phrases, 1.0, 0.0).take(10)).find(soundOf(phrases, 4)))
        assertNull(SubtitleSync(emptyList()).find(soundOf(phrases, 4)))
        assertNull(SubtitleSync(subtitlesOf(phrases, 1.0, 0.0)).find(FloatArray(0)))
        assertNull(SubtitleSync(subtitlesOf(phrases, 1.0, 0.0)).find(FloatArray(200 * steps)))
    }

    @Test
    fun nobodySeesASmallDifference() {
        val fit = SubtitleSync.Fit(1.0, -4.8, 0.5)
        assertTrue(fit.isCloseTo(SubtitleSync.Fit(1.0, -4.6, 0.4)))
        assertTrue(!fit.isCloseTo(SubtitleSync.Fit(1.0, -4.3, 0.5)))
        assertTrue(!fit.isCloseTo(SubtitleSync.Fit(25 / 23.976, -4.8, 0.5)))
        assertNotNull(SubtitleSync(subtitlesOf(phrases(1), 1.0, -4.8), fit).find(soundOf(phrases(1), 3)))
    }
}
