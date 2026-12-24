package com.example.mediagrab

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun DesktopSettingsSection(
    icon: ImageVector,
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 6.dp, start = 2.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

@Composable
private fun OptionRow(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label ->
            val selected = selectedIndex == i
            Surface(
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                modifier = Modifier.weight(1f).clickable { onSelect(i) }
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                    Text(
                        text = label,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = desc,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}

@Composable
fun SettingsScreen(
    prefs: Prefs,
    browser: BrowserState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pickFolder = rememberFolderPicker(prefs)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // 1. Title Bar Pengaturan Ala Windows 11 / Edge Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Default.Settings,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Pengaturan MediaGrab",
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Tutup",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // 2. Konten Pengaturan Berbentuk Kartu Desktop
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Bagian 1: Tampilan
            DesktopSettingsSection(icon = Icons.Default.Palette, title = "Tampilan & Tema") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Otomatis", "Terang", "Gelap PC").forEachIndexed { i, label ->
                        val selected = prefs.themeMode == i
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { prefs.setTheme(i) }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                Text("Warna tema", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                OptionRow(listOf("Emas (asli)", "Biru malam"), prefs.accent) { prefs.changeAccent(it) }

                Text("Ukuran panel tab", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                OptionRow(listOf("Kecil", "Sedang", "Besar"), prefs.tabSize) { prefs.changeTabSize(it) }

                Text("Jarak atas layar", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                OptionRow(listOf("Otomatis", "Dikurangi", "Rapat"), prefs.topSpace) { prefs.changeTopSpace(it) }
                Text(
                    "Kalau masih ada jarak kosong di atas toolbar, pilih Dikurangi atau Rapat.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }

            // Bagian 2: Folder Unduhan
            DesktopSettingsSection(icon = Icons.Default.FolderOpen, title = "Lokasi Penyimpanan") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = prefs.folderUri?.let { Folders.label(Uri.parse(it)) }
                            ?: "Default (Movies/MediaGrab, Music/MediaGrab)",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = pickFolder,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.DriveFolderUpload, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pilih Folder", fontSize = 12.sp)
                    }
                    if (prefs.folderUri != null) {
                        OutlinedButton(
                            onClick = { prefs.changeFolder(null) },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text("Pakai Default", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                        }
                    }
                }

                Text(
                    text = "Folder pilihan menggantikan \"Simpan ke galeri\". Android 11+ tidak mengizinkan memilih folder root atau Download.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )

                FadeDivider()

                SwitchRow(
                    title = "Simpan ke galeri",
                    desc = "Video ke Movies, audio ke Music (Android 10+)",
                    checked = prefs.saveToGallery,
                    onChange = { prefs.changeSaveToGallery(it) }
                )
            }

            // Bagian 3: Mesin Unduhan & Jaringan
            DesktopSettingsSection(icon = Icons.Default.Speed, title = "Mesin Unduhan & Jaringan") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Koneksi paralel per unduhan",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = if (prefs.connections == 0) "Auto" else "${prefs.connections} Thread",
                                color = MaterialTheme.colorScheme.secondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Slider(
                        value = prefs.connections.toFloat(),
                        onValueChange = { prefs.changeConnections(it.toInt()) },
                        valueRange = 0f..16f,
                        steps = 15,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.secondary,
                            activeTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    Text(
                        text = "Auto: 2 thread (<5 MB), 4 (5–50 MB), 8 (>50 MB), atau 12 via Wi-Fi; HLS memakai 6.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }

                FadeDivider()

                SwitchRow(
                    title = "Unduh hanya lewat Wi-Fi",
                    desc = "Hemat kuota data seluler",
                    checked = prefs.wifiOnly,
                    onChange = { prefs.changeWifiOnly(it) }
                )

                FadeDivider()

                SwitchRow(
                    title = "Konversi HLS (.ts) ke MP4",
                    desc = "Default untuk dialog unduh. Audio terpisah selalu digabung ke MP4",
                    checked = prefs.convertMp4,
                    onChange = { prefs.changeConvertMp4(it) }
                )
            }

            // Bagian 4: Peramban & Privasi
            DesktopSettingsSection(icon = Icons.Default.Shield, title = "Peramban & Privasi") {
                SwitchRow(
                    title = "Blokir iklan (AdBlock)",
                    desc = "Memblokir iklan, pop-up, dan pengalihan iklan memakai daftar filter yang diperbarui otomatis tiap 7 hari",
                    checked = prefs.adBlock,
                    onChange = { prefs.changeAdBlock(it) }
                )

                Text(
                    text = if (AdBlocker.updating) AdBlocker.lastResult
                    else "Aturan aktif: ${AdBlocker.ruleCount}" +
                        (if (AdBlocker.lastResult.isNotEmpty()) " · ${AdBlocker.lastResult}" else ""),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
                OutlinedButton(
                    onClick = { AdBlocker.update() },
                    enabled = !AdBlocker.updating,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Perbarui daftar filter iklan") }

                FadeDivider()

                SwitchRow(
                    title = "Deteksi media saat video diputar",
                    desc = "Hanya video yang benar-benar diputar yang muncul di daftar, bukan semua pratinjau di halaman",
                    checked = prefs.detectOnPlay,
                    onChange = { prefs.changeDetectOnPlay(it) }
                )

                SwitchRow(
                    title = "Sembunyikan klip pendek",
                    desc = "Menyembunyikan video HLS di bawah 10 detik (biasanya pratinjau)",
                    checked = prefs.hideShort,
                    onChange = { prefs.changeHideShort(it) }
                )

                FadeDivider()

                OutlinedButton(
                    onClick = { browser.clearData() },
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Hapus cache, riwayat, dan cookie",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp
                    )
                }
            }

            // Bagian 5: Direktori Sementara
            DesktopSettingsSection(icon = Icons.Default.Storage, title = "Direktori Sementara") {
                Text(
                    text = Downloader.dir.absolutePath,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }
        }
    }
}
