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
        private const val MAX_EPG_BYTES = 30 * 1024 * 1024 // 30 MB
    }

    @Volatile
    private var programsByChannel: Map<String, List<EpgProgram>> = emptyMap()

    fun getEpgUrl(): String = prefs.getString(KEY_EPG_URL, "").orEmpty()

    fun getLastUpdatedMillis(): Long = prefs.getLong(KEY_EPG_UPDATED, 0L)

    fun getEpgChannelCount(): Int = programsByChannel.size

    fun getNowNext(tvgId: String?, nowMillis: Long = System.currentTimeMillis()): NowNext {
        if (tvgId.isNullOrBlank()) return NowNext(null, null)
        val list = programsByChannel[tvgId.trim().lowercase(Locale.US)] ?: return NowNext(null, null)
        val now = list.firstOrNull { nowMillis in it.startMillis until it.endMillis }
        val next = if (now != null) {
            list.firstOrNull { it.startMillis >= now.endMillis }
        } else {
            list.firstOrNull { it.startMillis > nowMillis }
        }
        return NowNext(now, next)
    }

    suspend fun loadCachedIfNeeded() = withContext(Dispatchers.IO) {
        if (programsByChannel.isNotEmpty() || !cacheFile.exists()) return@withContext
        runCatching {
            FileInputStream(cacheFile).use { stream ->
                programsByChannel = EpgParser.parse(stream)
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
                readTimeout = 20_000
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
                if (cacheFile.exists()) cacheFile.delete()
                tempFile.renameTo(cacheFile)

                programsByChannel = parsed
                prefs.edit()
                    .putString(KEY_EPG_URL, clean)
                    .putLong(KEY_EPG_UPDATED, System.currentTimeMillis())
                    .apply()

                parsed.size
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun refreshSaved(): Result<Int> {
        val url = getEpgUrl()
        return if (url.isNotBlank()) {
            loadFromUrl(url)
        } else {
            Result.failure(IllegalStateException("No EPG URL saved"))
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        if (cacheFile.exists()) cacheFile.delete()
        programsByChannel = emptyMap()
        prefs.edit().remove(KEY_EPG_URL).remove(KEY_EPG_UPDATED).apply()
    }
}
