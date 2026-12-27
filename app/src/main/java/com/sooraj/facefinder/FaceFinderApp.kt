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

/** A reference face: a saved crop for display and its embedding. */
class RefFace(val id: String, val file: File, val emb: FloatArray)

/** One person to search for. Immutable: change it with copy(). */
data class Profile(
    val id: String,
    val name: String,
    val refs: List<RefFace>,
    val threshold: Float,
    val excluded: Set<String>,
    val created: Long,
)

/** All profiles in one JSON file (written atomically), face crops as JPEGs next to it. */
class ProfileStore(private val dir: File) {
    private val json = File(dir, "people.json")

    init {
        dir.mkdirs()
    }

    fun exists() = json.exists()

    fun fileFor(refId: String) = File(dir, "$refId.jpg")

    fun load(): List<Profile> = try {
        if (!json.exists()) emptyList()
        else {
            val arr = JSONArray(json.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val refsArr = o.optJSONArray("refs") ?: JSONArray()
                val refs = (0 until refsArr.length()).mapNotNull { j ->
                    val r = refsArr.getJSONObject(j)
                    val e = r.getJSONArray("emb")
                    if (e.length() != EMB_DIM) null
                    else RefFace(r.getString("id"), fileFor(r.getString("id")), FloatArray(EMB_DIM) { e.getDouble(it).toFloat() })
                }
                val exArr = o.optJSONArray("excluded") ?: JSONArray()
                Profile(
                    id = o.getString("id"),
                    name = o.optString("name", "Person"),
                    refs = refs,
                    threshold = o.optDouble("threshold", Matcher.DEFAULT_THRESHOLD.toDouble()).toFloat(),
                    excluded = (0 until exArr.length()).map { exArr.getString(it) }.toSet(),
                    created = o.optLong("created", 0L),
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun save(profiles: List<Profile>) {
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("threshold", p.threshold.toDouble())
                    .put("created", p.created)
                    .put("excluded", JSONArray().apply { p.excluded.forEach { put(it) } })
                    .put("refs", JSONArray().apply {
                        p.refs.forEach { r ->
                            put(JSONObject().put("id", r.id).put("emb", JSONArray().apply { r.emb.forEach { put(it.toDouble()) } }))
                        }
                    })
            )
        }
        val tmp = File(dir, "people.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(json)) {
            json.delete()
            tmp.renameTo(json)
        }
    }

    /** Version 1 had a single person: turn it into the first profile. */
    fun migrateFromV1(oldDir: File, prefs: Prefs): List<Profile> {
        val oldJson = File(oldDir, "refs.json")
        if (!oldJson.exists()) return emptyList()
        val refs = try {
            val arr = JSONArray(oldJson.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val e = o.getJSONArray("emb")
                val id = o.getString("id")
                if (e.length() != EMB_DIM) null
                else {
                    val old = File(oldDir, "$id.jpg")
                    val dest = fileFor(id)
                    if (old.exists() && !dest.exists()) old.copyTo(dest)
                    RefFace(id, dest, FloatArray(EMB_DIM) { e.getDouble(it).toFloat() })
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (refs.isEmpty()) return emptyList()
        val p = Profile(
            id = java.util.UUID.randomUUID().toString(),
            name = "Person 1",
            refs = refs,
            threshold = prefs.threshold,
            excluded = prefs.excluded,
            created = System.currentTimeMillis(),
        )
        save(listOf(p))
        return listOf(p)
    }
}
