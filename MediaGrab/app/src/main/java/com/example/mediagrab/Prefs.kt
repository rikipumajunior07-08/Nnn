package com.example.mediagrab

import android.content.Context
import androidx.compose.runtime.*

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    /** 0 = otomatis, 1 = terang, 2 = gelap */
    var themeMode by mutableIntStateOf(sp.getInt("theme", 0)); private set
    var adBlock by mutableStateOf(sp.getBoolean("adblock", true)); private set
    /** Deteksi media hanya saat video diputar (bukan semua permintaan jaringan). */
    var detectOnPlay by mutableStateOf(sp.getBoolean("detect_play", true)); private set
    /** Sembunyikan klip HLS pendek (< 10 dtk), umumnya pratinjau. */
    var hideShort by mutableStateOf(sp.getBoolean("hide_short", true)); private set
    var wifiOnly by mutableStateOf(sp.getBoolean("wifi", false)); private set
    var saveToGallery by mutableStateOf(sp.getBoolean("gallery", true)); private set
    /** URI pohon SAF folder unduhan pilihan pengguna; null = default (galeri). */
    var folderUri by mutableStateOf(sp.getString("folder", null)); private set
    /** 0 = otomatis, 1..16 = jumlah koneksi tetap. */
    var connections by mutableIntStateOf(sp.getInt("conns", 0)); private set
    var youtubeFeatures by mutableStateOf(sp.getBoolean("youtube_features", true)); private set
    /** Ukuran panel tab: 0 = kecil, 1 = sedang, 2 = besar */
    var tabSize by mutableIntStateOf(sp.getInt("tab_size", 0)); private set
    /** Jarak atas layar: 0 = otomatis, 1 = dikurangi setengah, 2 = tanpa jarak */
    var topSpace by mutableIntStateOf(sp.getInt("top_space", 0)); private set
    /** Tema warna: 0 = Emas (asli), 1 = Biru malam */
    var accent by mutableIntStateOf(sp.getInt("accent", 0)); private set
    var convertMp4 by mutableStateOf(sp.getBoolean("convert", true)); private set
    /** Lebar halaman mode desktop (px): 0 = otomatis, 1024, 1280, 1920 */
    var desktopWidth by mutableIntStateOf(sp.getInt("desk_w", 1280)); private set
    /** Mode desktop memutar layar ke landscape otomatis */
    var desktopRotate by mutableStateOf(sp.getBoolean("desk_rot", true)); private set

    val bookmarks = mutableStateListOf<String>().apply {
        addAll((sp.getString("bm", "") ?: "").split("\n").filter { it.isNotBlank() })
    }

    fun setTheme(v: Int) { themeMode = v; sp.edit().putInt("theme", v).apply() }
    fun changeAdBlock(v: Boolean) { adBlock = v; sp.edit().putBoolean("adblock", v).apply() }
    fun changeDetectOnPlay(v: Boolean) { detectOnPlay = v; sp.edit().putBoolean("detect_play", v).apply() }
    fun changeHideShort(v: Boolean) { hideShort = v; sp.edit().putBoolean("hide_short", v).apply() }
    fun changeWifiOnly(v: Boolean) { wifiOnly = v; sp.edit().putBoolean("wifi", v).apply() }
    fun changeSaveToGallery(v: Boolean) { saveToGallery = v; sp.edit().putBoolean("gallery", v).apply() }
    fun changeFolder(v: String?) { folderUri = v; sp.edit().putString("folder", v).apply() }
    fun changeConnections(v: Int) { connections = v.coerceIn(0, 16); sp.edit().putInt("conns", connections).apply() }
    fun changeYoutubeFeatures(v: Boolean) {
        youtubeFeatures = v
        sp.edit().putBoolean("youtube_features", v).apply()
    }
    fun changeTabSize(v: Int) { tabSize = v.coerceIn(0, 2); sp.edit().putInt("tab_size", tabSize).apply() }
    fun changeTopSpace(v: Int) { topSpace = v.coerceIn(0, 2); sp.edit().putInt("top_space", topSpace).apply() }
    fun changeAccent(v: Int) { accent = v.coerceIn(0, 1); sp.edit().putInt("accent", accent).apply() }
    fun changeConvertMp4(v: Boolean) { convertMp4 = v; sp.edit().putBoolean("convert", v).apply() }
    fun changeDesktopWidth(v: Int) { desktopWidth = v; sp.edit().putInt("desk_w", v).apply() }
    fun changeDesktopRotate(v: Boolean) { desktopRotate = v; sp.edit().putBoolean("desk_rot", v).apply() }

    /** Daftar tab yang terbuka (JSON) agar tidak hilang saat aplikasi ditutup. */
    fun loadSavedTabs(): String? = sp.getString("tabs", null)
    fun saveTabs(json: String) { sp.edit().putString("tabs", json).apply() }

    fun addBookmark(url: String): Boolean {
        if (url.isBlank() || url in bookmarks) return false
        bookmarks.add(url); saveBm(); return true
    }
    fun removeBookmark(url: String) { bookmarks.remove(url); saveBm() }
    private fun saveBm() = sp.edit().putString("bm", bookmarks.joinToString("\n")).apply()
}
