package com.sooraj.facefinder

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A photo to scan. Gallery photos have key "m:<MediaStore id>". Photos that the gallery cannot see
 * (inside .nomedia or dot-folders) have key "f:<absolute path>" and hidden = true.
 */
class PhotoItem(val key: String, val path: String, val modified: Long, val hidden: Boolean, val size: Long)

const val MEDIA_PREFIX = "m:"
const val FILE_PREFIX = "f:"

fun isMediaKey(key: String) = key.startsWith(MEDIA_PREFIX)

fun uriForKey(key: String): Uri =
    if (isMediaKey(key)) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, key.substring(2).toLong())
    else Uri.fromFile(File(key.substring(2)))

/** What Coil should load for a thumbnail. */
fun imageModel(key: String): Any = if (isMediaKey(key)) uriForKey(key) else File(key.substring(2))

fun openPhoto(cr: ContentResolver, key: String): InputStream? =
    if (isMediaKey(key)) cr.openInputStream(uriForKey(key)) else FileInputStream(key.substring(2))

@Suppress("DEPRECATION")
fun queryGallery(cr: ContentResolver): List<PhotoItem> {
    val out = ArrayList<PhotoItem>()
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.DATA,
        MediaStore.Images.Media.SIZE,
    )
    cr.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, null, null,
        "${MediaStore.Images.Media.DATE_ADDED} DESC"
    )?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        val modCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
        val dataCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATA)
        val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
        while (c.moveToNext()) {
            val id = c.getLong(idCol)
            out += PhotoItem(MEDIA_PREFIX + id, c.getString(dataCol) ?: "", c.getLong(modCol), false, c.getLong(sizeCol))
        }
    }
    return out
}

fun countGallery(cr: ContentResolver): Int =
    cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null, null)
        ?.use { it.count } ?: 0

private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")
private const val MIN_HIDDEN_BYTES = 8 * 1024

/**
 * Walks the whole internal storage for images that the gallery does not index: files in folders with
 * a .nomedia file, in dot-folders, and anything else MediaStore skipped. Needs "All files access".
 * Skips the gallery's own thumbnail caches and trashed files so results are not flooded with duplicates.
 */
fun walkHiddenImages(known: Set<String>, cancelled: () -> Boolean, onFolder: (String) -> Unit): List<PhotoItem> {
    if (!Environment.isExternalStorageManager()) return emptyList()
    val root = Environment.getExternalStorageDirectory()
    val skipDirs = setOf(File(root, "Android/data").path, File(root, "Android/obb").path)
    val out = ArrayList<PhotoItem>()
    val stack = ArrayDeque<File>()
    stack.addLast(root)
    var visited = 0
    while (stack.isNotEmpty()) {
        if (cancelled()) break
        val dir = stack.removeLast()
        if (++visited % 50 == 0) onFolder(dir.path.removePrefix(root.path))
        val listed: Array<File>? = try {
            dir.listFiles()
        } catch (e: SecurityException) {
            null
        }
        val children = listed ?: continue
        for (f in children) {
            val name = f.name
            if (f.isDirectory) {
                if (f.path in skipDirs || name == ".thumbnails" || name.startsWith(".Trash")) continue
                if (Files.isSymbolicLink(f.toPath())) continue
                stack.addLast(f)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in IMAGE_EXT) continue
                if (name.startsWith(".trashed-") || name.startsWith(".pending-")) continue
                if (f.path in known) continue
                if (f.length() < MIN_HIDDEN_BYTES) continue
                out += PhotoItem(FILE_PREFIX + f.path, f.path, f.lastModified() / 1000, true, f.length())
            }
        }
    }
    return out
}

/** Decodes with the long side at most [maxSide]. Software bitmap, EXIF rotation applied. */
fun decodeKey(cr: ContentResolver, key: String, maxSide: Int): Bitmap {
    val source = if (isMediaKey(key)) ImageDecoder.createSource(cr, uriForKey(key))
    else ImageDecoder.createSource(File(key.substring(2)))
    return decodeSource(source, maxSide)
}

fun decodeUri(cr: ContentResolver, uri: Uri, maxSide: Int): Bitmap =
    decodeSource(ImageDecoder.createSource(cr, uri), maxSide)

private fun decodeSource(source: ImageDecoder.Source, maxSide: Int): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val scale = maxSide.toFloat() / max(w, h)
        if (scale < 1f) {
            decoder.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
        }
    }

fun displayName(key: String, path: String): String {
    val n = File(path).name
    return if (n.isNotBlank()) n else "photo_${key.substringAfterLast(':').hashCode().toUInt()}.jpg"
}

fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    else -> "image/jpeg"
}

/**
 * Duplicate fingerprint of a decoded photo: (dHash, width / height). Shrinks by halves first so the
 * 9x8 thumbnail is a true average of the picture, not a few sampled pixels.
 */
fun fingerprint(bmp: Bitmap): Pair<Long, Float> {
    var b = bmp
    while (b.width > 64 || b.height > 64) {
        val next = Bitmap.createScaledBitmap(b, max(9, b.width / 2), max(8, b.height / 2), true)
        if (b !== bmp && next !== b) b.recycle()
        b = next
    }
    val small = Bitmap.createScaledBitmap(b, 9, 8, true)
    val px = IntArray(72)
    small.getPixels(px, 0, 9, 0, 0, 9, 8)
    if (small !== bmp && small !== b) small.recycle()
    if (b !== bmp) b.recycle()
    val gray = IntArray(72) {
        val p = px[it]
        (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
    }
    return Dupes.dHash(gray) to bmp.width.toFloat() / bmp.height.toFloat()
}

/** SHA-1 of a photo's bytes, for exact-duplicate checks. Null if it can't be read. */
fun contentHash(cr: ContentResolver, key: String): String? {
    return try {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val input = openPhoto(cr, key) ?: return null
        input.use { inp ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.1f GB", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> String.format("%.1f MB", b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "${b / 1024} KB"
    else -> "$b B"
}
