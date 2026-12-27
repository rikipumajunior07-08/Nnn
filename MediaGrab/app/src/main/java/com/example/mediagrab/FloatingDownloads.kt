package com.example.mediagrab

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Jendela unduhan mengambang: dibuka dari ikon ekstensi (puzzle), bisa digeser lewat judul
 * dan diubah ukurannya dari sudut kanan-bawah. Tab: Terdeteksi / Unduhan.
 */
@Composable
fun FloatingDownloads(
    state: BrowserState,
    visible: Boolean,
    onClose: () -> Unit,
    onOpenAll: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val tasks by Downloader.tasks.collectAsState()
    val target by Downloader.refreshTarget.collectAsState()
    val tg = target
    var tab by remember { mutableIntStateOf(0) }
    var pick by remember { mutableStateOf<Candidate?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var offX by remember { mutableFloatStateOf(Float.NaN) }
    var offY by remember { mutableFloatStateOf(Float.NaN) }
    var wDp by remember { mutableFloatStateOf(340f) }
    var hDp by remember { mutableFloatStateOf(280f) }
    var big by remember { mutableStateOf(false) }

    val dim by animateFloatAsState(if (visible) 0.28f else 0f, label = "dim")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth >= 600.dp
        val maxWpx = with(density) { maxWidth.toPx() }
        val maxHpx = with(density) { maxHeight.toPx() }
        if (!landscape && dim > 0.001f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))

        val maxPanelWidth = if (landscape) 440f else maxWidth.value - 16f
        val maxPanelHeight = if (landscape) maxHeight.value * 0.75f else maxHeight.value - 16f
        val wShow = (if (big) maxWidth.value * 0.8f else wDp)
            .coerceIn(240f, maxPanelWidth.coerceAtLeast(240f))
        val hShow = (if (big) maxHeight.value * 0.85f else hDp)
            .coerceIn(180f, maxPanelHeight.coerceAtLeast(180f))
        val wPx = with(density) { wShow.dp.toPx() }
        val hPx = with(density) { hShow.dp.toPx() }
        val pad = with(density) { 12.dp.toPx() }
        val x = (if (offX.isNaN()) maxWpx - wPx - pad else offX).coerceIn(0f, (maxWpx - wPx).coerceAtLeast(0f))
        val y = (if (offY.isNaN()) with(density) { (if (landscape) 16.dp else 52.dp).toPx() } else offY)
            .coerceIn(0f, (maxHpx - hPx).coerceAtLeast(0f))

        AnimatedVisibility(
            visible,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut() + scaleOut(targetScale = 0.94f),
            modifier = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
        ) {
            val shape = RoundedCornerShape(12.dp)
            Surface(
                modifier = Modifier.width(wShow.dp).height(hShow.dp).glow(shape, 18.dp, 0.25f),
                shape = shape,
                color = cs.surface,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f))
            ) {
                Column {
                    // Judul: geser jendela di sini
                    Row(
                        Modifier.fillMaxWidth().barGradient()
                            .pointerInput(big) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    if (!big) {
                                        offX = (if (offX.isNaN()) x else offX) + drag.x
                                        offY = (if (offY.isNaN()) y else offY) + drag.y
                                    }
                                }
                            }
                            .padding(start = 10.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.DragIndicator, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (tg != null) "Perbarui tautan" else "Unduhan MediaGrab",
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        IconButton({ big = !big }, Modifier.size(32.dp)) {
                            Icon(
                                if (big) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                "Ukuran", Modifier.size(15.dp), tint = cs.onSurfaceVariant
                            )
                        }
                        IconButton(onClose, Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, "Tutup", Modifier.size(16.dp), tint = cs.onSurface)
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, cs.primary, Color.Transparent))))

                    androidx.compose.runtime.LaunchedEffect(Unit) { state.retryFailedProbes() }
                    val targetTask = tg?.let { id -> tasks.firstOrNull { it.id == id } }
                    val cands = rankRefreshCandidates(buildCandidates(state), targetTask)
                    val activeCount = tasks.count { it.state == DlState.RUNNING || it.state == DlState.QUEUED }

                    // Tab segmen
                    Row(
                        Modifier.fillMaxWidth().padding(8.dp)
                            .clip(RoundedCornerShape(8.dp)).background(cs.surfaceVariant).padding(2.dp)
                    ) {
                        listOf("Terdeteksi ${cands.size}", "Unduhan ${tasks.size}").forEachIndexed { i, label ->
                            val sel = tab == i
                            val m = Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                                .then(if (sel) Modifier.background(accentBrush()) else Modifier)
                                .clickable { tab = i }.padding(vertical = 6.dp)
                            Box(m, contentAlignment = Alignment.Center) {
                                Text(
                                    label, fontSize = 12.sp,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (sel) cs.onPrimary else cs.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (tg != null) {
                        Text(
                            "Mode Perbarui Link: Pilih file bertanda ✓ COCOK",
                            color = Color(0xFFFFC107), fontSize = 11.sp,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                    msg?.let { Text(it, fontSize = 11.sp, color = cs.error, modifier = Modifier.padding(horizontal = 10.dp)) }

                    LazyColumn(Modifier.weight(1f)) {
                        if (tab == 0) {
                            if (cands.isEmpty()) item {
                                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "Putar videonya dulu. Media baru muncul saat video benar-benar berjalan.",
                                        fontSize = 12.sp, color = cs.onSurfaceVariant, textAlign = TextAlign.Center
                                    )
                                    if (state.pendingCount > 0) TextButton({ state.showAllPending() }) {
                                        Text("Tampilkan semua yang ditemukan (${state.pendingCount})", fontSize = 12.sp)
                                    }
                                }
                            }
                            items(cands.size, key = { cands[it].key }) { i ->
                                DetectedRow(state, cands[i], tg != null) {
                                    if (tg != null) {
                                        val e = state.refresh(tg, cands[i].item)
                                        msg = e
                                        if (e == null) onClose()
                                    } else pick = cands[i]
                                }
                                FadeDivider()
                            }
                        } else {
                            if (tasks.isEmpty()) item {
                                Text(
                                    "Belum ada unduhan", fontSize = 12.sp, color = cs.onSurfaceVariant,
                                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(20.dp)
                                )
                            }
                            items(tasks, key = { it.id }) { t ->
                                TaskRow(t)
                                FadeDivider()
                            }
                        }
                    }

                    // Kaki: folder + semua unduhan + gagang ubah ukuran
                    Box(Modifier.fillMaxWidth().background(cs.surfaceVariant)) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 10.dp, end = 22.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (activeCount > 0) "$activeCount aktif" else "Folder: Download/MediaGrab",
                                fontSize = 10.sp, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            if (tab == 0) {
                                Text(
                                    "RESET", fontSize = 10.sp, color = cs.error, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable { state.clearMedia(); msg = null }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                            Text(
                                "Semua unduhan →", fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { onClose(); onOpenAll() }
                            )
                        }
                        if (!big) Icon(
                            Icons.Default.SouthEast, "Ubah ukuran",
                            tint = cs.primary.copy(alpha = 0.8f),
                            modifier = Modifier.align(Alignment.BottomEnd).size(20.dp).padding(3.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        wDp = (wDp + drag.x / density.density).coerceIn(240f, 640f)
                                        hDp = (hDp + drag.y / density.density).coerceIn(180f, 640f)
                                    }
                                }
                        )
                    }
                }
            }
        }
    }

    pick?.let { c -> DownloadDialog(state, c, onCancel = { pick = null }, onDone = { pick = null; onClose() }) }
}

