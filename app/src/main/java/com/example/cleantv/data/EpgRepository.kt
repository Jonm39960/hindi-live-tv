package com.example.cleantv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class EpgRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("clean_tv_prefs", Context.MODE_PRIVATE)
    private val cacheFile = File(context.filesDir, "epg_cache.xml")

    companion object {
        private const val KEY_EPG_URL = "epg_url"
        private const val KEY_EPG_UPDATED = "epg_updated"
        private const val KEY_EPG_PARSER_VER = "epg_parser_ver"
        private const val CURRENT_PARSER_VER = 2
        private const val MAX_EPG_BYTES = 30 * 1024 * 1024 // 30 MB compressed/raw
        const val AUTO_REFRESH_AGE_MS = 6L * 60 * 60 * 1000 // 6 hours
    }

    @Volatile
    private var epgData: EpgData = EpgData()

    @Volatile
    private var lastError: String = ""

    fun getEpgUrl(): String = prefs.getString(KEY_EPG_URL, "").orEmpty()

    fun getLastUpdatedMillis(): Long = prefs.getLong(KEY_EPG_UPDATED, 0L)

    fun getEpgChannelCount(): Int = epgData.channelCount

    fun getLastError(): String = lastError

    fun needsParserUpgrade(): Boolean {
        val ver = prefs.getInt(KEY_EPG_PARSER_VER, 1)
        return ver < CURRENT_PARSER_VER
    }

    fun isCacheStale(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val updated = getLastUpdatedMillis()
        return updated <= 0L || (nowMillis - updated) > AUTO_REFRESH_AGE_MS
    }

    fun getNowNext(
        tvgId: String?,
        channelName: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): NowNext {
        val data = epgData
        if (data.programsByChannel.isEmpty()) return NowNext(null, null)

        val candidates = ArrayList<String>(6)
        fun addAll(ids: List<String>?) {
            if (ids == null) return
            for (id in ids) {
                if (!candidates.contains(id)) candidates.add(id)
            }
        }

        // 1. Exact tvg-id (case-insensitive)
        if (!tvgId.isNullOrBlank()) {
            val exact = tvgId.trim().lowercase(Locale.US)
            if (data.programsByChannel.containsKey(exact)) {
                candidates.add(exact)
            }
        }

        // 2. Exact normalized channel display-name (e.g. "Aaj Tak (720p)" -> "aajtak")
        val normName = EpgParser.normalizeName(channelName)
        if (normName.isNotEmpty()) {
            addAll(data.aliasToChannelIds[normName])
            addAll(data.baseIdToChannelIds[normName])
        }

        // 3. Normalized tvg-id ignoring @SD/@HD and country suffixes (e.g. "AajTak.in@SD" -> "aajtak")
        if (!tvgId.isNullOrBlank()) {
            val idNoDots = EpgParser.normalizeIdIgnoringDots(tvgId)
            val idBase = EpgParser.normalizeBaseId(tvgId)
            addAll(data.baseIdToChannelIds[idNoDots])
            addAll(data.aliasToChannelIds[idNoDots])
            addAll(data.baseIdToChannelIds[idBase])
            addAll(data.aliasToChannelIds[idBase])
        }

        // 4. Fallback: strip trailing HD/SD/FHD suffix from channel name and tvg-id
        val nameNoQuality = EpgParser.stripQualitySuffix(normName)
        if (nameNoQuality.isNotEmpty() && nameNoQuality != normName) {
            addAll(data.aliasToChannelIds[nameNoQuality])
            addAll(data.baseIdToChannelIds[nameNoQuality])
        }
        if (!tvgId.isNullOrBlank()) {
            val idNoQuality = EpgParser.stripQualitySuffix(EpgParser.normalizeIdIgnoringDots(tvgId))
            if (idNoQuality.isNotEmpty()) {
                addAll(data.baseIdToChannelIds[idNoQuality])
                addAll(data.aliasToChannelIds[idNoQuality])
            }
        }

        if (candidates.isEmpty()) return NowNext(null, null)

        // Prefer the first candidate that has an active Now programme, else first with Next
        var bestUpcoming: NowNext? = null
        for (cid in candidates) {
            val list = data.programsByChannel[cid] ?: continue
            val now = list.firstOrNull { nowMillis in it.startMillis until it.endMillis }
            val next = if (now != null) {
                list.firstOrNull { it.startMillis >= now.endMillis }
            } else {
                list.firstOrNull { it.startMillis > nowMillis }
            }
            if (now != null) {
                return NowNext(now, next)
            }
            if (bestUpcoming == null && next != null) {
                bestUpcoming = NowNext(null, next)
            }
        }
        return bestUpcoming ?: NowNext(null, null)
    }

    fun countMatchedChannels(
        channels: List<Channel>,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        if (epgData.programsByChannel.isEmpty() || channels.isEmpty()) return 0
        var count = 0
        for (ch in channels) {
            val nn = getNowNext(ch.tvgId, ch.name, nowMillis)
            if (nn.now != null || nn.next != null) count++
        }
        return count
    }

    suspend fun loadCachedIfNeeded() = withContext(Dispatchers.IO) {
        if (epgData.channelCount > 0 || !cacheFile.exists()) return@withContext
        runCatching {
            FileInputStream(cacheFile).use { stream ->
                epgData = EpgParser.parse(stream)
            }
        }
    }

    suspend fun loadFromUrl(urlString: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = urlString.trim()
            require(M3uParser.isAllowedStreamUrl(clean)) { "EPG URL must start with https:// or http://" }

            val conn = (URL(clean).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 25_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "CleanTVPlayer/1.0")
            }

            try {
                val code = conn.responseCode
                require(code in 200..299) { "EPG server returned HTTP $code" }

                val tempFile = File(context.filesDir, "epg_cache.tmp")
                conn.inputStream.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            require(total <= MAX_EPG_BYTES) { "EPG file exceeds 30 MB limit" }
                            out.write(buf, 0, read)
                        }
                    }
                }

                val parsed = FileInputStream(tempFile).use { EpgParser.parse(it) }
                require(parsed.channelCount > 0) { "EPG file has no active programmes for the next 24h" }

                if (cacheFile.exists()) cacheFile.delete()
                if (!tempFile.renameTo(cacheFile)) {
                    tempFile.copyTo(cacheFile, overwrite = true)
                    tempFile.delete()
                }

                epgData = parsed
                lastError = ""
                prefs.edit()
                    .putString(KEY_EPG_URL, clean)
                    .putLong(KEY_EPG_UPDATED, System.currentTimeMillis())
                    .putInt(KEY_EPG_PARSER_VER, CURRENT_PARSER_VER)
                    .apply()

                parsed.channelCount
            } finally {
                conn.disconnect()
            }
        }.onFailure { err ->
            lastError = err.message ?: err.javaClass.simpleName
        }
    }

    suspend fun loadDefaultWithFallback(): Result<Int> {
        val primary = loadFromUrl(PresetPlaylists.HINDI_EPG.url)
        if (primary.isSuccess) return primary
        val primaryErr = primary.exceptionOrNull()?.message ?: "primary failed"
        val fallback = loadFromUrl(PresetPlaylists.HINDI_EPG_FALLBACK.url)
        if (fallback.isFailure) {
            val fbErr = fallback.exceptionOrNull()?.message ?: "fallback failed"
            lastError = "IN1: $primaryErr | FB: $fbErr"
        }
        return fallback
    }

    suspend fun refreshSaved(): Result<Int> {
        val url = getEpgUrl()
        return if (url.isNotBlank()) {
            loadFromUrl(url)
        } else {
            loadDefaultWithFallback()
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        if (cacheFile.exists()) cacheFile.delete()
        epgData = EpgData()
        prefs.edit().remove(KEY_EPG_URL).remove(KEY_EPG_UPDATED).apply()
    }
}
