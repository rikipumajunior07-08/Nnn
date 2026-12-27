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
import android.net.NetworkCapabilities
import android.net.Uri
import android.media.RingtoneManager
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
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
import java.net.URLDecoder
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
    val downloadedBytes: Long = 0L,  // byte diterima (termasuk HLS/DASH yang menghitung done sebagai bagian)
    val mediaKind: HlsMediaKind = HlsMediaKind.VIDEO,
    val parts: Int = 0,
    val dash: Boolean = false,
    val dashVideoId: String? = null,
    val dashAudioId: String? = null,
    val totalParts: Int = 0,
    val threads: Int = 0,
    val threadsAuto: Boolean = false,
    val resolution: String? = null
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
    private val transferCounters = ConcurrentHashMap<Long, AtomicLong>()
    val totalTransferredBytes = AtomicLong(0L)

    private fun recordTransferredBytes(id: Long, bytes: Int) {
        if (bytes <= 0) return
        transferCounters.computeIfAbsent(id) { AtomicLong() }.addAndGet(bytes.toLong())
        totalTransferredBytes.addAndGet(bytes.toLong())
    }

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
        val dash = item.type == "mpd"
        val sourceUrl = if (hls) item.downloadVideoUrl else item.url
        var name = item.name ?: nameFromUrl(sourceUrl, item.type)
        if (hls) {
            val extension = when (item.mediaKind) {
                HlsMediaKind.AUDIO -> "m4a"
                HlsMediaKind.SUBTITLE -> "vtt"
                HlsMediaKind.VIDEO -> if (item.audioUrl != null) "mp4" else "ts"
            }
            name = name.substringBeforeLast('.') + ".$extension"
        } else if (dash) {
            name = name.substringBeforeLast('.') + ".mp4"
        }
        val t = DownloadTask(
            ids.getAndIncrement(), sourceUrl, name, item.headers, hls, uniqueFile(name),
            audioUrl = item.audioUrl, wifiOnly = opts.wifiOnly,
            retries = if (opts.retry) 3 else 1, convert = opts.convert,
            started = System.currentTimeMillis(), mediaKind = item.mediaKind, dash = dash,
            dashVideoId = item.dashVideoId, dashAudioId = item.dashAudioId,
            totalParts = item.totalParts,
            threads = when {
                hls -> 6
                dash && !item.dashAudioId.isNullOrEmpty() -> 2
                dash -> 1
                else -> 0
            },
            threadsAuto = !hls && !dash && prefs.connections == 0,
            resolution = item.resolution
        )
        tasks.update { it + t }
        persist()
        when {
            opts.startNow -> start(t.id)
            else -> change(t.id) { it.copy(state = DlState.PAUSED) }
        }
    }

    fun pause(id: Long) {
        jobs[id]?.cancel()
        change(id) { it.copy(state = DlState.PAUSED, speed = 0) }
    }

    fun resume(id: Long) = start(id)

    fun setRefreshTarget(id: Long?) {
        refreshTarget.value = id
        store.edit().putLong("refreshTarget", id ?: 0L).apply()
    }

    /**
     * Ganti tautan unduhan yang gagal/dijeda (mis. link kedaluwarsa) lalu lanjutkan dari bagian yang
     * sudah terunduh, tanpa mengulang dari awal. Mengembalikan pesan galat, atau null bila berhasil.
     */
    fun refreshLink(id: Long, item: MediaItem): String? {
        val t = find(id) ?: return "Unduhan tidak ditemukan"
        if (t.state == DlState.RUNNING || t.state == DlState.QUEUED) return "Jeda unduhan dulu sebelum memperbarui link"
        if (t.state == DlState.DONE) return "Unduhan ini sudah selesai"
        if ((item.type == "m3u8") != t.hls || (item.type == "mpd") != t.dash) {
            return "Jenis berkas link baru berbeda"
        }
        change(id) {
            it.copy(
                url = item.downloadVideoUrl,
                headers = if (item.headers.isNotEmpty()) item.headers else it.headers,
                audioUrl = if (it.hls) item.audioUrl else it.audioUrl,
                mediaKind = if (it.hls) item.mediaKind else it.mediaKind,
                dashVideoId = if (it.dash) item.dashVideoId else it.dashVideoId,
                dashAudioId = if (it.dash) item.dashAudioId else it.dashAudioId,
                totalParts = item.totalParts.takeIf { parts -> parts > 0 } ?: it.totalParts,
                resolution = item.resolution ?: it.resolution,
                error = null
            )
        }
        persist()
        setRefreshTarget(null)
        start(id)
        return null
    }

    fun remove(id: Long, deleteFile: Boolean = true): String? {
        jobs.remove(id)?.cancel()
        val t = tasks.value.firstOrNull { it.id == id }
        if (t != null && deleteFile) {
            try {
                if (t.publicUri == null) {
                    if (t.file.exists() && !t.file.delete()) return "Berkas tidak dapat dihapus"
                } else if (app.contentResolver.delete(Uri.parse(t.publicUri), null, null) <= 0) {
                    return "Berkas publik tidak dapat dihapus"
                }
            } catch (e: Exception) {
                return e.message ?: "Berkas tidak dapat dihapus"
            }
        }
        if (t != null) {
            File(dir, t.file.name + ".v.tmp").delete()
            File(dir, t.file.name + ".a.tmp").delete()
            File(dir, t.file.name + ".sub.tmp").delete()
            File(dir, t.file.name + ".parts").delete()
            File(dir, t.file.name + ".parts.tmp").delete()
            File(dir, t.file.name + ".seg").delete()
            File(dir, t.file.name + ".v.tmp.seg").delete()
            File(dir, t.file.name + ".a.tmp.seg").delete()
            File(dir, t.file.name + ".sub.tmp.seg").delete()
            File(dir, ".hls-${t.id}-video").deleteRecursively()
            File(dir, ".hls-${t.id}-audio").deleteRecursively()
        }
        tasks.update { l -> l.filter { it.id != id } }
        persist()
        return null
    }

    fun rename(id: Long, name: String): String? {
        val task = find(id) ?: return "Unduhan tidak ditemukan"
        if (task.state == DlState.RUNNING || task.state == DlState.QUEUED) {
            return "Jeda unduhan sebelum mengganti nama"
        }
        if (task.done > 0 && task.state != DlState.DONE) {
            return "Selesaikan unduhan sebelum mengganti nama agar progres bagian tetap aman"
        }
        val cleanName = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (cleanName.isBlank() || cleanName == "." || cleanName == "..") return "Nama berkas tidak valid"
        val destination = File(dir, cleanName)
        if (tasks.value.any { it.id != id && it.file == destination } ||
            (destination.exists() && destination != task.file)) return "Nama berkas sudah digunakan"
        var publicUri = task.publicUri
        if (task.publicUri == null && task.file.exists() && task.file != destination &&
            !task.file.renameTo(destination)) return "Berkas tidak dapat diganti nama"
        if (task.publicUri != null && task.name != cleanName) {
            publicUri = try {
                val uri = Uri.parse(task.publicUri)
                val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName) }
                if (app.contentResolver.update(uri, values, null, null) > 0) task.publicUri
                else DocumentsContract.renameDocument(app.contentResolver, uri, cleanName)?.toString()
                    ?: return "Berkas publik tidak dapat diganti nama"
            } catch (e: Exception) {
                return e.message ?: "Berkas publik tidak dapat diganti nama"
            }
        }
        tasks.update { list ->
            list.map { if (it.id == id) it.copy(name = cleanName, file = destination, publicUri = publicUri) else it }
        }
        persist()
        return null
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
                    if (n.state != it.state || n.publicUri != it.publicUri ||
                        n.total != it.total || n.parts != it.parts || n.totalParts != it.totalParts ||
                        n.threads != it.threads || n.threadsAuto != it.threadsAuto ||
                        n.resolution != it.resolution) important = true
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
                    val counter = transferCounters.computeIfAbsent(id) { AtomicLong() }
                    coroutineScope {
                        val speedMonitor = launch {
                            var lastTime = System.nanoTime()
                            while (true) {
                                delay(500)
                                val now = System.nanoTime()
                                val bytes = counter.getAndSet(0L)
                                val speed = bytes * 1_000_000_000L / maxOf(1L, now - lastTime)
                                change(id) { it.copy(speed = speed) }
                                lastTime = now
                            }
                        }
                        try {
                            when {
                                t.hls -> runHls(t)
                                t.dash -> runDash(t)
                                else -> runHttp(t)
                            }
                            finish(id)
                        } finally {
                            speedMonitor.cancel()
                            transferCounters.remove(id)
                            change(id) { it.copy(speed = 0) }
                        }
                    }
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
        try {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { soundUri ->
                RingtoneManager.getRingtone(app, soundUri)?.play()
            }
        } catch (e: RuntimeException) {
            Log.w("MediaGrab", "Could not play download-complete notification sound", e)
        }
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

    private data class DriveResolution(val url: String, val name: String?)

    private fun driveId(url: String): String? {
        val uri = Uri.parse(url)
        val host = uri.host?.lowercase() ?: return null
        if (host != "drive.google.com" && host != "drive.usercontent.google.com") return null
        return Regex("""/file/d/([^/]+)""").find(uri.path.orEmpty())?.groupValues?.get(1)
            ?: uri.getQueryParameter("id")
    }

    private fun driveDownloadUrl(id: String, resourceKey: String?, confirm: String = "t"): String =
        Uri.parse("https://drive.usercontent.google.com/download").buildUpon()
            .appendQueryParameter("id", id)
            .appendQueryParameter("export", "download")
            .appendQueryParameter("confirm", confirm)
            .apply { resourceKey?.let { appendQueryParameter("resourcekey", it) } }
            .build().toString()

    private fun dispositionName(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val extended = Regex("""filename\*\s*=\s*(?:UTF-8''|[^']*'[^']*')?([^;]+)""", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.get(1)?.trim()?.trim('"')
        val plain = Regex("""filename\s*=\s*"?([^";]+)""", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.get(1)?.trim()
        val raw = extended ?: plain ?: return null
        return try { URLDecoder.decode(raw, Charsets.UTF_8.name()) } catch (_: IllegalArgumentException) { raw }
    }

    private fun htmlDriveName(html: String): String? {
        val title = Regex("""(?is)<title[^>]*>(.*?)</title>""").find(html)
            ?.groupValues?.get(1)?.replace(Regex("""<[^>]+>"""), "")?.trim()
            ?.replace("&amp;", "&")?.replace("&quot;", "\"")?.replace("&#39;", "'")
            ?.removeSuffix(" - Google Drive")?.trim()
        return title?.takeIf { it.isNotBlank() && it != "Google Drive" }
            ?: Regex("(?is)[\"']name[\"']\\s*:\\s*[\"']([^\"']+)[\"']")
                .find(html)?.groupValues?.get(1)
    }

    private fun readPrefix(input: java.io.InputStream, maxBytes: Int = 512 * 1024): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() < maxBytes) {
            val count = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /** Resolve Drive's warning page before handing the URL to the range/multipart downloader. */
    private suspend fun resolveDrive(url: String, headers: Map<String, String>): DriveResolution? {
        val id = driveId(url) ?: return null
        val original = Uri.parse(url)
        var target = driveDownloadUrl(id, original.getQueryParameter("resourcekey"))
        var pageName: String? = null
        repeat(3) {
            client.newCall(req(target, headers)).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Google Drive HTTP ${response.code}")
                val finalUrl = response.request.url.toString()
                val body = response.body ?: throw IOException("Respons Google Drive kosong")
                val headerName = dispositionName(response.header("Content-Disposition"))
                if (headerName != null) return DriveResolution(finalUrl, headerName)
                val type = body.contentType()?.toString().orEmpty()
                if (!type.contains("text/html", ignoreCase = true)) return DriveResolution(finalUrl, pageName)
                val html = readPrefix(body.byteStream())
                pageName = htmlDriveName(html) ?: pageName
                val form = Regex("""(?is)<form\b([^>]*)>(.*?)</form>""").find(html)
                val attrs = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
                val formAttrs = form?.groupValues?.get(1)?.let { tag ->
                    attrs.findAll(tag).associate { m ->
                        m.groupValues[1].lowercase() to (m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } })
                    }
                }.orEmpty()
                val inputs = form?.groupValues?.get(2)?.let { content ->
                    Regex("""(?is)<input\b([^>]*)>""").findAll(content).mapNotNull { input ->
                        val values = attrs.findAll(input.groupValues[1]).associate { m ->
                            m.groupValues[1].lowercase() to (m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } })
                        }
                        val name = values["name"]
                        val value = values["value"]
                        if (name.isNullOrBlank() || value == null) null else name to value
                    }.toList()
                }.orEmpty()
                val confirmation = inputs.firstOrNull {
                    it.first.equals("confirm", true) || it.first.equals("uuid", true)
                }?.second ?: Regex("""(?i)[?&](?:confirm|uuid)=([A-Za-z0-9_-]+)""")
                    .find(html)?.groupValues?.get(1)
                val warning = html.contains("can't scan this file for viruses", true) ||
                    html.contains("cannot scan this file for viruses", true) ||
                    confirmation != null || form != null
                if (!warning) throw IOException("Google Drive mengembalikan halaman HTML, bukan berkas")
                if (form != null && formAttrs["action"].orEmpty().isNotBlank()) {
                    val action = URI(finalUrl).resolve(formAttrs.getValue("action").replace("&amp;", "&")).toString()
                    val actionUri = Uri.parse(action)
                    val fields = inputs.toMap()
                    val builder = actionUri.buildUpon().clearQuery()
                    actionUri.queryParameterNames.forEach { name ->
                        if (name !in fields) actionUri.getQueryParameters(name)
                            .forEach { value -> builder.appendQueryParameter(name, value) }
                    }
                    fields.forEach { (name, value) -> builder.appendQueryParameter(name, value) }
                    target = builder.build().toString()
                } else {
                    target = driveDownloadUrl(id, original.getQueryParameter("resourcekey"), confirmation ?: "t")
                }
            }
        }
        throw IOException("Google Drive masih meminta konfirmasi unduhan")
    }

    private fun applyDriveMetadata(task: DownloadTask, resolution: DriveResolution): DownloadTask {
        val safeName = resolution.name?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.replace(Regex("""[\\/:*?"<>|]"""), "_")?.take(180)?.takeIf { it.isNotBlank() }
        val newName = safeName ?: task.name
        val newFile = if (newName != task.name) uniqueFile(newName) else task.file
        if (newFile != task.file) {
            if (task.file.exists() && !task.file.renameTo(newFile)) {
                throw IOException("Tidak dapat mengganti nama berkas unduhan Google Drive")
            }
            val oldParts = File(dir, task.file.name + ".parts")
            val newParts = File(dir, newFile.name + ".parts")
            if (oldParts.exists() && !oldParts.renameTo(newParts)) {
                if (newFile.exists()) newFile.renameTo(task.file)
                throw IOException("Tidak dapat memindahkan data unduhan Google Drive")
            }
        }
        change(task.id) { it.copy(url = resolution.url, name = newName, file = newFile) }
        persist()
        return find(task.id) ?: task.copy(url = resolution.url, name = newName, file = newFile)
    }

    private data class RangeProbe(val total: Long, val supportsRanges: Boolean, val acceptRanges: String?)

    /** Server capabilities are taken from the actual range response, not the advertised header alone. */
    private fun probeRange(t: DownloadTask): RangeProbe {
        val request = req(t.url, t.headers).newBuilder().header("Range", "bytes=0-0").build()
        client.newCall(request).execute().use { response ->
            requireMediaResponse(response, "berkas")
            val advertised = response.header("Accept-Ranges")
            if (response.code == 206) {
                val match = Regex("""bytes\s+0-0/(\d+)""", RegexOption.IGNORE_CASE)
                    .matchEntire(response.header("Content-Range")?.trim().orEmpty())
                return RangeProbe(match?.groupValues?.get(1)?.toLongOrNull() ?: -1L, true, advertised)
            }
            return RangeProbe(response.body?.contentLength() ?: -1L, false, advertised)
        }
    }

    /** HTTP download; only use isolated byte ranges after verifying a real 206 response. */
    private suspend fun runHttp(t0: DownloadTask) {
        var t = t0
        resolveDrive(t.url, t.headers)?.let { t = applyDriveMetadata(t, it) }
        if (!t.audioUrl.isNullOrBlank()) {
            val videoTmp = File(dir, t.file.name + ".v.tmp")
            val audioTmp = File(dir, t.file.name + ".a.tmp")
            try {
                streamToFile(t.id, t.url, t.headers, videoTmp)
                streamToFile(t.id, t.audioUrl, t.headers, audioTmp)
                mux(videoTmp, audioTmp, t.file)
                val check = MediaExtractor()
                try {
                    check.setDataSource(t.file.path)
                    if (check.trackCount < 2) throw IOException("Hasil gabungan tidak berisi trek video dan audio")
                } finally {
                    check.release()
                }
            } finally {
                videoTmp.delete()
                audioTmp.delete()
            }
            return
        }
        val task = find(t.id) ?: t
        val side = File(dir, t.file.name + ".parts")
        val fileLength = if (t.file.exists()) t.file.length() else 0L
        val partial = side.exists() ||
            (fileLength > 0 && (task.total <= 0 || fileLength < task.total || task.done < task.total))
        val savedTotal = if (side.exists()) {
            try { side.useLines { it.firstOrNull()?.toLongOrNull() } }
            catch (e: IOException) { throw IOException("Tidak dapat membaca ukuran bagian tersimpan", e) }
        } else null
        val expectedTotal = task.total.takeIf { it > 0 } ?: savedTotal ?: -1L
        val probe = try {
            probeRange(t)
        } catch (e: IOException) {
            if (partial) throw IOException("Tidak dapat memvalidasi link untuk melanjutkan unduhan", e)
            RangeProbe(-1L, false, null)
        }
        val selectedThreads = if (prefs.connections > 0) prefs.connections else autoThreads(probe.total)
        val parallel = if (side.exists()) {
            probe.supportsRanges && probe.total > 0
        } else {
            !partial && selectedThreads > 1 && probe.supportsRanges && probe.total > 1L * 1024 * 1024
        }
        change(t.id) {
            it.copy(
                total = probe.total.takeIf { total -> total > 0 } ?: it.total,
                threads = if (parallel) selectedThreads.coerceIn(2, 16) else 1,
                threadsAuto = prefs.connections == 0
            )
        }
        if (partial) {
            if (expectedTotal <= 0) {
                throw IOException("Ukuran berkas sebelumnya tidak diketahui; mulai ulang agar data tidak tercampur")
            }
            if (!probe.supportsRanges || probe.total <= 0) {
                throw IOException("Link baru harus mendukung 206 Partial Content untuk melanjutkan dengan aman")
            }
            if (probe.total != expectedTotal) {
                throw IOException("Ukuran berkas di link ini berbeda (${probe.total} dari ${expectedTotal} byte). Hapus lalu unduh ulang")
            }
        }
        val threads = selectedThreads
        if (side.exists() && probe.supportsRanges && probe.total > 0) {
            runHttpParallel(t, probe.total, threads.coerceIn(2, 16))
        } else if (!partial && threads > 1 && probe.supportsRanges && probe.total > 1L * 1024 * 1024) {
            runHttpParallel(t, probe.total, threads.coerceIn(2, 16))
        } else {
            runHttpSingle(t, probe.total)
        }

        val completed = find(t.id) ?: t
        if (completed.total > 0 && (t.file.length() != completed.total || completed.done != completed.total)) {
            throw IOException("Unduhan tidak lengkap: ${t.file.length()} dari ${completed.total} byte")
        }
    }

    private fun autoThreads(size: Long): Int {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager?.activeNetwork?.let { network -> manager.getNetworkCapabilities(network) }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) return 12
        return when {
            size > 50_000_000L -> 8
            size > 0L && size < 5_000_000L -> 2
            else -> 4
        }
    }

    private suspend fun streamToFile(id: Long, url: String, headers: Map<String, String>, file: File) {
        client.newCall(req(url, headers)).execute().use { response ->
            requireMediaResponse(response, "berkas")
            val body = response.body ?: throw IOException("Respons kosong")
            FileOutputStream(file).use { output ->
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    recordTransferredBytes(id, count)
                }
            }
        }
    }

    /** Download a file as strict, independently resumable byte ranges. */
    private suspend fun runHttpParallel(t: DownloadTask, total: Long, conns: Int) {
        val side = File(dir, t.file.name + ".parts")
        val saved = if (side.exists()) {
            try {
                side.readLines()
            } catch (e: IOException) {
                throw IOException("Tidak dapat membaca progres tiap bagian", e)
            }
        } else null
        val n = (saved?.size?.minus(1) ?: conns).coerceIn(2, 16)
        val chunk = (total + n - 1) / n
        val starts = LongArray(n) { it * chunk }
        val ends = LongArray(n) { minOf(total - 1, (it + 1) * chunk - 1) }
        val pos = AtomicLongArray(n)

        if (saved != null) {
            if (!t.file.exists() || t.file.length() != total || saved.size != n + 1 ||
                saved[0].toLongOrNull() != total) {
                throw IOException("Data progres bagian tidak cocok; hapus unduhan lalu mulai ulang")
            }
            for (i in 0 until n) {
                val offset = saved[i + 1].toLongOrNull()
                if (offset == null || offset !in starts[i]..(ends[i] + 1)) {
                    throw IOException("Offset bagian unduhan tidak valid")
                }
                pos.set(i, offset)
            }
        } else {
            for (i in 0 until n) pos.set(i, starts[i])
            RandomAccessFile(t.file, "rw").use { it.setLength(total) }
        }

        fun doneBytes(): Long = (0 until n).sumOf { pos.get(it) - starts[it] }
        fun save() {
            val snapshot = buildString {
                append(total).append('\n')
                for (i in 0 until n) append(pos.get(i)).append('\n')
            }
            RandomAccessFile(t.file, "rw").use { it.fd.sync() }
            val tmp = File(dir, side.name + ".tmp")
            FileOutputStream(tmp).use {
                it.write(snapshot.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!tmp.renameTo(side)) throw IOException("Tidak dapat menyimpan progres bagian")
        }
        if (saved == null) save()
        change(t.id) { it.copy(total = total, parts = 0, threads = n) }

        suspend fun worker(i: Int) {
            var failures = 0
            while (pos.get(i) <= ends[i]) {
                currentCoroutineContext().ensureActive()
                val start = pos.get(i)
                try {
                    val request = req(t.url, t.headers).newBuilder()
                        .header("Range", "bytes=$start-${ends[i]}").build()
                    client.newCall(request).execute().use { response ->
                        if (response.code != 206) throw IOException("Server tidak mendukung Range (HTTP ${response.code})")
                        requireMediaResponse(response, "bagian unduhan")
                        val range = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
                            .matchEntire(response.header("Content-Range")?.trim().orEmpty())
                        val rangeStart = range?.groupValues?.get(1)?.toLongOrNull()
                        val rangeEnd = range?.groupValues?.get(2)?.toLongOrNull()
                        val rangeTotal = range?.groupValues?.get(3)?.toLongOrNull()
                        if (rangeStart != start || rangeEnd != ends[i] || rangeTotal != total) {
                            throw IOException("Rentang byte yang dikirim server tidak sesuai")
                        }
                        val expected = ends[i] - start + 1
                        val body = response.body ?: throw IOException("Respons kosong")
                        if (body.contentLength() >= 0 && body.contentLength() != expected) {
                            throw IOException("Panjang bagian dari server tidak sesuai")
                        }
                        RandomAccessFile(t.file, "rw").use { raf ->
                            raf.seek(start)
                            val buffer = ByteArray(64 * 1024)
                            body.byteStream().use { input ->
                                while (pos.get(i) <= ends[i]) {
                                    currentCoroutineContext().ensureActive()
                                    val remaining = ends[i] - pos.get(i) + 1
                                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    if (count < 0) break
                                    raf.write(buffer, 0, count)
                                    pos.addAndGet(i, count.toLong())
                                    recordTransferredBytes(t.id, count)
                                }
                            }
                        }
                        if (pos.get(i) != ends[i] + 1) throw IOException("Bagian terputus sebelum selesai")
                    }
                    failures = 0
                } catch (e: IOException) {
                    if (++failures > 5) throw e
                    delay(1000)
                }
            }
        }

        try {
            coroutineScope {
                val progress = launch {
                    while (true) {
                        delay(500)
                        val bytes = doneBytes()
                        change(t.id) { it.copy(done = bytes, total = total, parts = 0, threads = n) }
                        save()
                    }
                }
                val workers = (0 until n).map { i -> async { worker(i) } }
                try {
                    workers.forEach { it.await() }
                } finally {
                    progress.cancel()
                }
            }
        } finally {
            save()
        }

        if ((0 until n).any { pos.get(it) != ends[it] + 1 } || doneBytes() != total ||
            !t.file.exists() || t.file.length() != total) {
            throw IOException("Pemeriksaan integritas unduhan gagal")
        }
        change(t.id) { it.copy(done = total, total = total, speed = 0, parts = 0, threads = n) }
    }

    /** Single stream with strict Content-Range validation when resuming. */
    private suspend fun runHttpSingle(t: DownloadTask, probedTotal: Long) {
        val existing = if (t.file.exists()) t.file.length() else 0L
        val request = req(t.url, t.headers).newBuilder().apply {
            if (existing > 0) header("Range", "bytes=$existing-")
        }.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 416) {
                if (t.total > 0 && existing == t.total && t.done == t.total) return
                throw IOException("Server menolak rentang resume; unduhan tidak lengkap")
            }
            requireMediaResponse(response, "berkas")
            val body = response.body ?: throw IOException("Respons kosong")
            val resumed = response.code == 206
            val range = if (resumed) {
                Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
                    .matchEntire(response.header("Content-Range")?.trim().orEmpty())
                    ?: throw IOException("Content-Range tidak valid")
            } else null
            if (resumed && range?.groupValues?.get(1)?.toLongOrNull() != existing) {
                throw IOException("Server melanjutkan dari offset yang salah")
            }
            val base = if (resumed) existing else 0L
            val total = if (resumed) range?.groupValues?.get(3)?.toLongOrNull() ?: -1L
                else body.contentLength().takeIf { it > 0 } ?: probedTotal
            if (t.total > 0 && total > 0 && t.total != total) {
                throw IOException("Ukuran berkas berubah saat unduhan berlangsung")
            }
            val expectedBody = if (resumed) {
                val end = range?.groupValues?.get(2)?.toLongOrNull() ?: -1L
                if (end < base) throw IOException("Rentang resume tidak valid")
                end - base + 1
            } else total
            if (body.contentLength() >= 0 && expectedBody > 0 && body.contentLength() != expectedBody) {
                throw IOException("Panjang respons tidak sesuai ukuran berkas")
            }
            change(t.id) {
                it.copy(total = total, parts = 0, threads = 1, threadsAuto = prefs.connections == 0)
            }
            var done = base
            var lastProgressTime = System.nanoTime()
            FileOutputStream(t.file, resumed).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        done += count
                        recordTransferredBytes(t.id, count)
                        val now = System.nanoTime()
                        if (now - lastProgressTime > 500_000_000L) {
                            change(t.id) { it.copy(done = done, total = total, parts = 0, threads = 1) }
                            lastProgressTime = now
                        }
                    }
                }
            }
            if (expectedBody > 0 && done - base != expectedBody) {
                change(t.id) { it.copy(done = done, total = total) }
                throw IOException("Unduhan terputus: bagian hanya ${done - base} dari $expectedBody byte")
            }
            if (total > 0 && done != total) throw IOException("Ukuran akhir tidak cocok dengan Content-Length")
            change(t.id) {
                it.copy(done = done, total = if (total > 0) total else done, speed = 0, parts = 0, threads = 1)
            }
        }
    }

    private fun hget(u: String, h: Map<String, String>): String =
        client.newCall(req(u, h)).execute().use { r ->
            requireMediaResponse(r, "playlist HLS")
            r.body!!.string()
        }

    private fun requireMediaResponse(response: okhttp3.Response, resource: String) {
        val contentType = response.body?.contentType()?.let { "${it.type}/${it.subtype}" }
        if (response.code != 200 && response.code != 206) {
            throw IOException("HTTP ${response.code} saat mengunduh $resource${contentType?.let { " ($it)" } ?: ""}")
        }
        if (contentType?.equals("text/html", true) == true ||
            contentType?.equals("application/json", true) == true ||
            contentType?.equals("text/json", true) == true) {
            throw IOException("HTTP ${response.code} saat mengunduh $resource: respons bukan data media ($contentType)")
        }
    }

    /** URL playlist media (memilih kualitas tertinggi bila master) beserta isinya. */
    private data class ResolvedHlsPlaylist(
        val url: String,
        val text: String,
        val defaultAudioUrl: String? = null,
        val resolution: String? = null
    )

    private fun hlsAttributes(line: String): Map<String, String> =
        Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""").findAll(line.substringAfter(':'))
            .associate { it.groupValues[1] to it.groupValues[2].trim().trim('"') }

    private fun resolvePlaylist(url: String, h: Map<String, String>): ResolvedHlsPlaylist {
        var playUrl = url
        var text = hget(playUrl, h)
        var defaultAudioUrl: String? = null
        var resolution: String? = null
        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            val audioRenditions = lines.filter { it.startsWith("#EXT-X-MEDIA:") }
                .map(::hlsAttributes).filter { it["TYPE"] == "AUDIO" && !it["URI"].isNullOrBlank() }
            var best: Pair<String, Map<String, String>>? = null
            var bestBw = -1L
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
                val attributes = hlsAttributes(lines[i])
                val bw = attributes["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                if (bw > bestBw) { bestBw = bw; best = next.trim() to attributes }
            }
            val (variant, attributes) = best ?: throw IOException("Playlist tidak valid")
            playUrl = resolveMediaUrl(playUrl, variant)
            resolution = attributes["RESOLUTION"]
            val audioGroup = attributes["AUDIO"]
            val rendition = audioRenditions.filter { it["GROUP-ID"] == audioGroup }
                .firstOrNull { it["DEFAULT"] == "YES" }
                ?: audioRenditions.filter { it["GROUP-ID"] == audioGroup }
                    .firstOrNull { it["AUTOSELECT"] == "YES" }
                ?: audioRenditions.firstOrNull { it["GROUP-ID"] == audioGroup }
            defaultAudioUrl = rendition?.get("URI")?.let { resolveMediaUrl(url, it) }
            text = hget(playUrl, h)
        }
        return ResolvedHlsPlaylist(playUrl, text, defaultAudioUrl, resolution)
    }

    private data class HlsPlaylist(
        val segments: List<String>,
        val initUrl: String?,
    ) {
        val isFmp4: Boolean get() = initUrl != null || segments.any {
            Uri.parse(it).lastPathSegment?.substringBefore('?')?.endsWith(".m4s", true) == true
        }
        val allItems: List<String> get() = listOfNotNull(initUrl) + segments
    }

    /** URL segmen media dan init segment, masing-masing di-resolve terhadap URL manifest. */
    private fun segmentsOf(playUrl: String, text: String): HlsPlaylist {
        if (text.lines().any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") })
            throw IOException("Stream terenkripsi, tidak didukung")
        val initSegment = HlsInfo.initSegmentUrl(playUrl, text)
        val items = mutableListOf<String>()
        for (line in text.lines()) {
            if (line.isNotBlank() && !line.startsWith("#")) {
                val segment = resolveMediaUrl(playUrl, line.trim())
                if (segment != initSegment) {
                    items += segment
                }
            }
        }
        if (items.isEmpty()) throw IOException("Tidak ada segmen")
        return HlsPlaylist(items, initSegment)
    }

    private suspend fun runDash(task: DownloadTask) {
        val options = DashInfo.load(task.url, task.headers)
        val selected = options.firstOrNull { it.video.id == task.dashVideoId }
            ?: options.firstOrNull()
            ?: throw IOException("Manifest DASH tidak memiliki varian video")
        val audio = when (task.dashAudioId) {
            "" -> null
            null -> selected.audio
            else -> options.asSequence().mapNotNull { it.audio }
                .firstOrNull { it.id == task.dashAudioId }
                ?: throw IOException("Trek audio DASH tidak ditemukan")
        }
        val videoTmp = File(dir, task.file.name + ".dash-video.tmp")
        val audioTmp = File(dir, task.file.name + ".dash-audio.tmp")
        val total = (selected.video.segments.size + (audio?.segments?.size ?: 0)).toLong()
        change(task.id) { it.copy(totalParts = total.toInt(), threads = if (audio == null) 1 else 2) }
        val completed = AtomicLong(0L)
        val downloadedBytes = AtomicLong(0L)

        suspend fun downloadSegments(urls: List<String>, file: File) {
            FileOutputStream(file).use { output ->
                for (url in urls) {
                    currentCoroutineContext().ensureActive()
                    var bytes: ByteArray? = null
                    var lastError: IOException? = null
                    repeat(task.retries.coerceAtLeast(1)) { attempt ->
                        if (bytes != null) return@repeat
                        try {
                            client.newCall(req(url, task.headers)).execute().use { response ->
                                requireMediaResponse(response, "segmen DASH")
                                val body = response.body ?: throw IOException("Respons segmen DASH kosong")
                                val output = java.io.ByteArrayOutputStream()
                                body.byteStream().use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        output.write(buffer, 0, count)
                                        recordTransferredBytes(task.id, count)
                                    }
                                }
                                bytes = output.toByteArray().takeIf { it.isNotEmpty() }
                                    ?: throw IOException("Segmen DASH kosong")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: IOException) {
                            lastError = e
                            if (attempt + 1 < task.retries.coerceAtLeast(1)) delay(1000)
                        }
                    }
                    val segmentBytes = bytes ?: throw IOException(
                        "Segmen DASH gagal setelah ${task.retries.coerceAtLeast(1)} percobaan: ${lastError?.message ?: "respons kosong"}",
                        lastError
                    )
                    output.write(segmentBytes)
                    val done = completed.incrementAndGet()
                    val transferred = downloadedBytes.addAndGet(segmentBytes.size.toLong())
                    change(task.id) { it.copy(done = done, total = total, downloadedBytes = transferred) }
                }
            }
        }

        try {
            if (audio == null) {
                downloadSegments(selected.video.segments, videoTmp)
                mux(videoTmp, null, task.file)
            } else {
                coroutineScope {
                    val videoJob = async { downloadSegments(selected.video.segments, videoTmp) }
                    val audioJob = async { downloadSegments(audio.segments, audioTmp) }
                    videoJob.await()
                    audioJob.await()
                }
                mux(videoTmp, audioTmp, task.file)
                val verify = MediaExtractor()
                try {
                    verify.setDataSource(task.file.path)
                    if (verify.trackCount < 2) throw IOException("Hasil DASH tidak memiliki trek audio dan video")
                } finally {
                    verify.release()
                }
            }
        } finally {
            videoTmp.delete()
            audioTmp.delete()
        }
    }

    /**
     * HLS (.m3u8) tanpa enkripsi. Bila ada audio terpisah, video dan audio diunduh lalu digabung ke MP4;
     * bila tidak, segmen digabung jadi .ts (atau fMP4) dan opsional dikonversi ke MP4.
     */
    private suspend fun runHls(t0: DownloadTask) {
        var t = t0
        val h = t0.headers
        val tries = t0.retries.coerceAtLeast(1)
        val conns = 6

        suspend fun getSeg(s: String): ByteArray {
            var attempt = 0
            while (true) {
                try {
                    return client.newCall(req(s, h)).execute().use { r ->
                        requireMediaResponse(r, "segmen HLS")
                        val body = r.body ?: throw IOException("Respons segmen HLS kosong")
                        val output = java.io.ByteArrayOutputStream()
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                recordTransferredBytes(t0.id, count)
                            }
                        }
                        output.toByteArray().takeIf { it.isNotEmpty() }
                            ?: throw IOException("Segmen HLS kosong")
                    }
                } catch (e: IOException) {
                    if (++attempt >= tries) throw e
                    delay(1000)
                }
            }
        }

        val resolvedVideo = resolvePlaylist(t.url, h)
        resolvedVideo.resolution?.let { r -> change(t0.id) { it.copy(resolution = r) } }
        val videoPlaylist = segmentsOf(resolvedVideo.url, resolvedVideo.text)
        val audioUrl = t0.audioUrl ?: resolvedVideo.defaultAudioUrl
        val audioPlaylist = if (audioUrl != null) {
            val resolvedAudio = resolvePlaylist(audioUrl, h)
            segmentsOf(resolvedAudio.url, resolvedAudio.text)
        } else null

        val isSegmentMux = videoPlaylist.isFmp4 &&
            (audioPlaylist == null || audioPlaylist.isFmp4)
        val videoPartsDir = File(dir, ".hls-${t0.id}-video")
        val audioPartsDir = File(dir, ".hls-${t0.id}-audio")
        val videoInit = File(videoPartsDir, "init_video.mp4")
        val audioInit = File(audioPartsDir, "init_audio.mp4")
        val total = (if (isSegmentMux) {
            videoPlaylist.segments.size + (if (videoPlaylist.initUrl != null) 1 else 0) +
                (audioPlaylist?.let {
                    it.segments.size + (if (it.initUrl != null) 1 else 0)
                } ?: 0)
        } else {
            videoPlaylist.allItems.size + (audioPlaylist?.allItems?.size ?: 0)
        }).toLong()
        // Potongan lama hanya dipakai ulang bila berasal dari playlist yang sama (token CDN diabaikan).
        if (isSegmentMux) listOf(videoPartsDir to videoPlaylist, audioPartsDir to audioPlaylist).forEach { (partsDir, playlist) ->
            if (playlist == null) return@forEach
            val signature = playlist.allItems.joinToString("\n") {
                it.substringBefore('?').substringBefore('#').split('/').takeLast(3).joinToString("/")
            }
            val mark = File(partsDir, "playlist.txt")
            if (partsDir.exists() && (!mark.isFile || mark.readText() != signature)) partsDir.deleteRecursively()
            partsDir.mkdirs()
            mark.writeText(signature)
        }
        change(t0.id) { it.copy(done = 0, totalParts = total.toInt(), threads = conns) }
        val count = AtomicLong(0L)
        val downloadedByteCount = AtomicLong(0L)

        fun addDownloadedBytes(bytes: Long) {
            val transferred = downloadedByteCount.addAndGet(bytes)
            change(t0.id) { it.copy(downloadedBytes = transferred) }
        }

        fun savePart(file: File, bytes: ByteArray) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(tmp).use { it.write(bytes) }
            if (file.exists() && !file.delete()) throw IOException("Tidak dapat mengganti bagian tersimpan")
            if (!tmp.renameTo(file)) throw IOException("Tidak dapat menyimpan bagian HLS")
        }

        suspend fun grabFmp4(
            playlist: HlsPlaylist,
            partsDir: File,
            initFile: File,
            segmentPrefix: String
        ): List<File> {
            if (!partsDir.exists() && !partsDir.mkdirs()) throw IOException("Tidak dapat membuat folder bagian HLS")
            val initUrl = playlist.initUrl
            if (initUrl != null && (!initFile.isFile || initFile.length() == 0L)) {
                savePart(initFile, getSeg(initUrl))
            }
            if (initUrl != null) {
                addDownloadedBytes(initFile.length())
                change(t0.id) { it.copy(done = maxOf(it.done, count.incrementAndGet()), total = total) }
            }
            val files = playlist.segments.indices.map { index ->
                File(partsDir, "${segmentPrefix}_%04d.m4s".format(index))
            }
            coroutineScope {
                var next = 0
                val window = ArrayDeque<Pair<Int, Deferred<ByteArray>>>()
                var completed = 0
                while (completed < files.size) {
                    while (window.size < conns && next < files.size) {
                        val index = next++
                        val existing = files[index]
                        val legacy = File(partsDir, "segment_%06d.m4s".format(index))
                        if (!existing.exists() && legacy.isFile) {
                            legacy.copyTo(existing, overwrite = false)
                            legacy.delete()
                        }
                        if (existing.isFile && existing.length() > 0L) {
                            addDownloadedBytes(existing.length())
                            completed++
                            change(t0.id) { it.copy(done = maxOf(it.done, count.incrementAndGet()), total = total) }
                        } else {
                            window.addLast(index to async { getSeg(playlist.segments[index]) })
                        }
                    }
                    if (window.isNotEmpty()) {
                        val (index, download) = window.removeFirst()
                        val bytes = download.await()
                        savePart(files[index], bytes)
                        addDownloadedBytes(bytes.size.toLong())
                        completed++
                        change(t0.id) { it.copy(done = maxOf(it.done, count.incrementAndGet()), total = total) }
                    }
                }
            }
            return files
        }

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
            val cachedBytes = if (skip > 0) f.length() else 0L
            if (cachedBytes > 0L) addDownloadedBytes(cachedBytes)
            if (skip > 0) change(t0.id) { it.copy(done = count.get(), total = total, totalParts = total.toInt()) }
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
                                window.addLast(async {
                                    getSeg(s)
                                })
                            }
                            currentCoroutineContext().ensureActive()
                            val bytes = window.removeFirst().await()
                            out.write(bytes)
                            addDownloadedBytes(bytes.size.toLong())
                            written++
                            val c = count.incrementAndGet()
                            change(t0.id) { it.copy(done = maxOf(it.done, c), total = total, totalParts = total.toInt()) }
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
            grab(videoPlaylist.allItems, subtitleTmp)
            val text = subtitleTmp.readText()
                .replace(Regex("(?m)^WEBVTT[^\\n]*\\n"), "")
                .replace(Regex("(?m)^X-TIMESTAMP-MAP=.*\\n"), "")
                .trim()
            t.file.writeText("WEBVTT\n\n$text\n")
            subtitleTmp.delete()
            File(dir, subtitleTmp.name + ".seg").delete()
            return
        }

        if (isSegmentMux && (t0.mediaKind == HlsMediaKind.AUDIO || t0.mediaKind == HlsMediaKind.VIDEO)) {
            val singleAudio = t0.mediaKind == HlsMediaKind.AUDIO
            val separatedAudio = !singleAudio && audioPlaylist != null
            if (!singleAudio && t.name.endsWith(".ts")) {
                val mp4 = uniqueFile(t.name.removeSuffix(".ts") + ".mp4")
                change(t.id) { it.copy(name = mp4.name, file = mp4) }
                t = t.copy(name = mp4.name, file = mp4)
            }
            val inputs = mutableListOf<Fmp4Input>()
            try {
                if (separatedAudio) {
                    coroutineScope {
                        val videoFiles = async { grabFmp4(videoPlaylist, videoPartsDir, videoInit, "video") }
                        val audioFiles = async { grabFmp4(audioPlaylist!!, audioPartsDir, audioInit, "audio") }
                        inputs += Fmp4Input(
                            videoInit.takeIf { videoPlaylist.initUrl != null },
                            videoFiles.await(),
                            wantVideo = true, wantAudio = false
                        )
                        inputs += Fmp4Input(
                            audioInit.takeIf { audioPlaylist?.initUrl != null },
                            audioFiles.await(),
                            wantVideo = false, wantAudio = true
                        )
                    }
                } else {
                    val partsDir = if (singleAudio) audioPartsDir else videoPartsDir
                    val initFile = if (singleAudio) audioInit else videoInit
                    val files = grabFmp4(
                        videoPlaylist, partsDir, initFile,
                        if (singleAudio) "audio" else "video"
                    )
                    inputs += Fmp4Input(
                        initFile.takeIf { videoPlaylist.initUrl != null }, files,
                        wantVideo = !singleAudio,
                        wantAudio = true,
                        allowEitherTrack = !singleAudio
                    )
                }
                val assembledVideo = File(videoPartsDir, "assembled_video.mp4")
                val assembledAudio = File(audioPartsDir, "assembled_audio.mp4")
                try {
                    if (separatedAudio) {
                        assembleFmp4(videoInit.takeIf { videoPlaylist.initUrl != null }, inputs.first().segments, assembledVideo)
                        assembleFmp4(audioInit.takeIf { audioPlaylist?.initUrl != null }, inputs[1].segments, assembledAudio)
                        mux(assembledVideo, assembledAudio, t.file)
                    } else if (singleAudio) {
                        assembleFmp4(audioInit.takeIf { videoPlaylist.initUrl != null }, inputs.first().segments, assembledVideo)
                        mux(null, assembledVideo, t.file)
                    } else {
                        assembleFmp4(videoInit.takeIf { videoPlaylist.initUrl != null }, inputs.first().segments, assembledVideo)
                        try {
                            mux(assembledVideo, null, t.file)
                        } catch (muxError: Exception) {
                            if (!hasAudioAndVideoTracks(assembledVideo)) throw muxError
                            t.file.delete()
                            assembledVideo.inputStream().use { input ->
                                FileOutputStream(t.file).use { output -> input.copyTo(output) }
                            }
                        }
                    }
                } catch (segmentError: Exception) {
                    t.file.delete()
                    throw IOException("Mux fMP4 gagal: ${segmentError.message}", segmentError)
                } finally {
                    assembledVideo.delete()
                    assembledAudio.delete()
                }
                videoPartsDir.deleteRecursively()
                audioPartsDir.deleteRecursively()
                return
            } finally {
                File(videoPartsDir, "current_seg.mp4").delete()
                File(audioPartsDir, "current_seg.mp4").delete()
            }
        }

        if (t0.mediaKind == HlsMediaKind.AUDIO) {
            val audioTmp = File(dir, t.file.name + ".a.tmp")
            grab(videoPlaylist.allItems, audioTmp)
            try {
                mux(null, audioTmp, t.file)
            } catch (e: Exception) {
                t.file.delete()
                throw IOException(
                    "Gagal menggabung trek audio (${e.javaClass.simpleName}: ${e.message})",
                    e
                )
            }
            audioTmp.delete()
            File(dir, audioTmp.name + ".seg").delete()
            return
        }

        if (audioPlaylist != null) {
            val vTmp = File(dir, t.file.name + ".v.tmp")
            val aTmp = File(dir, t.file.name + ".a.tmp")
            coroutineScope {
                val videoDownload = async { grab(videoPlaylist.allItems, vTmp) }
                val audioDownload = async { grab(audioPlaylist.allItems, aTmp) }
                videoDownload.await()
                audioDownload.await()
            }
            try {
                mux(vTmp, aTmp, t.file)
            } catch (e: Exception) {
                t.file.delete()      // bagian sementara dipertahankan: "Lanjut" cukup menggabung ulang
                throw IOException(
                    "Gagal menggabung video dan audio (${e.javaClass.simpleName}: ${e.message})",
                    e
                )
            }
            vTmp.delete(); aTmp.delete()
            File(dir, vTmp.name + ".seg").delete()
            File(dir, aTmp.name + ".seg").delete()
            return
        }

        if (videoPlaylist.isFmp4 && t.name.endsWith(".ts")) { // fMP4: simpan sebagai .mp4
            val nf = uniqueFile(t.name.removeSuffix(".ts") + ".mp4")
            change(t.id) { it.copy(name = nf.name, file = nf) }
            t = t.copy(name = nf.name, file = nf)
        }
        grab(videoPlaylist.allItems, t.file)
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

    private data class Fmp4Input(
        val init: File?,
        val segments: List<File>,
        val segmentDurationsUs: List<Long?> = emptyList(),
        val wantVideo: Boolean,
        val wantAudio: Boolean,
        val allowEitherTrack: Boolean = false
    )

    private fun assembleFmp4(init: File?, segments: List<File>, out: File) {
        if (segments.isEmpty() || segments.any { !it.isFile || it.length() == 0L }) {
            throw IOException("Fragmen fMP4 tidak lengkap")
        }
        FileOutputStream(out).use { output ->
            init?.inputStream()?.use { it.copyTo(output) }
            segments.forEach { segment -> segment.inputStream().use { it.copyTo(output) } }
        }
    }

    private fun hasAudioAndVideoTracks(file: File): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            var video = false
            var audio = false
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                video = video || mime.startsWith("video/")
                audio = audio || mime.startsWith("audio/")
            }
            video && audio
        } finally {
            extractor.release()
        }
    }

    private fun writeProbe(init: File?, segment: File, probe: File) {
        FileOutputStream(probe).use { output ->
            init?.inputStream()?.use { it.copyTo(output) }
            segment.inputStream().use { it.copyTo(output) }
        }
    }

    /** Process each fMP4 fragment with its initialization segment so MediaExtractor sees moov. */
    private fun muxFmp4Segments(inputs: List<Fmp4Input>, out: File) {
        if (inputs.isEmpty() || inputs.any { it.segments.isEmpty() }) {
            throw IOException("Tidak ada fragmen fMP4 untuk digabung")
        }
        val probe = File(inputs.first().segments.first().parentFile, "current_seg.mp4")
        class TrackState(
            val destinationTrack: Int,
            val mime: String,
            val videoFrameRate: Int,
            val sampleRate: Int,
            var videoTimeOffsetUs: Long = 0L,
            var writtenAudioFrames: Long = 0L,
            var lastWrittenPts: Long = -1L,
            var lastVideoSamplePts: Long = -1L,
            var lastSampleDeltaUs: Long = 0L
        )
        val states = mutableListOf<List<TrackState>>()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        var expectedTracks = 0
        try {
            var trackCount = 0
            for (input in inputs) {
                writeProbe(input.init, input.segments.first(), probe)
                val extractor = MediaExtractor()
                val inputStates = mutableListOf<TrackState>()
                try {
                    extractor.setDataSource(probe.path)
                    var gotVideo = false
                    var gotAudio = false
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                        val isVideo = mime.startsWith("video/")
                        val isAudio = mime.startsWith("audio/")
                        if ((input.wantVideo && isVideo && !gotVideo) ||
                            (input.wantAudio && isAudio && !gotAudio)) {
                            val destinationTrack = muxer.addTrack(format)
                            extractor.selectTrack(i)
                            val frameRate = if (isVideo && format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                                format.getInteger(MediaFormat.KEY_FRAME_RATE).coerceAtLeast(0)
                            } else 0
                            val sampleRate = if (isAudio && format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: 48_000
                            } else if (isAudio) 48_000 else 0
                            inputStates += TrackState(destinationTrack, mime, frameRate, sampleRate)
                            trackCount++
                            if (isVideo) gotVideo = true else gotAudio = true
                        }
                    }
                    if ((!gotVideo && !gotAudio) ||
                        (!input.allowEitherTrack && input.wantVideo && !gotVideo) ||
                        (!input.allowEitherTrack && input.wantAudio && !gotAudio)) {
                        val head = probe.inputStream().use { st -> val b = ByteArray(12); val n = st.read(b); String(b, 0, maxOf(n, 0), Charsets.ISO_8859_1) }
                        throw IOException("Sumber tidak memiliki trek media yang diharapkan (trek=${extractor.trackCount}, init=${input.init?.length() ?: 0} B, awal=${head.filter { it.code in 32..126 }})")
                    }
                } finally {
                    extractor.release()
                }
                states += inputStates
                probe.delete()
            }
            if (trackCount == 0) throw IOException("Tidak ada trek fMP4 yang dapat digabung")
            expectedTracks = trackCount
            muxer.start()
            started = true

            for (inputIndex in inputs.indices) {
                val input = inputs[inputIndex]
                val inputStates = states[inputIndex]
                for ((segmentIndex, segment) in input.segments.withIndex()) {
                    writeProbe(input.init, segment, probe)
                    val extractor = MediaExtractor()
                    try {
                        extractor.setDataSource(probe.path)
                        val stateBySource = mutableMapOf<Int, TrackState>()
                        val unmatchedMimes = inputStates.map { it.mime }.toMutableSet()
                        for (i in 0 until extractor.trackCount) {
                            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                            val state = inputStates.firstOrNull { it.mime == mime && mime in unmatchedMimes }
                            if (state != null) {
                                extractor.selectTrack(i)
                                stateBySource[i] = state
                                unmatchedMimes.remove(state.mime)
                            }
                        }
                        if (unmatchedMimes.isNotEmpty()) {
                            throw IOException("Fragmen fMP4 tidak memiliki trek media yang diharapkan")
                        }
                        val buffer = ByteBuffer.allocate(8 shl 20)
                        val info = MediaCodec.BufferInfo()
                        val segmentLastPts = mutableMapOf<TrackState, Long>()
                        while (extractor.sampleTrackIndex >= 0) {
                            val sourceTrack = extractor.sampleTrackIndex
                            val state = stateBySource[sourceTrack]
                            if (state != null) {
                                buffer.clear()
                                val size = extractor.readSampleData(buffer, 0)
                                if (size >= 0) {
                                    val localPts = extractor.sampleTime.coerceAtLeast(0L)
                                    val adjustedPts = if (state.mime.startsWith("audio/")) {
                                        val audioPtsUs = state.writtenAudioFrames * 1024L * 1_000_000L /
                                            state.sampleRate.coerceAtLeast(1)
                                        state.writtenAudioFrames += 1024L
                                        audioPtsUs
                                    } else {
                                        if (state.lastVideoSamplePts >= 0L && localPts > state.lastVideoSamplePts) {
                                            state.lastSampleDeltaUs = localPts - state.lastVideoSamplePts
                                        }
                                        state.lastVideoSamplePts = localPts
                                        state.videoTimeOffsetUs + localPts
                                    }
                                    val finalPts = if (adjustedPts <= state.lastWrittenPts) {
                                        state.lastWrittenPts + 1L
                                    } else adjustedPts
                                    state.lastWrittenPts = finalPts
                                    segmentLastPts[state] = finalPts
                                    val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                                    } else 0
                                    info.set(0, size, finalPts, flags)
                                    muxer.writeSampleData(state.destinationTrack, buffer, info)
                                }
                            }
                            extractor.advance()
                        }
                        val segmentDurationUs = input.segmentDurationsUs.getOrNull(segmentIndex)
                        for (state in inputStates) {
                            if (!state.mime.startsWith("video/")) continue
                            val finalPts = segmentLastPts[state] ?: continue
                            val frameDurationUs = if (state.videoFrameRate > 0) {
                                1_000_000L / state.videoFrameRate
                            } else {
                                state.lastSampleDeltaUs.takeIf { it > 0L } ?: 33_333L
                            }
                            val nextByFrame = finalPts + frameDurationUs
                            val nextByDuration = segmentDurationUs?.let {
                                state.videoTimeOffsetUs + it
                            } ?: 0L
                            state.videoTimeOffsetUs = maxOf(nextByFrame, nextByDuration)
                        }
                    } finally {
                        extractor.release()
                        probe.delete()
                    }
                }
            }
            muxer.stop()
            started = false
        } finally {
            probe.delete()
            if (started) try { muxer.stop() } catch (_: Exception) { }
            muxer.release()
        }
        val verify = MediaExtractor()
        try {
            verify.setDataSource(out.path)
            if (verify.trackCount < expectedTracks || (inputs.size > 1 && verify.trackCount < 2)) {
                throw IOException("Hasil mux fMP4 tidak memiliki semua trek")
            }
        } finally {
            verify.release()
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
                // Setiap berkas hanya wajib punya trek yang diminta darinya (video dan audio bisa terpisah).
                val missing = if (wantV && wantA) !gotV && !gotA else if (wantV) !gotV else !gotA
                if (missing) {
                    val head = file.inputStream().use { st -> val b = ByteArray(16); val n = st.read(b); String(b, 0, maxOf(n, 0), Charsets.ISO_8859_1) }
                    val mimes = (0 until ex.trackCount).joinToString { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
                    throw IOException("Sumber tidak memiliki trek media yang diharapkan [trek=${ex.trackCount} $mimes; ukuran=${file.length()}; awal=${head.filter { it.code in 33..126 }}]")
                }
                maps.add(map)
            }
            if (tracks == 0) throw IOException("Tidak ada trek yang dapat digabung")
            if (video != null && audio != null && tracks < 2) throw IOException("Trek video/audio tidak lengkap")
            muxer.start()
            started = true

            val buf = ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            val lastPtsByTrack = LongArray(tracks) { -1L }
            // Waktu sampel bisa negatif (priming audio); akhir berkas ditandai sampleTrackIndex < 0.
            val offset = minOf(0L, exs.filter { it.sampleTrackIndex >= 0 }.minOfOrNull { it.sampleTime } ?: 0L)
            val written = IntArray(tracks)
            val isVideo = BooleanArray(tracks)
            exs.forEachIndexed { k, e ->
                maps[k].forEachIndexed { t, d ->
                    if (d >= 0) isVideo[d] = e.getTrackFormat(t).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                }
            }
            while (true) {
                var best = -1
                var bestT = Long.MAX_VALUE
                for (i in exs.indices) {
                    val st = exs[i].sampleTime
                    if (exs[i].sampleTrackIndex >= 0 && st < bestT) { bestT = st; best = i }
                }
                if (best < 0) break
                val ex = exs[best]
                val dst = maps[best].getOrElse(ex.sampleTrackIndex) { -1 }
                if (dst >= 0) {
                    buf.clear()
                    val n = ex.readSampleData(buf, 0)
                    if (n >= 0) {
                        var pts = bestT - offset
                        // Video dengan B-frame punya pts maju-mundur; memaksanya naik membuat video patah-patah.
                        val keepOrder = isVideo[dst] && android.os.Build.VERSION.SDK_INT >= 25
                        if (!keepOrder && pts <= lastPtsByTrack[dst]) {
                            pts = lastPtsByTrack[dst] + 1L
                        }
                        lastPtsByTrack[dst] = pts
                        val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        info.set(0, n, pts, flags)
                        muxer.writeSampleData(dst, buf, info)
                        written[dst]++
                    }
                }
                ex.advance()
            }
            if (written.any { it == 0 }) throw IOException("Ada trek tanpa sampel [sampel=${written.joinToString("/")}]")
            muxer.stop()
            started = false
        } finally {
            try { if (started) muxer.stop() } catch (_: Exception) { }
            muxer.release()
            exs.forEach { it.release() }
        }
        if (video != null && audio != null) {
            val verify = MediaExtractor()
            try {
                verify.setDataSource(out.path)
                if (verify.trackCount < 2) throw IOException("Hasil mux tidak memiliki dua trek media")
            } finally {
                verify.release()
            }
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
                put("downloadedBytes", t.downloadedBytes)
                put("parts", t.parts)
                put("totalParts", t.totalParts)
                put("threads", t.threads)
                put("threadsAuto", t.threadsAuto)
                put("resolution", t.resolution ?: JSONObject.NULL)
                put("dash", t.dash)
                put("dashVideoId", t.dashVideoId ?: JSONObject.NULL)
                put("dashAudioId", t.dashAudioId ?: JSONObject.NULL)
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
                val isHls = o.getBoolean("hls")
                val isDash = o.optBoolean("dash", false)
                val dashAudioId = if (o.has("dashAudioId") && !o.isNull("dashAudioId")) o.getString("dashAudioId") else null
                DownloadTask(
                    o.getLong("id"), o.getString("url"), o.getString("name"),
                    h.keys().asSequence().associateWith { h.getString(it) },
                    isHls, File(o.getString("file")),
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
                    size = o.optLong("size", 0L),
                    downloadedBytes = o.optLong("downloadedBytes", 0L),
                    parts = o.optInt("parts", 0),
                    dash = isDash,
                    dashVideoId = if (o.has("dashVideoId") && !o.isNull("dashVideoId")) o.getString("dashVideoId") else null,
                    dashAudioId = dashAudioId,
                    totalParts = o.optInt(
                        "totalParts",
                        if (isHls || isDash) o.optLong("total", 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() else 0
                    ),
                    threads = o.optInt(
                        "threads",
                        when {
                            isHls -> 6
                            isDash && !dashAudioId.isNullOrEmpty() -> 2
                            isDash -> 1
                            else -> o.optInt("parts", 0)
                        }
                    ),
                    threadsAuto = o.optBoolean("threadsAuto", false),
                    resolution = if (o.has("resolution") && !o.isNull("resolution")) o.getString("resolution") else null
                )
            }
            tasks.value = list
            ids.set((list.maxOfOrNull { it.id } ?: 0L) + 1)
            refreshTarget.value = store.getLong("refreshTarget", 0L).takeIf { id -> list.any { it.id == id } }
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
