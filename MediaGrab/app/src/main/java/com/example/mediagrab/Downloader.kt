package com.example.mediagrab

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicLong

enum class DlState { QUEUED, RUNNING, PAUSED, DONE, FAILED }

data class DownloadTask(
    val id: Long,
    val url: String,
    val name: String,
    val headers: Map<String, String>,
    val hls: Boolean,
    val file: File,
    val state: DlState = DlState.QUEUED,
    val done: Long = 0,        // byte (HTTP) atau jumlah segmen (HLS)
    val total: Long = -1,
    val speed: Long = 0,
    val error: String? = null,
    val publicUri: String? = null,  // lokasi di galeri/Unduhan setelah selesai
    val audioUrl: String? = null,   // HLS: playlist audio terpisah yang digabung di akhir
    val wifiOnly: Boolean = false,
    val retries: Int = 3,
    val convert: Boolean = true,    // HLS .ts -> .mp4 setelah selesai
    val started: Long = 0L,         // waktu dibuat (ms)
    val ended: Long = 0L,           // waktu selesai (ms)
    val size: Long = 0L,             // ukuran file akhir (byte)
    val mediaKind: HlsMediaKind = HlsMediaKind.VIDEO
) {
    val videoUrl: String? get() = url.takeIf { mediaKind == HlsMediaKind.VIDEO }
}

/** Opsi dari dialog "Unduh berkas". */
data class DlOptions(
    val wifiOnly: Boolean = false,
    val retry: Boolean = true,
    val convert: Boolean = true,
    val startNow: Boolean = true
)

fun mimeOf(name: String): String = when (name.substringAfterLast('.').lowercase()) {
    "mp4" -> "video/mp4"
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    "ts" -> "video/mp2t"
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "aac" -> "audio/aac"
    "ogg" -> "audio/ogg"
    "vtt" -> "text/vtt"
    "srt" -> "application/x-subrip"
    else -> "application/octet-stream"
}

object Downloader {
    lateinit var dir: File
    val tasks = MutableStateFlow<List<DownloadTask>>(emptyList())

    /** Unduhan yang menunggu link baru dari peramban (mode "Perbarui link"); null = tidak ada. */
    val refreshTarget = MutableStateFlow<Long?>(null)

    private lateinit var app: Context
    private lateinit var prefs: Prefs
    private lateinit var store: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val ids = AtomicLong(1)
    private val gate = Semaphore(3)                 // maks. 3 unduhan bersamaan
    private val client = OkHttpClient()

