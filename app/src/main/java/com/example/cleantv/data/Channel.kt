package com.example.cleantv.data

data class Channel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val group: String = "General",
    val logoUrl: String? = null,
    val tvgId: String? = null
)
