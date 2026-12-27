package com.example.mediagrab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.webkit.URLUtil
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

private val videoExt = setOf("mp4", "webm", "mkv", "ts", "avi", "mov", "m4v")
private val audioExt = setOf("mp3", "m4a", "aac", "ogg", "wav", "flac")
private val documentExt = setOf("zip", "rar", "7z", "tar", "gz", "xz", "pdf", "doc", "docx", "apk", "iso")
private val segLabels = listOf("All", "Downloading", "Completed", "Videos", "Audio", "Documents")
private val sortLabels = listOf("Terbaru", "Nama", "Ukuran", "Progres")

private fun iconFor(name: String): ImageVector = when (name.substringAfterLast('.', "").lowercase()) {
    "mp4", "mkv", "webm", "ts", "avi", "mov" -> Icons.Default.Movie
    "mp3", "m4a", "aac", "ogg", "wav", "flac" -> Icons.Default.MusicNote
    "zip", "rar", "7z", "tar", "gz", "xz" -> Icons.Default.Archive
    "apk", "xapk", "apks" -> Icons.Default.Android
    "jpg", "jpeg", "png", "gif", "webp" -> Icons.Default.Image
    else -> Icons.Default.Description
}

internal fun fileIconRes(name: String): Int = when (name.substringAfterLast('.', "").lowercase()) {
    "mp4", "mkv", "webm", "ts", "avi", "mov", "m4v" -> R.drawable.ic_file_video
    "mp3", "m4a", "aac", "ogg", "wav", "flac" -> R.drawable.ic_file_audio
    "zip", "rar", "7z", "tar", "gz", "xz" -> R.drawable.ic_file_zip
    "apk", "xapk", "apks" -> R.drawable.ic_file_apk
    "jpg", "jpeg", "png", "gif", "webp" -> R.drawable.ic_file_image
    else -> R.drawable.ic_file_doc
}

private fun extBadgeFor(name: String): String =
    name.substringAfterLast('.', "FILE").uppercase().take(4)

private fun fmtElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return when {
        h > 0 -> "%dh%02dm%02ds".format(h, m, r)
        m > 0 -> "%dm%02ds".format(m, r)
        else -> "${r}s"
    }
}

private fun fmtSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1_000_000L ->
        String.format(Locale("id", "ID"), "%.2f MB/s", bytesPerSecond / 1_000_000.0)
    else -> String.format(Locale("id", "ID"), "%.0f KB/s", bytesPerSecond / 1_000.0)
}

private fun fmtCardSize(bytes: Long): String {
    val (value, unit) = when {
        bytes >= 1_000_000_000L -> bytes / 1_000_000_000.0 to "GB"
        bytes >= 1_000_000L -> bytes / 1_000_000.0 to "MB"
        bytes >= 1_000L -> bytes / 1_000.0 to "KB"
        else -> return "$bytes B"
    }
    val format = DecimalFormat("#,##0.##", DecimalFormatSymbols(Locale("id", "ID")))
    return "${format.format(value)} $unit"
}

private fun matches(f: Int, t: DownloadTask): Boolean = when (f) {
    1 -> t.state == DlState.RUNNING || t.state == DlState.QUEUED
    2 -> t.state == DlState.DONE
    3 -> t.name.substringAfterLast('.', "").lowercase() in videoExt
    4 -> t.name.substringAfterLast('.', "").lowercase() in audioExt
    5 -> t.name.substringAfterLast('.', "").lowercase() in documentExt
    else -> true
}

internal fun percent(t: DownloadTask): Int =
    if (t.state == DlState.DONE) 100
    else if (t.total > 0) (t.done * 100 / t.total).toInt().coerceIn(0, 100) else 0