    fun init(ctx: Context, p: Prefs) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        prefs = p
        dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!.also { it.mkdirs() }
        store = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        load()
    }

    // ---------- API publik ----------

    fun enqueue(item: MediaItem, opts: DlOptions = DlOptions()) {
        val hls = item.type == "m3u8"
        val sourceUrl = if (hls) item.downloadVideoUrl else item.url
        var name = item.name ?: nameFromUrl(sourceUrl, item.type)
        if (hls) {
            val extension = when (item.mediaKind) {
                HlsMediaKind.AUDIO -> "m4a"
                HlsMediaKind.SUBTITLE -> "vtt"
                HlsMediaKind.VIDEO -> if (item.audioUrl != null) "mp4" else "ts"
            }
            name = name.substringBeforeLast('.') + ".$extension"
        }
        val t = DownloadTask(
            ids.getAndIncrement(), sourceUrl, name, item.headers, hls, uniqueFile(name),
            audioUrl = item.audioUrl, wifiOnly = opts.wifiOnly,
            retries = if (opts.retry) 3 else 1, convert = opts.convert,
            started = System.currentTimeMillis(), mediaKind = item.mediaKind
        )
        tasks.update { it + t }
        persist()
        when {
            item.type == "mpd" ->
                change(t.id) { it.copy(state = DlState.FAILED, error = "DASH (.mpd) belum didukung") }
            opts.startNow -> start(t.id)
            else -> change(t.id) { it.copy(state = DlState.PAUSED) }
        }
    }

    fun pause(id: Long) {
        jobs[id]?.cancel()
        change(id) { it.copy(state = DlState.PAUSED, speed = 0) }
    }

    fun resume(id: Long) = start(id)

    /**
     * Ganti tautan unduhan yang gagal/dijeda (mis. link kedaluwarsa) lalu lanjutkan dari bagian yang
     * sudah terunduh, tanpa mengulang dari awal. Mengembalikan pesan galat, atau null bila berhasil.
     */
    fun refreshLink(id: Long, item: MediaItem): String? {
        val t = find(id) ?: return "Unduhan tidak ditemukan"
        if (t.state == DlState.RUNNING || t.state == DlState.QUEUED) return "Jeda unduhan dulu sebelum memperbarui link"
        if (t.state == DlState.DONE) return "Unduhan ini sudah selesai"
        if ((item.type == "m3u8") != t.hls) return "Jenis berkas link baru berbeda (HLS dan biasa tidak bisa ditukar)"
        change(id) {
            it.copy(
                url = item.downloadVideoUrl,
                headers = if (item.headers.isNotEmpty()) item.headers else it.headers,
                audioUrl = if (it.hls) item.audioUrl else it.audioUrl,
                mediaKind = if (it.hls) item.mediaKind else it.mediaKind,
                error = null
            )
        }
        persist()
        refreshTarget.value = null
        start(id)
        return null
    }

    fun remove(id: Long) {
        jobs.remove(id)?.cancel()
        val t = tasks.value.firstOrNull { it.id == id }
        if (t != null && t.publicUri == null) t.file.delete()   // salinan publik tidak ikut dihapus
        if (t != null) {
            File(dir, t.file.name + ".v.tmp").delete()
            File(dir, t.file.name + ".a.tmp").delete()
            File(dir, t.file.name + ".sub.tmp").delete()
            File(dir, t.file.name + ".parts").delete()
            File(dir, t.file.name + ".seg").delete()
            File(dir, t.file.name + ".v.tmp.seg").delete()
            File(dir, t.file.name + ".a.tmp.seg").delete()
            File(dir, t.file.name + ".sub.tmp.seg").delete()
        }
        tasks.update { l -> l.filter { it.id != id } }
        persist()
    }

    /** Ekstrak jalur audio dari video yang sudah selesai menjadi file .m4a. */
    fun extractAudio(id: Long) {
        val src = tasks.value.firstOrNull { it.id == id } ?: return
        val file = uniqueFile(src.name.substringBeforeLast('.') + ".m4a")
        val t = DownloadTask(ids.getAndIncrement(), "", file.name, emptyMap(), false, file,
            state = DlState.RUNNING, started = System.currentTimeMillis())
        tasks.update { it + t }
        ensureService()
        jobs[t.id] = scope.launch {
            try {
                doExtract(src, file)
                finish(t.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                file.delete()
                change(t.id) { it.copy(state = DlState.FAILED, error = "Audio tidak dapat diekstrak") }
            }
        }
    }

    // ---------- inti ----------

    private fun find(id: Long) = tasks.value.firstOrNull { it.id == id }

    private fun change(id: Long, f: (DownloadTask) -> DownloadTask) {
        var important = false
        tasks.update { l ->
            l.map {
                if (it.id != id) it else f(it).also { n ->
                    if (n.state != it.state || n.publicUri != it.publicUri) important = true
                }
            }
        }
        if (important) persist()
    }

    private fun isMetered(): Boolean =
        app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false

    private fun ensureService() {
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        } catch (_: Exception) { /* sistem menolak start dari latar belakang */ }
    }

    private fun start(id: Long) {
        if ((prefs.wifiOnly || find(id)?.wifiOnly == true) && isMetered()) {
            change(id) { it.copy(state = DlState.PAUSED, error = "Menunggu Wi-Fi. Sambungkan lalu tekan Lanjut") }
            return
        }
        change(id) { it.copy(state = DlState.QUEUED, error = null) }
        ensureService()
        val old = jobs[id]
        old?.cancel()
        jobs[id] = scope.launch {
            old?.join()
            try {
                gate.withPermit {
                    change(id) { it.copy(state = DlState.RUNNING) }
                    val t = find(id) ?: return@withPermit
                    if (t.hls) runHls(t) else runHttp(t)
                    finish(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                change(id) { it.copy(state = DlState.FAILED, speed = 0, error = e.message ?: "Gagal") }
            }
        }
    }

    private fun finish(id: Long) {
        val t = find(id) ?: return
        val size = t.file.length()
        val tree = prefs.folderUri?.let { Uri.parse(it) }
        val pub = try {
            when {
                tree != null -> exportToTree(t.file, mimeOf(t.file.name), tree)
                prefs.saveToGallery -> exportToMedia(t.file, mimeOf(t.file.name))
                else -> null
            }?.also { t.file.delete() }?.toString()
        } catch (e: Exception) { null }
        val now = System.currentTimeMillis()
        change(id) { it.copy(state = DlState.DONE, speed = 0, publicUri = pub, size = size, ended = now,
            done = if (it.total > 0) it.total else it.done) }
    }

    /** Salin ke folder pilihan pengguna (Storage Access Framework). */
    private fun exportToTree(file: File, mime: String, tree: Uri): Uri? {
        val resolver = app.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(resolver, parent, mime, file.name) ?: return null
        try {
            resolver.openOutputStream(doc)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            try { DocumentsContract.deleteDocument(resolver, doc) } catch (_: Exception) { }
            throw e
        }
        return doc
    }

    /** Salin ke MediaStore (Android 10+): video -> Movies, audio -> Music, lainnya -> Download. */
    private fun exportToMedia(file: File, mime: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val vol = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val (collection, root) = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(vol) to Environment.DIRECTORY_MOVIES
            mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(vol) to Environment.DIRECTORY_MUSIC
            else -> MediaStore.Downloads.getContentUri(vol) to Environment.DIRECTORY_DOWNLOADS
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/MediaGrab")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    private fun req(url: String, headers: Map<String, String>) =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()

    /** Unduhan HTTP: multi-koneksi (rentang byte) bila server mendukung, jika tidak satu aliran. */
    private suspend fun runHttp(t: DownloadTask) {
        val conns = prefs.connections.coerceIn(1, 8)
        val side = File(dir, t.file.name + ".parts")
        val singlePartial = t.file.exists() && t.file.length() > 0 && !side.exists()
        if (t.total > 0 && t.done > 0 && t.file.exists()) {
            val nt = probeRange(t)
            if (nt > 0 && nt != t.total) {
                throw IOException("Ukuran berkas di link ini berbeda ($nt dari ${t.total} byte). Hapus lalu unduh ulang")
            }
        }
        if (conns > 1 && !singlePartial) {
            val total = probeRange(t)
            if (total > 4L * 1024 * 1024) {
                runHttpParallel(t, total, conns)
                return
            }
        }
        runHttpSingle(t)
    }

    /** Ukuran total bila server mendukung Range (206), -1 bila tidak. */
    private fun probeRange(t: DownloadTask): Long = try {
        val r0 = req(t.url, t.headers).newBuilder().header("Range", "bytes=0-0").build()
        client.newCall(r0).execute().use { r ->
            if (r.code != 206) -1L
            else r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
        }
    } catch (e: IOException) {
        -1L
    }

    /** Bagi file jadi [conns] rentang, unduh bersamaan ke satu file; posisi tiap bagian disimpan agar bisa dilanjutkan. */
    private suspend fun runHttpParallel(t: DownloadTask, total: Long, conns: Int) {
        val n = conns.coerceIn(2, 8)
        val tries = t.retries.coerceAtLeast(1)
        val side = File(dir, t.file.name + ".parts")
        val chunk = (total + n - 1) / n
        val starts = LongArray(n) { it * chunk }
        val ends = LongArray(n) { minOf(total - 1, (it + 1) * chunk - 1) }
        val pos = AtomicLongArray(n)

        var resumed = false
        if (side.exists() && t.file.exists() && t.file.length() == total) {
            try {
                val ls = side.readLines()
                if (ls.size == n + 1 && ls[0].toLong() == total) {
                    for (i in 0 until n) pos.set(i, ls[i + 1].toLong())
                    resumed = true
                }
            } catch (_: Exception) { }
        }
        if (!resumed) {
            for (i in 0 until n) pos.set(i, starts[i])
            RandomAccessFile(t.file, "rw").use { it.setLength(total) }
        }

        fun doneBytes(): Long {
            var s = 0L
            for (i in 0 until n) s += pos.get(i) - starts[i]
            return s
        }
        fun save() {
            try {
                side.writeText(buildString {
                    append(total).append('\n')
                    for (i in 0 until n) append(pos.get(i)).append('\n')
                })
            } catch (_: Exception) { }
        }

        suspend fun worker(i: Int) {
            var attempt = 0
            while (pos.get(i) <= ends[i]) {
                currentCoroutineContext().ensureActive()
                try {
                    val r0 = req(t.url, t.headers).newBuilder()
                        .header("Range", "bytes=${pos.get(i)}-${ends[i]}").build()
                    client.newCall(r0).execute().use { resp ->
                        if (resp.code != 206) throw IOException("Server tidak mendukung Range (HTTP ${resp.code})")
                        val body = resp.body ?: throw IOException("Respons kosong")
                        RandomAccessFile(t.file, "rw").use { raf ->
                            raf.seek(pos.get(i))
                            val buf = ByteArray(64 * 1024)
                            body.byteStream().use { inp ->
                                while (pos.get(i) <= ends[i]) {
                                    currentCoroutineContext().ensureActive()
                                    val want = minOf(buf.size.toLong(), ends[i] - pos.get(i) + 1).toInt()
                                    val k = inp.read(buf, 0, want)
                                    if (k < 0) break
                                    raf.write(buf, 0, k)
                                    pos.addAndGet(i, k.toLong())
                                    attempt = 0
                                }
                            }
                        }
                        if (pos.get(i) <= ends[i]) throw IOException("Koneksi terputus")
                    }
                } catch (e: IOException) {
                    if (++attempt >= tries) throw e
                    delay(1000)
                }
            }
        }

        try {
            coroutineScope {
                val progress = launch {
                    var lastT = System.nanoTime()
                    var lastB = doneBytes()
                    while (true) {
                        delay(500)
                        val now = System.nanoTime()
                        val d = doneBytes()
                        val sp = ((d - lastB) * 1_000_000_000L) / maxOf(1L, now - lastT)
                        change(t.id) { it.copy(done = d, total = total, speed = sp) }
                        save()
                        lastT = now; lastB = d
                    }
                }
                val ws = (0 until n).map { i -> async { worker(i) } }
                try {
                    ws.forEach { it.await() }
                } finally {
                    progress.cancel()
                }
            }
        } finally {
            save()
        }
        side.delete()
        change(t.id) { it.copy(done = total, total = total, speed = 0) }
    }

    /** Unduhan HTTP satu aliran, bisa dilanjutkan (Range). */
    private suspend fun runHttpSingle(t: DownloadTask) {
        val existing = if (t.file.exists()) t.file.length() else 0L
        val r0 = req(t.url, t.headers)
        val r = if (existing > 0) r0.newBuilder().header("Range", "bytes=$existing-").build() else r0
        client.newCall(r).execute().use { resp ->
            if (resp.code == 416) return                 // sudah lengkap
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Respons kosong")
            val resumed = resp.code == 206
            val base = if (resumed) existing else 0L
            val len = body.contentLength()
            val total = if (len > 0) len + base else -1L
            var done = base
            var lastT = System.nanoTime()
            var lastB = done
            FileOutputStream(t.file, resumed).use { out ->
                body.byteStream().use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        if (now - lastT > 500_000_000L) {
                            val sp = ((done - lastB) * 1_000_000_000L) / (now - lastT)
                            val d = done
                            change(t.id) { it.copy(done = d, total = total, speed = sp) }
                            lastT = now; lastB = done
                        }
                    }
                }
            }
            change(t.id) { it.copy(done = done, total = if (total > 0) total else done) }
        }
    }

    private fun hget(u: String, h: Map<String, String>): String =
        client.newCall(req(u, h)).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.string()
        }

    /** URL playlist media (memilih kualitas tertinggi bila master) beserta isinya. */
    private fun resolvePlaylist(url: String, h: Map<String, String>): Pair<String, String> {
        var playUrl = url
        var text = hget(playUrl, h)
        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            var best: String? = null
            var bestBw = -1L
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLong() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                if (bw > bestBw) { bestBw = bw; best = next }
            }
            playUrl = URI(playUrl).resolve((best ?: throw IOException("Playlist tidak valid")).trim()).toString()
            text = hget(playUrl, h)
        }
        return playUrl to text
    }

    /** Daftar URL segmen (init segment fMP4 di depan) dan apakah fMP4. */
    private fun segmentsOf(playUrl: String, text: String): Pair<List<String>, Boolean> {
        if (text.lines().any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") })
            throw IOException("Stream terenkripsi, tidak didukung")
        val items = mutableListOf<String>()
        val mapUri = Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        if (mapUri != null) items.add(URI(playUrl).resolve(mapUri).toString())
        text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
            .forEach { items.add(URI(playUrl).resolve(it.trim()).toString()) }
        if (items.size <= (if (mapUri != null) 1 else 0)) throw IOException("Tidak ada segmen")
        return items to (mapUri != null)
    }

    /**
     * HLS (.m3u8) tanpa enkripsi. Bila ada audio terpisah, video dan audio diunduh lalu digabung ke MP4;
     * bila tidak, segmen digabung jadi .ts (atau fMP4) dan opsional dikonversi ke MP4.
     */
    private suspend fun runHls(t0: DownloadTask) {
        var t = t0
        val h = t0.headers
        val tries = t0.retries.coerceAtLeast(1)
        val conns = prefs.connections.coerceIn(1, 8)

        suspend fun getSeg(s: String): ByteArray {
            var attempt = 0
            while (true) {
                try {
                    return client.newCall(req(s, h)).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        r.body!!.bytes()
                    }
                } catch (e: IOException) {
                    if (++attempt >= tries) throw e
                    delay(1000)
                }
            }
        }

        val (vPlay, vText) = resolvePlaylist(t.url, h)
        val (vItems, vFmp4) = segmentsOf(vPlay, vText)
        val audioUrl = t0.audioUrl
        val aItems: List<String> = if (audioUrl != null) {
            val (ap, at) = resolvePlaylist(audioUrl, h)
            segmentsOf(ap, at).first
        } else emptyList()

        val total = (vItems.size + aItems.size).toLong()
        val count = AtomicLong(0L)
        suspend fun grab(list: List<String>, f: File) {
            // Posisi terakhir disimpan di file samping (<nama>.seg: jumlah segmen + panjang file) agar bisa dilanjutkan.
            val side = File(dir, f.name + ".seg")
            var skip = 0
            if (f.exists() && side.exists()) {
                try {
                    val ls = side.readLines()
                    val c = ls[0].trim().toInt()
                    val len = ls[1].trim().toLong()
                    if (c in 1..list.size && f.length() >= len) {
                        if (f.length() > len) RandomAccessFile(f, "rw").use { it.setLength(len) }
                        skip = c
                    }
                } catch (_: Exception) { skip = 0 }
            }
            count.addAndGet(skip.toLong())
            if (skip > 0) change(t0.id) { it.copy(done = count.get(), total = total) }
            coroutineScope {
                val window = ArrayDeque<Deferred<ByteArray>>()
                var next = skip
                FileOutputStream(f, skip > 0).use { out ->
                    var written = skip
                    var lastSave = 0L
                    fun save() {
                        try { side.writeText("$written\n${f.length()}\n") } catch (_: Exception) { }
                    }
                    try {
                        while (written < list.size) {
                            while (window.size < conns && next < list.size) {
                                val s = list[next++]
                                window.addLast(async { getSeg(s) })
                            }
                            currentCoroutineContext().ensureActive()
                            out.write(window.removeFirst().await())
                            written++
                            val c = count.incrementAndGet()
                            change(t0.id) { it.copy(done = maxOf(it.done, c), total = total) }
                            val now = System.nanoTime()
                            if (now - lastSave > 1_000_000_000L) { save(); lastSave = now }
                        }
                    } finally {
                        save()
                    }
                }
            }
        }

        if (t0.mediaKind == HlsMediaKind.SUBTITLE) {
            val subtitleTmp = File(dir, t.file.name + ".sub.tmp")
            grab(vItems, subtitleTmp)
            val text = subtitleTmp.readText()
                .replace(Regex("(?m)^WEBVTT[^\\n]*\\n"), "")
                .replace(Regex("(?m)^X-TIMESTAMP-MAP=.*\\n"), "")
                .trim()
            t.file.writeText("WEBVTT\n\n$text\n")
            subtitleTmp.delete()
            File(dir, subtitleTmp.name + ".seg").delete()
            return
        }

        if (t0.mediaKind == HlsMediaKind.AUDIO) {
            val audioTmp = File(dir, t.file.name + ".a.tmp")
            grab(vItems, audioTmp)
            try {
                mux(null, audioTmp, t.file)
            } catch (e: Exception) {
                t.file.delete()
                throw IOException("Gagal menggabung trek audio")
            }
            audioTmp.delete()
            File(dir, audioTmp.name + ".seg").delete()
            return
        }

        if (aItems.isNotEmpty()) {
            val vTmp = File(dir, t.file.name + ".v.tmp")
            val aTmp = File(dir, t.file.name + ".a.tmp")
            coroutineScope {
                val videoDownload = async { grab(vItems, vTmp) }
                val audioDownload = async { grab(aItems, aTmp) }
                videoDownload.await()
                audioDownload.await()
            }
            try {
                mux(vTmp, aTmp, t.file)
            } catch (e: Exception) {
                t.file.delete()      // bagian sementara dipertahankan: "Lanjut" cukup menggabung ulang
                throw IOException("Gagal menggabung video dan audio")
            }
            vTmp.delete(); aTmp.delete()
            File(dir, vTmp.name + ".seg").delete()
            File(dir, aTmp.name + ".seg").delete()
            return
        }

        if (vFmp4 && t.name.endsWith(".ts")) {               // fMP4: simpan sebagai .mp4
            val nf = uniqueFile(t.name.removeSuffix(".ts") + ".mp4")
            change(t.id) { it.copy(name = nf.name, file = nf) }
            t = t.copy(name = nf.name, file = nf)
        }
        grab(vItems, t.file)
        File(dir, t.file.name + ".seg").delete()

        if (t.convert && t.name.endsWith(".ts")) {           // .ts -> .mp4 (bila gagal, .ts tetap dipakai)
            val nf = uniqueFile(t.name.removeSuffix(".ts") + ".mp4")
            try {
                mux(t.file, null, nf)
                t.file.delete()
                change(t.id) { it.copy(name = nf.name, file = nf) }
            } catch (e: Exception) {
                nf.delete()
            }
        }
    }

    /** Gabung trek video dari [video] dan audio dari [audio] (atau semua trek [video] bila audio null) ke MP4. */
    private fun mux(video: File?, audio: File?, out: File) {
        val exs = ArrayList<MediaExtractor>()
        val maps = ArrayList<IntArray>()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            val inputs = when {
                video != null && audio != null -> listOf(Triple(video, true, false), Triple(audio, false, true))
                video != null -> listOf(Triple(video, true, true))
                audio != null -> listOf(Triple(audio, false, true))
                else -> throw IOException("Tidak ada trek untuk digabung")
            }
            var tracks = 0
            for ((file, wantV, wantA) in inputs) {
                val ex = MediaExtractor()
                exs.add(ex)
                ex.setDataSource(file.path)
                val map = IntArray(ex.trackCount) { -1 }
                var gotV = false
                var gotA = false
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    val isV = mime.startsWith("video/")
                    val isA = mime.startsWith("audio/")
                    val ok = (wantV && !gotV && isV) || (wantA && !gotA && isA)
                    if (!ok) continue
                    if (isV) gotV = true else gotA = true
                    map[i] = muxer.addTrack(fmt)
                    ex.selectTrack(i)
                    tracks++
                }
                maps.add(map)
            }
            if (tracks == 0) throw IOException("Tidak ada trek yang dapat digabung")
            if (video != null && audio != null && tracks < 2) throw IOException("Trek video/audio tidak lengkap")
            muxer.start()
            started = true

            val bases = exs.map { it.sampleTime.takeIf { time -> time >= 0 } ?: 0L }

            val buf = ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                var best = -1
                var bestT = Long.MAX_VALUE
                for (i in exs.indices) {
                    val st = exs[i].sampleTime
                    val normalized = if (st >= 0) (st - bases[i]).coerceAtLeast(0L) else Long.MAX_VALUE
                    if (normalized < bestT) { bestT = normalized; best = i }
                }
                if (best < 0) break
                val ex = exs[best]
                val dst = maps[best].getOrElse(ex.sampleTrackIndex) { -1 }
                if (dst >= 0) {
                    buf.clear()
                    val n = ex.readSampleData(buf, 0)
                    if (n >= 0) {
                        info.set(0, n, bestT, ex.sampleFlags)
                        muxer.writeSampleData(dst, buf, info)
                    }
                }
                ex.advance()
            }
            muxer.stop()
            started = false
        } finally {
            try { if (started) muxer.stop() } catch (_: Exception) { }
            muxer.release()
            exs.forEach { it.release() }
        }
    }

    private fun doExtract(src: DownloadTask, out: File) {
        val ex = MediaExtractor()
        try {
            if (src.publicUri != null) ex.setDataSource(app, Uri.parse(src.publicUri), null)
            else ex.setDataSource(src.file.path)
            var track = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i; break
                }
            }
            if (track < 0) throw IOException("Tidak ada jalur audio")
            ex.selectTrack(track)
            val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val dst = muxer.addTrack(ex.getTrackFormat(track))
                muxer.start()
                val buf = ByteBuffer.allocate(1 shl 20)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) break
                    info.set(0, n, ex.sampleTime, ex.sampleFlags)
                    muxer.writeSampleData(dst, buf, info)
                    ex.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        } finally {
            ex.release()
        }
    }

    // ---------- penyimpanan daftar unduhan ----------

    private fun persist() {
        val arr = JSONArray()
        tasks.value.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id); put("url", t.url); put("name", t.name)
                put("h", JSONObject(t.headers)); put("hls", t.hls); put("file", t.file.path)
                put("state", t.state.name); put("done", t.done); put("total", t.total)
                put("error", t.error ?: ""); put("pub", t.publicUri ?: "")
                put("audio", t.audioUrl ?: ""); put("wifi", t.wifiOnly)
                put("mediaKind", t.mediaKind.name)
                put("retries", t.retries); put("convert", t.convert)
                put("started", t.started); put("ended", t.ended); put("size", t.size)
            })
        }
        store.edit().putString("tasks", arr.toString()).apply()
    }

    private fun load() {
        try {
            val arr = JSONArray(store.getString("tasks", "[]"))
            val list = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val h = o.getJSONObject("h")
                val st = DlState.valueOf(o.getString("state"))
                DownloadTask(
                    o.getLong("id"), o.getString("url"), o.getString("name"),
                    h.keys().asSequence().associateWith { h.getString(it) },
                    o.getBoolean("hls"), File(o.getString("file")),
                    state = if (st == DlState.RUNNING || st == DlState.QUEUED) DlState.PAUSED else st,
                    done = o.getLong("done"), total = o.getLong("total"),
                    error = o.optString("error").ifEmpty { null },
                    publicUri = o.optString("pub").ifEmpty { null },
                    audioUrl = o.optString("audio").ifEmpty { null },
                    mediaKind = runCatching { HlsMediaKind.valueOf(o.optString("mediaKind", "VIDEO")) }
                        .getOrDefault(HlsMediaKind.VIDEO),
                    wifiOnly = o.optBoolean("wifi", false),
                    retries = o.optInt("retries", 3),
                    convert = o.optBoolean("convert", true),
                    started = o.optLong("started", 0L),
                    ended = o.optLong("ended", 0L),
                    size = o.optLong("size", 0L)
                )
            }
            tasks.value = list
            ids.set((list.maxOfOrNull { it.id } ?: 0L) + 1)
        } catch (_: Exception) { /* abaikan data rusak */ }
    }

    private fun nameFromUrl(url: String, ext: String): String {
        val seg = Uri.parse(url).lastPathSegment ?: "media"
        val clean = seg.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return if (clean.contains('.')) clean else "$clean.$ext"
    }

    private fun uniqueFile(name: String): File {
        var f = File(dir, name)
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists() || tasks.value.any { it.file == f }) {
            f = File(dir, if (ext.isEmpty()) "$base($i)" else "$base($i).$ext"); i++
        }
        return f
    }
}
