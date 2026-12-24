package com.example.mediagrab

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import kotlin.math.ceil

data class DashRepresentation(
    val id: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val bandwidth: Long,
    val language: String?,
    val segments: List<String>
)

data class DashOption(
    val video: DashRepresentation,
    val audio: DashRepresentation?,
    val durationSec: Double
)

object DashInfo {
    private val client = OkHttpClient()
    private data class Node(
        val name: String,
        val attrs: Map<String, String>,
        val text: String,
        val children: List<Node>
    ) {
        fun children(name: String) = children.filter { it.name == name }
        fun child(name: String) = children.firstOrNull { it.name == name }
    }

    private fun readNode(parser: XmlPullParser): Node {
        val name = parser.name
        val attrs = (0 until parser.attributeCount).associate {
            parser.getAttributeName(it) to parser.getAttributeValue(it)
        }
        val children = mutableListOf<Node>()
        val text = StringBuilder()
        while (parser.next() != XmlPullParser.END_TAG) {
            if (parser.eventType == XmlPullParser.START_TAG) children.add(readNode(parser))
            else if (parser.eventType == XmlPullParser.TEXT) text.append(parser.text)
        }
        return Node(name, attrs, text.toString().trim(), children)
    }

    private fun parseXml(text: String): Node {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(text.reader())
        while (parser.next() != XmlPullParser.START_TAG) Unit
        return readNode(parser)
    }

    private fun resolve(base: String, value: String?): String =
        value?.takeIf { it.isNotBlank() }?.let { resolveMediaUrl(base, it) } ?: base

    private fun durationSeconds(value: String?): Double {
        val parts = Regex(
            """P(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?"""
        ).matchEntire(value.orEmpty())?.groupValues ?: return 0.0
        return (parts[1].toDoubleOrNull() ?: 0.0) * 86_400 +
            (parts[2].toDoubleOrNull() ?: 0.0) * 3_600 +
            (parts[3].toDoubleOrNull() ?: 0.0) * 60 +
            (parts[4].toDoubleOrNull() ?: 0.0)
    }

    private fun representations(
        node: Node,
        parentBase: String,
        inheritedTemplate: Map<String, String>,
        language: String?,
        duration: Double,
        kind: String
    ): List<DashRepresentation> {
        val base = resolve(parentBase, node.child("BaseURL")?.text)
        val templateNode = node.child("SegmentTemplate")
        val template = inheritedTemplate + (templateNode?.attrs ?: emptyMap())
        val reps = node.children("Representation")
        return reps.mapIndexedNotNull { index, rep ->
            val repBase = resolve(base, rep.child("BaseURL")?.text)
            val repTemplate = rep.child("SegmentTemplate")
            val attrs = template + (repTemplate?.attrs ?: emptyMap())
            val timeline = repTemplate?.child("SegmentTimeline")
                ?: templateNode?.child("SegmentTimeline")
                ?: node.child("SegmentTimeline")
            val mime = rep.attrs["mimeType"] ?: node.attrs["mimeType"]
                ?: if (kind == "video") "video/mp4" else "audio/mp4"
            val isMatch = if (kind == "video") mime.startsWith("video/") else mime.startsWith("audio/")
            if (!isMatch) return@mapIndexedNotNull null

            val id = rep.attrs["id"] ?: "rep-$index"
            val bandwidth = rep.attrs["bandwidth"] ?: attrs["bandwidth"] ?: "0"
            val init = attrs["initialization"]?.let {
                resolve(repBase, substitute(it, id, bandwidth, attrs["startNumber"] ?: "1", "0"))
            }
            val media = attrs["media"]
            val scale = attrs["timescale"]?.toLongOrNull()?.coerceAtLeast(1) ?: 1L
            val start = attrs["startNumber"]?.toLongOrNull() ?: 1L
            val urlList = mutableListOf<String>()
            if (init != null) urlList.add(init)
            if (media != null) {
                val timelineSegments = timeline?.children("S").orEmpty()
                var number = start
                if (timelineSegments.isNotEmpty()) {
                    var currentTime = 0L
                    timelineSegments.forEach { segment ->
                        val d = segment.attrs["d"]?.toLongOrNull() ?: return@forEach
                        currentTime = segment.attrs["t"]?.toLongOrNull() ?: currentTime
                        if (d <= 0) return@forEach
                        val repeatCount = segment.attrs["r"]?.toIntOrNull() ?: 0
                        val count = if (repeatCount >= 0) (repeatCount + 1).coerceAtMost(10_000)
                            else (((duration * scale - currentTime) / d).toInt().coerceIn(1, 10_000))
                        repeat(count) {
                            val path = substitute(media, id, bandwidth, number.toString(), currentTime.toString())
                            urlList.add(resolve(repBase, path))
                            currentTime += d
                            number++
                        }
                    }
                } else {
                    val d = attrs["duration"]?.toLongOrNull()?.takeIf { it > 0 }
                    if (d != null && duration > 0) {
                        val count = ceil(duration * scale / d).toInt().coerceIn(1, 10_000)
                        repeat(count) { i ->
                            val time = i.toLong() * d
                            val path = substitute(media, id, bandwidth, (start + i).toString(), time.toString())
                            urlList.add(resolve(repBase, path))
                        }
                    } else {
                        throw IOException("Manifest DASH tidak memiliki durasi atau SegmentTimeline")
                    }
                }
            } else if (init == null) {
                urlList.add(repBase)
            } else {
                throw IOException("Template DASH tidak memiliki URL segmen media")
            }
            if (urlList.isEmpty()) return@mapIndexedNotNull null
            DashRepresentation(
                id, mime, rep.attrs["width"]?.toIntOrNull() ?: node.attrs["width"]?.toIntOrNull() ?: 0,
                rep.attrs["height"]?.toIntOrNull() ?: node.attrs["height"]?.toIntOrNull() ?: 0,
                bandwidth.toLongOrNull() ?: 0L, language, urlList
            )
        }
    }

