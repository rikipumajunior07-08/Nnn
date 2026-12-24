package com.example.mediagrab

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Rational
import androidx.lifecycle.Lifecycle
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<String?>(null)
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        History.init(this)
        Downloader.init(this, prefs)
        AdBlocker.load(this)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        handle(intent)
        setContent {
            val dark = when (prefs.themeMode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            MediaGrabTheme(dark, prefs.accent) { App(prefs, incoming) { incoming = null } }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Fullscreen.active && Build.VERSION.SDK_INT >= 26 &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPip, config)
        // jendela kecil ditutup: keluar dari layar penuh agar video tidak jalan terus
        if (!inPip && lifecycle.currentState == Lifecycle.State.CREATED) Fullscreen.hide()
    }

    override fun onDestroy() {
        Fullscreen.hide()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Terima tautan dari "Bagikan" atau dari aplikasi lain yang membuka http(s). */
    private fun handle(i: Intent?) {
        i ?: return
        val url = when (i.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND ->
                Regex("https?://\\S+").find(i.getStringExtra(Intent.EXTRA_TEXT) ?: "")?.value
            else -> null
        }
        if (url != null) incoming = url
    }
}

/** Sekali saja, saat ada unduhan besar: minta agar penghemat baterai tidak menghentikannya. */
@Composable
private fun BatteryPrompt() {
    val ctx = LocalContext.current
    val tasks by Downloader.tasks.collectAsState()
    val sp = remember { ctx.getSharedPreferences("prompt", Context.MODE_PRIVATE) }
    var asked by remember { mutableStateOf(sp.getBoolean("battery", false)) }
    val big = tasks.any { it.state == DlState.RUNNING && (it.total > 200_000_000L || it.name.endsWith(".mp4")) }
    val exempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    if (asked || !big || exempt) return
    fun done() { asked = true; sp.edit().putBoolean("battery", true).apply() }
    AlertDialog(
        onDismissRequest = { done() },
        title = { Text("Jaga unduhan tetap jalan") },
        text = { Text("Izinkan MediaGrab berjalan tanpa batasan baterai agar unduhan besar tidak terhenti saat layar mati.") },
        confirmButton = {
            TextButton({
                done()
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${ctx.packageName}")))
                }
            }) { Text("Izinkan") }
        },
        dismissButton = { TextButton({ done() }) { Text("Nanti") } }
    )
}

@Composable
private fun App(prefs: Prefs, incoming: String?, onConsumed: () -> Unit) {
    val ctx = LocalContext.current
    val browser = remember { BrowserState(ctx, prefs) }
    var tab by remember { mutableIntStateOf(1) }          // 0 = Browser, 1 = Unduhan (layar awal), 2 = Pengaturan
    var settingsFrom by remember { mutableIntStateOf(1) }
    DisposableEffect(Unit) { onDispose { browser.release() } }

    // Mode desktop + "Putar otomatis ke landscape": layar mendatar selama browser terbuka (kecuali saat video layar penuh).
    val act = ctx as? android.app.Activity
    val wantLandscape = tab == 0 && browser.desktop && prefs.desktopRotate
    LaunchedEffect(wantLandscape, Fullscreen.active) {
        if (!Fullscreen.active) {
            act?.requestedOrientation = if (wantLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(incoming) {
        incoming?.let { browser.load(it); tab = 0; onConsumed() }
    }
    BackHandler(enabled = tab == 0 && browser.canGoBack) { browser.webView.goBack() }
    BackHandler(enabled = tab == 0 && !browser.canGoBack) { tab = 1 }
    BackHandler(enabled = tab == 2) { tab = settingsFrom }
    BackHandler(enabled = Fullscreen.active) { Fullscreen.hide() }   // terdaftar terakhir = didahulukan
    BatteryPrompt()

    // Jarak atas dihitung dari posisi sebenarnya di layar: bila jendela sudah berada di bawah bilah
    // status (sistem sudah menggeser isi), tidak perlu ditambah lagi. Ini mencegah celah dobel.
    val density = LocalDensity.current
    val statusInset = WindowInsets.statusBars.getTop(density)
    var rootTop by remember { mutableIntStateOf(0) }
    val faktor = when (prefs.topSpace) { 1 -> 0.5f; 2 -> 0f; else -> 1f }
    val topPad = with(density) { ((statusInset - rootTop).coerceAtLeast(0) * faktor).toDp() }

    Scaffold(
        modifier = Modifier.onGloballyPositioned { rootTop = it.positionOnScreen().y.roundToInt() },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.navigationBars
    ) { pad ->
        val m = Modifier.padding(pad).padding(top = topPad)
        when (tab) {
            0 -> BrowserScreen(browser, { tab = 1 }, { settingsFrom = 0; tab = 2 }, m)
            1 -> DownloadsScreen(
                prefs, browser.current.title,
                { tab = 0 }, { settingsFrom = 1; tab = 2 },
                { u -> if (u != null) browser.load(u); tab = 0 },
                m
            )
            else -> SettingsScreen(prefs, browser, { tab = settingsFrom }, m)
        }
    }
}
