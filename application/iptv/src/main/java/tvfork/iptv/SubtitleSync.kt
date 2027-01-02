// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds the time between some subtitles and a video they have not been made for. There are often several versions of an
 * episode: some have a few seconds more at the beginning, or 25 pictures per second instead of 24.
 *
 * The subtitles are moved until they are there when someone speaks, whatever the language is.
 *
 * @param expected what is expected, because the other episodes need it: less is asked to believe it
 */
class SubtitleSync(private val cues: List<SubtitleText.Cue>, expected: Fit? = null) {

    /**
     * What makes the time of the sound from the one of the subtitles: `time * scale + delay`, in seconds.
     *
     * @property likeness 1 if there is always something to read when someone speaks, and nothing otherwise. 0 without any relation
     */
    class Fit(val scale: Double, val delay: Double, val likeness: Double) {
        /** Nobody can see the difference */
        fun isCloseTo(other: Fit) = scale == other.scale && abs(delay - other.delay) < 0.3
    }

    /** The best one of the last time: it only stays the same when it's the right one */
    private var last = expected

    /**
     * @param levels what [SpeechMeter] has measured from the beginning of the video. A few minutes are needed, more and more of
     * them can be given
     * @return null if nothing is sure yet
     */
    fun find(levels: FloatArray): Fit? {
        val voice = Voice(prominence(levels))
        val candidates = scales.map { scale ->
            val texts = merge(cues, scale)
            val likenesses = (-MAX_DELAY..MAX_DELAY step DELAY_STEP).map { it to voice.likeness(texts, it) }
            val best = likenesses.maxByOrNull { it.second }!!
            val other = likenesses.maxOf { (delay, likeness) -> if (abs(delay - best.first) > SAME_DELAY) likeness else 0.0 }
            Candidate(scale, texts, best.first, best.second, other)
        }
        val best = candidates.maxByOrNull { it.likeness }!!
        if (cues.count { (it.start * best.scale * STEPS).toInt() + best.delay in 0 until voice.size } < MIN_CUES) return null
        val fit = Fit(best.scale, voice.startWith(best.texts, best.delay).toDouble() / STEPS, best.likeness)
        val isSame = last?.isCloseTo(fit) ?: false
        last = fit
        val other = candidates.maxOf { if (it === best) it.other else it.likeness }
        val isUsual = fit.scale == 1.0 && abs(fit.delay) <= USUAL_DELAY
        if (fit.likeness < MIN_LIKENESS || !isUsual && levels.size < UNUSUAL_LENGTH) return null
        val least = if (!isUsual) UNUSUAL_ADVANTAGE else if (isSame) SMALL_ADVANTAGE else ADVANTAGE
        return if (fit.likeness - other >= least) fit else null
    }

