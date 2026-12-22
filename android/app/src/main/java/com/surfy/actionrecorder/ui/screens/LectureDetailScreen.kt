package com.surfy.actionrecorder.ui.screens

import android.net.Uri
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.surfy.actionrecorder.ActionRecorderApp
import com.surfy.actionrecorder.data.AppSettings
import com.surfy.actionrecorder.data.LectureNotesDto
import com.surfy.actionrecorder.data.SectionDto
import com.surfy.actionrecorder.data.TranscriptDto
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import com.surfy.actionrecorder.data.db.SegmentEntity
import com.surfy.actionrecorder.ui.components.BulletRow
import com.surfy.actionrecorder.ui.components.ContentState
import com.surfy.actionrecorder.ui.components.ErrorCard
import com.surfy.actionrecorder.ui.components.InfoCard
import com.surfy.actionrecorder.ui.components.LectureStatusBadge
import com.surfy.actionrecorder.ui.components.LoadingBox
import com.surfy.actionrecorder.ui.components.annotatedText
import com.surfy.actionrecorder.util.Formats
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LectureDetailScreen(
    viewModel: LectureDetailViewModel,
    localId: String,
    onBack: () -> Unit
) {
    LaunchedEffect(localId) { viewModel.load(localId) }

    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as ActionRecorderApp).container }
    val appSettings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())

    val lecture by viewModel.lecture.collectAsStateWithLifecycle()
    val segments by viewModel.segments.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val notesState by viewModel.notesState.collectAsStateWithLifecycle()
    val transcriptState by viewModel.transcriptState.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(viewModel.deleted) {
        if (viewModel.deleted) onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        lecture?.title?.ifBlank { "Přednáška" } ?: "Přednáška",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Zpět")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "Obnovit")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        val lec = lecture
        if (lec == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        val audioUrl = remember(lec.serverId, appSettings.serverUrl) {
            lec.serverId?.let { container.api.audioUrl(it) }
        }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "header") { LectureHeaderCard(lec, stats) }
            item(key = "actions") {
                LectureActions(
                    lecture = lec,
                    onRetry = viewModel::retryUpload,
                    onReprocess = viewModel::reprocess,
                    onDelete = viewModel::deleteLocal
                )
            }
            item(key = "player") {
                PlayerCard(
                    lecture = lec,
                    segments = segments,
                    token = appSettings.token,
                    audioUrl = audioUrl
                )
            }
            item(key = "tabs") {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Výpisky") }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Přepis") }
                    )
                }
            }
            if (selectedTab == 0) {
                notesContent(
                    state = notesState,
                    serverAvailable = lec.serverId != null,
                    busyDownload = viewModel.busyDownload,
                    onRetry = viewModel::reloadNotes,
                    onDownload = viewModel::downloadNotesDocx
                )
            } else {
                transcriptContent(
                    state = transcriptState,
                    onRetry = viewModel::reloadTranscript
                )
            }
            item(key = "bottom") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun LectureHeaderCard(lecture: LectureEntity, stats: LectureSegmentStats?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        lecture.subjectName.ifBlank { "Ostatní" },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        lecture.title.ifBlank { "Přednáška" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(8.dp))
                LectureStatusBadge(lecture, stats)
            }
            Spacer(Modifier.height(6.dp))
            if (lecture.theme.isNotBlank()) {
                Text("Téma: ${lecture.theme}", style = MaterialTheme.typography.bodyMedium)
            }
            val meta = buildList {
                add(Formats.formatDateTime(lecture.recordedAt))
                if (lecture.durationSec > 0) add(Formats.formatDuration(lecture.durationSec))
                if (!lecture.teacherName.isNullOrBlank()) add(lecture.teacherName)
            }.joinToString(" • ")
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (stats != null && stats.total > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Segmenty nahrány: ${stats.uploaded}/${stats.total}" +
                        if (stats.failed > 0) " • chyba: ${stats.failed}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!lecture.error.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(lecture.error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun LectureActions(
    lecture: LectureEntity,
    onRetry: () -> Unit,
    onReprocess: () -> Unit,
    onDelete: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!lecture.remote && lecture.status != "recording") {
                OutlinedButton(onClick = onRetry) { Text("Zkusit odeslání znovu") }
            }
            if (Formats.isErrorStatus(lecture.status) && lecture.serverId != null) {
                Button(onClick = onReprocess) { Text("Znovu zpracovat") }
            }
        }
        if (!lecture.remote) {
            TextButton(onClick = onDelete) {
                Text("Smazat lokální nahrávku", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun PlayerCard(
    lecture: LectureEntity,
    segments: List<SegmentEntity>,
    token: String,
    audioUrl: String?
) {
    val context = LocalContext.current
    val localFiles = remember(segments) {
        segments
            .sortedBy { it.index }
            .map { File(it.filePath) }
            .filter { it.exists() && it.length() > 0 }
    }
    val useLocal = localFiles.isNotEmpty()
    val remoteUrl = if (!useLocal) audioUrl else null

    if (!useLocal && remoteUrl == null) {
        InfoCard(title = "Přehrávání") {
            Text(
                "Zvuk zatím není k dispozici. Objeví se po nahrání segmentů na server.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val player = remember(lecture.id, useLocal, remoteUrl, token) {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
            .apply {
                if (token.isNotBlank()) {
                    setDefaultRequestProperties(mapOf("Authorization" to "Bearer $token"))
                }
            }
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .apply {
                if (useLocal) {
                    setMediaItems(localFiles.map { MediaItem.fromUri(Uri.fromFile(it)) })
                } else if (remoteUrl != null) {
                    setMediaItem(MediaItem.fromUri(remoteUrl))
                }
                prepare()
            }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }

    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var duration by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }

    LaunchedEffect(player) {
        while (isActive) {
            isPlaying = player.isPlaying
            isBuffering = player.playbackState == Player.STATE_BUFFERING
            ended = player.playbackState == Player.STATE_ENDED
            duration = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L
            position = player.currentPosition.coerceAtLeast(0L)
            delay(250)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Přehrávání", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                if (useLocal) "${localFiles.size} lokálních segmentů (přehrává se postupně)"
                else "Stream ze serveru",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Slider(
                value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                onValueChange = { fraction ->
                    if (duration > 0) player.seekTo((fraction * duration).toLong())
                },
                enabled = duration > 0,
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    Formats.formatDuration(position / 1000),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (duration > 0) Formats.formatDuration(duration / 1000) else "--:--",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        when {
                            ended -> {
                                player.seekTo(0)
                                player.play()
                            }
                            player.isPlaying -> player.pause()
                            else -> player.play()
                        }
                    }
                ) {
                    Text(
                        when {
                            ended -> "Přehrát znovu"
                            player.isPlaying -> "Pozastavit"
                            isBuffering -> "Načítání…"
                            else -> "Přehrát"
                        }
                    )
                }
                if (isPlaying || position > 0) {
                    OutlinedButton(onClick = {
                        player.seekTo(0)
                        player.play()
                    }) { Text("Od začátku") }
                }
            }
            if (lecture.serverId != null && !useLocal) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Stream vyžaduje připojení k serveru (Tailscale).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun LazyListScope.notesContent(
    state: ContentState<LectureNotesDto>,
    serverAvailable: Boolean,
    busyDownload: Boolean,
    onRetry: () -> Unit,
    onDownload: () -> Unit
) {
    when (state) {
        ContentState.Loading -> item(key = "notes-loading") {
            LoadingBox(text = "Načítám výpisky…")
        }
        is ContentState.NotReady -> item(key = "notes-not-ready") {
            InfoCard(title = "Výpisky hodiny") {
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
            }
        }
        is ContentState.Error -> item(key = "notes-error") {
            ErrorCard(state.message, onRetry = onRetry)
        }
        is ContentState.Ready -> {
            val notes = state.data
            item(key = "notes-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Výpisky hodiny",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        val meta = listOfNotNull(
                            notes.theme.takeIf { it.isNotBlank() },
                            notes.date.takeIf { it.isNotBlank() }?.let { Formats.formatDate(it) }
                        ).joinToString(" • ")
                        if (meta.isNotBlank()) {
                            Text(
                                meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (serverAvailable) {
                        OutlinedButton(onClick = onDownload, enabled = !busyDownload) {
                            Text(if (busyDownload) "Stahuji…" else "DOCX")
                        }
                    }
                }
            }
            if (notes.sections.isEmpty()) {
                item(key = "notes-empty") {
                    Text(
                        "Výpisky této přednášky jsou prázdné.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(notes.sections) { section ->
                SectionCard(section)
            }
        }
    }
}

private fun LazyListScope.transcriptContent(
    state: ContentState<TranscriptDto>,
    onRetry: () -> Unit
) {
    when (state) {
        ContentState.Loading -> item(key = "transcript-loading") {
            LoadingBox(text = "Načítám přepis…")
        }
        is ContentState.NotReady -> item(key = "transcript-not-ready") {
            InfoCard(title = "Přepis") {
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
            }
        }
        is ContentState.Error -> item(key = "transcript-error") {
            ErrorCard(state.message, onRetry = onRetry)
        }
        is ContentState.Ready -> {
            val transcript = state.data
            if (transcript.segments.isNotEmpty()) {
                item(key = "transcript-title") {
                    Text(
                        "Přepis (${transcript.segments.size} úseků)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                items(transcript.segments) { segment ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(
                            Formats.formatTimestamp(segment.start),
                            modifier = Modifier.width(56.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            segment.text,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            } else {
                item(key = "transcript-text") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Text(
                            transcript.text,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(section: SectionDto) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            if (section.heading.isNotBlank()) {
                Text(
                    annotatedText(section.heading),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            section.bullets.forEach { bullet -> BulletRow(bullet) }
        }
    }
}
