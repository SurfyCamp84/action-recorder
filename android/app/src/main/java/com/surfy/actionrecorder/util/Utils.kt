package com.surfy.actionrecorder.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

object Formats {
    private val dateTimeFmt = DateTimeFormatter.ofPattern("d. M. yyyy HH:mm", Locale("cs", "CZ"))
    private val dateFmt = DateTimeFormatter.ofPattern("d. M. yyyy", Locale("cs", "CZ"))

    fun parseIsoMillis(iso: String?): Long? {
        val s = iso?.trim().orEmpty()
        if (s.isEmpty()) return null
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching {
                // Server timestamps without an offset are naive UTC.
                LocalDateTime.parse(s).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull()
            ?: runCatching {
                LocalDate.parse(s.take(10)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull()
    }

    fun formatDateTime(iso: String?): String {
        val millis = parseIsoMillis(iso) ?: return iso?.takeIf { it.isNotBlank() } ?: "—"
        return dateTimeFmt.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    }

    fun formatDate(iso: String?): String {
        val millis = parseIsoMillis(iso) ?: return iso?.takeIf { it.isNotBlank() } ?: "—"
        return dateFmt.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    }

    /** "1:05:09" for >= 1 h, otherwise "12:34". */
    fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%d:%02d", m, sec)
    }

    /** "00:05:12" timer from milliseconds. */
    fun formatElapsed(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0)) / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun formatTimestamp(seconds: Double): String {
        val total = seconds.coerceAtLeast(0.0).toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f kB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun sanitizeFileName(input: String): String =
        input.map { ch -> if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.') ch else '_' }
            .joinToString("")
            .take(60)
            .ifBlank { "soubor" }

    /** Fallback duration estimate for unfinalized segments: 32 kbps. */
    fun estimateDurationMs(bytes: Long): Long =
        if (bytes <= 0) 0 else (bytes * 8 * 1000) / 32_000

    // ---- status normalization ----

    fun normalizeRemoteStatus(raw: String): String = when (raw.trim().lowercase()) {
        "completed", "complete", "ready", "finished" -> "done"
        "failed", "failure" -> "error"
        "" -> "uploaded"
        else -> raw.trim().lowercase()
    }

    fun isDoneStatus(status: String?): Boolean =
        normalizeRemoteStatus(status.orEmpty()) == "done"

    fun isErrorStatus(status: String?): Boolean {
        val s = status.orEmpty().lowercase()
        return s == "error" || s == "failed" || s == "failure"
    }

    fun isProcessingStatus(status: String?): Boolean {
        val s = status.orEmpty().lowercase()
        return s in setOf(
            "uploaded", "queued", "pending", "processing", "transcribing", "transcription",
            "generating", "generating_notes", "notes", "asr", "running", "merging", "rendering"
        )
    }
}

object Hashing {
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { b -> String.format(Locale.US, "%02x", b) }
    }
}

object NetworkUtils {
    /** True when connected on a non-metered network (Wi-Fi / Ethernet / Tailscale over Wi-Fi). */
    fun isUnmetered(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !cm.isActiveNetworkMetered
    }

    fun isConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

object FileOpener {
    fun downloadsDir(context: Context): File =
        File(context.cacheDir, "downloads").apply { mkdirs() }

    fun open(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(view)
        } catch (e: ActivityNotFoundException) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(Intent.createChooser(send, "Otevřít v…").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: Exception) {
                // No viewer installed; the file stays in cache/downloads.
            }
        }
    }
}

object NotificationHelper {
    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_UPLOADS = "uploads"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val recording = NotificationChannel(
            CHANNEL_RECORDING,
            "Nahrávání",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Trvalé oznámení běžícího nahrávání"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        val uploads = NotificationChannel(
            CHANNEL_UPLOADS,
            "Odesílání",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Stav odesílání segmentů"
            setShowBadge(false)
        }
        nm.createNotificationChannel(recording)
        nm.createNotificationChannel(uploads)
    }
}