@Composable
private fun DetectedRow(state: BrowserState, c: Candidate, refresh: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val audio = c.kind.lowercase() in audioTypes
    val subtitle = c.kind.equals("SUBTITLE", true) || c.item.type.equals("vtt", true) || c.item.type.equals("srt", true)
    val name = "${baseName(state.webView.title, c.item.url)}.${extOf(c.item, state.prefs.convertMp4)}"
    val sub = buildList {
        c.resolution?.let { add(it) }
        add(c.kind)
        if (c.size > 0) add("~${fmtSize(c.size)}")
        if (c.durationSec > 0) add(fmtDur(c.durationSec))
        state.probeErrors[c.item.url]?.let { add("Gagal analisis: $it") }
    }.joinToString(" • ")
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .then(if (c.refreshMatch) Modifier.border(1.dp, Color(0xFFFFC107), RoundedCornerShape(6.dp)) else Modifier)
            .clickable(enabled = !c.loading, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(8.dp))
                .background(Brush.verticalGradient(listOf(cs.primary.copy(alpha = 0.30f), cs.primary.copy(alpha = 0.10f)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                when { audio -> Icons.Default.MusicNote; subtitle -> Icons.Default.Subtitles; else -> Icons.Default.Movie },
                null, Modifier.size(18.dp), tint = cs.primary
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.refreshMatch) {
                Text(
                    "✓ COCOK", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFF3B2A00),
                    modifier = Modifier.background(Color(0xFFFFC107), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
            Text(
                if (c.loading) "Memeriksa kualitas…" else sub,
                fontSize = 10.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (c.hasAudio == false) Text("Tidak ada suara", fontSize = 10.sp, color = cs.error)
        }
        Box {
            IconButton(onClick = { menu = true }, enabled = !c.loading, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.MoreVert, "Lainnya", Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (refresh) "Pakai" else "Unduh") },
                    onClick = { menu = false; onClick() }
                )
            }
        }
    }
}

@Composable
private fun TaskRow(t: DownloadTask) {
    val cs = MaterialTheme.colorScheme
    val done = t.state == DlState.DONE
    val running = t.state == DlState.RUNNING || t.state == DlState.QUEUED
    Row(Modifier.fillMaxWidth().accentRowTint(running).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(fileIconRes(t.name)), null, Modifier.size(30.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(infoText(t), fontSize = 10.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!done && t.total > 0) {
                Spacer(Modifier.height(4.dp))
                StripedProgress(percent(t) / 100f, height = 4.dp, animate = running)
            }
        }
        if (done) {
            Icon(Icons.Default.CheckCircle, null, Modifier.size(18.dp), tint = Color(0xFF34D399))
        } else {
            Text("${percent(t)}%", fontSize = 10.sp, color = cs.primary, fontWeight = FontWeight.SemiBold)
            if (t.url.isNotEmpty()) IconButton({ if (running) Downloader.pause(t.id) else Downloader.resume(t.id) }, Modifier.size(28.dp)) {
                Icon(if (running) Icons.Default.Pause else Icons.Default.PlayArrow, if (running) "Jeda" else "Lanjut", Modifier.size(16.dp))
            }
        }
    }
}
