package com.example.mediagrab

data class MediaItem(
    val url: String,
    val type: String,
    val headers: Map<String, String> = emptyMap(),
    val name: String? = null,
    val audioUrl: String? = null,   // playlist audio terpisah (HLS) untuk digabung
    val mediaKind: HlsMediaKind = HlsMediaKind.VIDEO,
    val videoUrl: String? = null,
    val resolution: String? = null
) {
    val downloadVideoUrl: String get() = videoUrl ?: url
}

enum class HlsMediaKind { VIDEO, AUDIO, SUBTITLE }

object MediaSniffer {
    private val regex = Regex(
        """\.(mp4|webm|mkv|mp3|m4a|aac|ogg|vtt|srt|m3u8|mpd)(\?.*)?$""",
        RegexOption.IGNORE_CASE
    )

    /** Mengembalikan ekstensi media (huruf kecil) bila URL tampak seperti media. */
    fun match(url: String): String? =
        regex.find(url)?.groupValues?.get(1)?.lowercase()
}
