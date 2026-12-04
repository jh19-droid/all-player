package com.example.allplayer

import android.net.Uri

data class Video(val uri: Uri, val title: String, val duration: Long, val size: Long, val folder: String)
data class Row(val title: String, val sub: String, val thumb: Uri, val folder: String?, val videoIndex: Int)

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%02d:%02d", m, sec)
}
