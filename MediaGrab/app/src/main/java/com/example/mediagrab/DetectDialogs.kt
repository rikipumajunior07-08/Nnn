package com.example.mediagrab

import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Satu baris pilihan di dialog "Berkas terdeteksi!". */
data class Candidate(
    val key: String,
    val item: MediaItem,
    val kind: String,
    val resolution: String?,
    val hasAudio: Boolean?,
    val lang: String?,
    val size: Long,
    val segments: Int,
    val durationSec: Double,
    val loading: Boolean = false,
    val refreshMatch: Boolean = false
)

fun fmtSize(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.1f MB".format(b / 1e6)
    b >= 1_000 -> "%.0f KB".format(b / 1e3)
    else -> "$b B"
}

fun fmtDur(sec: Double): String {
    val s = sec.toLong()
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "${h}j${m}m${r}s" else "${m}m${r}s"
}

internal val audioTypes = setOf("mp3", "m4a", "aac", "ogg")
private val subtitleTypes = setOf("vtt", "srt", "ass")

internal fun buildCandidates(state: BrowserState): List<Candidate> {
    val out = mutableListOf<Candidate>()
    var n = 0
    for (m in state.visibleMedia()) {
        val extension = m.type.lowercase()
        val isSubtitle = extension in subtitleTypes
        val fileSize = state.sizes[m.url] ?: 0L
        val fileName = (m.name ?: Uri.parse(m.url).lastPathSegment).orEmpty()
        if (MediaSniffer.isStreamingFragment(m.url)) continue
        if (!isSubtitle && extension !in setOf("m3u8", "mpd") &&
            MediaSniffer.isStreamingCdn(m.url) &&
            (state.probed[m.url] != true || fileSize < 1_048_576L)) continue
        if (!isSubtitle && (fileName.equals("init.mp4", true) || (fileSize in 1 until 5_000))) continue
        if (m.type == "m3u8") {
            val opts = state.variants[m.url]
            if (opts == null) {
                out.add(Candidate("${n++}|${m.url}", m, "HLS", null, null, null, 0L, 0, 0.0,
                    loading = state.probed[m.url] != true))
            } else {
                for (o in opts) {
                    out.add(Candidate(
                        "${n++}|${o.url}|${o.audioUrl ?: ""}",
                        m.copy(
                            url = o.url,
                            audioUrl = o.audioUrl,
                            mediaKind = o.mediaKind,
                            videoUrl = o.videoUrl,
                            totalParts = o.segments
                        ),
                        when (o.mediaKind) {
                            HlsMediaKind.VIDEO -> "HLS"
                            HlsMediaKind.AUDIO -> "AUDIO"
                            HlsMediaKind.SUBTITLE -> "SUBTITLE"
                        },
                        if (o.width > 0) "${o.width}x${o.height}" else null,
                        o.hasAudio, o.lang, o.estBytes, o.segments, o.durationSec
                    ))
                }
            }
        } else if (m.type == "mpd") {
            val options = state.dashVariants[m.url]
            if (options == null) {
                out.add(Candidate("${n++}|${m.url}", m, "DASH", null, null, null, 0L, 0, 0.0,
                    loading = state.probed[m.url] != true))
            } else {
                options.forEach { option ->
                    val item = m.copy(
                        dashVideoId = option.video.id,
                        dashAudioId = option.audio?.id ?: "",
                        resolution = if (option.video.width > 0 && option.video.height > 0)
                            "${option.video.width}x${option.video.height}" else null,
                        language = option.audio?.language ?: option.video.language,
                        totalParts = option.video.segments.size + (option.audio?.segments?.size ?: 0)
                    )
                    out.add(Candidate(
                        "${n++}|${item.url}|${item.dashVideoId}|${item.dashAudioId}",
                        item, "DASH", item.resolution, option.audio != null, item.language,
                        0L, option.video.segments.size + (option.audio?.segments?.size ?: 0),
                        option.durationSec
                    ))
                }
            }
        } else {
            out.add(Candidate(
                "${n++}|${m.url}", m, m.type.uppercase(), m.resolution, null, m.language, fileSize, 0, 0.0
            ))
        }
    }
    return out
}

