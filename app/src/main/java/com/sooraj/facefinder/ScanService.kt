package com.sooraj.facefinder

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Live scan status, shared by the service, the notification and the screens. */
object ScanState {
    val progress = MutableStateFlow(ScanProgress())
}

/**
 * Builds the face index in a foreground service, so it keeps going when the app is swiped away
 * (stopWithTask=false in the manifest) and while the screen is off (partial wake lock).
 * The notification shows progress, speed, time left and a Stop button, and cannot be cleared while running.
 * If Android kills the process anyway, START_STICKY plus Prefs.scanWanted let it resume where it stopped,
 * and opening the app also resumes it. Photos already in the index are never scanned twice.
 */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private var scanJob: Job? = null
    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val app: FaceFinderApp get() = application as FaceFinderApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            app.prefs.scanWanted = false
            if (scanJob?.isActive == true) scanJob?.cancel() else shutdown()
            return START_NOT_STICKY
        }
        // intent == null means Android restarted us after killing the process.
        if (intent == null && !app.prefs.scanWanted) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (scanJob?.isActive != true) {
            app.prefs.scanWanted = true
            scanJob = scope.launch { scan() }
        }
        return START_STICKY
    }

    private fun enterForeground(): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(ScanState.progress.value), type)
        true
    } catch (e: Exception) {
        // Android 12+ refuses to start a foreground service from the background in some cases.
        // The scan then resumes the next time the app is opened.
        false
    }

    private suspend fun scan() {
        val prefs = app.prefs
        val index = app.index
        acquireWakeLock()
        tickerJob = scope.launch {
            while (isActive) {
                postProgress()
                delay(1000)
            }
        }
        var outcome = Phase.FINISHED
        try {
            ScanState.progress.value = ScanProgress(Phase.LISTING, message = "Loading index", startedAt = now())
            index.ensureLoaded()

            ScanState.progress.update { it.copy(message = "Listing gallery photos") }
            val gallery = queryGallery(contentResolver)

            val job = currentCoroutineContext().job
            val hidden = if (prefs.includeHidden) {
                ScanState.progress.update { it.copy(message = "Searching hidden folders") }
                walkHiddenImages(gallery.mapTo(HashSet()) { it.path }, { !job.isActive }) { folder ->
                    ScanState.progress.update { it.copy(current = folder) }
                }
            } else emptyList()

            val all = gallery + hidden
            index.retainOnly(all.mapTo(HashSet()) { it.key })
            // Full scan for new or changed photos; a quick fingerprint-only pass for photos indexed
            // before duplicate detection existed.
            val todo = ArrayList<Work>()
            for (item in all) {
                when {
                    index.needs(item.key, item.modified) -> todo += Work(item, full = true)
                    index.needsHash(item.key, item.modified) -> todo += Work(item, full = false)
                }
            }
            val already = all.size - todo.size
            ScanState.progress.value = ScanProgress(
                phase = Phase.SCANNING,
                total = all.size,
                done = already,
                doneAtStart = already,
                faces = index.faceCount(),
                galleryCount = gallery.size,
                hiddenCount = hidden.size,
                startedAt = now(),
            )

            if (todo.isNotEmpty()) {
                val thorough = prefs.thorough
                val queue = Channel<Work>(capacity = 32)
                coroutineScope {
                    launch {
                        for (w in todo) queue.send(w)
                        queue.close()
                    }
                    repeat(WORKERS) {
                        launch {
                            FaceEngine(app, thorough, threads = 2).use { engine ->
                                for (w in queue) {
                                    val item = w.item
                                    val rec = if (w.full) analyze(engine, item) else fingerprintOnly(item)
                                    index.put(rec)
                                    ScanState.progress.update {
                                        it.copy(
                                            done = it.done + 1,
                                            failed = it.failed + (if (rec.failed) 1 else 0),
                                            faces = it.faces + (if (w.full) rec.faces.size else 0),
                                            current = item.path.substringAfterLast('/'),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            index.compactIfNeeded()
            prefs.scanWanted = false
        } catch (e: CancellationException) {
            outcome = Phase.STOPPED
            throw e
        } catch (e: Exception) {
            outcome = Phase.ERROR
            ScanState.progress.update { it.copy(message = "Scan error: ${e.message ?: e.javaClass.simpleName}") }
        } finally {
            index.flush()
            ScanState.progress.update { it.copy(phase = outcome, current = "") }
            tickerJob?.cancel()
            if (outcome == Phase.FINISHED) notifyFinished(ScanState.progress.value)
            main.post { shutdown() }
        }
    }

    private class Work(val item: PhotoItem, val full: Boolean)

    private class Scanned(val faces: List<FaceRec>, val dhash: Long, val aspect: Float)

    private suspend fun analyze(engine: FaceEngine, item: PhotoItem): PhotoRec {
        val r = withTimeoutOrNull(ITEM_TIMEOUT_MS) {
            try {
                val bmp = decodeKey(contentResolver, item.key, MAX_SIDE)
                val (dhash, aspect) = try {
                    fingerprint(bmp)
                } catch (e: Exception) {
                    0L to 0f
                }
                Scanned(engine.detect(bmp).map { FaceRec(it.box, it.embedding) }, dhash, aspect)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                null // unreadable, corrupt or too large: mark failed, keep going
            }
        }
        return PhotoRec(
            item.key, item.modified, item.hidden, item.path, r == null, r?.faces ?: emptyList(),
            size = item.size, dhash = r?.dhash ?: 0L, aspect = r?.aspect ?: 0f, hashed = true,
        )
    }

    /** Adds the duplicate fingerprint to a photo that already has its faces indexed. */
    private suspend fun fingerprintOnly(item: PhotoItem): PhotoRec {
        val prev = app.index.get(item.key)
        val fp = withTimeoutOrNull(ITEM_TIMEOUT_MS) {
            try {
                fingerprint(decodeKey(contentResolver, item.key, 256))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                null
            }
        }
        return PhotoRec(
            item.key, item.modified, item.hidden, item.path, prev?.failed ?: false, prev?.faces ?: emptyList(),
            size = item.size, dhash = fp?.first ?: 0L, aspect = fp?.second ?: 0f, hashed = true,
        )
    }

    // ---------------- notification ----------------

    private fun postProgress() {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(ScanState.progress.value))
    }

    private fun buildNotification(p: ScanProgress): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, ScanService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val t = now()
        val (title, text) = when (p.phase) {
            Phase.SCANNING -> "Scanning faces: ${p.percent}%" to
                "${p.done} of ${p.total} photos, ${formatSpeed(p.speed(t))}, ${formatEta(p.etaSeconds(t))}"
            Phase.LISTING -> "Preparing face scan" to p.message.ifEmpty { "Listing photos" }
            else -> "Face Finder" to "Starting"
        }
        return NotificationCompat.Builder(this, FaceFinderApp.CHANNEL_SCAN)
            .setSmallIcon(R.drawable.ic_stat_face)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setProgress(maxOf(p.total, 1), p.done, p.phase != Phase.SCANNING)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Stop scan", stop)
            .build()
    }

    private fun notifyFinished(p: ScanProgress) {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, FaceFinderApp.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_face)
            .setContentTitle("Face scan complete")
            .setContentText("${p.total} photos, ${p.faces} faces indexed. Tap to see matches.")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_ID, n)
    }

    // ---------------- lifecycle ----------------

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FaceFinder:scan").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MAX_MS)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: RuntimeException) {
        }
        wakeLock = null
    }

    private fun shutdown() {
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        const val ACTION_START = "com.sooraj.facefinder.START"
        const val ACTION_STOP = "com.sooraj.facefinder.STOP"
        private const val NOTIF_ID = 41
        private const val DONE_ID = 42
        private const val WORKERS = 3
        private const val MAX_SIDE = 1600
        private const val ITEM_TIMEOUT_MS = 30_000L
        private const val WAKE_LOCK_MAX_MS = 10L * 60 * 60 * 1000
    }
}