internal fun infoText(t: DownloadTask): String {
    if (t.state == DlState.FAILED) {
        val e = t.error ?: "tidak diketahui"
        val kode = Regex("HTTP (\\d{3})").find(e)?.groupValues?.get(1)
        val pesan = when (kode) {
            "401", "403" -> "Akses dilarang server. Gunakan Perbarui link."
            "404", "410" -> "Tautan kedaluwarsa. Gunakan Perbarui link."
            else -> "Gagal: $e."
        }
        val sisa = if (t.done > 0) " Bagian terunduh tersimpan." else ""
        return pesan + sisa
    }
    if (t.state == DlState.QUEUED) return "Dalam antrean…"
    if (t.state == DlState.DONE) return if (t.size > 0) "Selesai • ${fmtSize(t.size)}" else "Selesai"
    if (t.state == DlState.RUNNING && t.url.isEmpty()) return "Mengekstrak audio…"
    if ((t.hls || t.dash) && t.total > 0 && t.done >= t.total) return "Menggabung / mengonversi…"
    return when {
        (t.hls || t.dash) && t.total > 0 ->
            "Bagian ${t.done} dari ${t.total} • ${t.totalParts} parts (${t.threads} threads)"
        t.total > 0 -> "${fmtSize(t.done)} / ${fmtSize(t.total)}" +
            (if (t.state == DlState.RUNNING) " • ${fmtSpeed(t.speed)}" else "") +
            (if (t.threads > 0) " • ${t.threads} threads${if (t.threadsAuto) " (Auto)" else ""}" else "") +
            (if (t.state == DlState.RUNNING && t.speed > 0) {
                val etaMs = (((t.total - t.done).coerceAtLeast(0).toDouble() / t.speed) * 1000).toLong()
                " • ETA ${fmtElapsed(etaMs)}"
            } else "")
        else -> fmtSize(t.done) + (if (t.state == DlState.RUNNING) " • ${fmtSpeed(t.speed)}" else "")
    }
}

private fun statusLabel(t: DownloadTask): String = when (t.state) {
    DlState.QUEUED -> "Antre"
    DlState.RUNNING -> "Mengunduh"
    DlState.PAUSED -> "Dijeda"
    DlState.DONE -> "Selesai"
    DlState.FAILED -> "Galat"
}

private fun compactStatus(t: DownloadTask): String = when {
    t.state == DlState.DONE -> "Completed"
    t.state == DlState.FAILED -> "Error"
    t.state == DlState.PAUSED -> "Paused"
    t.state == DlState.QUEUED -> "Queued"
    (t.hls || t.dash) && t.total > 0 && t.done >= t.total -> "Muxing..."
    else -> "Downloading"
}

private fun compactProgress(t: DownloadTask): String {
    if (t.state == DlState.DONE) {
        return fmtCardSize(t.size.takeIf { it > 0 } ?: t.done)
    }
    val downloadedBytes = if (t.hls || t.dash) t.downloadedBytes else t.done
    return if (t.hls || t.dash) {
        val totalParts = t.totalParts.takeIf { it > 0 } ?: t.total.toInt().takeIf { it > 0 }
        "${fmtCardSize(downloadedBytes)}" +
            (totalParts?.let { " • Part ${t.done.coerceAtMost(it.toLong())}/$it" } ?: "")
    } else {
        "${fmtCardSize(t.done)}" + (if (t.total > 0) " / ${fmtCardSize(t.total)}" else "")
    }
}

private fun itemEta(t: DownloadTask): String? {
    if (t.state != DlState.RUNNING || t.speed <= 0L) return null
    val remainingBytes = if (t.hls || t.dash) {
        val totalParts = t.totalParts.takeIf { it > 0 }?.toLong() ?: return null
        if (t.done >= totalParts) return null
        if (t.done <= 0L || t.downloadedBytes <= 0L) return null
        (t.downloadedBytes * (totalParts - t.done).coerceAtLeast(0L)) / t.done
    } else {
        if (t.total <= 0L) return null
        (t.total - t.done).coerceAtLeast(0L)
    }
    return fmtElapsed(remainingBytes * 1_000L / t.speed)
}

private fun play(ctx: Context, t: DownloadTask) {
    val uri: Uri = t.publicUri?.let(Uri::parse)
        ?: FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", t.file)
    ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra("uri", uri.toString()))
}