internal fun rankRefreshCandidates(candidates: List<Candidate>, task: DownloadTask?): List<Candidate> {
    if (task == null || candidates.isEmpty()) return candidates
    val oldType = when {
        task.hls -> "m3u8"
        task.dash -> "mpd"
        else -> MediaSniffer.match(task.url) ?: task.name.substringAfterLast('.', "").lowercase()
    }
    val oldSize = task.size.takeIf { it > 0 } ?: task.total.takeIf { it > 0 } ?: 0L
    val scored = candidates.mapIndexed { index, candidate ->
        var score = 0
        if (!task.resolution.isNullOrBlank() &&
            task.resolution.equals(candidate.resolution, ignoreCase = true)) score += 8
        if (oldType.isNotBlank() && oldType == candidate.item.type.lowercase()) score += 4
        if (oldSize > 0 && candidate.size > 0) {
            val ratio = maxOf(oldSize, candidate.size).toDouble() / minOf(oldSize, candidate.size)
            score += when {
                ratio <= 1.15 -> 3
                ratio <= 1.5 -> 2
                ratio <= 2.5 -> 1
                else -> 0
            }
        }
        Triple(candidate, score, index)
    }
    val best = scored.maxWithOrNull(compareBy<Triple<Candidate, Int, Int>> { it.second }.thenBy { -it.third })
        ?.takeIf { it.second > 0 }?.first ?: return candidates
    return scored.sortedWith(
        compareByDescending<Triple<Candidate, Int, Int>> { it.first.key == best.key }
            .thenBy { it.third }
    ).map { it.first.copy(refreshMatch = it.first.key == best.key) }
}

private val Orange = Color(0xFFE8A23D)

private fun sanitize(s: String): String =
    s.replace(Regex("(?i)\\.(mp4|m4v|webm|mkv|mov|avi|mp3|m4a|aac|ogg|ts)(?=\\s|$)"), "")
        .replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(120)

internal fun baseName(title: String?, url: String): String =
    title?.takeIf { it.isNotBlank() }?.let { sanitize(it) }
        ?: sanitize(Uri.parse(url).lastPathSegment?.substringBeforeLast('.') ?: "media").ifEmpty { "media" }

internal fun extOf(item: MediaItem, convert: Boolean): String = when {
    item.type == "mpd" -> "mp4"
    item.type != "m3u8" -> item.type
    item.mediaKind == HlsMediaKind.AUDIO -> "m4a"
    item.mediaKind == HlsMediaKind.SUBTITLE -> "vtt"
    item.audioUrl != null || convert -> "mp4"
    else -> "ts"
}

