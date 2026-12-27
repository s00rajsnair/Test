package com.sooraj.facefinder

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

const val EMB_DIM = 512

/** One face in a photo: box as fractions of the image (left, top, right, bottom) and its unit-length embedding. */
class FaceRec(val box: FloatArray, val emb: FloatArray)

/** One scanned photo. [failed] = could not be read; it is not retried until the file changes. */
class PhotoRec(
    val key: String,
    val modified: Long,
    val hidden: Boolean,
    val path: String,
    val failed: Boolean,
    val faces: List<FaceRec>,
    /** File size in bytes (0 = unknown). */
    val size: Long = 0L,
    /** 64-bit perceptual hash (dHash) for duplicate detection. Valid only when [aspect] > 0. */
    val dhash: Long = 0L,
    /** Width / height of the image; 0 when no fingerprint could be made. */
    val aspect: Float = 0f,
    /** True once a duplicate fingerprint was attempted for this version of the file. */
    val hashed: Boolean = false,
) {
    val hasFingerprint: Boolean get() = hashed && aspect > 0f
}

/**
 * The face index: every scanned photo and the faces in it, kept in memory and in one append-only file.
 *
 * Built to survive being killed at any moment:
 *  - every record is framed as [length][CRC32][payload] and flushed as soon as it is written,
 *  - on load, a half-written or corrupt tail is detected by its length or CRC and cut off,
 *  - so a kill mid-scan loses at most the photo that was being written.
 * Deleted photos are written as tombstones; the file is compacted when it gets too much dead weight.
 */
class IndexStore(private val file: File, private val dim: Int = EMB_DIM) {
    private val map = ConcurrentHashMap<String, PhotoRec>()
    private var out: DataOutputStream? = null
    private var garbage = 0
    private val crc = CRC32()

    @Volatile
    private var loaded = false

    val size: Int get() = map.size
    fun get(key: String): PhotoRec? = map[key]
    fun all(): Collection<PhotoRec> = map.values
    fun faceCount(): Int = map.values.sumOf { it.faces.size }

    /** True if this photo has never been scanned or has changed since. */
    fun needs(key: String, modified: Long): Boolean = map[key]?.let { it.modified != modified } ?: true

