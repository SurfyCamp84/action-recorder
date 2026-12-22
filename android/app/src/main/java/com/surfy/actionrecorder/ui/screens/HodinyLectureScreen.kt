package com.surfy.actionrecorder.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import com.surfy.actionrecorder.ui.components.ContentState
import com.surfy.actionrecorder.ui.components.ErrorCard
import com.surfy.actionrecorder.ui.components.InfoCard
import com.surfy.actionrecorder.ui.components.LoadingBox
import com.surfy.actionrecorder.ui.components.PureLectureNotesView
import com.surfy.actionrecorder.util.Formats

/** Chronologically previous/next lecture of the same subject among server-backed lectures. */
fun hodinySiblings(all: List<LectureEntity>, current: LectureEntity?): Pair<LectureEntity?, LectureEntity?> {
    if (current == null) return null to null
    val subjectKey = current.subjectName.trim()
    val list = all
        .filter {
            it.serverId != null &&
                (it.remote || it.completeSent) &&
                Formats.isDoneStatus(it.status) &&
                it.subjectName.trim().equals(subjectKey, ignoreCase = true)
        }
        .sortedBy { Formats.parseIsoMillis(it.recordedAt) ?: it.createdAt }
    val idx = list.indexOfFirst { it.id == current.id }
    if (idx == -1) return null to null
    return list.getOrNull(idx - 1) to list.getOrNull(idx + 1)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HodinyLectureScreen(
    viewModel: HodinyLectureViewModel,
    localId: String,
    onBack: () -> Unit,
    onOpenLecture: (String) -> Unit
) {
    LaunchedEffect(localId) { viewModel.load(localId) }

    val lecture by viewModel.lecture.collectAsStateWithLifecycle()
    val allLectures by viewModel.allLectures.collectAsStateWithLifecycle()
    val notesState by viewModel.notesState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    val lec = lecture
    val (previous, next) = remember(allLectures, lec) { hodinySiblings(allLectures, lec) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hodina", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Zpět")
                    }
                },
                actions = {
                    if (lec?.serverId != null) {
                        TextButton(
                            onClick = viewModel::downloadDocx,
                            enabled = !viewModel.busyDownload
                        ) {
                            Text(if (viewModel.busyDownload) "Stahuji…" else "DOCX")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "lecture-header") {
                if (lec == null) {
                    LoadingBox(text = "Načítám hodinu…")
                } else {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                lec.subjectName.ifBlank { "Ostatní" },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                lec.title.ifBlank { "Přednáška" },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (lec.theme.isNotBlank()) {
                                Text("Téma: ${lec.theme}", style = MaterialTheme.typography.bodyMedium)
                            }
                            val meta = buildList {
                                add(Formats.formatDateTime(lec.recordedAt))
                                if (!lec.teacherName.isNullOrBlank()) add(lec.teacherName)
                            }.joinToString(" • ")
                            Text(
                                meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item(key = "previous-shortcut") {
                PreviousLectureCard(
                    previous = previous,
                    next = next,
                    onOpenLecture = onOpenLecture
                )
            }

            when (val state = notesState) {
                ContentState.Loading -> item(key = "notes-loading") {
                    LoadingBox(text = "Načítám výpisky hodiny…")
                }
                is ContentState.NotReady -> item(key = "notes-not-ready") {
                    InfoCard(title = "Výpisky hodiny") {
                        Text(state.message, style = MaterialTheme.typography.bodyMedium)
                        if (lec?.serverId != null) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = viewModel::retry) { Text("Zkusit znovu") }
                        }
                    }
                }
                is ContentState.Error -> item(key = "notes-error") {
                    ErrorCard(state.message, onRetry = viewModel::retry)
                }
                is ContentState.Ready -> item(key = "notes-content") {
                    PureLectureNotesView(state.data)
                }
            }

            item(key = "bottom") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun PreviousLectureCard(
    previous: LectureEntity?,
    next: LectureEntity?,
    onOpenLecture: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "Předchozí hodina",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (previous == null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "V tomto předmětu není žádná starší hodina.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLecture(previous.id) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowLeft,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            previous.title.ifBlank { "Předchozí hodina" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            listOfNotNull(
                                Formats.formatDateTime(previous.recordedAt),
                                previous.theme.takeIf { it.isNotBlank() }
                            ).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        contentDescription = "Otevřít předchozí hodinu",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            if (next != null) {
                TextButton(onClick = { onOpenLecture(next.id) }) {
                    Text(
                        "Novější hodina: ${next.title.ifBlank { "Přednáška" }}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
