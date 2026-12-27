package com.sooraj.facefinder

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A selected result: its index key and file path. */
class Target(val key: String, val path: String) {
    val hidden: Boolean get() = !isMediaKey(key)
}

object Actions {
    class DeleteResult(val deleted: List<String>, val needSystemConfirm: List<String>, val failed: Int)

    /**
     * With "All files access" photos are deleted directly (Android's media index updates itself).
     * Without it, gallery photos are returned in needSystemConfirm for Android's own delete dialog,
     * and hidden-folder files cannot be deleted at all.
     */
    suspend fun delete(ctx: Context, targets: List<Target>, report: suspend (Int) -> Unit): DeleteResult {
        val manager = Environment.isExternalStorageManager()
        val deleted = ArrayList<String>()
        val needSystem = ArrayList<String>()
        val removedPaths = ArrayList<String>()
        var failed = 0
        targets.forEachIndexed { i, t ->
            currentCoroutineContext().ensureActive()
            val f = File(t.path)
            val ok = manager && t.path.isNotEmpty() && (!f.exists() || f.delete())
            when {
                ok -> {
                    deleted += t.key
                    removedPaths += t.path
                }
                !t.hidden -> needSystem += t.key
                else -> failed++
            }
            report(i + 1)
        }
        if (removedPaths.isNotEmpty()) {
            MediaScannerConnection.scanFile(ctx, removedPaths.toTypedArray(), null, null)
        }
        return DeleteResult(deleted, needSystem, failed)
    }

    /** Copies into Pictures/Face Finder/<folder>, visible in the gallery. Returns how many were copied. */
    suspend fun copyToFolder(ctx: Context, targets: List<Target>, folder: String, report: suspend (Int) -> Unit): Int {
        val cr = ctx.contentResolver
        val rel = "${Environment.DIRECTORY_PICTURES}/Face Finder/${safeFolder(folder)}"
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var copied = 0
        targets.forEachIndexed { i, t ->
            currentCoroutineContext().ensureActive()
            val name = displayName(t.key, t.path)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mimeFor(name))
                put(MediaStore.Images.Media.RELATIVE_PATH, rel)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val dest = cr.insert(collection, values)
            if (dest != null) {
                try {
                    val input = openPhoto(cr, t.key) ?: throw IOException("cannot read")
                    input.use { inp ->
                        val out = cr.openOutputStream(dest) ?: throw IOException("cannot write")
                        out.use { inp.copyTo(it, 1 shl 16) }
                    }
                    cr.update(dest, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    copied++
                } catch (e: Exception) {
                    try {
                        cr.delete(dest, null, null)
                    } catch (ignored: Exception) {
                    }
                }
            }
            report(i + 1)
        }
        return copied
    }

    /** Writes all photos into one .zip at [dest] (chosen by the user). Hidden-folder files go in a "hidden" folder. */
    suspend fun exportZip(ctx: Context, targets: List<Target>, dest: Uri, report: suspend (Int) -> Unit): Int {
        val cr = ctx.contentResolver
        val used = HashSet<String>()
        var written = 0
        val os = cr.openOutputStream(dest) ?: throw IOException("Cannot write the export file")
        ZipOutputStream(BufferedOutputStream(os, 1 shl 16)).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION) // photos are already compressed; this keeps it fast
            targets.forEachIndexed { i, t ->
                currentCoroutineContext().ensureActive()
                val base = (if (t.hidden) "hidden/" else "") + displayName(t.key, t.path)
                val stem = base.substringBeforeLast('.')
                val ext = base.substringAfterLast('.', "jpg")
                var name = base
                var n = 2
                while (!used.add(name)) {
                    name = "$stem ($n).$ext"
                    n++
                }
                try {
                    openPhoto(cr, t.key)?.use { inp ->
                        zip.putNextEntry(ZipEntry(name))
                        inp.copyTo(zip, 1 shl 16)
                        zip.closeEntry()
                        written++
                    }
                } catch (e: IOException) {
                    // skip unreadable file
                }
                report(i + 1)
            }
        }
        return written
    }

    /** Share sheet for up to [MAX_SHARE] photos. */
    fun shareIntent(ctx: Context, targets: List<Target>): Intent? {
        val uris = ArrayList<Uri>()
        for (t in targets.take(MAX_SHARE)) {
            val uri = if (t.hidden) {
                try {
                    FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", File(t.path))
                } catch (e: IllegalArgumentException) {
                    null
                }
            } else uriForKey(t.key)
            if (uri != null) uris += uri
        }
        if (uris.isEmpty()) return null
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = android.content.ClipData.newRawUri(null, uris[0]).also { clip ->
                for (u in uris.drop(1)) clip.addItem(android.content.ClipData.Item(u))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share ${uris.size} photos")
    }

    const val MAX_SHARE = 100

    private fun safeFolder(s: String): String =
        s.trim().replace(Regex("[\\\\/:*?\"<>|]"), " ").replace(Regex("\\s+"), " ").ifBlank { "Results" }.take(60)
}