    /** True if the photo is indexed but has no duplicate fingerprint yet (e.g. scanned by version 1). */
    fun needsHash(key: String, modified: Long): Boolean =
        map[key]?.let { it.modified == modified && !it.failed && !it.hashed } ?: false

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        load()
        loaded = true
    }

    @Synchronized
    fun put(r: PhotoRec) {
        ensureLoaded()
        writeFrame(encode(r))
        if (map.put(r.key, r) != null) garbage++
    }

    @Synchronized
    fun remove(keys: Collection<String>) {
        ensureLoaded()
        for (k in keys) {
            if (map.remove(k) != null) {
                writeFrame(encodeRemove(k))
                garbage += 2
            }
        }
    }

    /** Drops photos that no longer exist on the phone. */
    @Synchronized
    fun retainOnly(live: Set<String>) {
        ensureLoaded()
        remove(map.keys.filter { it !in live })
    }

    @Synchronized
    fun compactIfNeeded(force: Boolean = false) {
        ensureLoaded()
        if (!force && garbage < maxOf(200, map.size / 3)) return
        rewrite()
    }

    private fun rewrite() {
        closeOut()
        val tmp = File(file.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 1 shl 16)).use { o ->
            writeHeader(o)
            for (r in map.values) writeFrameTo(o, encode(r))
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        garbage = 0
    }

    @Synchronized
    fun clear() {
        closeOut()
        map.clear()
        file.delete()
        garbage = 0
        loaded = true
    }

    @Synchronized
    fun flush() {
        try {
            out?.flush()
        } catch (e: IOException) {
            closeOut()
        }
    }

    // ---------------- file format ----------------

    private fun load() {
        map.clear()
        garbage = 0
        if (!file.exists()) return
        if (file.length() < HEADER_BYTES) {
            file.delete()
            return
        }
        var good = 0L
        var compatible = true
        var version = VERSION
        try {
            DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 16)).use { inp ->
                val magic = inp.readInt()
                version = inp.readInt()
                if (magic != MAGIC || version !in 1..VERSION || inp.readInt() != dim) {
                    compatible = false
                    return@use
                }
                good = HEADER_BYTES.toLong()
                while (true) {
                    val len = try {
                        inp.readInt()
                    } catch (e: EOFException) {
                        break
                    }
                    if (len <= 0 || len > MAX_RECORD_BYTES) break
                    val sum = inp.readLong()
                    val buf = ByteArray(len)
                    inp.readFully(buf)
                    crc.reset()
                    crc.update(buf)
                    if (crc.value != sum) break
                    if (!apply(buf, version)) break
                    good += FRAME_OVERHEAD + len
                }
            }
        } catch (e: IOException) {
            // Truncated tail from a kill mid-write: keep everything before it.
        }
        if (!compatible) {
            map.clear()
            file.delete()
            return
        }
        if (good < file.length()) {
            RandomAccessFile(file, "rw").use { it.setLength(good) }
        }
        if (version < VERSION) {
            // Older file format: rewrite it in the current format before appending anything.
            if (map.isEmpty()) file.delete() else rewrite()
        }
    }

    private fun apply(buf: ByteArray, version: Int): Boolean = try {
        val bb = ByteBuffer.wrap(buf)
        when (bb.get().toInt()) {
            T_PHOTO -> {
                val key = readString(bb)
                val modified = bb.long
                val flags = bb.get().toInt()
                val path = readString(bb)
                var size = 0L
                var dhash = 0L
                var aspect = 0f
                if (version >= 2) {
                    size = bb.long
                    dhash = bb.long
                    aspect = bb.float
                }
                val n = bb.short.toInt()
                val faces = ArrayList<FaceRec>(n)
                repeat(n) {
                    val box = FloatArray(4) { bb.float }
                    val emb = FloatArray(dim)
                    bb.asFloatBuffer().get(emb)
                    bb.position(bb.position() + 4 * dim)
                    faces += FaceRec(box, emb)
                }
                val rec = PhotoRec(
                    key, modified, flags and 1 != 0, path, flags and 2 != 0, faces,
                    size, dhash, aspect, flags and 4 != 0,
                )
                if (map.put(key, rec) != null) garbage++
                true
            }
            T_REMOVE -> {
                if (map.remove(readString(bb)) != null) garbage += 2 else garbage++
                true
            }
            else -> false
        }
    } catch (e: RuntimeException) {
        false
    }

    private fun encode(r: PhotoRec): ByteArray {
        val k = r.key.toByteArray(Charsets.UTF_8)
        val p = r.path.toByteArray(Charsets.UTF_8)
        val faces = r.faces.take(Short.MAX_VALUE.toInt())
        val bb = ByteBuffer.allocate(1 + 4 + k.size + 8 + 1 + 4 + p.size + 8 + 8 + 4 + 2 + faces.size * (4 + dim) * 4)
        bb.put(T_PHOTO.toByte())
        bb.putInt(k.size).put(k)
        bb.putLong(r.modified)
        bb.put(((if (r.hidden) 1 else 0) or (if (r.failed) 2 else 0) or (if (r.hashed) 4 else 0)).toByte())
        bb.putInt(p.size).put(p)
        bb.putLong(r.size).putLong(r.dhash).putFloat(r.aspect)
        bb.putShort(faces.size.toShort())
        for (f in faces) {
            require(f.box.size == 4 && f.emb.size == dim) { "bad face record" }
            for (v in f.box) bb.putFloat(v)
            bb.asFloatBuffer().put(f.emb)
            bb.position(bb.position() + 4 * dim)
        }
        return bb.array()
    }

    private fun encodeRemove(key: String): ByteArray {
        val k = key.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(1 + 4 + k.size).put(T_REMOVE.toByte()).putInt(k.size).put(k).array()
    }

    private fun readString(bb: ByteBuffer): String {
        val n = bb.int
        require(n in 0..bb.remaining())
        val b = ByteArray(n)
        bb.get(b)
        return String(b, Charsets.UTF_8)
    }

    private fun writeFrame(payload: ByteArray) {
        val o = out ?: openOut()
        try {
            writeFrameTo(o, payload)
            o.flush()
        } catch (e: IOException) {
            closeOut()
            throw e
        }
    }

    private fun writeFrameTo(o: DataOutputStream, payload: ByteArray) {
        crc.reset()
        crc.update(payload)
        o.writeInt(payload.size)
        o.writeLong(crc.value)
        o.write(payload)
    }

    private fun openOut(): DataOutputStream {
        val fresh = !file.exists() || file.length() == 0L
        val o = DataOutputStream(BufferedOutputStream(FileOutputStream(file, true), 1 shl 16))
        if (fresh) {
            writeHeader(o)
            o.flush()
        }
        out = o
        return o
    }

    private fun writeHeader(o: DataOutputStream) {
        o.writeInt(MAGIC)
        o.writeInt(VERSION)
        o.writeInt(dim)
    }

    private fun closeOut() {
        try {
            out?.close()
        } catch (e: IOException) {
        }
        out = null
    }

    companion object {
        private const val MAGIC = 0x46464958 // "FFIX"
        private const val VERSION = 2
        private const val HEADER_BYTES = 12
        private const val FRAME_OVERHEAD = 12
        private const val MAX_RECORD_BYTES = 8 * 1024 * 1024
        private const val T_PHOTO = 1
        private const val T_REMOVE = 2
    }
}