@Composable
fun DownloadsScreen(
    prefs: Prefs,
    pageTitle: String,
    onOpenBrowser: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefreshInBrowser: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val tasks by Downloader.tasks.collectAsState()
    val ctx = LocalContext.current
    var filter by remember { mutableIntStateOf(0) }
    var sort by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var showSort by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var selectedTaskId by remember { mutableStateOf<Long?>(null) }

    val shown = tasks.filter { matches(filter, it) && (query.isBlank() || it.name.contains(query, true)) }
        .let { l ->
            when (sort) {
                1 -> l.sortedBy { it.name.lowercase() }
                2 -> l.sortedByDescending { if (it.size > 0) it.size else it.total }
                3 -> l.sortedByDescending { percent(it) }
                else -> l.sortedByDescending { it.id }
            }
        }
    val selectedId = shown.firstOrNull { it.id == selectedTaskId }?.id ?: shown.firstOrNull()?.id

    val activeTasks = tasks.filter { it.state == DlState.RUNNING || it.state == DlState.QUEUED }
    val activeDownloads = tasks.count { it.state == DlState.RUNNING }
    val totalSpeed = activeTasks.sumOf { if (it.state == DlState.RUNNING) it.speed else 0L }
    val totalDownloadSize = tasks.sumOf {
        when {
            it.size > 0L -> it.size
            it.hls || it.dash -> it.downloadedBytes
            it.total > 0L -> it.total
            else -> it.done
        }
    }
    val freeBytes = remember { runCatching { StatFs(Downloader.dir.path).availableBytes }.getOrDefault(0L) }
    var speedHistory by remember { mutableStateOf(listOf(0L)) }
    val latestSpeed by rememberUpdatedState(totalSpeed)
    LaunchedEffect(activeDownloads) {
        while (activeDownloads > 0) {
            delay(750)
            speedHistory = (speedHistory + latestSpeed).takeLast(24)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val desktopLayout = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF0E0E10))) {
        // 1. Header besar + ringkasan
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Wordmark()
                if (desktopLayout) Text("$activeDownloads aktif", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            if (desktopLayout) {
                SpeedChip(totalSpeed, speedHistory)
                Spacer(Modifier.width(8.dp))
                StoragePill(freeBytes)
                Spacer(Modifier.width(8.dp))
            }
            Box(
                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable { showAdd = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Add, "Tambah URL", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(22.dp))
            }
            Box {
                IconButton(onClick = { showSort = true }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Sort, "Urutkan", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                    sortLabels.forEachIndexed { i, l ->
                        DropdownMenuItem(
                            text = { Text(if (i == sort) "✓ $l" else l) },
                            onClick = { sort = i; showSort = false }
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { showMore = true }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.MoreVert, "Lainnya", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    DropdownMenuItem(text = { Text("Jeda semua") }, onClick = {
                        showMore = false
                        tasks.filter { it.state == DlState.RUNNING || it.state == DlState.QUEUED }
                            .filter { it.url.isNotEmpty() }.forEach { Downloader.pause(it.id) }
                    })
                    DropdownMenuItem(text = { Text("Lanjutkan semua") }, onClick = {
                        showMore = false
                        tasks.filter { it.state == DlState.PAUSED && it.url.isNotEmpty() }
                            .forEach { Downloader.resume(it.id) }
                    })
                    DropdownMenuItem(text = { Text("Bersihkan yang selesai") }, onClick = {
                        showMore = false
                        tasks.filter { it.state == DlState.DONE }.forEach { Downloader.remove(it.id) }
                    })
                    DropdownMenuItem(text = { Text("Pengaturan") }, onClick = {
                        showMore = false; onOpenSettings()
                    })
                }
            }
            IconButton(onClick = onOpenBrowser, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Language, "Buka Browser", tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(21.dp))
            }
        }

        if (!desktopLayout) SummaryCard(totalSpeed, speedHistory, activeDownloads, totalDownloadSize, freeBytes)

        // 2. Kolom cari bulat + filter segmen
        Column(modifier = Modifier.padding(horizontal = if (desktopLayout) 10.dp else 14.dp, vertical = 4.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Cari unduhan", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, "Hapus pencarian", modifier = Modifier.size(16.dp))
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.secondary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth().height(if (desktopLayout) 42.dp else 50.dp)
            )

            Spacer(Modifier.height(if (desktopLayout) 4.dp else 10.dp))

                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    segLabels.forEachIndexed { i, label ->
                        val selected = filter == i
                        Column(
                            Modifier.clickable { filter = i }.padding(horizontal = 10.dp, vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                "$label (${tasks.count { matches(i, it) }})", fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) Color(0xFFFFC107) else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Spacer(Modifier.height(4.dp))
                            Box(
                                Modifier.width(30.dp).height(2.dp)
                                    .background(if (selected) Color(0xFFFFC107) else Color.Transparent)
                            )
                        }
                    }
                }
            Spacer(Modifier.height(if (desktopLayout) 0.dp else 6.dp))
        }
        FadeDivider()

        // 3. Daftar Kartu Unduhan
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = desktopLayout
            Row(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                            Box(Modifier.size(72.dp).border(1.dp, MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Download, null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Spacer(Modifier.height(16.dp))
                            Text("Belum ada unduhan", color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Spacer(Modifier.height(8.dp))
                            Text("Buka video di browser atau tempel link.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(12.dp))
                            Row {
                                Button(onClick = onOpenBrowser) { Text("Buka Browser") }
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(onClick = { showAdd = true }) { Text("+ Tambah Link") }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = 8.dp)
                    ) {
                        items(shown, key = { it.id }) { t ->
                            TaskRow(
                                t, ctx, onRefreshInBrowser, wide,
                                selected = selectedId == t.id,
                                onSelect = { selectedTaskId = t.id }
                            )
                        }
                    }
                }
                if (wide) {
                    val selected = shown.firstOrNull { it.id == selectedId }
                    val inspectorWidth = (this@BoxWithConstraints.maxWidth * 0.38f).coerceIn(280.dp, 420.dp)
                    if (selected != null) InspectorPanel(selected, onRefreshInBrowser, Modifier.width(inspectorWidth))
                    else EmptyInspectorPanel(Modifier.width(inspectorWidth))
                }
            }
        }

        // 4. Lokasi folder
        if (!desktopLayout) Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                .background(Color(0xFF17171B), RoundedCornerShape(10.dp))
                .border(1.dp, Color(0xFF34343A), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFFFFC107), modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Folder: ${Downloader.dir.absolutePath}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
        }
        }

    if (showAdd) AddUrlDialog(prefs, pageTitle, onClose = { showAdd = false })
}