@Composable
private fun FooterButton(text: String, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(horizontal = 10.dp)) {
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FlatIcon(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    IconButton(onClick, modifier = Modifier.size(40.dp)) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun DetectedDialog(state: BrowserState, onClose: () -> Unit) {
    var pick by remember { mutableStateOf<Candidate?>(null) }
    var refreshMsg by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableIntStateOf(0) }   // 0 semua, 1 video, 2 audio
    var sort by remember { mutableIntStateOf(0) }     // resolusi, ukuran, durasi, nama
    var sortMenu by remember { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    var multiSelect by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf(setOf<String>()) }
    val target by Downloader.refreshTarget.collectAsState()
    val tg = target
    val tgName = tg?.let { id -> Downloader.tasks.value.firstOrNull { it.id == id }?.name }
    val all = buildCandidates(state)
    val filtered = all.filter {
        val audio = it.kind.lowercase() in audioTypes
        val subtitle = it.kind.equals("SUBTITLE", true) || it.item.type.lowercase() in subtitleTypes
        filter == 0 || when (filter) {
            1 -> !audio && !subtitle
            2 -> audio
            else -> subtitle
        }
    }
    val targetTask = tg?.let { id -> Downloader.tasks.value.firstOrNull { it.id == id } }
    val ranked = rankRefreshCandidates(filtered, targetTask)
    val list = when (sort) {
        0 -> ranked.sortedWith(
            compareByDescending<Candidate> { it.refreshMatch }
                .thenByDescending { it.resolution?.substringAfter('x')?.toIntOrNull() ?: 0 }
                .thenByDescending { it.resolution?.substringBefore('x')?.toIntOrNull() ?: 0 }
                .thenBy { it.key.substringBefore('|').toIntOrNull() ?: Int.MAX_VALUE }
        )
        1 -> ranked.sortedWith(compareByDescending<Candidate> { it.refreshMatch }.thenByDescending { it.size })
        2 -> ranked.sortedWith(compareByDescending<Candidate> { it.refreshMatch }.thenByDescending { it.durationSec })
        3 -> ranked.sortedWith(compareByDescending<Candidate> { it.refreshMatch }
            .thenBy { baseName(state.webView.title, it.item.url).lowercase() })
        else -> ranked
    }
    val line = MaterialTheme.colorScheme.outline
    val dim = MaterialTheme.colorScheme.onSurfaceVariant

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 10.dp)
        ) {
            Column {
                Column(Modifier.padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (tg != null) "Perbarui tautan" else "Berkas terdeteksi!",
                            fontSize = 20.sp, modifier = Modifier.weight(1f)
                        )
                        Box {
                            FlatIcon(Icons.Outlined.FilterAlt, "Saring", MaterialTheme.colorScheme.primary) { filterMenu = true }
                            DropdownMenu(filterMenu, { filterMenu = false }) {
                                listOf("Semua", "Video", "Audio", "Subtitle").forEachIndexed { i, t ->
                                    DropdownMenuItem(
                                        text = { Text(if (i == filter) "✓ $t" else t) },
                                        onClick = { filter = i; filterMenu = false }
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (tg != null) "Pilih link baru untuk: ${tgName ?: "unduhan"}"
                        else "Ketuk sebuah berkas untuk membuka pengaturan unduhan",
                        fontSize = 12.sp, color = dim
                    )
                    if (tg != null) {
                        Text(
                            "Mode Perbarui Link: Pilih file bertanda ✓ COCOK",
                            color = Color(0xFFFFC107), fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    refreshMsg?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                }
                HorizontalDivider(color = line)

                LazyColumn(Modifier.weight(1f)) {
                    if (list.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (all.isNotEmpty()) "Tidak ada berkas untuk saringan ini."
                                else "Putar videonya dulu, lalu buka lagi tombol ini. Media baru muncul saat video benar-benar berjalan.",
                                fontSize = 13.sp, color = dim, textAlign = TextAlign.Center
                            )
                            if (all.isEmpty() && state.pendingCount > 0) {
                                TextButton({ state.showAllPending() }) {
                                    Text("Tampilkan semua yang ditemukan (${state.pendingCount})", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    items(list.size, key = { list[it].key }) { i ->
                        CandidateRow(state, list[i], multiSelect, list[i].key in selectedKeys) {
                            if (multiSelect && tg == null) {
                                selectedKeys = if (list[i].key in selectedKeys) selectedKeys - list[i].key
                                    else selectedKeys + list[i].key
                            } else if (tg != null) {
                                val e = state.refresh(tg, list[i].item)
                                refreshMsg = e
                                if (e == null) onClose()
                            } else pick = list[i]
                        }
                        HorizontalDivider(color = line)
                    }
                }

                HorizontalDivider(color = line)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (tg != null) FooterButton("BATAL PERBARUI") { Downloader.setRefreshTarget(null); refreshMsg = null }
                    else FooterButton("RESET") { state.clearMedia(); selectedKeys = emptySet() }
                    if (tg == null) FooterButton(if (multiSelect) "BATAL PILIH" else "MULTI-SELECT") {
                        multiSelect = !multiSelect
                        selectedKeys = emptySet()
                    }
                    if (multiSelect && selectedKeys.isNotEmpty()) FooterButton("UNDUH ${selectedKeys.size}") {
                        list.filter { it.key in selectedKeys }.forEach { candidate ->
                            val name = "${baseName(state.webView.title, candidate.item.url)}.${extOf(candidate.item, state.prefs.convertMp4)}"
                            state.download(candidate.item.copy(name = name))
                        }
                        selectedKeys = emptySet()
                        onClose()
                    }
                    Box {
                        FooterButton("SORT") { sortMenu = true }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            listOf("Resolution", "Size", "Duration", "Name").forEachIndexed { index, label ->
                                DropdownMenuItem(
                                    text = { Text(if (sort == index) "✓ $label" else label) },
                                    onClick = { sort = index; sortMenu = false }
                                )
                            }
                        }
                    }
                    FooterButton("CLOSE", onClick = onClose)
                }
            }
        }
    }

    pick?.let { c ->
        DownloadDialog(state, c, onCancel = { pick = null }, onDone = { pick = null; onClose() })
    }
}

@Composable
private fun CandidateRow(
    state: BrowserState,
    c: Candidate,
    multiSelect: Boolean,
    selected: Boolean,
    onClick: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val audio = c.kind.lowercase() in audioTypes
    val subtitle = c.kind.equals("SUBTITLE", true) || c.item.type.lowercase() in subtitleTypes
    val name = "${baseName(state.webView.title, c.item.url)}.${extOf(c.item, state.prefs.convertMp4)}"

    Row(
        Modifier.fillMaxWidth()
            .then(if (c.refreshMatch) Modifier.border(1.dp, Color(0xFFFFC107), RoundedCornerShape(6.dp)) else Modifier)
            .clickable(enabled = !c.loading, onClick = onClick)
            .padding(start = 18.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)
    ) {
        if (multiSelect) {
            Checkbox(checked = selected, onCheckedChange = { onClick() })
        }
        Column(Modifier.width(88.dp)) {
            Icon(
                when {
                    audio -> Icons.Outlined.MusicNote
                    subtitle -> Icons.Outlined.Subtitles
                    else -> Icons.Outlined.Theaters
                },
                null, tint = dim, modifier = Modifier.size(30.dp)
            )
            if (c.item.audioUrl != null) BadgeText("Experimental", Orange)
            else if (c.hasAudio == false) BadgeText("No audio", MaterialTheme.colorScheme.error)
            if (c.size > 0) Text("~${fmtSize(c.size)}", fontSize = 11.sp, color = dim)
            if (c.segments > 0) Text("${c.segments} parts", fontSize = 11.sp, color = dim)
        }
        Column(Modifier.weight(1f)) {
            Text(
                c.item.name ?: name, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (c.refreshMatch) BadgeText("✓ COCOK", Color(0xFFFFC107))
            if (c.loading) Text("Memeriksa kualitas…", fontSize = 13.sp, color = dim)
            if ((audio || subtitle) && c.lang != null) Text("Language: ${if (c.lang == "original") "(original)" else c.lang}", fontSize = 12.sp)
            c.resolution?.let { Text("Resolution: $it", fontSize = 12.sp) }
            if (c.durationSec > 0) Text("Duration: ${fmtDur(c.durationSec)}", fontSize = 12.sp)
        }

        Box {
            FlatIcon(Icons.Default.MoreVert, "Lainnya") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Unduh") }, enabled = !c.loading, onClick = { menu = false; onClick() })
                DropdownMenuItem(text = { Text("Salin tautan") }, onClick = {
                    menu = false; clip.setText(AnnotatedString(c.item.url))
                })
            }
        }
    }
}

@Composable
private fun BadgeText(text: String, color: Color) {
    Text(
        text, color = color, fontSize = 9.sp, lineHeight = 10.sp, maxLines = 1,
        modifier = Modifier.padding(top = 2.dp)
    )
}

/** true bila server mendukung Range (unduhan bisa dilanjutkan); null bila tidak bisa dipastikan. */
private suspend fun canResume(url: String, headers: Map<String, String>): Boolean? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setRequestProperty("Range", "bytes=0-0")
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            when (conn.responseCode) { 206 -> true; 200 -> false; else -> null }
        } finally { conn.disconnect() }
    }.getOrNull()
}

