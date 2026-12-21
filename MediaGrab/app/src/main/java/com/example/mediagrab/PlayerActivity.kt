package com.example.mediagrab

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView

/** Pemutar media bawaan bergaya Windows 11 Media Player Dark Mode. */
class PlayerActivity : Activity() {
    private lateinit var videoView: VideoView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var seekBar: SeekBar
    private lateinit var tvCurrent: TextView
    private lateinit var tvDuration: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnLoop: ImageButton

    private val handler = Handler(Looper.getMainLooper())
    private var isSeeking = false
    private var isLooping = false
    private var controlsVisible = true
    private var player: MediaPlayer? = null
    private var speed = 1f
    private var key = ""

    private val updateProgressTask = object : Runnable {
        override fun run() {
            if (!isSeeking && videoView.duration > 0) {
                val pos = videoView.currentPosition
                seekBar.progress = pos
                tvCurrent.text = formatTime(pos)
            }
            handler.postDelayed(this, 400)
        }
    }

    private val autoHideTask = Runnable { setControlsVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = Uri.parse(intent.getStringExtra("uri") ?: run { finish(); return })

        key = uri.toString()

        window.statusBarColor = pc("#0A0A0A")
        window.navigationBarColor = pc("#0A0A0A")

        val root = FrameLayout(this).apply {
            setBackgroundColor(pc("#000000"))
        }

        videoView = VideoView(this).apply {
            setOnPreparedListener { mp ->
                player = mp
                mp.isLooping = isLooping
                val last = getSharedPreferences("resume", MODE_PRIVATE).getInt(key, 0)
                if (last > 5_000 && last < mp.duration - 10_000) videoView.seekTo(last)
                seekBar.max = mp.duration
                tvDuration.text = formatTime(mp.duration)
                start()
                btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                handler.post(updateProgressTask)
                scheduleAutoHide()
            }
            setOnCompletionListener {
                getSharedPreferences("resume", MODE_PRIVATE).edit().remove(key).apply()
                if (!isLooping) {
                    btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
                    setControlsVisible(true)
                }
            }
            setOnErrorListener { _, _, _ ->
                Toast.makeText(this@PlayerActivity, "Format tidak dapat diputar", Toast.LENGTH_SHORT).show()
                finish()
                true
            }
            setVideoURI(uri)
        }

        root.addView(
            videoView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        // Tap layar untuk sembunyikan / tampilkan kontrol
        // Ketuk dua kali kiri/kanan = mundur/maju 10 detik
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible)
                if (controlsVisible) scheduleAutoHide()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val step = if (e.x < resources.displayMetrics.widthPixels / 2) -10_000 else 10_000
                videoView.seekTo((videoView.currentPosition + step).coerceIn(0, videoView.duration.coerceAtLeast(0)))
                Toast.makeText(this@PlayerActivity, if (step < 0) "-10 detik" else "+10 detik", Toast.LENGTH_SHORT).show()
                return true
            }
        })
        val tapLayer = View(this).apply {
            setOnTouchListener { _, e -> gesture.onTouchEvent(e) }
        }
        root.addView(
            tapLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 1. Title Bar Atas Ala Windows 11 Media Player
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(pc("#E6141414"))
                setStroke(dp(1), pc("#332D1C"))
            }
        }

        val btnBack = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(pc("#F4EFE1"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { finish() }
        }
        topBar.addView(btnBack, LinearLayout.LayoutParams(dp(34), dp(34)))

        val tvTitle = TextView(this).apply {
            text = resolveDisplayName(uri)
            setTextColor(pc("#F4EFE1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
        }
        topBar.addView(
            tvTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        val btnRotate = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_always_landscape_portrait)
            setColorFilter(pc("#D4AF37"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener {
                requestedOrientation = if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                scheduleAutoHide()
            }
        }
        topBar.addView(btnRotate, LinearLayout.LayoutParams(dp(34), dp(34)))

        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // 2. Panel Kontrol Bawah Ala Windows 11 Media Player
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(14))
            background = GradientDrawable().apply {
                setColor(pc("#EB141414"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), pc("#332D1C"))
            }
        }

        // Baris Waktu & SeekBar
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tvCurrent = TextView(this).apply {
            text = "00:00"
            setTextColor(pc("#B5AC91"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        timeRow.addView(tvCurrent)

        seekBar = SeekBar(this).apply {
            progressDrawable.setTint(pc("#D4AF37"))
            thumb.setTint(pc("#D4AF37"))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) tvCurrent.text = formatTime(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isSeeking = true
                    handler.removeCallbacks(autoHideTask)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    videoView.seekTo(sb?.progress ?: 0)
                    scheduleAutoHide()
                }
            })
        }
        timeRow.addView(
            seekBar,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        )

        tvDuration = TextView(this).apply {
            text = "00:00"
            setTextColor(pc("#B5AC91"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        timeRow.addView(tvDuration)
        bottomBar.addView(timeRow)

        // Baris Tombol Transport (Mundur 10d, Play/Pause Biru Windows, Maju 10d, Loop)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }

        btnLoop = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_rotate)
            setColorFilter(pc("#B5AC91"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setOnClickListener {
                isLooping = !isLooping
                setColorFilter(if (isLooping) pc("#D4AF37") else pc("#B5AC91"))
                Toast.makeText(
                    this@PlayerActivity,
                    if (isLooping) "Ulangi otomatis aktif" else "Ulangi otomatis nonaktif",
                    Toast.LENGTH_SHORT
                ).show()
                scheduleAutoHide()
            }
        }
        btnRow.addView(btnLoop, LinearLayout.LayoutParams(dp(38), dp(38)))

        val btnRew = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_rew)
            setColorFilter(pc("#F4EFE1"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setOnClickListener {
                videoView.seekTo((videoView.currentPosition - 10_000).coerceAtLeast(0))
                scheduleAutoHide()
            }
        }
        btnRow.addView(btnRew, LinearLayout.LayoutParams(dp(42), dp(38)).apply { marginStart = dp(12) })

        btnPlayPause = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_pause)
            setColorFilter(Color.WHITE)
            background = roundedBox("#0078D4", "#0078D4", 8)
            setOnClickListener {
                if (videoView.isPlaying) {
                    videoView.pause()
                    setImageResource(android.R.drawable.ic_media_play)
                } else {
                    videoView.start()
                    applySpeed()
                    setImageResource(android.R.drawable.ic_media_pause)
                }
                scheduleAutoHide()
            }
        }
        btnRow.addView(btnPlayPause, LinearLayout.LayoutParams(dp(56), dp(42)).apply { marginStart = dp(12); marginEnd = dp(12) })

        val btnFf = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_ff)
            setColorFilter(pc("#F4EFE1"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setOnClickListener {
                val target = (videoView.currentPosition + 10_000).coerceAtMost(videoView.duration.coerceAtLeast(0))
                videoView.seekTo(target)
                scheduleAutoHide()
            }
        }
        btnRow.addView(btnFf, LinearLayout.LayoutParams(dp(42), dp(38)))

        val btnSpeed = TextView(this).apply {
            text = "1x"
            gravity = Gravity.CENTER
            setTextColor(pc("#D4AF37"))
            background = roundedBox("#0A0A0A", "#332D1C", 6)
            setOnClickListener {
                val steps = floatArrayOf(1f, 1.25f, 1.5f, 2f, 0.5f)
                speed = steps[(steps.indexOfFirst { it == speed } + 1) % steps.size]
                text = if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"
                if (videoView.isPlaying) applySpeed()
                scheduleAutoHide()
            }
        }
        btnRow.addView(btnSpeed, LinearLayout.LayoutParams(dp(46), dp(38)).apply { marginStart = dp(12) })

        bottomBar.addView(btnRow)

        val bottomParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            setMargins(dp(12), 0, dp(12), dp(14))
        }
        root.addView(bottomBar, bottomParams)

        setContentView(root)
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val vis = if (visible) View.VISIBLE else View.GONE
        topBar.visibility = vis
        bottomBar.visibility = vis
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideTask)
        if (videoView.isPlaying) {
            handler.postDelayed(autoHideTask, 4000)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return c.getString(idx)
                    }
                }
            }
        }
        return uri.lastPathSegment ?: "MediaGrab Player"
    }

    private fun formatTime(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    // Warna mengikuti tema pilihan (0 = Emas, 1 = Biru malam)
    private val blueTheme by lazy { getSharedPreferences("prefs", MODE_PRIVATE).getInt("accent", 0) == 1 }
    private fun pc(hex: String): Int {
        if (!blueTheme || hex.length < 7) return Color.parseColor(hex)
        val rgb = hex.takeLast(6).uppercase()
        val pre = hex.substring(0, hex.length - 6)
        val m = when (rgb) {
            "0A0A0A" -> "090B10"; "141414" -> "10141C"; "332D1C" -> "232C3F"
            "D4AF37" -> "5AA9FF"; "F4EFE1" -> "E8EEF8"; "B5AC91" -> "8E9BB3"
            else -> rgb
        }
        return Color.parseColor(pre + m)
    }

    private fun roundedBox(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(pc(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), pc(strokeHex))
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun applySpeed() {
        runCatching { player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) } }
    }

    private fun savePosition() {
        if (!::videoView.isInitialized) return
        val pos = videoView.currentPosition
        if (pos > 0) getSharedPreferences("resume", MODE_PRIVATE).edit().putInt(key, pos).apply()
    }

    private fun pauseVideo() {
        if (::videoView.isInitialized && videoView.isPlaying) {
            videoView.pause()
            btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= 26 && ::videoView.isInitialized && videoView.isPlaying &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) runCatching {
            setControlsVisible(false)
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPause() {
        super.onPause()
        savePosition()
        if (Build.VERSION.SDK_INT < 24 || !isInPictureInPictureMode) pauseVideo()
    }

    override fun onStop() {
        savePosition()
        pauseVideo()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(updateProgressTask)
        handler.removeCallbacks(autoHideTask)
        super.onDestroy()
    }
}