@Composable
private fun SpeedChip(speed: Long, samples: List<Long>) {
    Row(
        Modifier.background(Color(0xFF17171B), RoundedCornerShape(18.dp))
            .padding(start = 10.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(fmtSpeed(speed), color = Color(0xFFFFD54F), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("LIVE SPEED", color = Color(0xFF8A8A91), fontSize = 7.sp)
        }
        Spacer(Modifier.width(6.dp))
        Canvas(Modifier.size(width = 48.dp, height = 22.dp)) {
            if (samples.size > 1) {
                val low = samples.minOrNull() ?: 0L
                val span = ((samples.maxOrNull() ?: low) - low).coerceAtLeast(1L).toFloat()
                val path = Path()
                samples.forEachIndexed { index, value ->
                    val x = size.width * index.toFloat() / (samples.size - 1)
                    val ratio = (value - low).toFloat() / span
                    val y = size.height - ratio * (size.height - 2.dp.toPx()) - 1.dp.toPx()
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Color(0xFFFFC107), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
private fun DualToneProgress(progress: Float, color: Color) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.outline)
    ) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f))
                .background(
                    Brush.horizontalGradient(
                        if (color == Color(0xFF6CCB5F)) listOf(Color(0xFF3E8E41), Color(0xFFFFC107))
                        else listOf(Color(0xFF9A7410), Color(0xFFFFC107))
                    ),
                    RoundedCornerShape(4.dp)
                )
        )
    }
}

