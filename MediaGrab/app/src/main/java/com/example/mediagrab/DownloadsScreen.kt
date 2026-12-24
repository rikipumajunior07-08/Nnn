package com.example.mediagrab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.webkit.URLUtil
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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

private fun fmtSpeed(bytesPerSecond: Long): String = "%.2f MB/s".format(bytesPerSecond / 1_000_000.0)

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
    val totalSpeed = activeTasks.sumOf { if (it.state == DlState.RUNNING) it.speed else 0L }
    val freeBytes = remember { runCatching { StatFs(Downloader.dir.path).availableBytes }.getOrDefault(0L) }

    Column(modifier.fillMaxSize().background(Color(0xFF121212))) {
        // 1. Header besar + ringkasan
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Unduhan",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp
                )
                Text(
                    text = "${activeTasks.size} aktif • ${fmtSpeed(totalSpeed)}" +
                        (if (freeBytes > 0) " • sisa ${fmtSize(freeBytes)}" else ""),
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 11.5.sp
                )
            }
            SmallFloatingActionButton(
                onClick = { showAdd = true },
                modifier = Modifier.size(40.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Default.Add, "Tambah URL", modifier = Modifier.size(22.dp)) }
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

        // 2. Kolom cari bulat + filter segmen
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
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
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.secondary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1E1E1E)
                ),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(Color(0xFF1E1E1E), RoundedCornerShape(12.dp))
                    .padding(3.dp)
            ) {
                segLabels.forEachIndexed { i, label ->
                    val count = tasks.count { matches(i, it) }
                    val selected = filter == i
                    Box(
                        modifier = Modifier
                            .widthIn(min = 88.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                            .clickable { filter = i }
                            .padding(vertical = 8.dp, horizontal = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (count > 0) "$label $count" else label,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        FadeDivider()

        // 3. Daftar Kartu Unduhan
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 700.dp
            Row(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Text("Belum ada unduhan", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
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
                    selected?.let {
                        InspectorPanel(it, Modifier.width((this@BoxWithConstraints.maxWidth * 0.38f).coerceIn(280.dp, 420.dp)))
                    }
                }
            }
        }

        // 4. Lokasi folder
        Text(
            text = "Folder: ${Downloader.dir.absolutePath}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }

    if (showAdd) AddUrlDialog(prefs, pageTitle, onClose = { showAdd = false })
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

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color(0xFF1E1E1E))
            .clickable {
                if (wide) onSelect() else showDetails = true
            }
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(fileIconRes(t.name)),
                    contentDescription = null,
                    modifier = Modifier.size(40.dp)
                )
                if (fileIconRes(t.name) == R.drawable.ic_file_doc) {
                    Text(
                        text = extBadgeFor(t.name),
                        color = Color.White,
                        fontSize = 7.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = t.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp
                )
                Text(
                    text = infoText(t),
                    maxLines = if (failed) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
                if (!done && t.total > 0) {
                    Spacer(Modifier.height(6.dp))
                    if (failed) LinearProgressIndicator(
                        progress = { (t.done.toFloat() / t.total).coerceIn(0f, 1f) },
                        color = MaterialTheme.colorScheme.error,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                    ) else StripedProgress(
                        (t.done.toFloat() / t.total).coerceIn(0f, 1f),
                        animate = t.state == DlState.RUNNING
                    )
                } else if (t.state == DlState.RUNNING) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        color = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                    )
                }
            }

            Spacer(Modifier.width(6.dp))

            Column(horizontalAlignment = Alignment.End) {
                if (done) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "Selesai", tint = Color(0xFF6CCB5F), modifier = Modifier.size(18.dp))
                } else {
                    Text(
                        text = if (failed) statusLabel(t) else "${percent(t)}%",
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (elapsed > 0) {
                    Text(fmtElapsed(elapsed), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Aksi cepat: putar / jeda / lanjut / coba lagi
            if (done) {
                IconButton(onClick = { play(ctx, t) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.PlayArrow, "Putar", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
                }
            } else if (canResume) {
                val running = t.state == DlState.RUNNING || t.state == DlState.QUEUED
                IconButton(
                    onClick = { if (running) Downloader.pause(t.id) else Downloader.resume(t.id) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (running) Icons.Default.Pause else if (failed) Icons.Default.Refresh else Icons.Default.PlayArrow,
                        contentDescription = if (running) "Jeda" else if (failed) "Coba lagi" else "Lanjut",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.MoreVert, "Lainnya", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (done) {
                            DropdownMenuItem(text = { Text("Putar") }, onClick = { menu = false; play(ctx, t) })
                            if (t.name.substringAfterLast('.').lowercase() in videoExt) {
                                DropdownMenuItem(text = { Text("Ambil audio") }, onClick = { menu = false; Downloader.extractAudio(t.id) })
                            }
                        }
                        if (!done && canResume && t.state != DlState.RUNNING && t.state != DlState.QUEUED) {
                            DropdownMenuItem(
                                text = { Text(if (failed) "Coba lagi (lanjutkan)" else "Lanjut") },
                                onClick = { menu = false; Downloader.resume(t.id) }
                            )
                            DropdownMenuItem(text = { Text("Perbarui link") }, onClick = { menu = false; showRefresh = true })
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
        FadeDivider()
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
private fun InspectorPanel(t: DownloadTask, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxHeight()
            .background(Color(0xFF1E1E1E), RoundedCornerShape(14.dp))
            .padding(16.dp)
    ) {
        Text("Download Inspector", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.height(12.dp))
        InspectorDetails(t, LocalContext.current)
    }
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
private fun AddUrlDialog(prefs: Prefs, pageTitle: String, onClose: () -> Unit) {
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
