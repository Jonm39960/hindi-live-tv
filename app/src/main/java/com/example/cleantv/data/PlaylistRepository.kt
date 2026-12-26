package com.example.cleantv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class PlaylistRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("clean_tv_prefs", Context.MODE_PRIVATE)
    private val playlistFile = File(context.filesDir, "saved_playlist.m3u")

    companion object {
        private const val KEY_SOURCE_URL = "source_url"
        private const val KEY_FAVORITES = "favorite_ids"
        private const val KEY_LAST_UPDATED = "last_updated"
        private const val MAX_PLAYLIST_BYTES = 15 * 1024 * 1024 // 15 MB (fits iptv-org index.m3u)
    }

    @Volatile
    private var cachedChannels: List<Channel> = emptyList()

    fun getSourceUrl(): String = prefs.getString(KEY_SOURCE_URL, "").orEmpty()

    fun getLastUpdatedMillis(): Long = prefs.getLong(KEY_LAST_UPDATED, 0L)

    fun getFavorites(): Set<String> = prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun toggleFavorite(channelId: String): Boolean {
        val updated = getFavorites().toMutableSet()
        val added = if (updated.contains(channelId)) {
            updated.remove(channelId)
            false
        } else {
            updated.add(channelId)
            true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, updated).apply()
        return added
    }

    fun getChannels(): List<Channel> {
        if (cachedChannels.isEmpty() && playlistFile.exists()) {
            cachedChannels = M3uParser.parse(readSavedPlaylistText())
        }
        return cachedChannels
    }

    fun readSavedPlaylistText(): String {
        return if (playlistFile.exists()) {
            runCatching { playlistFile.readText(Charsets.UTF_8) }.getOrDefault("")
        } else {
            ""
        }
    }

    suspend fun saveFromText(m3uText: String, sourceLabel: String = "manual"): Result<List<Channel>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = m3uText.toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_PLAYLIST_BYTES) { "Playlist exceeds 15 MB limit" }

                val parsed = M3uParser.parse(m3uText)
                require(parsed.isNotEmpty()) { "No valid http/https stream entries found in playlist" }

                playlistFile.writeText(m3uText, Charsets.UTF_8)
                prefs.edit()
                    .putString(KEY_SOURCE_URL, sourceLabel)
                    .putLong(KEY_LAST_UPDATED, System.currentTimeMillis())
                    .apply()
                cachedChannels = parsed
                parsed
            }
        }

    suspend fun saveFromUrl(urlString: String): Result<List<Channel>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = urlString.trim()
                require(M3uParser.isAllowedStreamUrl(clean)) { "URL must start with https:// or http://" }

                val conn = (URL(clean).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "CleanTVPlayer/1.0")
                }

                try {
                    val code = conn.responseCode
                    require(code in 200..299) { "Server returned HTTP $code" }

                    val rawBytes = conn.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            require(total <= MAX_PLAYLIST_BYTES) { "Playlist exceeds 15 MB limit" }
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }

                    val text = rawBytes.toString(Charsets.UTF_8)
                    val parsed = M3uParser.parse(text)
                    require(parsed.isNotEmpty()) { "No valid stream URLs found in downloaded playlist" }

                    playlistFile.writeText(text, Charsets.UTF_8)
                    prefs.edit()
                        .putString(KEY_SOURCE_URL, clean)
                        .putLong(KEY_LAST_UPDATED, System.currentTimeMillis())
                        .apply()
                    cachedChannels = parsed
                    parsed
                } finally {
                    conn.disconnect()
                }
            }
        }

    suspend fun refreshFromSavedUrl(): Result<List<Channel>> {
        val url = getSourceUrl()
        return if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            saveFromUrl(url)
        } else {
            Result.failure(IllegalStateException("No remote playlist URL saved"))
        }
    }

    suspend fun clearPlaylist() = withContext(Dispatchers.IO) {
        if (playlistFile.exists()) playlistFile.delete()
        prefs.edit()
            .remove(KEY_SOURCE_URL)
            .remove(KEY_LAST_UPDATED)
            .apply()
        cachedChannels = emptyList()
    }
}
