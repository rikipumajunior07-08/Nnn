package com.example.mediagrab

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Satu pilihan unduhan dari playlist HLS (kualitas + apakah suaranya ikut). */
data class HlsOption(
    val url: String,          // playlist media video
    val audioUrl: String?,    // playlist audio terpisah yang akan digabung (null = tidak ada)
    val width: Int,
    val height: Int,
    val bandwidth: Long,
    val lang: String?,
    val hasAudio: Boolean,    // false = video saja ("Tidak ada suara")
    val segments: Int,
    val durationSec: Double,
    val estBytes: Long,
    val encrypted: Boolean,
    val mediaKind: HlsMediaKind = HlsMediaKind.VIDEO,
    val videoInitUrl: String? = null,
    val audioInitUrl: String? = null
) {
    val videoUrl: String? get() = if (mediaKind == HlsMediaKind.VIDEO) url else null
}

object HlsInfo {
    private val client = OkHttpClient()

    private fun get(url: String, headers: Map<String, String>): String {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return client.newCall(req).execute().use { r ->
            val contentType = r.body?.contentType()?.let { "${it.type}/${it.subtype}" }
            if (r.code != 200 && r.code != 206) throw IOException(
                "HTTP ${r.code} saat membaca playlist HLS [${r.request.url.host}: ${r.body?.string()?.take(60)?.replace('\n', ' ')}]"
            )
            if (contentType?.equals("text/html", true) == true ||
                contentType?.equals("application/json", true) == true ||
                contentType?.equals("text/json", true) == true) {
                throw IOException("HTTP ${r.code} saat membaca playlist HLS: respons bukan playlist ($contentType)")
            }
            r.body!!.string()
        }
    }

