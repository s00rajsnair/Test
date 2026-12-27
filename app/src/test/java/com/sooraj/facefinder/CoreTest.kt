package com.sooraj.facefinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.io.RandomAccessFile
import kotlin.random.Random

class CoreTest {
    private fun unit(seed: Int): FloatArray {
        val r = Random(seed)
        return Matcher.normalize(FloatArray(EMB_DIM) { r.nextFloat() - 0.5f })
    }

    private fun rec(key: String, vararg seeds: Int, modified: Long = 1L, hidden: Boolean = false) =
        PhotoRec(key, modified, hidden, "/storage/emulated/0/DCIM/$key.jpg", false,
            seeds.map { FaceRec(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), unit(it)) })

    private fun tmpFile() = File.createTempFile("idx", ".bin").also { it.delete() }

    @Test fun roundTrip() {
        val f = tmpFile()
        IndexStore(f).apply { ensureLoaded(); put(rec("m:1", 1, 2)); put(rec("f:/x/.hidden/a.jpg", 3, hidden = true)); put(rec("m:2")) }
        val s = IndexStore(f).apply { ensureLoaded() }
        assertEquals(3, s.size)
        assertEquals(3, s.faceCount())
        val r = s.get("m:1")!!
        assertEquals(2, r.faces.size)
        assertTrue(r.faces[0].emb.contentEquals(unit(1)))
        assertTrue(r.faces[0].box.contentEquals(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)))
        assertTrue(s.get("f:/x/.hidden/a.jpg")!!.hidden)
        assertEquals(false, s.get("m:2")!!.needsRescanCheck(s))
    }

    private fun PhotoRec.needsRescanCheck(s: IndexStore) = s.needs(key, modified)

    @Test fun survivesTruncatedTail() {
        val f = tmpFile()
        IndexStore(f).apply { ensureLoaded(); for (i in 1..10) put(rec("m:$i", i)) }
        val full = f.length()
        RandomAccessFile(f, "rw").use { it.setLength(full - 100) } // kill mid-write of the last record
        val s = IndexStore(f).apply { ensureLoaded() }
        assertEquals(9, s.size)
        assertTrue(f.length() < full - 100) // half record cut off
        s.put(rec("m:99", 99)) // appending after recovery still works
        assertEquals(10, IndexStore(f).apply { ensureLoaded() }.size)
    }

    @Test fun survivesCorruptByte() {
        val f = tmpFile()
        IndexStore(f).apply { ensureLoaded(); for (i in 1..5) put(rec("m:$i", i)) }
        RandomAccessFile(f, "rw").use { it.seek(f.length() - 50); it.write(0x55) }
        assertEquals(4, IndexStore(f).apply { ensureLoaded() }.size)
    }

    @Test fun removeUpdateCompact() {
        val f = tmpFile()
        val s = IndexStore(f).apply { ensureLoaded() }
        for (i in 1..300) s.put(rec("m:$i", i))
        s.put(rec("m:1", 7, modified = 2L))
        s.remove(listOf("m:2", "m:3"))
        s.retainOnly((1..300).map { "m:$it" }.filter { it != "m:4" }.toSet())
        assertEquals(297, s.size)
        assertTrue(s.needs("m:1", 1L))
        assertTrue(!s.needs("m:1", 2L))
        assertTrue(s.needs("m:new", 1L))
        val before = f.length()
        s.compactIfNeeded(force = true)
        assertTrue(f.length() < before)
        val r = IndexStore(f).apply { ensureLoaded() }
        assertEquals(297, r.size)
        assertTrue(r.get("m:1")!!.faces[0].emb.contentEquals(unit(7)))
        assertEquals(null, r.get("m:2"))
        r.put(rec("m:500", 5))
        assertEquals(298, IndexStore(f).apply { ensureLoaded() }.size)
    }

    @Test fun incompatibleFileIsReset() {
        val f = tmpFile()
        f.writeBytes(ByteArray(64) { 7 })
        val s = IndexStore(f).apply { ensureLoaded() }
        assertEquals(0, s.size)
        s.put(rec("m:1", 1))
        assertEquals(1, IndexStore(f).apply { ensureLoaded() }.size)
    }

    @Test fun matching() {
        val person = unit(42)
        val noisy = Matcher.normalize(FloatArray(EMB_DIM) { person[it] + (Random(it).nextFloat() - 0.5f) * 0.03f })
        val photos = listOf(
            PhotoRec("m:group", 1, false, "", false, listOf(FaceRec(FloatArray(4), unit(5)), FaceRec(FloatArray(4), noisy))),
            PhotoRec("m:other", 1, false, "", false, listOf(FaceRec(FloatArray(4), unit(6)))),
            PhotoRec("m:empty", 1, false, "", false, emptyList()),
        )
        val m = Matcher.score(listOf(unit(1), person), photos)
        assertEquals(1, m.size)
        assertEquals("m:group", m[0].key)
        assertEquals(1, m[0].face)
        assertTrue(m[0].score > 0.9f)
        assertTrue(Matcher.score(emptyList(), photos).isEmpty())
    }

    @Test fun fingerprintFieldsAndNeedsHash() {
        val f = tmpFile()
        val s = IndexStore(f).apply { ensureLoaded() }
        s.put(PhotoRec("m:1", 5, false, "/a.jpg", false, emptyList(), size = 1234, dhash = -77L, aspect = 1.5f, hashed = true))
        s.put(PhotoRec("m:2", 5, false, "/b.jpg", false, emptyList()))
        val r = IndexStore(f).apply { ensureLoaded() }
        val a = r.get("m:1")!!
        assertEquals(1234L, a.size); assertEquals(-77L, a.dhash); assertEquals(1.5f, a.aspect); assertTrue(a.hasFingerprint)
        assertTrue(!r.needsHash("m:1", 5)); assertTrue(r.needsHash("m:2", 5)); assertTrue(!r.needsHash("m:2", 6)); assertTrue(!r.needsHash("m:9", 5))
    }

    /** A file written by app version 1 (no size/hash fields) must load and be upgraded in place. */
    @Test fun migratesVersion1() {
        val f = tmpFile()
        DataOutputStream(FileOutputStream(f)).use { o ->
            o.writeInt(0x46464958); o.writeInt(1); o.writeInt(EMB_DIM)
            fun frame(payload: ByteArray) { val c = CRC32(); c.update(payload); o.writeInt(payload.size); o.writeLong(c.value); o.write(payload) }
            for (i in 1..3) {
                val k = "m:$i".toByteArray(); val p = "/storage/emulated/0/DCIM/$i.jpg".toByteArray()
                val bb = ByteBuffer.allocate(1 + 4 + k.size + 8 + 1 + 4 + p.size + 2 + (4 + EMB_DIM) * 4)
                bb.put(1).putInt(k.size).put(k).putLong(10L).put(0).putInt(p.size).put(p).putShort(1)
                for (v in floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)) bb.putFloat(v)
                bb.asFloatBuffer().put(unit(i)); frame(bb.array())
            }
        }
        val s = IndexStore(f).apply { ensureLoaded() }
        assertEquals(3, s.size)
        assertTrue(s.get("m:2")!!.faces[0].emb.contentEquals(unit(2)))
        assertTrue(s.needsHash("m:2", 10L))
        s.put(PhotoRec("m:2", 10L, false, "/x.jpg", false, s.get("m:2")!!.faces, 99, 5L, 1f, true))
        val r = IndexStore(f).apply { ensureLoaded() }
        assertEquals(3, r.size)
        assertEquals(99L, r.get("m:2")!!.size)
        assertTrue(r.get("m:1")!!.faces[0].emb.contentEquals(unit(1)))
    }

    private fun item(key: String, hash: Long, size: Long = 1000, aspect: Float = 1.33f, hidden: Boolean = false, path: String = "/storage/emulated/0/Pictures/$key.jpg", modified: Long = 1) =
        DupItem(key, path, size, hash, aspect, hidden, modified)

    @Test fun dHashBits() {
        val rising = IntArray(72) { (it % 9) * 10 }     // brighter to the right: no bits set
        val falling = IntArray(72) { 100 - (it % 9) * 10 } // darker to the right: all bits set
        assertEquals(0L, Dupes.dHash(rising))
        assertEquals(-1L, Dupes.dHash(falling))
        assertEquals(64, Dupes.distance(0L, -1L))
    }

    @Test fun similarGrouping() {
        val base = 0x0F0F_1234_5678_9ABCL
        val items = listOf(
            item("a", base, size = 3_000_000, path = "/storage/emulated/0/DCIM/Camera/a.jpg"),
            item("b", base xor 0b111, size = 200_000),                     // WhatsApp copy, 3 bits off
            item("c", base xor 0b11, size = 150_000, hidden = true),        // hidden copy
            item("d", base, aspect = 0.75f),                                 // same hash, different shape
            item("e", base.inv()),                                           // unrelated
            item("f", base, aspect = 0f),                                    // no fingerprint
        )
        val g = Dupes.similarGroups(items, 4)
        assertEquals(1, g.size)
        assertEquals(setOf("a", "b", "c"), g[0].items.map { it.key }.toSet())
        assertEquals("a", g[0].keep.key)
        assertEquals(350_000L, g[0].reclaimBytes)
        assertTrue(Dupes.similarGroups(items, 0).isEmpty())
    }

    @Test fun exactGrouping() {
        val items = listOf(item("x", 1, size = 500), item("y", 2, size = 500, hidden = true), item("z", 3, size = 500), item("w", 4, size = 777))
        val cands = Dupes.sameSizeCandidates(items)
        assertEquals(setOf("x", "y", "z"), cands.map { it.key }.toSet())
        val hashes = mapOf("x" to "H1", "y" to "H1", "z" to "H2")
        val g = Dupes.exactGroups(cands) { hashes[it.key] }
        assertEquals(1, g.size)
        assertEquals("x", g[0].keep.key) // gallery copy kept over hidden
        assertEquals(listOf("y"), g[0].extras.map { it.key })
    }

    @Test fun progressMath() {
        val p = ScanProgress(Phase.SCANNING, total = 1000, done = 400, doneAtStart = 100, startedAt = 0L)
        assertEquals(40, p.percent)
        assertEquals(10.0, p.speed(30_000L), 1e-9)
        assertEquals(60L, p.etaSeconds(30_000L))
        assertEquals("about 2 min left", formatEta(60))
        assertEquals("estimating time", formatEta(null))
    }
}
