package com.example.cleantv.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

data class EpgData(
    val programsByChannel: Map<String, List<EpgProgram>> = emptyMap(),
    val aliasToChannelIds: Map<String, List<String>> = emptyMap(),
    val baseIdToChannelIds: Map<String, List<String>> = emptyMap()
) {
    val channelCount: Int get() = programsByChannel.size
}

/**
 * Low-memory, high-speed streaming XMLTV parser (.xml and .xml.gz).
 * - Strips optional UTF-8 BOM (EF BB BF) so Android's XmlPullParser never fails on epgshare01 feeds.
 * - Uses fast integer XMLTV timestamp parsing (no SimpleDateFormat overhead on 100k+ programmes).
 * - Captures <channel><display-name> aliases and normalized base IDs for cross-feed matching.
 */
object EpgParser {

    private val parenTagRegex = Regex("""\s*\([^)]*\)""")
    private val nonAlphaNumRegex = Regex("""[^a-z0-9]""")

    private val utcCalendar = ThreadLocal.withInitial {
        Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
    }

    fun normalizeName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val stripped = parenTagRegex.replace(raw, "").lowercase(Locale.US)
        return nonAlphaNumRegex.replace(stripped, "")
    }

    fun normalizeBaseId(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val beforeAt = raw.substringBefore('@')
        val beforeDot = beforeAt.substringBefore('.')
        return normalizeName(beforeDot)
    }

    fun normalizeIdIgnoringDots(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val beforeAt = raw.substringBefore('@').lowercase(Locale.US)
        val withoutCountry = beforeAt
            .removeSuffix(".in")
            .removeSuffix(".uk")
            .removeSuffix(".us")
            .removeSuffix(".pk")
            .removeSuffix(".bd")
        return nonAlphaNumRegex.replace(withoutCountry, "")
    }

    fun stripQualitySuffix(normalized: String): String {
        return when {
            normalized.length > 4 && normalized.endsWith("fhd") -> normalized.dropLast(3)
            normalized.length > 3 && normalized.endsWith("hd") -> normalized.dropLast(2)
            normalized.length > 3 && normalized.endsWith("sd") -> normalized.dropLast(2)
            else -> normalized
        }
    }

    private fun addAlias(
        map: MutableMap<String, MutableList<String>>,
        key: String,
        channelId: String
    ) {
        if (key.isEmpty() || channelId.isEmpty()) return
        val list = map.getOrPut(key) { ArrayList(2) }
        if (!list.contains(channelId)) {
            list.add(channelId)
        }
    }

    fun parse(rawStream: InputStream, nowMillis: Long = System.currentTimeMillis()): EpgData {
        val buffered = BufferedInputStream(rawStream, 16 * 1024)
        val decompressed = maybeGunzip(buffered)
        val noBomStream = stripUtf8Bom(decompressed)
        val reader = BufferedReader(InputStreamReader(noBomStream, Charsets.UTF_8), 16 * 1024)
        val maxWindowEnd = nowMillis + 24L * 60 * 60 * 1000 // keep next 24h only

        val result = HashMap<String, MutableList<EpgProgram>>()
        val aliasMap = HashMap<String, MutableList<String>>()
        val baseIdMap = HashMap<String, MutableList<String>>()

        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(reader)
        }

        var inChannel = false
        var currentDefChannelId = ""
        var inDisplayName = false
        val displayNameBuf = StringBuilder()

        var inProgramme = false
        var currentChannelId = ""
        var currentStart = 0L
        var currentEnd = 0L
        var inTitle = false
        var inDesc = false
        val titleBuf = StringBuilder()
        val descBuf = StringBuilder()
        var capturedTitle = ""
        var capturedDesc = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.orEmpty().lowercase(Locale.US)
                    when (tag) {
                        "channel" -> {
                            val cid = parser.getAttributeValue(null, "id")?.trim()?.lowercase(Locale.US).orEmpty()
                            if (cid.isNotEmpty()) {
                                inChannel = true
                                currentDefChannelId = cid
                                addAlias(baseIdMap, normalizeIdIgnoringDots(cid), cid)
                                addAlias(baseIdMap, normalizeBaseId(cid), cid)
                            } else {
                                inChannel = false
                            }
                        }

                        "display-name" -> {
                            if (inChannel) {
                                inDisplayName = true
                                displayNameBuf.setLength(0)
                            }
                        }

                        "programme" -> {
                            val ch = parser.getAttributeValue(null, "channel")?.trim()?.lowercase(Locale.US).orEmpty()
                            val start = parseXmlTvTime(parser.getAttributeValue(null, "start"))
                            val stop = parseXmlTvTime(parser.getAttributeValue(null, "stop"))
                            if (ch.isNotEmpty() && start > 0L && stop > nowMillis && start < maxWindowEnd) {
                                inProgramme = true
                                currentChannelId = ch
                                currentStart = start
                                currentEnd = stop
                                capturedTitle = ""
                                capturedDesc = ""
                                inTitle = false
                                inDesc = false
                            } else {
                                inProgramme = false
                            }
                        }

                        "title" -> {
                            if (inProgramme && capturedTitle.isEmpty()) {
                                inTitle = true
                                titleBuf.setLength(0)
                            }
                        }

                        "desc" -> {
                            if (inProgramme && capturedDesc.isEmpty()) {
                                inDesc = true
                                descBuf.setLength(0)
                            }
                        }
                    }
                }

                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    val txt = parser.text
                    if (!txt.isNullOrEmpty()) {
                        when {
                            inDisplayName -> displayNameBuf.append(txt)
                            inTitle -> titleBuf.append(txt)
                            inDesc && descBuf.length < 240 -> descBuf.append(txt)
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag = parser.name.orEmpty().lowercase(Locale.US)
                    when (tag) {
                        "display-name" -> {
                            if (inDisplayName) {
                                val normalized = normalizeName(displayNameBuf.toString())
                                if (normalized.isNotEmpty()) {
                                    addAlias(aliasMap, normalized, currentDefChannelId)
                                }
                                inDisplayName = false
                            }
                        }

                        "channel" -> {
                            inChannel = false
                            inDisplayName = false
                            currentDefChannelId = ""
                        }

                        "title" -> {
                            if (inTitle) {
                                capturedTitle = titleBuf.toString().trim()
                                inTitle = false
                            }
                        }

                        "desc" -> {
                            if (inDesc) {
                                capturedDesc = descBuf.toString().trim().take(200)
                                inDesc = false
                            }
                        }

                        "programme" -> {
                            if (inProgramme) {
                                if (capturedTitle.isNotEmpty()) {
                                    val list = result.getOrPut(currentChannelId) { ArrayList(8) }
                                    list.add(
                                        EpgProgram(
                                            channelId = currentChannelId,
                                            title = capturedTitle,
                                            description = capturedDesc,
                                            startMillis = currentStart,
                                            endMillis = currentEnd
                                        )
                                    )
                                }
                                inProgramme = false
                                inTitle = false
                                inDesc = false
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }

        // Index programme channel IDs too in case a feed omits <channel> header tags
        for (cid in result.keys) {
            addAlias(baseIdMap, normalizeIdIgnoringDots(cid), cid)
            addAlias(baseIdMap, normalizeBaseId(cid), cid)
        }

        // Keep programmes sorted chronologically for instant Now/Next lookups
        result.values.forEach { list -> list.sortBy { it.startMillis } }

        return EpgData(
            programsByChannel = result,
            aliasToChannelIds = aliasMap,
            baseIdToChannelIds = baseIdMap
        )
    }

    private fun maybeGunzip(buffered: BufferedInputStream): InputStream {
        buffered.mark(2)
        val b1 = buffered.read()
        val b2 = buffered.read()
        buffered.reset()
        return if (b1 == 0x1F && b2 == 0x8B) {
            GZIPInputStream(buffered, 16 * 1024)
        } else {
            buffered
        }
    }

    private fun stripUtf8Bom(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input, 16 * 1024)
        buffered.mark(3)
        val b1 = buffered.read()
        val b2 = buffered.read()
        val b3 = buffered.read()
        if (!(b1 == 0xEF && b2 == 0xBB && b3 == 0xBF)) {
            buffered.reset()
        }
        return buffered
    }

    internal fun parseXmlTvTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim()
        if (s.length < 14) return 0L
        val year = parseInt4(s, 0) ?: return 0L
        val month = parseInt2(s, 4) ?: return 0L
        val day = parseInt2(s, 6) ?: return 0L
        val hour = parseInt2(s, 8) ?: return 0L
        val min = parseInt2(s, 10) ?: return 0L
        val sec = parseInt2(s, 12) ?: return 0L

        val cal = utcCalendar.get() ?: return 0L
        cal.clear()
        cal.set(year, month - 1, day, hour, min, sec)
        var millis = cal.timeInMillis

        var idx = 14
        while (idx < s.length && s[idx] == ' ') idx++
        if (idx < s.length && (s[idx] == '+' || s[idx] == '-')) {
            val sign = if (s[idx] == '+') 1 else -1
            idx++
            val tzHour = parseInt2(s, idx) ?: 0
            idx += 2
            if (idx < s.length && s[idx] == ':') idx++
            val tzMin = parseInt2(s, idx) ?: 0
            val offsetMillis = sign * (tzHour * 60L + tzMin) * 60_000L
            millis -= offsetMillis
        }
        return millis
    }

    private fun parseInt2(s: String, offset: Int): Int? {
        if (offset + 2 > s.length) return null
        val d1 = s[offset] - '0'
        val d2 = s[offset + 1] - '0'
        if (d1 !in 0..9 || d2 !in 0..9) return null
        return d1 * 10 + d2
    }

    private fun parseInt4(s: String, offset: Int): Int? {
        if (offset + 4 > s.length) return null
        val h1 = parseInt2(s, offset) ?: return null
        val h2 = parseInt2(s, offset + 2) ?: return null
        return h1 * 100 + h2
    }
}
