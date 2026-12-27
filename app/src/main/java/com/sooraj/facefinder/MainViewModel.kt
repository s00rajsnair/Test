package com.sooraj.facefinder

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Busy(val label: String, val done: Int, val total: Int, val cancellable: Boolean)

/** A photo with several faces: the user taps the one that is the person. */
class FacePick(val profileId: String, val faces: List<DetectedFace>)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FaceFinderApp
    private val prefs = app.prefs
    private val index = app.index
    private val store = ProfileStore(File(app.filesDir, "people"))
    private var engine: FaceEngine? = null
    private val engineLock = Mutex()

    // ---------------- setup and permissions ----------------
    var perms by mutableStateOf(readPerms(app)); private set
    var resumeTick by mutableIntStateOf(0); private set
    var setupDone by mutableStateOf(prefs.setupDone); private set
    var backgroundVisited by mutableStateOf(prefs.backgroundSettingsVisited); private set

    /** Bottom tabs: 0 People, 1 Duplicates, 2 Scan. */
    var tab by mutableIntStateOf(0)

    // ---------------- people ----------------
    var profiles by mutableStateOf<List<Profile>>(emptyList()); private set
    var openProfileId by mutableStateOf<String?>(null); private set

    /** Every photo scoring above the floor for each profile, best first, without "not them" photos. */
    var matchesByProfile by mutableStateOf<Map<String, List<Match>>>(emptyMap()); private set
    var resultFilter by mutableIntStateOf(0) // 0 all, 1 gallery, 2 hidden
    val selected = mutableStateListOf<String>()
    var facePick by mutableStateOf<FacePick?>(null); private set
    private val pickQueue = ArrayDeque<FacePick>()

    val openProfile: Profile? get() = profiles.firstOrNull { it.id == openProfileId }

    // ---------------- duplicates ----------------
    var dupMode by mutableIntStateOf(0); private set // 0 exact, 1 similar
    var similarDist by mutableIntStateOf(5); private set
    var dupGroups by mutableStateOf<List<DupGroup>>(emptyList()); private set
    var dupRunning by mutableStateOf(false); private set
    var dupSearched by mutableStateOf(false); private set
    var dupProgressDone by mutableIntStateOf(0); private set
    var dupProgressTotal by mutableIntStateOf(0); private set
    val dupSelected = mutableStateListOf<String>()
    private val shaCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private var dupJob: Job? = null

    // ---------------- scan / library ----------------
    var includeHidden by mutableStateOf(prefs.includeHidden); private set
    var thorough by mutableStateOf(prefs.thorough); private set
    var indexed by mutableIntStateOf(0); private set
    var facesIndexed by mutableIntStateOf(0); private set
    var hiddenIndexed by mutableIntStateOf(0); private set
    var missingFingerprints by mutableIntStateOf(0); private set
    var galleryCount by mutableIntStateOf(0); private set
    var newPhotos by mutableIntStateOf(0); private set
    var indexReady by mutableStateOf(false); private set
    val progress = ScanState.progress

    // ---------------- feedback ----------------
    var busy by mutableStateOf<Busy?>(null); private set
    var message by mutableStateOf<String?>(null); private set
    var deleteRequest by mutableStateOf<IntentSenderRequest?>(null); private set
    private val systemDeleteQueue = ArrayDeque<List<String>>()
    private var systemDeleteInFlight: List<String> = emptyList()
    private var busyJob: Job? = null
    private var recomputeJob: Job? = null

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                index.ensureLoaded()
                if (store.exists()) store.load() else store.migrateFromV1(File(app.filesDir, "refs"), prefs)
            }
            profiles = loaded
            indexReady = true
            refreshCounts()
            recomputeAll()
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
                    recomputeAll()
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
        var miss = 0
        for (r in index.all()) {
            f += r.faces.size
            if (r.hidden) h++
            if (!r.hashed && !r.failed) miss++
        }
        facesIndexed = f
        hiddenIndexed = h
        missingFingerprints = miss
    }

    private fun refreshLibrary() {
        if (perms.photos == PhotoAccess.NONE) return
        viewModelScope.launch {
            val (total, fresh) = withContext(Dispatchers.IO) {
                try {
                    val g = queryGallery(app.contentResolver)
                    g.size to g.count { index.needs(it.key, it.modified) || index.needsHash(it.key, it.modified) }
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
        try {
            ContextCompat.startForegroundService(app, Intent(app, ScanService::class.java).setAction(ScanService.ACTION_START))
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
            matchesByProfile = emptyMap()
            dupGroups = emptyList()
            selected.clear()
            dupSelected.clear()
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

    // ---------------- profiles ----------------

    private fun saveProfiles(list: List<Profile>) {
        profiles = list
        viewModelScope.launch(Dispatchers.IO) { store.save(list) }
    }

    private fun updateProfile(id: String, change: (Profile) -> Profile) {
        saveProfiles(profiles.map { if (it.id == id) change(it) else it })
    }

    fun createProfile(name: String): String {
        val p = Profile(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "Person ${profiles.size + 1}" },
            refs = emptyList(),
            threshold = Matcher.DEFAULT_THRESHOLD,
            excluded = emptySet(),
            created = System.currentTimeMillis(),
        )
        saveProfiles(profiles + p)
        openProfile(p.id)
        return p.id
    }

    fun renameProfile(id: String, name: String) {
        if (name.isBlank()) return
        updateProfile(id) { it.copy(name = name.trim()) }
    }

    fun deleteProfile(id: String) {
        val p = profiles.firstOrNull { it.id == id } ?: return
        if (openProfileId == id) closeProfile()
        saveProfiles(profiles.filter { it.id != id })
        matchesByProfile = matchesByProfile - id
        viewModelScope.launch(Dispatchers.IO) { p.refs.forEach { it.file.delete() } }
    }

    fun openProfile(id: String) {
        openProfileId = id
        resultFilter = 0
        selected.clear()
    }

    fun closeProfile() {
        openProfileId = null
        selected.clear()
    }

    fun matchCount(p: Profile): Int = matchesByProfile[p.id]?.count { it.score >= p.threshold } ?: 0

    /** In memory while dragging; [commitThreshold] saves it when the slider is released. */
    fun updateThreshold(id: String, v: Float) {
        profiles = profiles.map { if (it.id == id) it.copy(threshold = v) else it }
    }

    fun commitThreshold() {
        saveProfiles(profiles)
    }

    fun visibleMatches(p: Profile): List<Match> = (matchesByProfile[p.id] ?: emptyList()).filter {
        it.score >= p.threshold && when (resultFilter) {
            1 -> !it.hidden
            2 -> it.hidden
            else -> true
        }
    }

    // ---------------- reference faces ----------------

    private suspend fun engine(): FaceEngine = engineLock.withLock {
        engine ?: withContext(Dispatchers.IO) { FaceEngine(app, thorough = true, threads = 4) }.also { engine = it }
    }

    fun addReferencePhotos(profileId: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        runBusy("Finding faces", uris.size, cancellable = false) { report ->
            val eng = engine()
            var noFace = 0
            for ((i, uri) in uris.withIndex()) {
                val found = try {
                    eng.detect(decodeUri(app.contentResolver, uri, 2048), withCrops = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                when {
                    found.isEmpty() -> noFace++
                    found.size == 1 -> addRef(profileId, found[0].crop!!, found[0].embedding)
                    else -> withContext(Dispatchers.Main) { pickQueue.addLast(FacePick(profileId, found)) }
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
        val pick = facePick ?: return
        facePick = null
        viewModelScope.launch {
            addRef(pick.profileId, face.crop!!, face.embedding)
            showNextPick()
        }
    }

    fun skipFacePick() = showNextPick()

    private suspend fun addRef(profileId: String, crop: Bitmap, emb: FloatArray) {
        val id = UUID.randomUUID().toString()
        val file = store.fileFor(id)
        withContext(Dispatchers.IO) { file.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
        withContext(Dispatchers.Main) {
            updateProfile(profileId) { it.copy(refs = it.refs + RefFace(id, file, emb)) }
            recompute(profileId)
        }
    }

    fun removeRef(profileId: String, ref: RefFace) {
        updateProfile(profileId) { p -> p.copy(refs = p.refs.filter { it.id != ref.id }) }
        viewModelScope.launch(Dispatchers.IO) { ref.file.delete() }
        recompute(profileId)
    }

    fun addMatchAsReference(profileId: String, m: Match) {
        runBusy("Adding reference", 1, cancellable = false) { report ->
            val rec = index.get(m.key) ?: return@runBusy
            val face = rec.faces.getOrNull(m.face) ?: return@runBusy
            val bmp = decodeKey(app.contentResolver, m.key, 2048)
            addRef(profileId, cropBox(bmp, face.box), face.emb)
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

    /** "Not them": hides these photos from this person's results. */
    fun exclude(profileId: String, keys: Collection<String>) {
        val set = keys.toSet()
        updateProfile(profileId) { it.copy(excluded = it.excluded + set) }
        matchesByProfile = matchesByProfile.mapValues { (id, list) -> if (id == profileId) list.filter { it.key !in set } else list }
        selected.removeAll { it in set }
    }

    fun resetExcluded(profileId: String) {
        updateProfile(profileId) { it.copy(excluded = emptySet()) }
        recompute(profileId)
    }

    // ---------------- scoring ----------------

    private fun scoreProfile(p: Profile): List<Match> =
        Matcher.score(p.refs.map { it.emb }, index.all()).filter { it.key !in p.excluded }

    private fun recomputeAll() {
        val snapshot = profiles
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                val out = HashMap<String, List<Match>>()
                for (p in snapshot) {
                    currentCoroutineContext().ensureActive()
                    out[p.id] = scoreProfile(p)
                }
                out
            }
            matchesByProfile = result
            pruneSelection()
        }
    }

    private fun recompute(profileId: String) {
        val p = profiles.firstOrNull { it.id == profileId } ?: return
        viewModelScope.launch {
            val list = withContext(Dispatchers.Default) { scoreProfile(p) }
            matchesByProfile = matchesByProfile + (profileId to list)
            pruneSelection()
        }
    }

    private fun pruneSelection() {
        val id = openProfileId ?: return
        val keys = matchesByProfile[id]?.mapTo(HashSet()) { it.key } ?: return
        selected.retainAll(keys)
    }

    fun toggle(key: String) {
        if (key in selected) selected.remove(key) else selected.add(key)
    }

    fun selectAll(keys: List<String>) {
        selected.clear()
        selected.addAll(keys)
    }

    fun clearSelection() = selected.clear()

    // ---------------- duplicates ----------------

    fun setDuplicateMode(mode: Int) {
        if (mode == dupMode) return
        dupJob?.cancel()
        dupMode = mode
        dupGroups = emptyList()
        dupSelected.clear()
        dupSearched = false
    }

    fun setSimilarity(dist: Int) {
        similarDist = dist
        if (dupSearched && dupMode == 1) findDuplicates()
    }

    fun findDuplicates() {
        dupJob?.cancel()
        dupJob = viewModelScope.launch {
            dupRunning = true
            dupProgressDone = 0
            dupProgressTotal = 0
            try {
                val items = withContext(Dispatchers.Default) {
                    index.all().filter { !it.failed }.map {
                        DupItem(it.key, it.path, it.size, it.dhash, it.aspect, it.hidden, it.modified)
                    }
                }
                val groups = if (dupMode == 0) {
                    val cands = Dupes.sameSizeCandidates(items)
                    dupProgressTotal = cands.size
                    val hashes = HashMap<String, String?>()
                    withContext(Dispatchers.IO) {
                        for ((i, c) in cands.withIndex()) {
                            currentCoroutineContext().ensureActive()
                            hashes[c.key] = cachedHash(c)
                            if (i % 20 == 0) withContext(Dispatchers.Main) { dupProgressDone = i }
                        }
                    }
                    dupProgressDone = cands.size
                    withContext(Dispatchers.Default) { Dupes.exactGroups(cands) { hashes[it.key] } }
                } else {
                    val d = similarDist
                    withContext(Dispatchers.Default) { Dupes.similarGroups(items, d) }
                }
                dupGroups = groups
                val keys = groups.flatMapTo(HashSet()) { g -> g.items.map { it.key } }
                dupSelected.retainAll(keys)
                dupSearched = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Duplicate search failed: ${e.message}"
            } finally {
                dupRunning = false
            }
        }
    }

    private fun cachedHash(item: DupItem): String? {
        val cached = shaCache[item.key]
        if (cached != null && cached.first == item.modified) return cached.second
        val sha = contentHash(app.contentResolver, item.key) ?: return null
        shaCache[item.key] = item.modified to sha
        return sha
    }

    fun toggleDup(key: String) {
        if (key in dupSelected) dupSelected.remove(key) else dupSelected.add(key)
    }

    /** Selects every copy except the suggested keeper in every group. */
    fun selectAllExtras() {
        dupSelected.clear()
        dupSelected.addAll(dupGroups.flatMap { g -> g.extras.map { it.key } })
    }

    /** Keeps [key] and selects the rest of its group. */
    fun keepOnly(group: DupGroup, key: String) {
        val keys = group.items.map { it.key }.toSet()
        dupSelected.removeAll { it in keys }
        dupSelected.addAll(keys.filter { it != key })
    }

    fun clearDupSelection() = dupSelected.clear()

    // ---------------- actions (shared by results and duplicates) ----------------

    private fun targets(keys: Collection<String>): List<Target> =
        keys.distinct().mapNotNull { k -> index.get(k)?.let { Target(k, it.path) } }

    fun delete(keys: Collection<String>) {
        val list = targets(keys)
        if (list.isEmpty()) return
        runBusy("Deleting", list.size, cancellable = false) { report ->
            val res = Actions.delete(app, list, report)
            index.remove(res.deleted)
            withContext(Dispatchers.Main) {
                onDeleted(res.deleted)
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

    /** Removes deleted photos from every profile's results, the duplicate groups and the selections. */
    private fun onDeleted(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val set = keys.toSet()
        matchesByProfile = matchesByProfile.mapValues { (_, list) -> list.filter { it.key !in set } }
        dupGroups = dupGroups.mapNotNull { g ->
            val left = g.items.filter { it.key !in set }
            when {
                left.size < 2 -> null
                left.size == g.items.size -> g
                else -> DupGroup(g.id, left, if (g.keep.key in set) Dupes.keeper(left) else g.keep)
            }
        }
        selected.removeAll { it in set }
        dupSelected.removeAll { it in set }
        refreshCounts()
    }

    private fun nextSystemDelete() {
        val batch = systemDeleteQueue.removeFirstOrNull()
        if (batch == null) {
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
        onDeleted(done)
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
        if (list.size > Actions.MAX_SHARE) message = "Sharing the first ${Actions.MAX_SHARE}. Use Export for more."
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
