package com.surfy.actionrecorder.recording

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.surfy.actionrecorder.ActionRecorderApp
import com.surfy.actionrecorder.R
import com.surfy.actionrecorder.data.AppRepository
import com.surfy.actionrecorder.ui.MainActivity
import com.surfy.actionrecorder.util.Formats
import com.surfy.actionrecorder.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.log10

/**
 * Foreground microphone service (Android 14 FGS type "microphone").
 * Records AAC 16 kHz mono 32 kbps in rolling segments (default 5 min, ADTS preferred with
 * MPEG_4/M4A fallback). Each closed segment is hashed, stored in Room and uploaded right away.
 */
class RecordingService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.surfy.actionrecorder.action.START"
        const val ACTION_STOP = "com.surfy.actionrecorder.action.STOP"
        const val EXTRA_LECTURE_ID = "lecture_id"
        const val CHANNEL_ID = NotificationHelper.CHANNEL_RECORDING
        const val NOTIFICATION_ID = 4201

        fun start(context: Context, lectureId: String) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_LECTURE_ID, lectureId)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (_: Exception) {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }

    private data class RecorderAttempt(
        val outputFormat: Int,
        val sampleRate: Int,
        val extension: String
    )

    private val attempts = listOf(
        RecorderAttempt(MediaRecorder.OutputFormat.AAC_ADTS, 16000, "aac"),
        RecorderAttempt(MediaRecorder.OutputFormat.MPEG_4, 16000, "m4a"),
        RecorderAttempt(MediaRecorder.OutputFormat.MPEG_4, 44100, "m4a")
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: AppRepository

    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    private var recorder: MediaRecorder? = null
    private var lectureId: String? = null
    private var currentIndex = -1
    private var currentFile: File? = null
    private var currentFormat = "aac"
    private var currentStartedElapsed = 0L
    private var preferredAttempt = 0
    private var segmentDurationMs = 5 * 60 * 1000L
    private var lectureStartedElapsed = 0L
    private var segmentsClosed = 0
    private var stopping = false
    private var subjectLabel = ""
    private var lectureTitle = ""
    private var lastNotifSecond = -1L
    private val saveMutex = Mutex()

    private val rotateRunnable = object : Runnable {
        override fun run() {
            if (stopping || lectureId == null) return
            rotateSegment()
        }
    }

    override fun onCreate() {
        super.onCreate()
        repo = (application as ActionRecorderApp).container.repository
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        NotificationHelper.createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> handleStart(intent.getStringExtra(EXTRA_LECTURE_ID))
            ACTION_STOP -> {
                if (lectureId == null) {
                    // Started via startForegroundService() with nothing to stop: satisfy the FGS contract.
                    startForegroundSafely("Zastavuji…", "")
                    cleanupAndStop()
                } else {
                    handleStop()
                }
            }
            else -> if (lectureId == null) {
                startForegroundSafely("Zastavuji…", "")
                cleanupAndStop()
            }
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------
    // Start
    // ------------------------------------------------------------------

    private fun startForegroundSafely(title: String, text: String): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(title, text),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        true
    } catch (_: Throwable) {
        false
    }

    private fun handleStart(id: String?) {
        if (id == null) {
            startForegroundSafely("Zastavuji…", "")
            cleanupAndStop()
            return
        }
        if (lectureId != null) return

        // Always satisfy startForegroundService() before any early exit (permission/start failure).
        if (!startForegroundSafely("Spouštím nahrávání…", "Příprava mikrofonu")) {
            val msg = "Nepodařilo se spustit foreground službu."
            serviceScope.launch {
                withContext(Dispatchers.IO) { repo.markRecordingFailed(id, msg) }
                RecordingStateHolder.fail("Nepodařilo se spustit nahrávání na pozadí.")
                stopSelf()
            }
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val msg = "Chybí oprávnění k mikrofonu. Povol mikrofon v Úvodním nastavení."
            serviceScope.launch {
                withContext(Dispatchers.IO) { repo.markRecordingFailed(id, msg) }
                RecordingStateHolder.fail(msg)
                cleanupAndStop()
            }
            return
        }

        lectureId = id
        stopping = false
        segmentsClosed = 0
        preferredAttempt = 0
        lastNotifSecond = -1L

        serviceScope.launch {
            val lecture = withContext(Dispatchers.IO) { repo.lectureDao.getById(id) }
            if (lecture == null) {
                cleanupAndStop()
                return@launch
            }
            // Stop was requested while we were still loading the lecture.
            if (stopping || lectureId != id) return@launch
            subjectLabel = lecture.subjectName.ifBlank { "Přednáška" }
            lectureTitle = lecture.title.ifBlank { "Nahrávka" }
            val settings = repo.settings.snapshot()
            segmentDurationMs = settings.segmentMinutes.coerceIn(1, 30) * 60_000L
            val maxIndex = withContext(Dispatchers.IO) { repo.segmentDao.maxIndex(id) }
            val firstIndex = (maxIndex ?: -1) + 1

            acquireWakeLock()
            registerAudioCallback()
            lectureStartedElapsed = SystemClock.elapsedRealtime()

            if (!startSegment(firstIndex)) {
                val msg = "Nepodařilo se spustit mikrofon. Zkontroluj oprávnění a jestli ho nepoužívá jiná aplikace."
                withContext(Dispatchers.IO) { repo.markRecordingFailed(id, msg) }
                RecordingStateHolder.fail(msg)
                cleanupAndStop()
                return@launch
            }
            RecordingStateHolder.start(id, firstIndex, segmentDurationMs, lectureStartedElapsed)
            startTicker()
            updateNotification(force = true)
        }
    }

    // ------------------------------------------------------------------
    // MediaRecorder segment handling
    // ------------------------------------------------------------------

    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

    /** Opens the microphone for [index], trying ADTS first and falling back to MPEG_4/M4A. */
    private fun startSegment(index: Int): Boolean {
        val id = lectureId ?: return false
        val dir = repo.recordingsDir(id)
        if (!dir.exists()) dir.mkdirs()
        var lastError: Throwable? = null

        for (attemptIdx in preferredAttempt until attempts.size) {
            val attempt = attempts[attemptIdx]
            val file = File(dir, String.format(Locale.US, "segment-%03d.%s", index, attempt.extension))
            runCatching { if (file.exists()) file.delete() }
            val rec = newRecorder()
            try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(attempt.outputFormat)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(attempt.sampleRate)
                rec.setAudioEncodingBitRate(32000)
                rec.setAudioChannels(1)
                rec.setOutputFile(file.absolutePath)
                rec.prepare()
                rec.start()

                recorder = rec
                currentIndex = index
                currentFile = file
                currentFormat = attempt.extension
                currentStartedElapsed = SystemClock.elapsedRealtime()
                preferredAttempt = attemptIdx
                mainHandler.removeCallbacks(rotateRunnable)
                mainHandler.postDelayed(rotateRunnable, segmentDurationMs)
                RecordingStateHolder.onSegmentStarted(index, segmentDurationMs)
                return true
            } catch (t: Throwable) {
                lastError = t
                runCatching { rec.reset() }
                runCatching { rec.release() }
                runCatching { file.delete() }
            }
        }
        RecordingStateHolder.update {
            it.copy(warning = "Mikrofon se nepodařilo otevřít: ${lastError?.message ?: "neznámá chyba"}")
        }
        return false
    }

    private fun stopRecorderSafely() {
        val rec = recorder
        recorder = null
        if (rec != null) {
            try {
                rec.stop()
            } catch (_: Throwable) {
                // Too short / no valid audio data; for ADTS the file is still usable.
            }
            runCatching { rec.reset() }
            runCatching { rec.release() }
        }
    }

    private fun rotateSegment() {
        val id = lectureId ?: return
        if (stopping) return
        val oldFile = currentFile ?: return
        val oldIndex = currentIndex
        val oldFormat = currentFormat
        val oldStarted = currentStartedElapsed
        val durationMs = (SystemClock.elapsedRealtime() - oldStarted).coerceAtLeast(0)

        stopRecorderSafely()
        currentFile = null
        segmentsClosed += 1

        val nextIndex = oldIndex + 1
        val ok = startSegment(nextIndex)
        if (!ok) {
            val msg = "Nahrávání přerušeno: nepodařilo se spustit další segment mikrofonu."
            RecordingStateHolder.fail(msg)
            serviceScope.launch {
                withContext(Dispatchers.IO) {
                    saveAndQueue(id, oldIndex, oldFile, oldFormat, durationMs)
                    repo.markRecordingFailed(id, msg)
                }
                cleanupAndStop()
            }
            return
        }

        serviceScope.launch {
            withContext(Dispatchers.IO) { saveAndQueue(id, oldIndex, oldFile, oldFormat, durationMs) }
        }
        updateNotification(force = true)
    }

    private suspend fun saveAndQueue(id: String, index: Int, file: File, format: String, durationMs: Long) {
        saveMutex.withLock {
            repo.saveFinalizedSegment(id, index, file, format, durationMs)
            repo.enqueueSegmentUpload(id, index)
        }
    }

    // ------------------------------------------------------------------
    // Stop
    // ------------------------------------------------------------------

    private fun handleStop() {
        val id = lectureId
        if (id == null) {
            cleanupAndStop()
            return
        }
        if (stopping) return
        stopping = true
        mainHandler.removeCallbacks(rotateRunnable)

        val oldFile = currentFile
        val oldIndex = currentIndex
        val oldFormat = currentFormat
        val segDuration = (SystemClock.elapsedRealtime() - currentStartedElapsed).coerceAtLeast(0)
        stopRecorderSafely()
        currentFile = null

        val totalDurationSec = ((SystemClock.elapsedRealtime() - lectureStartedElapsed) / 1000).coerceAtLeast(0)
        tickerJob?.cancel()
        tickerJob = null
        unregisterAudioCallback()
        releaseWakeLock()
        // Keep active=true (stopping=true) until the final segment is saved so the UI cannot
        // start a second recording that the service would silently ignore.
        RecordingStateHolder.beginStopping()

        serviceScope.launch {
            withContext(Dispatchers.IO) {
                saveMutex.withLock {
                    if (oldFile != null && oldFile.exists() && oldFile.length() > 0) {
                        repo.saveFinalizedSegment(id, oldIndex, oldFile, oldFormat, segDuration)
                        repo.enqueueSegmentUpload(id, oldIndex)
                    }
                    val count = repo.segmentDao.getByLecture(id).size
                    if (count == 0) {
                        repo.markRecordingFailed(id, "Nahrávka neobsahuje žádný audio segment.")
                    } else {
                        repo.markRecordingStopped(id, totalDurationSec)
                        repo.enqueueCompleteIfReady(id)
                    }
                }
            }
            RecordingStateHolder.reset()
            cleanupAndStop()
        }
    }

    private fun cleanupAndStop() {
        mainHandler.removeCallbacks(rotateRunnable)
        stopRecorderSafely()
        tickerJob?.cancel()
        tickerJob = null
        unregisterAudioCallback()
        releaseWakeLock()
        lectureId = null
        stopping = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(rotateRunnable)
        tickerJob?.cancel()
        val orphanId = lectureId
        // Unexpected destroy (or a cancelled stop): stop the encoder so the file is finalized and
        // mark the lecture interrupted if it was not finalized yet.
        if (recorder != null) stopRecorderSafely()
        unregisterAudioCallback()
        releaseWakeLock()
        if (orphanId != null) {
            val app = application as? ActionRecorderApp
            app?.container?.applicationScope?.launch(Dispatchers.IO) {
                runCatching {
                    val lec = repo.lectureDao.getById(orphanId) ?: return@launch
                    if (lec.status == "recording") {
                        repo.recoverLectureFiles(lec)
                        repo.lectureDao.setStatus(
                            orphanId,
                            "interrupted",
                            "Nahrávání bylo přerušeno. Můžeš nahrávku obnovit a odeslat, nebo ji zahodit.",
                            System.currentTimeMillis()
                        )
                    }
                }
            }
        }
        if (RecordingStateHolder.state.value.active) RecordingStateHolder.reset()
        serviceScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Ticker, battery, level, audio callback
    // ------------------------------------------------------------------

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            while (isActive) {
                val rec = recorder
                val level = if (rec != null) {
                    val amp = runCatching { rec.maxAmplitude }.getOrDefault(0)
                    amplitudeToLevel(amp)
                } else 0f
                val elapsed = SystemClock.elapsedRealtime() - lectureStartedElapsed
                val (batteryLevel, batteryLow) = readBattery()
                RecordingStateHolder.update {
                    it.copy(
                        elapsedMs = elapsed,
                        level = level,
                        batteryLevel = batteryLevel,
                        batteryLow = batteryLow
                    )
                }
                updateNotification(force = false)
                delay(100)
            }
        }
    }

    private fun amplitudeToLevel(amp: Int): Float {
        if (amp <= 0) return 0f
        val db = 20.0 * log10(amp / 32767.0)
        return ((db + 60.0) / 60.0).coerceIn(0.0, 1.0).toFloat()
    }

    private fun readBattery(): Pair<Int?, Boolean> {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val capacity = runCatching {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        }.getOrDefault(-1)
        val level = if (capacity in 0..100) capacity else null
        val charging = runCatching { bm?.isCharging ?: false }.getOrDefault(false)
        val low = level != null && level <= 20 && !charging
        return level to low
    }

    private fun registerAudioCallback() {
        val am = audioManager ?: return
        val initialSilenced = runCatching {
            am.getActiveRecordingConfigurations().any { it.isClientSilenced }
        }.getOrDefault(false)
        RecordingStateHolder.setMicSilenced(initialSilenced)
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val silenced = configs.any { it.isClientSilenced }
                RecordingStateHolder.setMicSilenced(silenced)
            }
        }
        recordingCallback = cb
        runCatching { am.registerAudioRecordingCallback(cb, Handler(Looper.getMainLooper())) }
    }

    private fun unregisterAudioCallback() {
        val am = audioManager
        val cb = recordingCallback
        if (am != null && cb != null) runCatching { am.unregisterAudioRecordingCallback(cb) }
        recordingCallback = null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ActionRecorder:recording")
        wl.setReferenceCounted(false)
        runCatching { wl.acquire(8 * 60 * 60 * 1000L) }
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        val wl = wakeLock
        wakeLock = null
        if (wl != null) runCatching { if (wl.isHeld) wl.release() }
    }

    // ------------------------------------------------------------------
    // Notification
    // ------------------------------------------------------------------

    private fun buildNotification(titleText: String, text: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, RecordingActionReceiver::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getBroadcast(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(titleText)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentPi)
            .addAction(0, "Zastavit", stopPi)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun updateNotification(force: Boolean) {
        if (lectureId == null) return
        val elapsedSec = (SystemClock.elapsedRealtime() - lectureStartedElapsed) / 1000
        if (!force && elapsedSec == lastNotifSecond) return
        lastNotifSecond = elapsedSec
        val text = "$lectureTitle • ${Formats.formatElapsed(elapsedSec * 1000)} • segment ${segmentsClosed + 1}"
        val notif = buildNotification("Nahrávání: $subjectLabel", text)
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notif) }
    }
}

/** Handles the "Zastavit" action button on the recording notification. */
class RecordingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == RecordingService.ACTION_STOP) {
            RecordingService.stop(context)
        }
    }
}
