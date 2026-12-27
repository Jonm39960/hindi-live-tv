package com.example.cleantv.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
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
 * Low-memory streaming XMLTV parser (.xml and .xml.gz).
 * - Discards already-ended programmes and programmes >24h ahead while parsing.
 * - Captures <channel><display-name> aliases and normalized base IDs so playlists with
 *   different tvg-id conventions (iptv-org vs epgshare01 vs mitthu786) still match.
 */
object EpgParser {

    private val parenTagRegex = Regex("""\s*\([^)]*\)""")
    private val nonAlphaNumRegex = Regex("""[^a-z0-9]""")
    private val tzColonRegex = Regex("""([+-]\d{2}):(\d{2})$""")
    private val tzCompactRegex = Regex("""^(\d{14})([+-]\d{4})$""")

    private val tzFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    }
    private val utcFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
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
        val input = maybeGunzip(buffered)
        val maxWindowEnd = nowMillis + 24L * 60 * 60 * 1000 // keep next 24h only

        val result = HashMap<String, MutableList<EpgProgram>>()
        val aliasMap = HashMap<String, MutableList<String>>()
        val baseIdMap = HashMap<String, MutableList<String>>()

        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, "UTF-8")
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
                            if (ch.isNotEmpty() && start > 0 && stop > nowMillis && start < maxWindowEnd) {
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

    private fun parseXmlTvTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        var trimmed = raw.trim()
        trimmed = tzColonRegex.replace(trimmed, "$1$2")
        trimmed = tzCompactRegex.replace(trimmed, "$1 $2")
        return try {
            if (trimmed.length >= 19 && (trimmed.contains('+') || trimmed.contains('-'))) {
                tzFormat.get()?.parse(trimmed)?.time ?: 0L
            } else {
                val digits = trimmed.take(14)
                if (digits.length == 14) utcFormat.get()?.parse(digits)?.time ?: 0L else 0L
            }
        } catch (_: Exception) {
            0L
        }
    }
}
