package com.example.mediagrab

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

object Folders {
    /** "primary:Foo/Bar" -> "/storage/emulated/0/Foo/Bar". */
    private fun pathOfDocId(id: String): String {
        val vol = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val root = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"
        return if (path.isEmpty()) root else "$root/$path"
    }

    /** Tampilan jalur folder dari URI pohon SAF. */
    fun label(tree: Uri): String = try {
        pathOfDocId(DocumentsContract.getTreeDocumentId(tree))
    } catch (e: Exception) {
        tree.toString()
    }

    /** Lokasi file hasil unduhan untuk ditampilkan. */
    fun locationOf(t: DownloadTask): String {
        val pub = t.publicUri ?: return t.file.absolutePath
        val uri = Uri.parse(pub)
        val docId = try { DocumentsContract.getDocumentId(uri) } catch (e: Exception) { null }
        if (docId != null && docId.contains(':') && uri.toString().contains("/tree/")) return pathOfDocId(docId)
        val root = when {
            mimeOf(t.name).startsWith("video/") -> "Movies"
            mimeOf(t.name).startsWith("audio/") -> "Music"
            else -> "Download"
        }
        return "$root/MediaGrab/${t.name}"
    }

    /** Folder default (tanpa pilihan pengguna) untuk jenis file tertentu. */
    fun defaultLabel(isAudio: Boolean, toGallery: Boolean): String =
        if (toGallery && android.os.Build.VERSION.SDK_INT >= 29)
            (if (isAudio) "Music/MediaGrab" else "Movies/MediaGrab")
        else Downloader.dir.absolutePath
}

/** Mengembalikan fungsi yang membuka pemilih folder sistem dan menyimpan pilihannya. */
@Composable
fun rememberFolderPicker(prefs: Prefs): () -> Unit {
    val ctx: Context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) { }
            prefs.changeFolder(uri.toString())
        }
    }
    return { launcher.launch(null) }
}
