package com.example.cleantv.data

data class EpgProgram(
    val channelId: String,
    val title: String,
    val description: String = "",
    val startMillis: Long,
    val endMillis: Long
)

data class NowNext(
    val now: EpgProgram?,
    val next: EpgProgram?
)
