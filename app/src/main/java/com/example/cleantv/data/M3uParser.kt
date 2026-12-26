package com.example.cleantv.data

import java.security.MessageDigest

object M3uParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")

    fun parse(content: String): List<Channel> {
        val channels = mutableListOf<Channel>()
        val lines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        var pendingName: String? = null
        var pendingGroup = "General"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null

        for (line in lines) {
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val attrs = mutableMapOf<String, String>()
                attrRegex.findAll(line).forEach { match ->
                    attrs[match.groupValues[1].lowercase()] = match.groupValues[2].trim()
                }

                val commaIdx = line.lastIndexOf(',')
                val title = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    attrs["tvg-name"].orEmpty().ifBlank { "Unnamed Channel" }
                }

                pendingName = title.ifBlank { "Unnamed Channel" }
                pendingGroup = attrs["group-title"].orEmpty().ifBlank { "General" }
                pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
            } else if (!line.startsWith("#")) {
                if (isAllowedStreamUrl(line)) {
                    val name = pendingName ?: extractFallbackName(line)
                    val id = sha256Short("$name|$line")
                    channels.add(
                        Channel(
                            id = id,
                            name = name,
                            streamUrl = line,
                            group = pendingGroup,
                            logoUrl = pendingLogo,
                            tvgId = pendingTvgId
                        )
                    )
                }
                pendingName = null
                pendingGroup = "General"
                pendingLogo = null
                pendingTvgId = null
            }
        }
        return channels
    }

    fun isAllowedStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    private fun extractFallbackName(url: String): String {
        val last = url.substringAfterLast('/').substringBefore('?')
        return last.ifBlank { "Channel" }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