@Composable
private fun StoragePill(freeBytes: Long) {
    Row(
        Modifier.background(Color(0xFF17171B), RoundedCornerShape(18.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Storage, null, Modifier.size(14.dp), tint = Color(0xFFFFC107))
        Spacer(Modifier.width(5.dp))
        Text("Free ${fmtSize(freeBytes)}", fontSize = 9.sp, color = Color(0xFFD0D0D4), maxLines = 1)
    }
}

@Composable
private fun EmptyInspectorPanel(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxHeight().background(Color(0xFF17171B), RoundedCornerShape(14.dp)).padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.Tune, null, Modifier.size(28.dp), tint = Color(0xFFFFC107))
        Spacer(Modifier.height(8.dp))
        Text("Download Inspector", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("Select a download to inspect its stream, progress and file details.", fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun TaskRow(
    t: DownloadTask,
    ctx: Context,
    onRefreshInBrowser: (String?) -> Unit,
    wide: Boolean,
    selected: Boolean,
    onSelect: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var showRefresh by remember { mutableStateOf(false) }
    var showRetry by remember { mutableStateOf(false) }
    var showLoc by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    val done = t.state == DlState.DONE
    val failed = t.state == DlState.FAILED
    val canResume = t.url.isNotEmpty() && t.error?.contains("belum didukung") != true
    val now = System.currentTimeMillis()
    val elapsed = when {
        t.started <= 0L -> 0L
        done && t.ended > 0L -> t.ended - t.started
        else -> now - t.started
    }

    val resumable = t.hls || t.dash || t.threads > 1 || t.parts > 1
    val progress = if (done) 1f else if (t.total > 0) {
        (t.done.toFloat() / t.total).coerceIn(0f, 1f)
    } else 0f
    val active = t.state == DlState.RUNNING || t.state == DlState.QUEUED
    val running = t.state == DlState.RUNNING
    val progressColor = when {
        done -> Color(0xFF6CCB5F)
        failed -> MaterialTheme.colorScheme.error
        else -> Color(0xFFFFC107)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, if (selected || active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable { if (wide) onSelect() else showDetails = true }
            .padding(horizontal = 12.dp, vertical = if (wide) 10.dp else 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Thumb(t.name, t.resolution, done)
            Spacer(Modifier.width(10.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = t.name,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Resume: ${if (resumable) "Yes" else "No"}",
                        modifier = Modifier.clip(RoundedCornerShape(20.dp))
                            .background(if (resumable) Color(0xFF153522) else Color(0xFF24242A))
                            .border(0.7.dp, if (resumable) Color(0xFF39764C) else Color(0xFF44444A), RoundedCornerShape(20.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        color = if (resumable) Color(0xFF8FE39A) else Color(0xFFB4B4BA),
                        fontSize = 8.sp, maxLines = 1
                    )
                    if (running) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "${t.threads.coerceAtLeast(1)} Threads",
                            modifier = Modifier.clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF3B2A00))
                                .border(0.7.dp, Color(0xFF8F6B12), RoundedCornerShape(20.dp))
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            color = Color(0xFFFFD978), fontSize = 8.sp, maxLines = 1
                        )
                    }
                    if (wide) {
                        Spacer(Modifier.width(5.dp))
                        val resolutionBadge = t.resolution?.takeIf { it.isNotBlank() }?.let {
                            if ('x' in it) "${it.substringAfter('x')}p" else it
                        } ?: extBadgeFor(t.name)
                        Text(
                            resolutionBadge,
                            modifier = Modifier.background(Color(0xFF24242A), RoundedCornerShape(20.dp))
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            color = Color(0xFFD8D8DE), fontSize = 8.sp, maxLines = 1
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Column {
            Text(
                "${if (done) 100 else percent(t)}%",
                modifier = Modifier.align(Alignment.End)
                    .background(Color(0xFF3B2A00), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                color = Color(0xFFFFD54F), fontSize = 8.sp, fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(3.dp))
            if (running && t.total <= 0L) {
                LinearProgressIndicator(
                    color = progressColor,
                    trackColor = Color(0xFF333333),
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                )
            } else {
                DualToneProgress(progress, progressColor)
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = compactProgress(t),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp
            )
            Spacer(Modifier.width(6.dp))
            val eta = itemEta(t)
            val statusText = when {
                done -> "Completed • ${fmtElapsed(elapsed)}"
                running && eta != null -> "ETA $eta • ${fmtSpeed(t.speed)}"
                running && compactStatus(t) == "Muxing..." -> "Muxing..."
                running -> "${compactStatus(t)} • ${fmtSpeed(t.speed)}"
                else -> compactStatus(t)
            }
            Text(
                text = statusText,
                modifier = Modifier.widthIn(max = 145.dp),
                color = when {
                    failed -> MaterialTheme.colorScheme.error
                    done -> Color(0xFF6CCB5F)
                    else -> MaterialTheme.colorScheme.secondary
                },
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val paused = t.state == DlState.PAUSED
            if ((running || paused) && canResume) {
                Spacer(Modifier.width(3.dp))
                // Box biasa: IconButton memaksa area 48dp sehingga lingkarannya tetap besar.
                Box(
                    Modifier.size(22.dp).clip(CircleShape).background(Color(0xFFFFC107))
                        .clickable { if (paused) Downloader.resume(t.id) else Downloader.pause(t.id) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (paused) "Lanjut" else "Jeda",
                        tint = Color(0xFF0E0E10),
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.MoreVert, "Lainnya", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (done) {
                        DropdownMenuItem(text = { Text("Putar") }, onClick = { menu = false; play(ctx, t) })
                        if (t.name.substringAfterLast('.').lowercase() in videoExt) {
                            DropdownMenuItem(text = { Text("Ambil audio") }, onClick = { menu = false; Downloader.extractAudio(t.id) })
                        }
                    }
                    if (!done && canResume && !active) {
                        DropdownMenuItem(
                            text = { Text(if (failed) "Coba lagi (lanjutkan)" else "Lanjut") },
                            onClick = { menu = false; Downloader.resume(t.id) }
                        )
                        if (!failed) {
                            DropdownMenuItem(text = { Text("Perbarui link") }, onClick = { menu = false; showRefresh = true })
                        }
                    }
                    DropdownMenuItem(text = { Text("Details / Inspector") }, onClick = {
                        menu = false
                        onSelect()
                        showDetails = !wide
                    })
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; showRename = true })
                    DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; shareDownload(ctx, t) })
                    DropdownMenuItem(text = { Text("Lokasi folder") }, onClick = { menu = false; showLoc = true })
                    if (t.url.isNotEmpty()) {
                        DropdownMenuItem(text = { Text("Salin tautan") }, onClick = {
                            menu = false
                            ctx.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("url", t.url))
                        })
                    }
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        onClick = { menu = false; showDelete = true }
                    )
                }
            }
        }
        HorizontalDivider(color = Color(0xFF303030), thickness = 0.5.dp)
    }

    if (showRefresh) RefreshDialog(t, onRefreshInBrowser) { showRefresh = false }
    if (showDetails) {
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("Download Inspector") },
            text = { InspectorDetails(t, ctx) },
            confirmButton = { TextButton({ showDetails = false }) { Text("Tutup") } }
        )
    }
    if (showRename) RenameDialog(t, onClose = { showRename = false })
    if (showDelete) DeleteDialog(t, onClose = { showDelete = false })

    if (showRetry) {
        AlertDialog(
            onDismissRequest = { showRetry = false },
            title = { Text("Konfirmasi") },
            text = { Text("Apakah Anda ingin mencoba lagi mengunduh berkas?") },
            dismissButton = {
                TextButton({
                    showRetry = false
                    val page = t.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                    Downloader.setRefreshTarget(t.id)
                    onRefreshInBrowser(page)
                }) { Text("Buka di peramban") }
            },
            confirmButton = {
                TextButton({ showRetry = false; Downloader.resume(t.id) }) { Text("Lanjutkan") }
            }
        )
    }

    if (showLoc) {
        AlertDialog(
            onDismissRequest = { showLoc = false },
            title = { Text("Lokasi folder") },
            text = { Text(Folders.locationOf(t)) },
            confirmButton = { TextButton({ showLoc = false }) { Text("Tutup") } }
        )
    }
}

private fun shareDownload(ctx: Context, t: DownloadTask) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        if (t.publicUri != null || t.file.exists()) {
            val uri = t.publicUri?.let(Uri::parse)
                ?: FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", t.file)
            type = mimeOf(t.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, t.url)
        }
    }
    ctx.startActivity(Intent.createChooser(intent, "Share download"))
}

