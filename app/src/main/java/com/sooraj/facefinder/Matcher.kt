package com.sooraj.facefinder

import kotlin.math.sqrt

/** A photo whose best face resembles the person. [face] is the index of that face in the photo. */
class Match(val key: String, val score: Float, val face: Int, val hidden: Boolean, val path: String)

object Matcher {
    /** Matches at or above this are kept, so the strictness slider can filter instantly without rescoring. */
    const val FLOOR = 0.30f
    const val DEFAULT_THRESHOLD = 0.55f

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += (x * x).toDouble()
        val n = sqrt(s).toFloat().coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /**
     * Scores every photo against the reference faces (cosine similarity, embeddings are unit length).
     * A photo's score is its best face against its best reference, so one good reference photo of the
     * right angle is enough. Sorted best first.
     */
    fun score(refs: List<FloatArray>, photos: Collection<PhotoRec>, floor: Float = FLOOR): List<Match> {
        if (refs.isEmpty()) return emptyList()
        val out = ArrayList<Match>()
        for (p in photos) {
            var best = -2f
            var bestFace = -1
            for ((i, f) in p.faces.withIndex()) {
                for (r in refs) {
                    val s = dot(r, f.emb)
                    if (s > best) {
                        best = s
                        bestFace = i
                    }
                }
            }
            if (bestFace >= 0 && best >= floor) out += Match(p.key, best, bestFace, p.hidden, p.path)
        }
        out.sortByDescending { it.score }
        return out
    }
}

enum class Phase { IDLE, LISTING, SCANNING, FINISHED, STOPPED, ERROR }

data class ScanProgress(
    val phase: Phase = Phase.IDLE,
    val total: Int = 0,
    val done: Int = 0,
    val doneAtStart: Int = 0,
    val failed: Int = 0,
    val faces: Int = 0,
    val galleryCount: Int = 0,
    val hiddenCount: Int = 0,
    val startedAt: Long = 0L,
    val message: String = "",
    val current: String = "",
) {
    val running: Boolean get() = phase == Phase.LISTING || phase == Phase.SCANNING
    val percent: Int get() = if (total > 0) (done * 100L / total).toInt() else 0

    /** Photos per second since this scan started (ignores photos already indexed before it). */
    fun speed(now: Long): Double {
        val secs = (now - startedAt) / 1000.0
        val n = done - doneAtStart
        return if (secs >= 3 && n > 0) n / secs else 0.0
    }

    fun etaSeconds(now: Long): Long? {
        val s = speed(now)
        return if (s > 0) ((total - done) / s).toLong() else null
    }
}

fun formatEta(seconds: Long?): String = when {
    seconds == null -> "estimating time"
    seconds < 60 -> "under a minute left"
    seconds < 3600 -> "about ${seconds / 60 + 1} min left"
    else -> "about ${seconds / 3600} h ${(seconds % 3600) / 60} min left"
}

fun formatSpeed(perSecond: Double): String =
    if (perSecond <= 0) "measuring speed" else String.format("%.1f photos/s", perSecond)
