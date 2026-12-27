package com.sooraj.facefinder

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class FaceFinderApp : Application() {
    lateinit var prefs: Prefs
        private set

    /** One index per process, shared by the scan service and the screens. */
    val index: IndexStore by lazy { IndexStore(File(filesDir, "face_index.bin")) }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SCAN, "Scan progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows the running face scan with a progress bar and a stop button"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Scan finished", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Tells you when a scan is complete"
            }
        )
    }

    companion object {
        const val CHANNEL_SCAN = "scan_progress"
        const val CHANNEL_DONE = "scan_done"
    }
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("facefinder", Context.MODE_PRIVATE)

    var threshold: Float
        get() = sp.getFloat("threshold", Matcher.DEFAULT_THRESHOLD)
        set(v) = sp.edit().putFloat("threshold", v).apply()

    var includeHidden: Boolean
        get() = sp.getBoolean("includeHidden", true)
        set(v) = sp.edit().putBoolean("includeHidden", v).apply()

    var thorough: Boolean
        get() = sp.getBoolean("thorough", true)
        set(v) = sp.edit().putBoolean("thorough", v).apply()

    /** True while the user wants a scan to run; lets it resume after the phone or Android kills it. */
    var scanWanted: Boolean
        get() = sp.getBoolean("scanWanted", false)
        set(v) {
            sp.edit().putBoolean("scanWanted", v).commit()
        }

    var setupDone: Boolean
        get() = sp.getBoolean("setupDone", false)
        set(v) = sp.edit().putBoolean("setupDone", v).apply()

    var backgroundSettingsVisited: Boolean
        get() = sp.getBoolean("bgVisited", false)
        set(v) = sp.edit().putBoolean("bgVisited", v).apply()

    var excluded: Set<String>
        get() = sp.getStringSet("excluded", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("excluded", v).apply()
}

/** A reference face of the person being searched for: a saved crop for display and its embedding. */
class RefFace(val id: String, val file: File, val emb: FloatArray)

class RefStore(private val dir: File) {
    private val json = File(dir, "refs.json")

    init {
        dir.mkdirs()
    }

    fun fileFor(id: String) = File(dir, "$id.jpg")

    fun load(): List<RefFace> = try {
        if (!json.exists()) emptyList()
        else {
            val arr = JSONArray(json.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val e = o.getJSONArray("emb")
                if (e.length() != EMB_DIM) null
                else RefFace(o.getString("id"), fileFor(o.getString("id")), FloatArray(EMB_DIM) { e.getDouble(it).toFloat() })
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun save(refs: List<RefFace>) {
        val arr = JSONArray()
        for (r in refs) {
            arr.put(JSONObject().put("id", r.id).put("emb", JSONArray().apply { r.emb.forEach { put(it.toDouble()) } }))
        }
        val tmp = File(dir, "refs.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(json)
    }
}
