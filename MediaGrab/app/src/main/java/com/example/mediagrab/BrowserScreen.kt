package com.example.mediagrab

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    state: BrowserState,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var input by remember { mutableStateOf(TextFieldValue("")) }
    var focused by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf(false) }      // sedang diketik: jangan ditimpa alamat halaman
    var selectAll by remember { mutableStateOf(false) }   // baru ditekan: blok seluruh URL
    val focusManager = LocalFocusManager.current
    var showMedia by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showAddLink by remember { mutableStateOf(false) }

    val tab = state.current
    LaunchedEffect(tab.id) { tab.ensureLoaded() }   // tab dimuat saat browser dibuka, bukan saat aplikasi mulai
    LaunchedEffect(tab.id) { edited = false; focusManager.clearFocus() }
    LaunchedEffect(tab.id, state.address) { if (!edited) input = TextFieldValue(state.address) }

    val visible = state.visibleMedia()
    val loading = state.progress in 0.01f..0.99f
    val secure = state.address.startsWith("https://")
    val tasks by Downloader.tasks.collectAsState()
    val activeDlCount = tasks.count { it.state == DlState.RUNNING || it.state == DlState.QUEUED }

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wideLayout = maxWidth >= 600.dp || state.desktop
        Row(Modifier.fillMaxSize()) {
        if (wideLayout) {
            MediaGrabRail(
                active = "Browser",
                onBrowser = {},
                onDownloads = onOpenDownloads,
                onAddLink = { showAddLink = true },
                onSettings = onOpenSettings
            )
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            // Strip tab dihapus; tab dibuka lewat menu titik tiga (Tab baru / Daftar tab)
            // Toolbar Navigasi & URL Tunggal Ala Edge Desktop
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .barGradient()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (wideLayout) {
                IconButton(onClick = { if (state.webView.canGoBack()) state.webView.goBack() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = { if (state.webView.canGoForward()) state.webView.goForward() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "Maju", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                }
                }
                if (wideLayout) {
                IconButton(onClick = { if (loading) state.webView.stopLoading() else state.webView.reload() }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        if (loading) Icons.Default.Close else Icons.Default.Refresh,
                        if (loading) "Berhenti" else "Muat ulang",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }

                // Kotak jumlah tab (buka daftar tab)
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .size(22.dp)
                        .border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(6.dp))
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showTabs = true },
                    contentAlignment = Alignment.Center
                ) {
                    Text(state.tabs.size.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface)
                }

                IconButton(onClick = { state.home() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Home, "Beranda", Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                }
                // Bilah Alamat URL
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(19.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(19.dp))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (secure) Icons.Default.VerifiedUser else Icons.Default.LockOpen,
                        contentDescription = null,
                        tint = if (secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    BasicTextField(
                        value = input,
                        onValueChange = { v ->
                            val sameText = v.text == input.text
                            // ketukan pertama memindahkan kursor; kembalikan ke blok semua
                            input = if (selectAll && sameText) v.copy(selection = TextRange(0, v.text.length)) else v
                            if (!sameText) edited = true
                            selectAll = false
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.secondary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                        keyboardActions = KeyboardActions(onGo = {
                            if (input.text.isNotBlank()) {
                                state.load(input.text)
                                edited = false
                                focusManager.clearFocus()
                            }
                        }),
                        modifier = Modifier.weight(1f).onFocusChanged {
                            if (it.isFocused && !focused) {
                                selectAll = true
                                input = input.copy(selection = TextRange(0, input.text.length))
                            } else if (!it.isFocused && focused) {
                                edited = false
                                input = TextFieldValue(state.address)
                            }
                            focused = it.isFocused
                        }
                    )
                    if (focused && input.text.isNotEmpty()) {
                        Icon(
                            Icons.Default.Close, "Hapus alamat",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp).clickable { input = TextFieldValue(""); edited = true }
                        )
                    }
                }

                if (wideLayout) {
                    Row(
                        Modifier.widthIn(max = 188.dp).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.tabs.forEachIndexed { index, item ->
                            val selected = index == state.currentIndex
                            Column(
                                Modifier.widthIn(min = 40.dp, max = 82.dp)
                                    .clickable { state.selectTab(index) }
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    item.title.ifBlank { item.address.ifBlank { "New tab" } },
                                    fontSize = 10.sp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    Modifier.fillMaxWidth().height(2.dp)
                                        .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.width(6.dp))

                // Tombol Ekstensi MediaGrab (Deteksi Media)
                Box(
                    modifier = Modifier
                        .size(38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { showMedia = !showMedia },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Media terdeteksi",
                        tint = if (showMedia) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp)
                    )
                    if (visible.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.secondary),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = visible.size.toString(),
                                color = Color.Black,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(Modifier.width(2.dp))

                // Menu Titik Tiga
                Box {
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.MoreVert, "Menu", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(17.dp))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(text = { Text("Muat ulang") }, onClick = { showMenu = false; state.webView.reload() })
                        DropdownMenuItem(text = { Text("Tab baru") }, onClick = { showMenu = false; state.newTab() })
                        DropdownMenuItem(text = { Text("Daftar tab (${state.tabs.size})") }, onClick = { showMenu = false; showTabs = true })
                        DropdownMenuItem(text = { Text("Unduhan") }, onClick = { showMenu = false; onOpenDownloads() })
                        DropdownMenuItem(
                            text = { Text("Mode Verifikasi / Fix Cloudflare") },
                            trailingIcon = { Switch(checked = tab.verificationMode, onCheckedChange = null) },
                            onClick = { showMenu = false; tab.toggleVerificationMode() }
                        )
                        DropdownMenuItem(text = { Text("Simpan markah") }, onClick = { showMenu = false; state.addBookmark() })
                        DropdownMenuItem(text = { Text("Markah") }, onClick = { showMenu = false; showBookmarks = true })
                        DropdownMenuItem(text = { Text("Riwayat") }, onClick = { showMenu = false; showHistory = true })
                        DropdownMenuItem(
                            text = { Text("Mode desktop") },
                            trailingIcon = { Switch(checked = state.desktop, onCheckedChange = null) },
                            onClick = { showMenu = false; state.toggleDesktop() }
                        )
                        if (state.desktop) {
                            Text(
                                "Lebar halaman", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                            )
                            listOf(0 to "Otomatis", 1024 to "1024 px", 1280 to "1280 px (laptop)", 1920 to "1920 px (monitor)", 2560 to "2560 px (kecil sekali)", 3200 to "3200 px (paling kecil)")
                                .forEach { (w, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                RadioButton(selected = state.prefs.desktopWidth == w, onClick = null)
                                                Spacer(Modifier.width(8.dp))
                                                Text(label, fontSize = 13.sp)
                                            }
                                        },
                                        onClick = { showMenu = false; state.setDesktopWidth(w) }
                                    )
                                }
                            DropdownMenuItem(
                                text = { Text("Putar otomatis ke landscape") },
                                trailingIcon = { Switch(checked = state.prefs.desktopRotate, onCheckedChange = null) },
                                onClick = { state.prefs.changeDesktopRotate(!state.prefs.desktopRotate) }
                            )
                            DropdownMenuItem(
                                text = { Text("Zoom: ${state.zoomPercent}%") },
                                trailingIcon = { Text("Atur ulang", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary) },
                                onClick = { showMenu = false; state.resetZoom() }
                            )
                        }
                        DropdownMenuItem(text = { Text("Hapus cache & cookie") }, onClick = { showMenu = false; state.clearData() })
                        DropdownMenuItem(text = { Text("Pengaturan") }, onClick = { showMenu = false; onOpenSettings() })
                    }
                }
            }

            FadeDivider()
            if (loading) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }

            if (focused && edited && input.text.length >= 2) {
                val q = input.text
                val saved = state.prefs.bookmarks.filter { it.contains(q, true) }.take(3).map { Visit(it, "Markah", 0L) }
                (saved + History.search(q)).distinctBy { it.url }.take(5).forEach { v ->
                    Column(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                            .clickable { state.load(v.url); edited = false; focusManager.clearFocus() }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(v.title.ifBlank { v.url }, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(v.url, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // 3. Area Utama WebView (dibungkus FrameLayout agar tidak menimpa toolbar)
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                key(tab.id) {
                    AndroidView(
                        factory = { c ->
                            FrameLayout(c).apply {
                                clipChildren = true
                                setBackgroundColor(0xFF0A0A0A.toInt())
                            }
                        },
                        update = { host ->
                            val wv = tab.webView
                            if (wv.parent !== host) {
                                (wv.parent as? ViewGroup)?.removeView(wv)
                                host.removeAllViews()
                                host.addView(
                                    wv,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (state.desktop) ZoomPill(state, Modifier.align(Alignment.BottomEnd).padding(12.dp))
            }

            if (state.desktop) DesktopStatus(state)
            if (!wideLayout) Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton({ if (state.webView.canGoBack()) state.webView.goBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") }
                IconButton({ if (state.webView.canGoForward()) state.webView.goForward() }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Maju") }
                IconButton({ state.home() }) { Icon(Icons.Default.Home, "Beranda") }
                IconButton({ showTabs = true }) {
                    Box(Modifier.size(22.dp).border(1.5.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                        Text(state.tabs.size.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                IconButton(onOpenSettings) { Icon(Icons.Default.Tune, "Pengaturan") }
            }
        }
        }

        FloatingDownloads(state, showMedia, { showMedia = false; Downloader.setRefreshTarget(null) }) { onOpenDownloads() }
        if (showTabs) TabPanel(state) { showTabs = false }
    }

    val refreshing by Downloader.refreshTarget.collectAsState()
    LaunchedEffect(refreshing) { if (refreshing != null) showMedia = true }

    if (showAddLink) AddUrlDialog(state.prefs, tab.title, onClose = { showAddLink = false })

    tab.longLink?.let { link ->
        AlertDialog(
            onDismissRequest = { tab.longLink = null },
            title = { Text(link, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Text(
                    "Buka di tab latar belakang",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { tab.longLink = null; state.newBackgroundTab(link) }
                        .padding(vertical = 14.dp)
                )
            },
            confirmButton = { TextButton({ tab.longLink = null }) { Text("Batal") } }
        )
    }

    if (showHistory) {
        ModalBottomSheet(onDismissRequest = { showHistory = false }) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Riwayat", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton({ History.clear() }) { Text("Hapus semua") }
            }
            LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                items(History.items.toList(), key = { it.url }) { v ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable { state.load(v.url); showHistory = false }
                            .padding(vertical = 8.dp)
                    ) {
                        Text(v.title.ifBlank { v.url }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(v.url, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    if (showBookmarks) {
        ModalBottomSheet(onDismissRequest = { showBookmarks = false }) {
            Text(
                "Markah",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            if (state.prefs.bookmarks.isEmpty()) {
                Text(
                    "Belum ada markah. Pilih \"Simpan markah\" di menu untuk menyimpan halaman.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
            LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                items(state.prefs.bookmarks.toList(), key = { it }) { url ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            url,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { state.load(url); showBookmarks = false }
                                .padding(vertical = 12.dp)
                        )
                        TextButton({ state.prefs.removeBookmark(url) }) { Text("Hapus") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TabPanel(state: BrowserState, onClose: () -> Unit) {
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val shown = state.tabs.indices.filter { i ->
        val t = state.tabs[i]
        query.isBlank() || t.title.contains(query, true) || t.address.contains(query, true)
    }

    // Ukuran panel mengikuti pengaturan (kecil / sedang / besar)
    val sz = state.prefs.tabSize
    val k = when (sz) { 0 -> 0.78f; 1 -> 0.9f; else -> 1f }          // skala isi
    val lebar = when (sz) { 0 -> 0.5f; 1 -> 0.58f; else -> 0.65f }   // lebar panel
    val tombol = (44 * k).dp
    val ikon = (22 * k).dp

    Box(Modifier.fillMaxSize()) {
        // Latar gelap seluruh layar; ketuk untuk menutup
        Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable { onClose() })
        // Tinggi panel mengikuti jumlah tab; bila banyak, daftarnya bisa digulir
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth(lebar)
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = (4 * k).dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Filled.List, null, modifier = Modifier.size(ikon))
                    Spacer(Modifier.width((12 * k).dp))
                    if (searching) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = (14 * k).sp),
                            placeholder = { Text("Cari tab", fontSize = (14 * k).sp) },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Text("Tab", fontSize = (20 * k).sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    }
                    IconButton({ searching = !searching; if (!searching) query = "" }, modifier = Modifier.size(tombol)) {
                        Icon(if (searching) Icons.Default.Close else Icons.Default.Search, "Cari tab", modifier = Modifier.size(ikon))
                    }
                }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(shown, key = { state.tabs[it].id }) { i ->
                        val t = state.tabs[i]
                        val sel = i == state.currentIndex
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (sel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { state.selectTab(i); onClose() }
                                .padding(start = 12.dp, top = (3 * k).dp, bottom = (3 * k).dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${i + 1}.", fontSize = (13 * k).sp, modifier = Modifier.width((24 * k).dp))
                            Icon(
                                Icons.Default.Language,
                                null,
                                modifier = Modifier.size((22 * k).dp).clip(CircleShape)
                            )
                            Spacer(Modifier.width((8 * k).dp))
                            Text(
                                t.title.ifBlank { t.address.ifBlank { "Tab Baru" } },
                                fontSize = (13 * k).sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton({ state.closeTab(i) }, modifier = Modifier.size(tombol)) {
                                Icon(Icons.Default.Close, "Tutup tab", modifier = Modifier.size((18 * k).dp))
                            }
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    IconButton({ state.closeAll(); onClose() }, modifier = Modifier.size(tombol)) { Icon(Icons.Default.PowerSettingsNew, "Tutup semua tab", modifier = Modifier.size(ikon)) }
                    IconButton({ if (state.webView.canGoBack()) state.webView.goBack() }, modifier = Modifier.size(tombol)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali", modifier = Modifier.size(ikon))
                    }
                    IconButton({ state.home(); onClose() }, modifier = Modifier.size(tombol)) { Icon(Icons.Default.Home, "Beranda", modifier = Modifier.size(ikon)) }
                    IconButton({ if (state.webView.canGoForward()) state.webView.goForward() }, modifier = Modifier.size(tombol)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, "Maju", modifier = Modifier.size(ikon))
                    }
                    IconButton({ state.newTab(); onClose() }, modifier = Modifier.size(tombol)) { Icon(Icons.Default.Add, "Tab baru", modifier = Modifier.size(ikon)) }
                }
            }
        }
    }
}