@Composable
private fun InspectorPanel(t: DownloadTask, onBrowse: (String?) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var refresh by remember(t.id) { mutableStateOf(false) }
    var delete by remember(t.id) { mutableStateOf(false) }
    val done = t.state == DlState.DONE
    val active = t.state == DlState.RUNNING || t.state == DlState.QUEUED
    val progress = if (done) 1f else if (t.total > 0) (t.done.toFloat() / t.total).coerceIn(0f, 1f) else 0f
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable fun Field(label: String, value: String) {
        Text(label, color = dim, fontSize = 11.sp)
        Text(value, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
    }
    Column(
        modifier.fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Text("Inspektur Unduhan", color = dim, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Text(t.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(8.dp))
        Text("${statusLabel(t)} (${percent(t)}%)", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        DualToneProgress(progress, if (done) Color(0xFF6CCB5F) else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Field("Kecepatan", fmtSpeed(t.speed))
        Field("Sambungan aktif", "${t.threads.coerceAtLeast(1)} Threads${if (t.threadsAuto) " (Auto)" else ""}")
        Field("URL Sumber", t.url.ifEmpty { "—" })
        if (t.url.isNotEmpty()) Row {
            OutlinedButton({
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("url", t.url))
            }) { Text("Salin") }
            Spacer(Modifier.width(8.dp))
            if (!done) OutlinedButton({ refresh = true }) { Text("Perbarui Tautan") }
        }
        Spacer(Modifier.height(10.dp))
        Field("Jalur Penyimpanan", Folders.locationOf(t))
        if (t.totalParts > 0) Field("Detail Bagian", "${t.totalParts} bagian")
        if (t.started > 0) Field("Waktu Mulai", java.text.SimpleDateFormat("d MMM yyyy, HH:mm", java.util.Locale("id")).format(java.util.Date(t.started)))
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (!done && t.url.isNotEmpty()) {
                Button({ if (active) Downloader.pause(t.id) else Downloader.resume(t.id) }) { Text(if (active) "JEDA" else "LANJUT") }
                Spacer(Modifier.width(8.dp))
            }
            OutlinedButton({
                runCatching { ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }
            }) { Text("BUKA FOLDER") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton({ delete = true }) { Text("HAPUS", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (refresh) RefreshDialog(t, onBrowse) { refresh = false }
    if (delete) DeleteDialog(t) { delete = false }
}

@Composable
private fun InspectorDetails(t: DownloadTask, ctx: Context) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(t.name, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("URL", color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
        Text(t.url.ifEmpty { "—" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("Lokasi: ${Folders.locationOf(t)}", fontSize = 12.sp)
        val progress = if (t.hls || t.dash) {
            "${t.done} / ${t.total.takeIf { it > 0 } ?: "?"} parts"
        } else {
            "${fmtSize(t.done)} / ${if (t.total > 0) fmtSize(t.total) else "?"}"
        }
        Text("Progress: $progress", fontSize = 12.sp)
        val partsThreads = when {
            t.totalParts > 0 -> "${t.totalParts} parts (${t.threads} threads)"
            t.threads > 0 -> "${t.threads} threads${if (t.threadsAuto) " (Auto)" else ""}"
            else -> "Belum diketahui"
        }
        Text("Parts / threads: $partsThreads", fontSize = 12.sp)
        Text("Status: ${statusLabel(t)}${t.error?.let { " • $it" } ?: ""}", fontSize = 12.sp)
        if (t.url.isNotEmpty()) {
            TextButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("url", t.url))
            }) { Text("Copy URL") }
        }
    }
}

@Composable
private fun RenameDialog(t: DownloadTask, onClose: () -> Unit) {
    var name by remember(t.id) { mutableStateOf(t.name) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Rename download") },
        text = {
            Column {
                OutlinedTextField(name, { name = it; error = null }, label = { Text("Nama berkas") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val result = Downloader.rename(t.id, name)
                if (result == null) onClose() else error = result
            }) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClose) { Text("Batal") } }
    )
}

@Composable
private fun DeleteDialog(t: DownloadTask, onClose: () -> Unit) {
    var deleteFile by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Delete download?") },
        text = {
            Column {
                Text("Hapus ${t.name} dari daftar unduhan?")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = deleteFile, onCheckedChange = { deleteFile = it })
                    Text("Hapus juga file fisik")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val result = Downloader.remove(t.id, deleteFile)
                if (result == null) onClose() else error = result
            }) { Text("Hapus") }
        },
        dismissButton = { TextButton(onClose) { Text("Batal") } }
    )
}

@Composable
private fun RefreshDialog(t: DownloadTask, onBrowse: (String?) -> Unit, onClose: () -> Unit) {
    var url by remember { mutableStateOf(t.url) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Perbarui link") },
        text = {
            Column {
                Text(
                    "Bagian yang sudah terunduh dipertahankan. Unduhan dilanjutkan dari sana.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it; err = null },
                    label = { Text("Link baru (http/https)") }, maxLines = 3,
                    isError = err != null,
                    supportingText = if (err != null) ({ Text(err ?: "") }) else null,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton({
                    val page = t.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                    Downloader.setRefreshTarget(t.id)
                    onClose()
                    onBrowse(page)
                }) { Text("Cari link baru di peramban") }
            }
        },
        confirmButton = {
            TextButton({
                val u = url.trim()
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    val type = if (t.hls) "m3u8" else (MediaSniffer.match(u) ?: "file")
                    val e = Downloader.refreshLink(t.id, MediaItem(u, type, emptyMap()))
                    if (e != null) { err = e } else { onClose() }
                } else {
                    err = "Link harus diawali http:// atau https://"
                }
            }) { Text("Simpan & lanjut") }
        },
        dismissButton = { TextButton(onClose) { Text("Batal") } }
    )
}

@Composable
internal fun AddUrlDialog(prefs: Prefs, pageTitle: String, onClose: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var connections by remember { mutableIntStateOf(listOf(1, 4, 8, 16).minBy { kotlin.math.abs(it - prefs.connections) }) }
    var menu by remember { mutableStateOf(false) }
    val size by produceState(-1L, url) {
        value = if (url.startsWith("http://") || url.startsWith("https://")) {
            MediaProbe.size(url, emptyMap())
        } else -1L
    }
    LaunchedEffect(url, pageTitle) {
        if (name.isBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
            val suggested = URLUtil.guessFileName(url, null, null)
            name = if (suggested.substringBeforeLast('.', "").matches(Regex("0|master|index", RegexOption.IGNORE_CASE))) {
                "${baseName(pageTitle, url)}.${suggested.substringAfterLast('.', "mp4")}"
            } else suggested
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Konfirmasi unduhan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url, onValueChange = { url = it; name = ""; error = null },
                    label = { Text("Tautan (http/https)") }, maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("Nama berkas") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Koneksi paralel", modifier = Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { menu = true }) { Text("$connections") }
                        DropdownMenu(menu, { menu = false }) {
                            listOf(1, 4, 8, 16).forEach { count ->
                                DropdownMenuItem(
                                    text = { Text(if (count == connections) "✓ $count" else "$count") },
                                    onClick = { connections = count; menu = false }
                                )
                            }
                        }
                    }
                }
                Text(
                    if (size > 0) "Estimasi ukuran: ${fmtSize(size)}" else "Estimasi ukuran: belum diketahui",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
        },
        confirmButton = {
            TextButton({
                val u = url.trim()
                if ((u.startsWith("http://") || u.startsWith("https://")) && Uri.parse(u).host != null) {
                    val type = MediaSniffer.match(u) ?: "file"
                    val fileName = name.trim().ifBlank { URLUtil.guessFileName(u, null, null) }
                    prefs.changeConnections(connections)
                    Downloader.enqueue(MediaItem(u, type, emptyMap(), fileName))
                    onClose()
                } else error = "Tautan harus berupa URL http:// atau https:// yang valid"
            }) { Text("Mulai unduhan") }
        },
        dismissButton = { TextButton(onClose) { Text("Batal") } }
    )
}

@Composable
private fun Wordmark() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(48.dp))
        Spacer(Modifier.width(8.dp))
        Text("Media", color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Text("Grab", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
    }
}

@Composable
private fun SummaryCard(speed: Long, samples: List<Long>, active: Int, totalSize: Long, freeBytes: Long) {
    val total = remember { runCatching { StatFs(android.os.Environment.getExternalStorageDirectory().path).totalBytes }.getOrDefault(0L) }
    val used = if (total > 0 && freeBytes > 0) 1f - freeBytes.toFloat() / total else 0f
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SpeedChip(speed, samples)
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("$active Aktif", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text("SEDANG UNDUH", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 7.sp)
            }
            Spacer(Modifier.width(14.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(fmtCardSize(totalSize), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text("TOTAL UKURAN", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 7.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        DualToneProgress(used, MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        Text(if (freeBytes > 0) "Sisa ${fmtSize(freeBytes)} • Internal" else "Internal", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
    }
}

@Composable
private fun Thumb(name: String, resolution: String?, done: Boolean) {
    val audio = fileIconRes(name) == R.drawable.ic_file_audio
    val res = resolution?.takeIf { it.isNotBlank() }?.let { if ('x' in it) "${it.substringAfter('x')}p • " else "$it • " } ?: ""
    Box(
        Modifier.size(width = 84.dp, height = 58.dp).clip(RoundedCornerShape(8.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2E3A45), Color(0xFF3A2418)))),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (done) Icons.Default.Check else if (audio) Icons.Default.MusicNote else iconFor(name), null,
            tint = if (done) Color(0xFF4ADE80) else Color(0xFFFFC107)
        )
        Text(
            res + extBadgeFor(name), color = Color.White, fontSize = 8.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(3.dp)
                .background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp)
        )
    }
}
