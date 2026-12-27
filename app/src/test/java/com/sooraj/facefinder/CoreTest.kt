package com.sooraj.facefinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test fun progressMath() {
        val p = ScanProgress(Phase.SCANNING, total = 1000, done = 400, doneAtStart = 100, startedAt = 0L)
        assertEquals(40, p.percent)
        assertEquals(10.0, p.speed(30_000L), 1e-9)
        assertEquals(60L, p.etaSeconds(30_000L))
        assertEquals("about 2 min left", formatEta(60))
        assertEquals("estimating time", formatEta(null))
    }
}