    internal companion object {
        private const val STEPS = SpeechMeter.STEPS_PER_SECOND

        private val scales = listOf(1.0, 25 / 23.976, 23.976 / 25)
        private const val MAX_DELAY = 60 * STEPS
        private const val DELAY_STEP = 2

        /** Two delays closer than that are the same one */
        private const val SAME_DELAY = 3 * STEPS / 2

        private const val MIN_CUES = 15

        /** The right delay gives 0.2 to 0.6: it depends on the music */
        private const val MIN_LIKENESS = 0.18

        /**
         * How much better than any other delay it must be. With the subtitles of another episode, the best one is never that far:
         * 0.065 at most in thousands of comparisons, and 0.04 when it's twice the same.
         */
        private const val ADVANTAGE = 0.08
        private const val SMALL_ADVANTAGE = 0.06

        /** What is seldom needed must be surer: another speed, or more than these seconds */
        private const val USUAL_DELAY = 20.0
        private const val UNUSUAL_ADVANTAGE = 0.12
        private const val UNUSUAL_LENGTH = 4 * 60 * STEPS

        /** Two subtitles without silence between them */
        private const val MIN_GAP = 0.05

        /** The voice can be seen to start after such a silence, which is also what is compared on each side */
        private const val SILENCE = 7 * STEPS / 10
        private const val SIDE = STEPS / 2
        private const val MAX_CORRECTION = 6 * STEPS / 10
        private const val MIN_STARTS = 8

        /** In steps */
        private class Text(val start: Int, val end: Int)

        private class Candidate(val scale: Double, val texts: List<Text>, val delay: Int, val likeness: Double, val other: Double)

        private fun merge(cues: List<SubtitleText.Cue>, scale: Double): List<Text> {
            val texts = ArrayList<Text>()
            for (cue in cues.sortedBy { it.start }) {
                val start = (cue.start * scale * STEPS).roundToInt()
                val end = (cue.end * scale * STEPS).roundToInt()
                val last = texts.lastOrNull()
                if (last != null && start <= last.end + MIN_GAP * STEPS) texts[texts.lastIndex] = Text(last.start, max(last.end, end))
                else texts.add(Text(start, end))
            }
            return texts
        }

        /** How much each step stands out of the quietest ones around it, in decibels: the music and the noises last longer than the words */
        internal fun prominence(levels: FloatArray): FloatArray {
            val around = 2 * STEPS
            val window = FloatArray(2 * around / 5 + 1)
            val raw = FloatArray(levels.size) { step ->
                for (i in window.indices) window[i] = levels[(step - around + 5 * i).coerceIn(levels.indices)]
                window.sort()
                (levels[step] - window[window.size / 5]).coerceIn(0f, 20f)
            }
            return FloatArray(raw.size) { step ->
                var sum = 0f
                for (i in step - 2..step + 2) sum += raw.getOrElse(i) { 0f }
                sum / 5
            }
        }

        private class Voice(prominence: FloatArray) {
            val size = prominence.size
            private val sums = DoubleArray(size + 1)
            private val squares = DoubleArray(size + 1)

            init {
                for (i in 0 until size) {
                    sums[i + 1] = sums[i] + prominence[i]
                    squares[i + 1] = squares[i] + prominence[i] * prominence[i]
                }
            }

            /** @return their correlation, when the texts are put off by [delay] steps */
            fun likeness(texts: List<Text>, delay: Int): Double {
                // What both have
                val from = max(0, delay)
                val to = min(size, (texts.lastOrNull()?.end ?: 0) + delay)
                val length = to - from
                if (length < size * 6 / 10 || length <= 0) return 0.0
                var covered = 0
                var inside = 0.0
                for (text in texts) {
                    val start = max(from, text.start + delay)
                    val end = min(to, text.end + delay)
                    if (end > start) {
                        covered += end - start
                        inside += sums[end] - sums[start]
                    }
                    if (text.start + delay >= to) break
                }
                val mean = (sums[to] - sums[from]) / length
                val variance = (squares[to] - squares[from]) / length - mean * mean
                val part = covered.toDouble() / length
                val spread = sqrt(max(0.0, variance) * part * (1 - part))
                return if (spread < 1e-6) 0.0 else (inside / length - mean * part) / spread
            }

            /** The texts stay longer than the words, so that the delay found with all of it is a little too early: they must start together */
            fun startWith(texts: List<Text>, delay: Int): Int {
                val starts = texts.filterIndexed { i, text -> i == 0 || text.start - texts[i - 1].end >= SILENCE }.map { it.start }
                fun inside(start: Int, delay: Int) = start + delay in SIDE until size - SIDE
                if (starts.count { inside(it, delay) } < MIN_STARTS) return delay
                return (delay - MAX_CORRECTION..delay + MAX_CORRECTION).maxByOrNull { moved ->
                    starts.sumOf { start ->
                        val step = start + moved
                        if (inside(start, moved)) sums[step + SIDE] - 2 * sums[step] + sums[step - SIDE] else 0.0
                    }
                }!!
            }
        }
    }
}
