package com.example.mediagrab

import java.net.URI

internal fun resolveMediaUrl(baseUrl: String, reference: String): String {
    val base = URI(baseUrl)
    val ref = URI(reference)
    val resolved = base.resolve(ref)
    val baseQuery = base.rawQuery ?: return resolved.toASCIIString()
    if (ref.isAbsolute || ref.rawAuthority != null) return resolved.toASCIIString()
    val existingQuery = resolved.rawQuery.orEmpty()
    val existingNames = existingQuery.split('&').filter { it.isNotEmpty() }
        .map { it.substringBefore('=') }.toSet()
    val inherited = baseQuery.split('&').filter { it.isNotEmpty() }
        .filter { it.substringBefore('=') !in existingNames }
    if (inherited.isEmpty()) return resolved.toASCIIString()

    val value = resolved.toASCIIString()
    val fragment = value.indexOf('#')
    val url = if (fragment >= 0) value.substring(0, fragment) else value
    val suffix = if (fragment >= 0) value.substring(fragment) else ""
    val query = listOf(existingQuery, inherited.joinToString("&")).filter { it.isNotEmpty() }.joinToString("&")
    val queryStart = url.indexOf('?')
    val path = if (resolved.rawQuery == null) url else url.substring(0, queryStart)
    return "$path?$query$suffix"
}

data class MediaItem(
    val url: String,
    val type: String,
    val headers: Map<String, String> = emptyMap(),
    val name: String? = null,
    val audioUrl: String? = null,   // playlist audio terpisah (HLS) untuk digabung
    val mediaKind: HlsMediaKind = HlsMediaKind.VIDEO,
    val videoUrl: String? = null,
    val resolution: String? = null,
    val language: String? = null,
    val dashVideoId: String? = null,
    val dashAudioId: String? = null,
    val totalParts: Int = 0
) {
    val downloadVideoUrl: String get() = videoUrl ?: url
}

enum class HlsMediaKind { VIDEO, AUDIO, SUBTITLE }

object MediaSniffer {
    private val fragmentPath = Regex(
        """(?i)(?:^|/)(?:seg-|frag-|chunk-)|segment|init\.mp4|\.m4s$|\.ts$"""
    )
    private val streamingCdnHosts = setOf("dmcdn.net", "googlevideo.com", "fbcdn.net", "twimg.com")

    private val regex = Regex(
        """\.(mp4|webm|mkv|mp3|m4a|aac|ogg|vtt|srt|ass|m3u8|mpd|zip|rar|7z|apk|pdf|epub)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val mimeTypes = mapOf(
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/x-matroska" to "mkv",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/aac" to "aac",
        "audio/ogg" to "ogg",
        "application/dash+xml" to "mpd",
        "application/vnd.apple.mpegurl" to "m3u8",
        "application/x-mpegurl" to "m3u8",
        "text/vtt" to "vtt",
        "application/x-subrip" to "srt",
        "application/x-ass" to "ass",
        "text/x-ssa" to "ass",
        "application/zip" to "zip",
        "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar",
        "application/x-7z-compressed" to "7z",
        "application/vnd.android.package-archive" to "apk",
        "application/pdf" to "pdf",
        "application/epub+zip" to "epub"
    )

    /** Mengembalikan ekstensi media (huruf kecil) bila URL tampak seperti media. */
    fun match(url: String): String? {
        val uri = android.net.Uri.parse(url)
        val host = uri.host?.lowercase()
        if ((host == "drive.google.com" &&
                (uri.path?.startsWith("/file/d/") == true || uri.path == "/uc")) ||
            (host == "drive.usercontent.google.com" && uri.path == "/download")) return "file"
        return regex.find(url)?.groupValues?.get(1)?.lowercase()
    }

    fun match(url: String, contentType: String?): String? =
        match(url) ?: contentType?.substringBefore(';')?.trim()?.lowercase()?.let(mimeTypes::get)

    fun isDownloadableFile(type: String?): Boolean =
        type?.lowercase() in setOf("zip", "rar", "7z", "apk", "pdf", "epub")

    fun isStreamingFragment(url: String): Boolean {
        val uri = android.net.Uri.parse(url)
        if (fragmentPath.containsMatchIn(uri.path.orEmpty())) return true
        return uri.getQueryParameterNames().any { it.equals("range", true) || it.equals("sq", true) }
    }

    fun isStreamingCdn(url: String): Boolean {
        val host = android.net.Uri.parse(url).host?.lowercase() ?: return false
        return streamingCdnHosts.any { host == it || host.endsWith(".$it") }
    }
}
