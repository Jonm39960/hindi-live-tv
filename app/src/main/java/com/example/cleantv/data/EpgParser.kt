package com.example.cleantv.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/**
 * Low-memory streaming XMLTV parser (.xml and .xml.gz).
 * Discards already-ended programmes during parsing so memory usage stays low on Android TV devices.
 */
object EpgParser {

    private val tzFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    }
    private val utcFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    fun parse(rawStream: InputStream, nowMillis: Long = System.currentTimeMillis()): Map<String, List<EpgProgram>> {
        val buffered = BufferedInputStream(rawStream, 16 * 1024)
        val input = maybeGunzip(buffered)
        val maxWindowEnd = nowMillis + 24L * 60 * 60 * 1000 // keep next 24h only

        val result = HashMap<String, MutableList<EpgProgram>>()
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, "UTF-8")
        }

        var inProgramme = false
        var currentChannelId = ""
        var currentStart = 0L
        var currentEnd = 0L
        var currentTitle = ""
        var currentDesc = ""
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name.orEmpty().lowercase(Locale.US)
                    if (currentTag == "programme") {
                        val ch = parser.getAttributeValue(null, "channel")?.trim()?.lowercase(Locale.US).orEmpty()
                        val start = parseXmlTvTime(parser.getAttributeValue(null, "start"))
                        val stop = parseXmlTvTime(parser.getAttributeValue(null, "stop"))
                        if (ch.isNotEmpty() && start > 0 && stop > nowMillis && start < maxWindowEnd) {
                            inProgramme = true
                            currentChannelId = ch
                            currentStart = start
                            currentEnd = stop
                            currentTitle = ""
                            currentDesc = ""
                        } else {
                            inProgramme = false
                        }
                    }
                }

                XmlPullParser.TEXT -> {
                    if (inProgramme) {
                        val txt = parser.text?.trim().orEmpty()
                        if (txt.isNotEmpty()) {
                            when (currentTag) {
                                "title" -> if (currentTitle.isEmpty()) currentTitle = txt
                                "desc" -> if (currentDesc.isEmpty()) currentDesc = txt
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag = parser.name.orEmpty().lowercase(Locale.US)
                    if (tag == "programme" && inProgramme) {
                        if (currentTitle.isNotEmpty()) {
                            val list = result.getOrPut(currentChannelId) { ArrayList(8) }
                            list.add(
                                EpgProgram(
                                    channelId = currentChannelId,
                                    title = currentTitle,
                                    description = currentDesc,
                                    startMillis = currentStart,
                                    endMillis = currentEnd
                                )
                            )
                        }
                        inProgramme = false
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }

        // Keep programmes sorted chronologically for instant Now/Next lookups
        result.values.forEach { list -> list.sortBy { it.startMillis } }
        return result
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
        val trimmed = raw.trim()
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
