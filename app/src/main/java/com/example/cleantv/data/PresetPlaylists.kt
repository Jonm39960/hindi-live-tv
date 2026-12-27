package com.example.cleantv.data

data class PresetPlaylist(
    val label: String,
    val url: String
)

/**
 * Public free-to-air Hindi playlist and matching India XMLTV EPG sources.
 */
object PresetPlaylists {
    val HINDI = PresetPlaylist(
        label = "Hindi (iptv-org)",
        url = "https://iptv-org.github.io/iptv/languages/hin.m3u"
    )

    // Best live coverage for Indian channels (uses display-name/base-id matching)
    val HINDI_EPG = PresetPlaylist(
        label = "India EPG (EPGShare01 IN1)",
        url = "https://epgshare01.online/epgshare01/epg_ripper_IN1.xml.gz"
    )

    // Lightweight GitHub Pages fallback with exact iptv-org tvg-ids
    val HINDI_EPG_FALLBACK = PresetPlaylist(
        label = "India EPG (GaneshT2305)",
        url = "https://GaneshT2305.github.io/india-epg/epg.xml.gz"
    )

    // Optional alternative AIO OTT EPG (JioTV / Tata Play / Zee5)
    val HINDI_EPG_ALT = PresetPlaylist(
        label = "India AIO EPG (mitthu786)",
        url = "https://mitthu786.github.io/tvepg/epg.xml.gz"
    )
}
