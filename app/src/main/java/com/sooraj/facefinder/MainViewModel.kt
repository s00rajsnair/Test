package com.sooraj.facefinder

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Busy(val label: String, val done: Int, val total: Int, val cancellable: Boolean)

/** A photo with several faces: the user taps the one that is the person. */
class FacePick(val faces: List<DetectedFace>)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FaceFinderApp
    private val prefs = app.prefs
    private val index = app.index
    private val refStore = RefStore(File(app.filesDir, "refs"))
    private var engine: FaceEngine? = null
    private val engineLock = Mutex()

    // setup and permissions
    var perms by mutableStateOf(readPerms(app)); private set
    var resumeTick by mutableIntStateOf(0); private set
    var setupDone by mutableStateOf(prefs.setupDone); private set
    var backgroundVisited by mutableStateOf(prefs.backgroundSettingsVisited); private set

    // navigation: 0 person, 1 scan, 2 results
    var tab by mutableIntStateOf(0)

    // person (input)
    val refs = mutableStateListOf<RefFace>()
    var facePick by mutableStateOf<FacePick?>(null); private set
    private val pickQueue = ArrayDeque<FacePick>()

    // scan settings and library numbers
    var includeHidden by mutableStateOf(prefs.includeHidden); private set
    var thorough by mutableStateOf(prefs.thorough); private set
    var indexed by mutableIntStateOf(0); private set
    var facesIndexed by mutableIntStateOf(0); private set
    var hiddenIndexed by mutableIntStateOf(0); private set
    var galleryCount by mutableIntStateOf(0); private set
    var newPhotos by mutableIntStateOf(0); private set
    var indexReady by mutableStateOf(false); private set
    val progress = ScanState.progress

    // results (output)
    var threshold by mutableFloatStateOf(prefs.threshold); private set
    var filter by mutableIntStateOf(0) // 0 all, 1 gallery, 2 hidden
    var matches by mutableStateOf<List<Match>>(emptyList()); private set
    private val excluded = prefs.excluded.toMutableSet()
    val selected = mutableStateListOf<String>()

    // feedback
    var busy by mutableStateOf<Busy?>(null); private set
    var message by mutableStateOf<String?>(null); private set
    var deleteRequest by mutableStateOf<IntentSenderRequest?>(null); private set
    private val systemDeleteQueue = ArrayDeque<List<String>>()
    private var systemDeleteInFlight: List<String> = emptyList()
    private var busyJob: Job? = null
    private var recomputeJob: Job? = null

    init {
        viewModelScope.launch {
            val loadedRefs = withContext(Dispatchers.IO) {
                index.ensureLoaded()
                refStore.load()
            }
            refs.addAll(loadedRefs)
            indexReady = true
            refreshCounts()
            recompute()
            refreshLibrary()
            if (prefs.scanWanted && !progress.value.running && perms.photos != PhotoAccess.NONE) startScan()
        }
        // Keep results live while the scan runs (re-score every few seconds, and once at the end).
        viewModelScope.launch {
            var last = 0L
            var lastPhase = Phase.IDLE
            progress.collect { p ->
                val now = SystemClock.elapsedRealtime()
                val phaseChanged = p.phase != lastPhase
                lastPhase = p.phase
                if (indexReady && (phaseChanged || now - last > 3000)) {
                    last = now
                    refreshCounts()
                    recompute()
                    if (phaseChanged && !p.running) refreshLibrary()
                }
            }
        }
    }

    fun onResume() {
        perms = readPerms(app)
        resumeTick++
        if (indexReady && !progress.value.running) refreshLibrary()
    }

    fun refreshPerms() {
        perms = readPerms(app)
    }

    fun finishSetup() {
        prefs.setupDone = true
        setupDone = true
        perms = readPerms(app)
        // Start building the index right away, so it is ready by the time the person is added.
        if (index.size == 0 && !progress.value.running) startScan()
    }

    fun markBackgroundVisited() {
        prefs.backgroundSettingsVisited = true
        backgroundVisited = true
    }

    fun clearMessage() {
        message = null
    }

    private fun refreshCounts() {
        indexed = index.size
        var f = 0
        var h = 0
        for (r in index.all()) {
            f += r.faces.size
            if (r.hidden) h++
        }
        facesIndexed = f
        hiddenIndexed = h
    }

    /** Counts gallery photos and how many are not indexed yet (cheap, no hidden-folder walk). */
    private fun refreshLibrary() {
        if (perms.photos == PhotoAccess.NONE) return
        viewModelScope.launch {
            val (total, fresh) = withContext(Dispatchers.IO) {
                try {
                    val g = queryGallery(app.contentResolver)
                    g.size to g.count { index.needs(it.key, it.modified) }
                } catch (e: Exception) {
                    0 to 0
                }
            }
            galleryCount = total
            newPhotos = fresh
        }
    }

    // ---------------- scanning ----------------

    fun startScan() {
        if (perms.photos == PhotoAccess.NONE) {
            message = "Allow photo access first."
            return
        }
        val i = Intent(app, ScanService::class.java).setAction(ScanService.ACTION_START)
        try {
            ContextCompat.startForegroundService(app, i)
        } catch (e: Exception) {
            message = "Could not start the scan: ${e.message}"
        }
    }

    fun stopScan() {
        prefs.scanWanted = false
        try {
            app.startService(Intent(app, ScanService::class.java).setAction(ScanService.ACTION_STOP))
        } catch (e: Exception) {
        }
    }

    fun rebuildIndex() {
        if (progress.value.running) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { index.clear() }
            refreshCounts()
            matches = emptyList()
            selected.clear()
            startScan()
        }
    }

    fun updateIncludeHidden(v: Boolean) {
        includeHidden = v
        prefs.includeHidden = v
    }

    fun updateThorough(v: Boolean) {
        thorough = v
        prefs.thorough = v
    }

    // ---------------- person ----------------

    private suspend fun engine(): FaceEngine = engineLock.withLock {
        engine ?: withContext(Dispatchers.IO) { FaceEngine(app, thorough = true, threads = 4) }.also { engine = it }
    }

    fun addReferencePhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        runBusy("Finding faces", uris.size, cancellable = false) { report ->
            val eng = engine()
            var noFace = 0
            uris.forEachIndexed { i, uri ->
                val found = try {
                    eng.detect(decodeUri(app.contentResolver, uri, 2048), withCrops = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                when {
                    found.isEmpty() -> noFace++
                    found.size == 1 -> addRef(found[0].crop!!, found[0].embedding)
                    else -> withContext(Dispatchers.Main) { pickQueue.addLast(FacePick(found)) }
                }
                report(i + 1)
            }
            withContext(Dispatchers.Main) {
                if (noFace > 0) message = "No clear face found in $noFace photo${if (noFace > 1) "s" else ""}."
                showNextPick()
            }
        }
    }

    private fun showNextPick() {
        facePick = pickQueue.removeFirstOrNull()
    }

    fun pickFace(face: DetectedFace) {
        facePick = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) { addRef(face.crop!!, face.embedding) }
            showNextPick()
        }
    }

    fun skipFacePick() = showNextPick()

    /** Saves a reference face. Safe to call from any dispatcher. */
    private suspend fun addRef(crop: Bitmap, emb: FloatArray) {
        val id = UUID.randomUUID().toString()
        val file = refStore.fileFor(id)
        withContext(Dispatchers.IO) { file.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
        withContext(Dispatchers.Main) {
            refs.add(RefFace(id, file, emb))
            saveRefsAndRescore()
        }
    }

    fun removeRef(ref: RefFace) {
        refs.remove(ref)
        viewModelScope.launch(Dispatchers.IO) { ref.file.delete() }
        saveRefsAndRescore()
    }

    fun clearPerson() {
        val old = refs.toList()
        refs.clear()
        excluded.clear()
        prefs.excluded = emptySet()
        selected.clear()
        viewModelScope.launch(Dispatchers.IO) { old.forEach { it.file.delete() } }
        saveRefsAndRescore()
    }

    private fun saveRefsAndRescore() {
        val snapshot = refs.toList()
        viewModelScope.launch(Dispatchers.IO) { refStore.save(snapshot) }
        recompute()
    }

    /** Uses a confirmed match as another reference photo, which helps find more photos of the same person. */
    fun addMatchAsReference(m: Match) {
        runBusy("Adding reference", 1, cancellable = false) { report ->
            val rec = index.get(m.key) ?: return@runBusy
            val face = rec.faces.getOrNull(m.face) ?: return@runBusy
            val bmp = decodeKey(app.contentResolver, m.key, 2048)
            addRef(cropBox(bmp, face.box), face.emb)
            report(1)
            withContext(Dispatchers.Main) { message = "Added as a reference photo." }
        }
    }

    private fun cropBox(bmp: Bitmap, box: FloatArray): Bitmap {
        val l = box[0] * bmp.width
        val t = box[1] * bmp.height
        val r = box[2] * bmp.width
        val b = box[3] * bmp.height
        val side = max(r - l, b - t) * 1.25f
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        val x0 = (cx - side / 2).roundToInt().coerceIn(0, bmp.width - 1)
        val y0 = (cy - side / 2).roundToInt().coerceIn(0, bmp.height - 1)
        val w = min(side.roundToInt(), bmp.width - x0).coerceAtLeast(1)
        val h = min(side.roundToInt(), bmp.height - y0).coerceAtLeast(1)
        val crop = Bitmap.createBitmap(bmp, x0, y0, w, h)
        return Bitmap.createScaledBitmap(crop, 256, (256f * h / w).roundToInt().coerceAtLeast(1), true)
    }

    // ---------------- results ----------------

    fun updateThreshold(v: Float) {
        threshold = v
        prefs.threshold = v
    }

    fun visibleMatches(): List<Match> = matches.filter {
        it.score >= threshold && when (filter) {
            1 -> !it.hidden
            2 -> it.hidden
            else -> true
        }
    }

    private fun recompute() {
        val r = refs.map { it.emb }
        val ex = excluded.toSet()
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            val list = withContext(Dispatchers.Default) {
                Matcher.score(r, index.all()).filter { it.key !in ex }
            }
            matches = list
            val keys = list.mapTo(HashSet()) { it.key }
            selected.retainAll(keys)
        }
    }

    fun toggle(key: String) {
        if (key in selected) selected.remove(key) else selected.add(key)
    }

    fun selectAll(keys: List<String>) {
        selected.clear()
        selected.addAll(keys)
    }

    fun clearSelection() = selected.clear()

    /** "Not this person": hides these photos from the results until the person is cleared. */
    fun exclude(keys: Collection<String>) {
        val set = keys.toSet()
        excluded.addAll(set)
        prefs.excluded = excluded.toSet()
        matches = matches.filter { it.key !in set }
        selected.removeAll { it in set }
    }

    private fun targets(keys: Collection<String>): List<Target> {
        val set = keys.toSet()
        return matches.filter { it.key in set }.map { Target(it.key, it.path) }
    }

    fun delete(keys: Collection<String>) {
        val list = targets(keys)
        if (list.isEmpty()) return
        runBusy("Deleting", list.size, cancellable = false) { report ->
            val res = Actions.delete(app, list, report)
            index.remove(res.deleted)
            withContext(Dispatchers.Main) {
                removeFromResults(res.deleted)
                if (res.needSystemConfirm.isNotEmpty()) {
                    res.needSystemConfirm.chunked(SYSTEM_DELETE_BATCH).forEach { systemDeleteQueue.addLast(it) }
                    nextSystemDelete()
                } else {
                    message = "Deleted ${res.deleted.size} photo${if (res.deleted.size == 1) "" else "s"}." +
                        if (res.failed > 0) " ${res.failed} hidden-folder files need All files access." else ""
                }
            }
        }
    }

    private fun removeFromResults(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val set = keys.toSet()
        matches = matches.filter { it.key !in set }
        selected.removeAll { it in set }
        refreshCounts()
    }

    private fun nextSystemDelete() {
        val batch = systemDeleteQueue.removeFirstOrNull() ?: run {
            systemDeleteInFlight = emptyList()
            return
        }
        systemDeleteInFlight = batch
        val pi = MediaStore.createDeleteRequest(app.contentResolver, batch.map { uriForKey(it) })
        deleteRequest = IntentSenderRequest.Builder(pi.intentSender).build()
    }

    fun takeDeleteRequest(): IntentSenderRequest? {
        val r = deleteRequest
        deleteRequest = null
        return r
    }

    fun onSystemDeleteResult(confirmed: Boolean) {
        if (!confirmed) {
            systemDeleteQueue.clear()
            systemDeleteInFlight = emptyList()
            message = "Delete cancelled."
            return
        }
        val done = systemDeleteInFlight
        viewModelScope.launch(Dispatchers.IO) { index.remove(done) }
        removeFromResults(done)
        if (systemDeleteQueue.isEmpty()) message = "Deleted."
        nextSystemDelete()
    }

    fun copy(keys: Collection<String>, folder: String) {
        val list = targets(keys)
        if (list.isEmpty()) return
        runBusy("Copying", list.size) { report ->
            val n = Actions.copyToFolder(app, list, folder, report)
            withContext(Dispatchers.Main) { message = "Copied $n photos to Pictures/Face Finder/$folder." }
        }
    }

    fun export(keys: Collection<String>, dest: Uri) {
        val list = targets(keys)
        if (list.isEmpty()) return
        runBusy("Exporting", list.size) { report ->
            val n = Actions.exportZip(app, list, dest, report)
            withContext(Dispatchers.Main) { message = "Exported $n photos to the zip file." }
        }
    }

    fun shareIntent(keys: Collection<String>): Intent? {
        val list = targets(keys)
        if (list.size > Actions.MAX_SHARE) {
            message = "Sharing the first ${Actions.MAX_SHARE}. Use Export for more."
        }
        return Actions.shareIntent(app, list)
    }

    // ---------------- busy work ----------------

    private fun runBusy(
        label: String,
        total: Int,
        cancellable: Boolean = true,
        block: suspend (report: suspend (Int) -> Unit) -> Unit,
    ) {
        if (busy != null) return
        busy = Busy(label, 0, total, cancellable)
        busyJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    block { done -> withContext(Dispatchers.Main) { busy = busy?.copy(done = done) } }
                }
            } catch (e: CancellationException) {
                message = "$label stopped."
            } catch (e: Exception) {
                message = "$label failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = null
            }
        }
    }

    fun cancelBusy() {
        if (busy?.cancellable == true) busyJob?.cancel()
    }

    override fun onCleared() {
        engine?.close()
        engine = null
        super.onCleared()
    }

    companion object {
        private const val SYSTEM_DELETE_BATCH = 300
    }
}
