package com.surfy.actionrecorder.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.surfy.actionrecorder.data.BulletDto
import com.surfy.actionrecorder.data.ExamItemDto
import com.surfy.actionrecorder.data.LectureNotesDto
import com.surfy.actionrecorder.data.SectionDto
import com.surfy.actionrecorder.data.ThemeDocDto
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import com.surfy.actionrecorder.util.Formats
import kotlinx.coroutines.delay

sealed interface ContentState<out T> {
    data object Loading : ContentState<Nothing>
    data class Ready<T>(val data: T) : ContentState<T>
    data class NotReady(val message: String) : ContentState<Nothing>
    data class Error(val message: String) : ContentState<Nothing>
}

data class StatusStyle(val label: String, val container: Color, val content: Color)

@Composable
fun lectureStatusStyle(lecture: LectureEntity, stats: LectureSegmentStats?): StatusStyle {
    val dark = isSystemInDarkTheme()
    val greenContainer = if (dark) Color(0xFF1E4D38) else Color(0xFFD7F2E3)
    val greenContent = if (dark) Color(0xFFB7F0D0) else Color(0xFF14532D)
    val amberContainer = if (dark) Color(0xFF4D3B1E) else Color(0xFFFFEFD2)
    val amberContent = if (dark) Color(0xFFFFDDA8) else Color(0xFF6B4300)
    val status = lecture.status.lowercase()
    return when {
        status == "recording" -> StatusStyle(
            "Nahrává se",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        status == "interrupted" -> StatusStyle("Přerušeno", amberContainer, amberContent)
        status == "error" || status == "failed" || status == "failure" -> StatusStyle(
            "Chyba",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        status == "recorded" -> {
            val uploaded = stats?.uploaded ?: 0
            val total = stats?.total ?: 0
            val label = if (total > 0 && uploaded < total && uploaded > 0) "Odesílá se $uploaded/$total"
            else "Čeká na odeslání"
            StatusStyle(
                label,
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
        Formats.isDoneStatus(status) -> StatusStyle("Hotovo", greenContainer, greenContent)
        status == "created" -> StatusStyle(
            "Vytvořeno",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        status == "uploading" -> StatusStyle(
            "Nahrává se na server",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        Formats.isProcessingStatus(status) -> StatusStyle(
            "Zpracovává se",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        lecture.completeSent -> StatusStyle(
            "Zpracovává se",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        else -> StatusStyle(
            "Nahráno",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
fun LectureStatusBadge(lecture: LectureEntity, stats: LectureSegmentStats?, modifier: Modifier = Modifier) {
    val style = lectureStatusStyle(lecture, stats)
    Surface(
        modifier = modifier,
        color = style.container,
        contentColor = style.content,
        shape = RoundedCornerShape(50)
    ) {
        Text(
            text = style.label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/** Renders **bold** markers from notes without pulling in a markdown library. */
fun annotatedText(text: String): AnnotatedString {
    return buildAnnotatedString {
        var i = 0
        var bold = false
        while (i < text.length) {
            if (text.startsWith("**", i)) {
                bold = !bold
                i += 2
                continue
            }
            val next = text.indexOf("**", i)
            val end = if (next == -1) text.length else next
            if (end > i) {
                val chunk = text.substring(i, end)
                if (bold) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(chunk) }
                } else {
                    append(chunk)
                }
            }
            i = end
        }
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier, text: String? = null) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator()
        if (text != null) {
            Spacer(Modifier.height(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun ErrorCard(message: String, onRetry: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            if (onRetry != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onRetry) { Text("Zkusit znovu") }
            }
        }
    }
}

@Composable
fun EmptyState(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun BulletRow(bullet: BulletDto, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            "–",
            modifier = Modifier.width(18.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(Modifier.weight(1f)) {
            Text(
                annotatedText(bullet.text),
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 23.sp
            )
            bullet.subbullets.forEach { sub ->
                Row(Modifier.padding(start = 6.dp, top = 3.dp)) {
                    Text(
                        "·",
                        modifier = Modifier.width(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        annotatedText(sub),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 20.sp
                    )
                }
            }
        }
    }
}

@Composable
fun NotesSections(sections: List<SectionDto>, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        sections.forEach { section ->
            if (section.heading.isNotBlank()) {
                Text(
                    annotatedText(section.heading),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp)
                )
            }
            section.bullets.forEach { bullet -> BulletRow(bullet) }
        }
    }
}

@Composable
fun ExamItemRow(item: ExamItemDto) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text("•", modifier = Modifier.width(16.dp), style = MaterialTheme.typography.bodyLarge)
        Column(Modifier.weight(1f)) {
            Text(
                annotatedText(item.topic),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold
            )
            if (item.detail.isNotBlank()) {
                Text(
                    annotatedText(item.detail),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Yearly document theme: pure notes, then Shrnutí, then K testu at the end. */
@Composable
fun ThemeBlock(theme: ThemeDocDto, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val willColor = if (dark) Color(0xFF8FE0B4) else Color(0xFF1B6B43)
    val wontColor = MaterialTheme.colorScheme.error
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                annotatedText(theme.theme),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(4.dp))
            NotesSections(theme.sections)

            if (theme.summary.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))
                Text(
                    "Shrnutí",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                theme.summary.forEach { line -> BulletRow(BulletDto(line, emptyList())) }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text(
                "K testu",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.tertiary
            )
            if (theme.exam.will.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Bude u testu",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = willColor
                )
                theme.exam.will.forEach { ExamItemRow(it) }
            }
            if (theme.exam.wont.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Nebude u testu",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = wontColor
                )
                theme.exam.wont.forEach { ExamItemRow(it) }
            }
            if (theme.exam.will.isEmpty() && theme.exam.wont.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Zatím žádné informace k testu.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Per-lecture pure notes (Hodiny tab): title/date/theme + sections only, never summary or exam. */
@Composable
fun PureLectureNotesView(notes: LectureNotesDto, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            if (notes.theme.isNotBlank()) {
                Text(
                    notes.theme,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
            }
            if (notes.title.isNotBlank()) {
                Text(notes.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            val meta = listOfNotNull(
                notes.subject.takeIf { it.isNotBlank() },
                Formats.formatDate(notes.date).takeIf { it != "—" }
            ).joinToString(" • ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            if (notes.sections.isEmpty()) {
                Text(
                    "Výpisky této hodiny jsou prázdné.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                NotesSections(notes.sections)
            }
        }
    }
}

@Composable
fun InfoCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

// ---------------------------------------------------------------------------
// Permission / battery / lifecycle helpers
// ---------------------------------------------------------------------------

fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

fun needsNotificationPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

@Composable
fun rememberPermissionGranted(permission: String): State<Boolean> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(hasPermission(context, permission)) }
    DisposableEffect(lifecycleOwner, permission) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.value = hasPermission(context, permission)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return state
}

@Composable
fun rememberResumeTick(): State<Int> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val tick = remember { mutableStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick.value += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return tick
}

fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
}

fun requestIgnoreBatteryOptimization(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    )
    try {
        context.startActivity(direct)
    } catch (_: Exception) {
        openBatterySettings(context)
    }
}

fun openBatterySettings(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Intent(Settings.ACTION_SETTINGS)
    )
    for (intent in candidates) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
            // try next
        }
    }
}

data class BatteryInfo(val level: Int?, val charging: Boolean, val low: Boolean)

/** Polls the sticky battery broadcast (no receiver registration needed). */
@Composable
fun rememberBatteryInfo(pollMs: Long = 4000L): State<BatteryInfo> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(readBatteryInfo(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            state.value = readBatteryInfo(context)
            delay(pollMs)
        }
    }
    return state
}

private fun readBatteryInfo(context: Context): BatteryInfo {
    val intent = runCatching {
        context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val level = intent?.getIntExtra("level", -1) ?: -1
    val scale = intent?.getIntExtra("scale", 100) ?: 100
    val status = intent?.getIntExtra("status", -1) ?: -1
    val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
        status == android.os.BatteryManager.BATTERY_STATUS_FULL
    val percent = if (level in 0..100 && scale > 0) (level * 100 / scale) else null
    return BatteryInfo(percent, charging, percent != null && percent <= 20 && !charging)
}
