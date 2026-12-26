package com.example.cleantv.data

data class PresetPlaylist(
    val label: String,
    val url: String
)

/**
 * Public free-to-air Hindi playlist from https://github.com/iptv-org/iptv
 */
object PresetPlaylists {
    val HINDI = PresetPlaylist(
        label = "Hindi (iptv-org)",
        url = "https://iptv-org.github.io/iptv/languages/hin.m3u"
    )
}