private fun Modifier.underlined(color: Color): Modifier = drawBehind {
    drawLine(color, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
}

@Composable
private fun CheckRow(text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(40.dp).clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary))
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 13.sp)
    }
}

@Composable
fun DownloadDialog(state: BrowserState, c: Candidate, onCancel: () -> Unit, onDone: () -> Unit) {
    val prefs = state.prefs
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val isHls = c.item.type == "m3u8"
    val isDash = c.item.type == "mpd"
    val merged = c.item.audioUrl != null

    var url by remember { mutableStateOf(c.item.url) }
    var editing by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var connMenu by remember { mutableStateOf(false) }
    var useTitle by remember { mutableStateOf(true) }
    var wifiOnly by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(true) }
    var convert by remember { mutableStateOf(prefs.convertMp4) }

    val title = state.webView.title?.takeIf { it.isNotBlank() }
    var name by remember { mutableStateOf(baseName(title, c.item.url)) }
    val ext = extOf(c.item, convert)

    // HLS dilanjutkan per segmen; berkas HTTP bergantung pada dukungan Range di server.
    val resume by produceState<Boolean?>(if (isHls || isDash) true else null, url) {
        if (!isHls && !isDash) value = canResume(url, state.current.buildHeaders(c.item.copy(url = url)))
    }

    val sf = remember { runCatching { StatFs(Downloader.dir.path) }.getOrNull() }
    val free = sf?.availableBytes ?: 0L
    val tot = sf?.totalBytes ?: 0L
    val pickFolder = rememberFolderPicker(prefs)
    val folder = prefs.folderUri?.let { Folders.label(Uri.parse(it)) }
        ?: Folders.defaultLabel(ext in audioTypes, prefs.saveToGallery)

    // HLS yang dikonversi ke MP4 butuh ruang sementara sekitar dua kali lipat
    val needed = c.size * (if (isHls && ext == "mp4") 2 else 1)
    val tooBig = c.size > 0 && tot > 0 && needed > free - 100_000_000L
    var confirmSpace by remember { mutableStateOf(false) }

    fun go(startNow: Boolean) {
        val full = "${name.trim().ifEmpty { "media" }}.$ext"
        val finalUrl = url.trim().ifEmpty { c.item.url }
        val item = c.item.copy(
            url = finalUrl,
            videoUrl = if (isHls && c.item.mediaKind == HlsMediaKind.VIDEO) finalUrl else null,
            name = full
        )
        state.download(item, DlOptions(wifiOnly, retry, convert, startNow))
        onDone()
    }

    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.outline
    val gold = MaterialTheme.colorScheme.primary
    val field = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val landscape = maxWidth >= 600.dp
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = if (landscape) {
                    Modifier.widthIn(max = 440.dp).fillMaxHeight(0.82f)
                        .align(Alignment.BottomEnd).padding(16.dp)
                } else Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(10.dp)
            ) {
            Column(
                (if (landscape) Modifier.fillMaxSize() else Modifier)
                    .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Unduh berkas!", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Box {
                        FlatIcon(Icons.Outlined.Dns, "Jumlah koneksi", dim) { connMenu = true }
                        DropdownMenu(connMenu, { connMenu = false }) {
                            listOf(0, 1, 2, 4, 8, 12, 16).forEach { n ->
                                DropdownMenuItem(
                                    text = {
                                        val label = if (n == 0) "Auto" else "$n koneksi"
                                        Text(if (n == prefs.connections) "✓ $label" else label)
                                    },
                                    onClick = { prefs.changeConnections(n); connMenu = false }
                                )
                            }
                        }
                    }
                }

                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildAnnotatedString {
                                append("Tautan (Lanjut lagi: ")
                                withStyle(SpanStyle(color = if (resume == true) Color(0xFF6CCB5F) else Orange)) {
                                    append(when (resume) { true -> "Ya"; false -> "Tidak"; else -> "?" })
                                }
                                append(")")
                            },
                            fontSize = 13.sp, modifier = Modifier.weight(1f)
                        )
                        FlatIcon(Icons.Outlined.ContentCopy, "Salin") { clip.setText(AnnotatedString(url)) }
                        FlatIcon(Icons.Outlined.PlayArrow, "Putar") {
                            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra("uri", url))
                        }
                        FlatIcon(Icons.Outlined.Share, "Bagikan") {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                            ctx.startActivity(Intent.createChooser(send, "Bagikan tautan"))
                        }
                        FlatIcon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Tampilkan tautan") {
                            expanded = !expanded
                        }
                    }
                    Row(Modifier.fillMaxWidth().underlined(line), verticalAlignment = Alignment.CenterVertically) {
                        if (editing) BasicTextField(url, { url = it }, textStyle = field, cursorBrush = SolidColor(gold),
                            maxLines = 4, modifier = Modifier.weight(1f))
                        else Text(url, fontSize = 13.sp, color = dim, maxLines = if (expanded) 8 else 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        FlatIcon(Icons.Outlined.Edit, "Ubah tautan") { editing = !editing }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text("Simpan sebagai:", fontSize = 13.sp, color = dim)
                    Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.Bottom) {
                        BasicTextField(name, { name = it }, textStyle = field, cursorBrush = SolidColor(gold), maxLines = 2,
                            modifier = Modifier.weight(1f).underlined(line).padding(vertical = 8.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(ext, color = gold, fontSize = 14.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.width(48.dp).underlined(line).padding(vertical = 8.dp))
                    }

                    Spacer(Modifier.height(14.dp))
                    val details = buildList {
                        if (c.segments > 0) add("${c.segments} bagian")
                        if (c.durationSec > 0) add("durasi: ${fmtDur(c.durationSec)}")
                    }.joinToString(", ")
                    val size = if (c.size > 0) "~${fmtSize(c.size)}" else "Ukuran belum diketahui"
                    Text(if (details.isEmpty()) size else "$size ($details)", fontSize = 13.sp)
                    if (tot > 0) Text(
                        buildAnnotatedString {
                            append("Penyimpanan: ")
                            withStyle(SpanStyle(color = Orange)) { append(fmtSize(free)) }
                            append("/${fmtSize(tot)}, ")
                            withStyle(SpanStyle(color = Orange)) { append("%.1f%%".format(free * 100.0 / tot)) }
                            append(" bebas")
                        },
                        fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)
                    )

                    if (tooBig) Text("Ruang kosong mungkin tidak cukup (butuh sekitar ${fmtSize(needed)}).",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error)

                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth().padding(end = 8.dp).underlined(line), verticalAlignment = Alignment.CenterVertically) {
                        FlatIcon(Icons.Default.History, "Kembali ke folder bawaan", dim) { prefs.changeFolder(null) }
                        Text(folder, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        FlatIcon(Icons.Outlined.DriveFolderUpload, "Pilih folder", dim, pickFolder)
                    }

                    Spacer(Modifier.height(8.dp))
                    CheckRow("Gunakan judul halaman web sebagai nama file", useTitle, enabled = title != null) {
                        useTitle = it
                        name = baseName(if (it) title else null, c.item.url)
                    }
                    CheckRow("Hanya Wi-Fi", wifiOnly) { wifiOnly = it }
                    CheckRow("Coba lagi otomatis", retry) { retry = it }
                    if (isHls && c.item.mediaKind == HlsMediaKind.VIDEO) {
                        CheckRow("Konversi ke MP4", convert || merged, enabled = !merged) { convert = it }
                    }

                    if (isHls && c.hasAudio == false) Text("Catatan: pilihan ini hanya video, tanpa suara.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    if (merged) Text("Catatan: video + audio digabung di perangkat (eksperimental).",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }

                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FooterButton("TAMBAH") { go(false) }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onCancel) { Text("BATAL", color = dim) }
                    Spacer(Modifier.width(8.dp))
                    Button({ if (tooBig) confirmSpace = true else go(true) }) { Text("MULAI", fontWeight = FontWeight.Bold) }
                }
            }
            }
        }
    }

    if (confirmSpace) AlertDialog(
        onDismissRequest = { confirmSpace = false },
        title = { Text("Ruang hampir penuh") },
        text = { Text("Butuh sekitar ${fmtSize(needed)}, tersisa ${fmtSize(free)}. Unduhan bisa gagal.") },
        confirmButton = { TextButton({ confirmSpace = false; go(true) }) { Text("Tetap mulai") } },
        dismissButton = { TextButton({ confirmSpace = false }) { Text("Batal") } }
    )
}
