package com.sooraj.facefinder

import kotlin.math.abs
import kotlin.math.max

/** One photo as the duplicate finder sees it. */
class DupItem(
    val key: String,
    val path: String,
    val size: Long,
    val dhash: Long,
    val aspect: Float,
    val hidden: Boolean,
    val modified: Long,
)

/** A set of copies of the same photo. [keep] is the suggested copy to keep; the rest are extras. */
class DupGroup(val id: String, val items: List<DupItem>, val keep: DupItem) {
    val extras: List<DupItem> get() = items.filter { it.key != keep.key }
    val reclaimBytes: Long get() = extras.sumOf { it.size }
}

object Dupes {
    /**
     * Difference hash from a 9x8 grayscale image (row-major, 72 values). Each bit says whether a pixel
     * is brighter than its right neighbour, so it survives resizing, recompression and small edits.
     */
    fun dHash(gray: IntArray): Long {
        require(gray.size == 72) { "need 9x8 pixels" }
        var h = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (gray[y * 9 + x] > gray[y * 9 + x + 1]) h = h or (1L shl bit)
                bit++
            }
        }
        return h
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    private fun aspectClose(a: Float, b: Float): Boolean =
        abs(a - b) / max(a, b) < 0.06f

    /**
     * Groups photos whose fingerprints differ by at most [maxDist] bits out of 64 and whose shapes match.
     * 0-4 = the same photo resized or re-saved (WhatsApp copies, screenshots of it), 5-10 = near-identical
     * shots, above that = loosely similar. Single-link: A~B and B~C puts A, B, C together.
     */
    fun similarGroups(items: List<DupItem>, maxDist: Int): List<DupGroup> {
        val list = items.filter { it.aspect > 0f }
        val n = list.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        val h = LongArray(n) { list[it].dhash }
        val a = FloatArray(n) { list[it].aspect }
        for (i in 0 until n) {
            val hi = h[i]
            val ai = a[i]
            for (j in i + 1 until n) {
                if (java.lang.Long.bitCount(hi xor h[j]) <= maxDist && aspectClose(ai, a[j])) {
                    val ri = find(i)
                    val rj = find(j)
                    if (ri != rj) parent[ri] = rj
                }
            }
        }
        return (0 until n).groupBy { find(it) }.values
            .filter { it.size > 1 }
            .map { idx -> idx.map { list[it] } }
            .map { g -> DupGroup("s:" + g.minOf { it.key }, g, keeper(g)) }
            .sortedWith(compareByDescending<DupGroup> { it.items.size }.thenByDescending { it.reclaimBytes })
    }

    /** Photos that share a file size with another photo: the only ones worth content-hashing. */
    fun sameSizeCandidates(items: List<DupItem>): List<DupItem> =
        items.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }.flatten()

    /** Exact duplicates: identical content hash. [hashOf] returns null for unreadable files. */
    fun exactGroups(candidates: List<DupItem>, hashOf: (DupItem) -> String?): List<DupGroup> =
        candidates.mapNotNull { item -> hashOf(item)?.let { it to item } }
            .groupBy({ it.first }, { it.second })
            .filter { it.value.size > 1 }
            .map { (hash, g) -> DupGroup("e:$hash", g, keeper(g)) }
            .sortedWith(compareByDescending<DupGroup> { it.reclaimBytes }.thenByDescending { it.items.size })

    /**
     * The copy to keep: prefer the gallery over hidden folders, then the biggest file (highest quality),
     * then the camera folder, then the oldest (the original rather than a forwarded copy).
     */
    fun keeper(group: List<DupItem>): DupItem = group.sortedWith(
        compareBy<DupItem>({ it.hidden }, { -it.size }, { !it.path.contains("/DCIM/") }, { it.modified }, { it.key })
    ).first()
}