    private fun substitute(template: String, id: String, bandwidth: String, number: String, time: String): String {
        var result = template.replace("$$", "\u0000")
        val values = mapOf("RepresentationID" to id, "Bandwidth" to bandwidth, "Number" to number, "Time" to time)
        val token = Regex("""\$(RepresentationID|Bandwidth|Number|Time)(%0(\d+)d)?\$""")
        result = token.replace(result) { match ->
            val value = values.getValue(match.groupValues[1])
            val width = match.groupValues[3].toIntOrNull()
            if (width != null) value.padStart(width, '0') else value
        }
        return result.replace("\u0000", "$")
    }

    fun parse(url: String, text: String): List<DashOption> {
        val root = parseXml(text)
        val duration = durationSeconds(root.attrs["mediaPresentationDuration"])
        val rootBase = resolve(url, root.child("BaseURL")?.text)
        val periods = root.children("Period").ifEmpty { listOf(root) }
        val videos = mutableListOf<DashRepresentation>()
        val audios = mutableListOf<DashRepresentation>()
        periods.forEach { period ->
            val periodBase = resolve(rootBase, period.child("BaseURL")?.text)
            val periodDuration = durationSeconds(period.attrs["duration"]).takeIf { it > 0 } ?: duration
            period.children("AdaptationSet").forEach { adaptation ->
                val template = adaptation.child("SegmentTemplate")?.attrs ?: emptyMap()
                val language = adaptation.attrs["lang"]
                val kind = adaptation.attrs["contentType"] ?: adaptation.attrs["mimeType"]
                    ?.substringBefore('/') ?: "video"
                if (kind == "video" || kind == "audio") {
                    val list = representations(adaptation, periodBase, template, language, periodDuration, kind)
                    if (kind == "video") videos.addAll(list) else audios.addAll(list)
                }

            }
        }
        if (videos.isEmpty()) throw IOException("Manifest DASH tidak memiliki trek video yang didukung")
        val audioChoices = audios.sortedByDescending { it.bandwidth }
        return videos.sortedWith(compareByDescending<DashRepresentation> { it.height }
            .thenByDescending { it.bandwidth }).flatMap { video ->
            if (audioChoices.isEmpty()) listOf(DashOption(video, null, duration))
            else listOf(DashOption(video, null, duration)) + audioChoices.map { DashOption(video, it, duration) }
        }
    }

    suspend fun load(url: String, headers: Map<String, String>): List<DashOption> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { headers.forEach { (key, value) -> header(key, value) } }.build()
        client.newCall(request).execute().use { response ->
            val contentType = response.body?.contentType()?.let { "${it.type}/${it.subtype}" }
            if (response.code != 200 && response.code != 206) throw IOException("HTTP ${response.code} saat membaca manifest DASH")
            if (contentType?.equals("text/html", true) == true ||
                contentType?.equals("application/json", true) == true ||
                contentType?.equals("text/json", true) == true) {
                throw IOException("HTTP ${response.code} saat membaca manifest DASH: respons bukan manifest ($contentType)")
            }
            parse(url, response.body?.string() ?: throw IOException("Manifest DASH kosong"))
        }
    }
}
