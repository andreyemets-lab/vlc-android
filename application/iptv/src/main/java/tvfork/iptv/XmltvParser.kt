// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Reads the XMLTV guides. They can be very large: only the wanted channels and period are kept.
 */
object XmltvParser {

    /**
     * @param input the guide, plain or gzipped
     * @param channels the channels to read the programmes of
     * @param from start of the period to keep, in milliseconds
     * @param to end of the period to keep, in milliseconds
     */
    fun parse(input: InputStream, channels: List<IptvChannel>, from: Long, to: Long): EpgGuide {
        val handler = Handler(
            wantedIds = channels.mapNotNullTo(HashSet()) { it.tvgId?.lowercase() },
            wantedNames = channels.flatMapTo(HashSet()) { channel ->
                listOfNotNull(channel.name, channel.tvgName).map { normalizeChannelName(it) }
            }.apply { remove("") },
            from = from,
            to = to
        )
        try {
            SAXParserFactory.newInstance().newSAXParser().parse(InputSource(unzip(input)), handler)
        } catch (e: SAXException) {
            // Many guides have an invalid character somewhere: keep what was read before it
            if (handler.isEmpty) throw IOException("Invalid TV guide", e)
        } catch (e: IOException) {
            if (handler.isEmpty) throw e
        }
        return handler.toGuide()
    }

    private fun unzip(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val zipped = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return if (zipped) GZIPInputStream(buffered) else buffered
    }

    /**
     * Parses "20261222013000 +0200". The seconds, minutes and offset are optional. XMLTV times without offset are in UTC.
     *
     * @return the time in milliseconds, or -1 if it's not valid
     */
    fun parseTime(value: String?): Long {
        if (value == null) return -1L
        val digits = value.takeWhile { it in '0'..'9' }
        if (digits.length < 8) return -1L
        fun part(start: Int, length: Int) = if (digits.length >= start + length) digits.substring(start, start + length).toInt() else 0
        val month = part(4, 2)
        val day = part(6, 2)
        if (month !in 1..12 || day !in 1..31) return -1L
        val seconds = daysFromEpoch(part(0, 4), month, day) * 86_400L + part(8, 2) * 3_600L + part(10, 2) * 60L + part(12, 2)
        return (seconds - parseOffset(value.substring(digits.length).trim())) * 1_000L
    }

    private fun parseOffset(offset: String): Long {
        val sign = when (offset.firstOrNull()) {
            '+' -> 1
            '-' -> -1
            else -> return 0L
        }
        val digits = offset.drop(1).filter { it in '0'..'9' }
        if (digits.length < 4) return 0L
        return sign * (digits.substring(0, 2).toInt() * 3_600L + digits.substring(2, 4).toInt() * 60L)
    }

    /** java.time isn't available on the older Android versions without desugaring */
    private fun daysFromEpoch(year: Int, month: Int, day: Int): Long {
        val shiftedYear = if (month <= 2) year - 1 else year
        val era = (if (shiftedYear >= 0) shiftedYear else shiftedYear - 399) / 400
        val yearOfEra = shiftedYear - era * 400
        val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era * 146_097L + dayOfEra - 719_468L
    }

    private class Handler(
        private val wantedIds: Set<String>,
        private val wantedNames: Set<String>,
        private val from: Long,
        private val to: Long
    ) : DefaultHandler() {
        private val idsByName = HashMap<String, String>()
        private val idsFromNames = HashSet<String>()
        private val programs = HashMap<String, ArrayList<EpgProgram>>()

        private val text = StringBuilder()
        private var readText = false
        private var channelId: String? = null
        private var program: EpgProgram? = null

        val isEmpty: Boolean get() = programs.isEmpty()

        fun toGuide(): EpgGuide {
            val sorted = programs.mapValues { (_, list) -> closeOpenPrograms(list.sortedBy { it.start }) }
            return EpgGuide(sorted, idsByName)
        }

        /** The stop time is optional: such a programme lasts until the next one */
        private fun closeOpenPrograms(list: List<EpgProgram>) = list.mapIndexedNotNull { index, program ->
            when {
                program.stop > program.start -> program
                index + 1 < list.size -> program.copy(stop = list[index + 1].start)
                else -> null
            }
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            when (nameOf(localName, qName)) {
                "channel" -> channelId = attributes.getValue("id")?.lowercase()
                "display-name" -> startText()
                "programme" -> {
                    val id = attributes.getValue("channel")?.lowercase()
                    channelId = id
                    program = null
                    if (id == null || (id !in wantedIds && id !in idsFromNames)) return
                    val start = parseTime(attributes.getValue("start"))
                    val stop = parseTime(attributes.getValue("stop"))
                    if (start < 0 || start > to || (stop in 0 until from)) return
                    program = EpgProgram(start, stop, "")
                }
                // Only the first title is kept: the next ones are translations
                "title" -> if (program?.title?.isEmpty() == true) startText()
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (nameOf(localName, qName)) {
                "channel" -> channelId = null
                "display-name" -> {
                    val name = normalizeChannelName(endText())
                    channelId?.let { id ->
                        if (name in wantedNames) {
                            idsByName.getOrPut(name) { id }
                            idsFromNames.add(id)
                        }
                    }
                }
                "title" -> if (readText) program = program?.copy(title = endText())
                "programme" -> {
                    val id = channelId
                    program?.takeIf { it.title.isNotEmpty() && id != null }?.let { programs.getOrPut(id!!) { ArrayList() }.add(it) }
                    program = null
                    channelId = null
                }
            }
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            if (readText) text.append(chars, start, length)
        }

        /** The guides reference xmltv.dtd: never load it, or any other external entity */
        @Throws(SAXException::class)
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

        private fun nameOf(localName: String?, qName: String?) = if (localName.isNullOrEmpty()) qName else localName

        private fun startText() {
            text.setLength(0)
            readText = true
        }

        private fun endText(): String {
            readText = false
            return text.toString().trim()
        }
    }
}

/**
 * The programmes of the channels, sorted by time.
 */
class EpgGuide(private val programsById: Map<String, List<EpgProgram>>, private val idsByName: Map<String, String>) {

    val isEmpty: Boolean get() = programsById.isEmpty()

    fun programs(channel: IptvChannel): List<EpgProgram> {
        channel.tvgId?.lowercase()?.let { programsById[it] }?.let { return it }
        return listOfNotNull(channel.tvgName, channel.name)
            .firstNotNullOfOrNull { name -> idsByName[normalizeChannelName(name)]?.let { programsById[it] } }
            .orEmpty()
    }

    fun current(channel: IptvChannel, now: Long): EpgProgram? = programs(channel).lastOrNull { it.start <= now }?.takeIf { it.isOn(now) }

    fun next(channel: IptvChannel, now: Long): EpgProgram? = programs(channel).firstOrNull { it.start > now }

    /** Merges the guides, this one coming first when both have the same channel */
    operator fun plus(other: EpgGuide) = EpgGuide(other.programsById + programsById, other.idsByName + idsByName)

    companion object {
        val EMPTY = EpgGuide(emptyMap(), emptyMap())
    }
}