    private fun attrs(line: String): Map<String, String> =
        Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)").findAll(line.substringAfter(':'))
            .associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    private class Info(
        val segments: Int,
        val duration: Double,
        val encrypted: Boolean,
        val initUrl: String?
    )

    internal fun initSegmentUrl(manifestUrl: String, text: String): String? {
        val line = text.lineSequence().firstOrNull { it.startsWith("#EXT-X-MAP:") } ?: return null
        val uri = attrs(line)["URI"] ?: return null
        return resolveMediaUrl(manifestUrl, uri)
    }

    private fun infoOf(manifestUrl: String, text: String): Info {
        var dur = 0.0
        var n = 0
        var enc = false
        for (l in text.lines()) {
            if (l.startsWith("#EXTINF:")) {
                dur += l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                n++
            } else if (l.startsWith("#EXT-X-MAP")) {
                n++
            } else if (l.startsWith("#EXT-X-KEY") && !l.contains("METHOD=NONE")) {
                enc = true
            }
        }
        return Info(n, dur, enc, initSegmentUrl(manifestUrl, text))
    }

    /** Baca playlist HLS; bila master, kembalikan semua varian kualitas (video+audio dan video saja). */
    suspend fun load(url: String, headers: Map<String, String>): List<HlsOption> = withContext(Dispatchers.IO) {
        val text = get(url, headers)
        if (!text.contains("#EXT-X-STREAM-INF")) {
            val i = infoOf(url, text)
            return@withContext listOf(
                HlsOption(
                    url, null, 0, 0, 0L, null, true, i.segments, i.duration, 0L, i.encrypted,
                    videoInitUrl = i.initUrl
                )
            )
        }
        val lines = text.lines()
        val renditions = lines.filter { it.startsWith("#EXT-X-MEDIA") }.map { attrs(it) }
            .filter { !it["URI"].isNullOrEmpty() }
        val cache = HashMap<String, Info?>()
        fun info(u: String): Info? = cache.getOrPut(u) {
            try { infoOf(u, get(u, headers)) } catch (e: Exception) { null }
        }

        val seen = HashSet<String>()
        val seenAudio = HashSet<String>()
        val seenSubtitle = HashSet<String>()
        val result = mutableListOf<HlsOption>()
        for (idx in lines.indices) {
            val line = lines[idx]
            if (!line.startsWith("#EXT-X-STREAM-INF")) continue
            val a = attrs(line)
            val next = lines.subList(idx + 1, lines.size)
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
            val vUrl = resolveMediaUrl(url, next.trim())
            if (!seen.add(vUrl)) continue

            val bw = a["BANDWIDTH"]?.toLongOrNull() ?: 0L
            val res = a["RESOLUTION"]?.split('x')
            val w = res?.getOrNull(0)?.toIntOrNull() ?: 0
            val h = res?.getOrNull(1)?.toIntOrNull() ?: 0
            val vi = info(vUrl)
            val seg = vi?.segments ?: 0
            val dur = vi?.duration ?: 0.0
            val enc = vi?.encrypted ?: false
            val est = if (dur > 0 && bw > 0) (bw * dur / 8).toLong() else 0L

            val group = a["AUDIO"]
            val audioRends = renditions.filter { it["TYPE"] == "AUDIO" && it["GROUP-ID"] == group }
            if (audioRends.isNotEmpty()) {
                val videoEst = if (dur > 0 && bw > 0)
                    ((bw - 16_000L).coerceAtLeast(0L) * dur / 8).toLong()
                else est
                result.add(HlsOption(
                    vUrl, null, w, h, bw, null, false, seg, dur, videoEst, enc,
                    videoInitUrl = vi?.initUrl
                ))
                audioRends.forEach { rend ->
                    val aUrl = resolveMediaUrl(url, rend["URI"]!!)
                    val ai = info(aUrl)
                    val aDur = ai?.duration?.takeIf { it > 0 } ?: dur
                    val aEst = (aDur * 16000).toLong()
                    val lang = rend["LANGUAGE"] ?: rend["NAME"]
                    result.add(
                        HlsOption(vUrl, aUrl, w, h, bw, lang, true,
                            seg + (ai?.segments ?: 0), maxOf(dur, aDur), videoEst + aEst,
                            enc || (ai?.encrypted == true),
                            videoInitUrl = vi?.initUrl,
                            audioInitUrl = ai?.initUrl)
                    )
                    if (seenAudio.add(aUrl)) {
                        result.add(HlsOption(aUrl, null, 0, 0, 0L, lang, true,
                            ai?.segments ?: 0, aDur, aEst, ai?.encrypted ?: false, HlsMediaKind.AUDIO,
                            audioInitUrl = ai?.initUrl))
                    }
                }
            } else {
                result.add(HlsOption(
                    vUrl, null, w, h, bw, null, true, seg, dur, est, enc,
                    videoInitUrl = vi?.initUrl
                ))
            }

            val subtitleGroup = a["SUBTITLES"]
            renditions.filter { it["TYPE"] == "SUBTITLES" && it["GROUP-ID"] == subtitleGroup }
                .forEach { subtitle ->
                    val subtitleUrl = resolveMediaUrl(url, subtitle["URI"]!!)
                    if (seenSubtitle.add(subtitleUrl)) {
                        val si = info(subtitleUrl)
                        result.add(HlsOption(
                            subtitleUrl, null, 0, 0, 0L,
                            subtitle["LANGUAGE"] ?: subtitle["NAME"], true,
                            si?.segments ?: 0, si?.duration ?: dur, 0L,
                            si?.encrypted ?: false, HlsMediaKind.SUBTITLE
                        ))
                    }
                }
        }
        result.sortedWith(compareBy<HlsOption> { it.mediaKind.ordinal }
            .thenByDescending { it.height }.thenByDescending { it.hasAudio })
    }
}

object MediaProbe {
    private val client = OkHttpClient()

    /** Ukuran file lewat HEAD (Content-Length); -1 bila tidak diketahui. */
    suspend fun size(url: String, headers: Map<String, String>): Long = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).head()
                .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            client.newCall(req).execute().use { r ->
                if (r.isSuccessful) (r.header("Content-Length")?.toLongOrNull() ?: -1L) else -1L
            }
        } catch (e: Exception) {
            -1L
        }
    }
}
