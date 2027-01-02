// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Measures the voices of a stream from its beginning, whatever is being watched. Nothing is heard */
internal class StreamVoices(private val sound: StreamSound) : Closeable {

    private var decoder: MediaCodec? = null
    private var meter: SpeechMeter? = null
    private val output = MediaCodec.BufferInfo()

    /** What the decoder has been given, in microseconds */
    private var given = 0L

    /** When the sound starts, in microseconds of the clock of the stream. null until something has been read */
    var start: Long? = null
        private set

    /** See [SpeechMeter.levels] */
    val levels: FloatArray get() = meter?.levels ?: FloatArray(0)

    /** In seconds */
    val length: Int get() = (meter?.size ?: 0) / SpeechMeter.STEPS_PER_SECOND

    /**
     * Reads a few seconds more.
     *
     * @return false at the end of the stream, or if nothing more can be read
     * @throws IOException if it can't be decoded
     */
    @Throws(IOException::class)
    fun readMore(): Boolean {
        val part = sound.next() ?: return false
        if (start == null) start = part.start
        try {
            val decoder = decoder ?: createDecoder(part.frames.first()).also { decoder = it }
            for (frame in part.frames) {
                val index = awaitInput(decoder)
                decoder.getInputBuffer(index)!!.put(part.data, frame.offset, frame.size)
                decoder.queueInputBuffer(index, 0, frame.size, given, 0)
                given += AacFrame.LENGTH * 1_000_000L / frame.rate
                measure(decoder)
            }
        } catch (e: RuntimeException) {
            // The decoders have many of them, which depend on the device
            throw IOException("The sound can't be decoded", e)
        }
        return true
    }

    private fun awaitInput(decoder: MediaCodec): Int {
        repeat(MAX_ATTEMPTS) {
            val index = decoder.dequeueInputBuffer(ATTEMPT_TIME)
            if (index >= 0) return index
            // It can need the place of what is already decoded
            measure(decoder)
        }
        throw IOException("The decoder doesn't answer")
    }

    private fun measure(decoder: MediaCodec) {
        while (true) {
            val index = decoder.dequeueOutputBuffer(output, 0L)
            if (index >= 0) {
                meter?.add(decoder.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder()).asShortBuffer())
                decoder.releaseOutputBuffer(index, false)
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                // The rate can be twice the one of the stream (HE-AAC)
                val next = SpeechMeter(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                val last = meter
                if (last == null || last.size == 0) meter = next
                // What changes can also be something else
                else if (next.rate != last.rate || next.channels != last.channels) throw IOException("The sound has changed")
            } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return
        }
    }

    private fun createDecoder(frame: AacFrame): MediaCodec {
        val type = MediaFormat.MIMETYPE_AUDIO_AAC
        // The one of Android itself: the one of a TV can be needed by what is being watched
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { codec ->
            !codec.isEncoder && (codec.name.startsWith("OMX.google.") || codec.name.startsWith("c2.android.")) &&
                    codec.supportedTypes.any { it.equals(type, ignoreCase = true) }
        }?.name
        val decoder = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(type)
        try {
            val format = MediaFormat.createAudioFormat(type, frame.rate, frame.channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(frame.configuration))
            decoder.configure(format, null, null, 0)
            decoder.start()
            meter = SpeechMeter(frame.rate, frame.channels)
        } catch (e: RuntimeException) {
            decoder.release()
            throw e
        }
        return decoder
    }

    override fun close() {
        decoder?.release()
        decoder = null
    }

    private companion object {
        /** In microseconds */
        private const val ATTEMPT_TIME = 10_000L
        private const val MAX_ATTEMPTS = 300
    }
}
