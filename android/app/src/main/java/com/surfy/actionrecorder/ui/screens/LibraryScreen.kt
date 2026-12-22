package com.surfy.actionrecorder.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import com.surfy.actionrecorder.ui.components.EmptyState
import com.surfy.actionrecorder.ui.components.LectureStatusBadge
import com.surfy.actionrecorder.util.Formats

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenLecture: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Box(modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = ui.refreshing,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier.fillMaxSize()
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Knihovna", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text(
                                "${ui.lectures.size} přednášek • lokální i ze serveru",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                val interrupted = ui.lectures.filter { it.status == "interrupted" }
                val normal = ui.lectures.filter { it.status != "interrupted" }

                if (interrupted.isNotEmpty()) {
                    item(key = "interrupted-header") {
                        Text(
                            "Přerušené nahrávky",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    items(interrupted, key = { "interrupted-${it.id}" }) { lecture ->
                        InterruptedCard(
                            lecture = lecture,
                            stats = ui.stats[lecture.id],
                            onRecover = { viewModel.recover(lecture.id) },
                            onDiscard = { viewModel.discard(lecture.id) }
                        )
                    }
                }

                if (ui.lectures.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            title = "Zatím žádné přednášky",
                            subtitle = "Nahraj první přednášku nebo stáhni knihovnu ze serveru (pull-to-refresh).",
                            modifier = Modifier.padding(top = 48.dp)
                        )
                    }
                }

                val grouped = normal
                    .groupBy { it.subjectName.ifBlank { "Ostatní" } }
                    .toSortedMap(String.CASE_INSENSITIVE_ORDER)

                grouped.forEach { (subject, lectures) ->
                    item(key = "subject-$subject") {
                        SubjectHeader(
                            subject = subject,
                            teacher = lectures.firstNotNullOfOrNull { it.teacherName?.takeIf { t -> t.isNotBlank() } },
                            count = lectures.size
                        )
                    }
                    val sorted = lectures.sortedByDescending {
                        Formats.parseIsoMillis(it.recordedAt) ?: it.createdAt
                    }
                    items(sorted, key = { it.id }) { lecture ->
                        LectureCard(
                            lecture = lecture,
                            stats = ui.stats[lecture.id],
                            onClick = { onOpenLecture(lecture.id) },
                            onRetry = { viewModel.retry(lecture.id) }
                        )
                    }
                }

                item(key = "bottom-space") { Spacer(Modifier.height(12.dp)) }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
        )
    }
}

@Composable
private fun SubjectHeader(subject: String, teacher: String?, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                subject,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            if (teacher != null) {
                Text(
                    "Vyučující: $teacher",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            "$count×",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LectureCard(
    lecture: LectureEntity,
    stats: LectureSegmentStats?,
    onClick: () -> Unit,
    onRetry: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        lecture.title.ifBlank { "Přednáška" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (lecture.theme.isNotBlank()) {
                        Text(
                            "Téma: ${lecture.theme}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                LectureStatusBadge(lecture, stats)
            }
            Spacer(Modifier.height(6.dp))
            val meta = buildList {
                add(Formats.formatDateTime(lecture.recordedAt))
                if (lecture.durationSec > 0) add(Formats.formatDuration(lecture.durationSec))
                if (lecture.remote) add("server")
            }.joinToString(" • ")
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (stats != null && stats.total > 0 && (stats.uploaded < stats.total || stats.failed > 0)) {
                Spacer(Modifier.height(8.dp))
                val progress = if (stats.total > 0) stats.uploaded.toFloat() / stats.total else 0f
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = if (stats.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Segmenty nahrány: ${stats.uploaded}/${stats.total}" +
                        if (stats.failed > 0) " • chyba: ${stats.failed}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!lecture.error.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    lecture.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val showRetry = !lecture.remote && lecture.status != "recording" &&
                (!lecture.error.isNullOrBlank() || (stats?.failed ?: 0) > 0 || lecture.status == "error")
            if (showRetry) {
                TextButton(onClick = onRetry, modifier = Modifier.padding(top = 0.dp)) {
                    Text(if (lecture.completeSent) "Znovu zpracovat" else "Zkusit odeslání znovu")
                }
            }
        }
    }
}

@Composable
private fun InterruptedCard(
    lecture: LectureEntity,
    stats: LectureSegmentStats?,
    onRecover: () -> Unit,
    onDiscard: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                lecture.title.ifBlank { "Přednáška" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "${lecture.subjectName} • ${Formats.formatDateTime(lecture.recordedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (stats != null && stats.total > 0) {
                Text(
                    "Nalezeno segmentů: ${stats.total}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                lecture.error ?: "Nahrávání bylo přerušeno.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRecover) { Text("Obnovit a odeslat") }
                OutlinedButton(onClick = onDiscard) { Text("Zahodit") }
            }
        }
    }
}
