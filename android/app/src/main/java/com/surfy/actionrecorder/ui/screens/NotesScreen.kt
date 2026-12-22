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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.surfy.actionrecorder.data.DocumentSummaryDto
import com.surfy.actionrecorder.data.YearDocumentDto
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.ui.components.ContentState
import com.surfy.actionrecorder.ui.components.EmptyState
import com.surfy.actionrecorder.ui.components.ErrorCard
import com.surfy.actionrecorder.ui.components.LectureStatusBadge
import com.surfy.actionrecorder.ui.components.LoadingBox
import com.surfy.actionrecorder.ui.components.ThemeBlock
import com.surfy.actionrecorder.util.Formats

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(
    viewModel: NotesViewModel,
    onOpenHodinyLecture: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val documentsState by viewModel.documentsState.collectAsStateWithLifecycle()
    val documentState by viewModel.documentState.collectAsStateWithLifecycle()
    val selectedDocId by viewModel.selectedDocumentId.collectAsStateWithLifecycle()
    val allLectures by viewModel.allLectures.collectAsStateWithLifecycle()
    val seedYear by viewModel.seedYear.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Výpisky") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Hodiny") }
                )
            }
            when (selectedTab) {
                0 -> VypiskyTab(
                    documentsState = documentsState,
                    documentState = documentState,
                    selectedDocId = selectedDocId,
                    seedYear = seedYear,
                    onOpenDocument = viewModel::openDocument,
                    onCloseDocument = viewModel::closeDocument,
                    onRetryDocuments = { viewModel.loadDocuments() },
                    onRetryDocument = { selectedDocId?.let { viewModel.loadDocument(it) } },
                    onRefresh = viewModel::refreshAll,
                    onDownload = viewModel::downloadDocument
                )
                else -> HodinyTab(
                    lectures = allLectures,
                    onOpenLecture = onOpenHodinyLecture,
                    onRefresh = viewModel::refreshAll
                )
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
private fun VypiskyTab(
    documentsState: ContentState<List<DocumentSummaryDto>>,
    documentState: ContentState<YearDocumentDto>,
    selectedDocId: String?,
    seedYear: Int,
    onOpenDocument: (String) -> Unit,
    onCloseDocument: () -> Unit,
    onRetryDocuments: () -> Unit,
    onRetryDocument: () -> Unit,
    onRefresh: () -> Unit,
    onDownload: (String) -> Unit
) {
    if (selectedDocId == null) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Výpisky", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Roční dokumenty podle předmětů ($seedYear)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Obnovit")
                }
            }
            when (documentsState) {
                ContentState.Loading -> LoadingBox(text = "Načítám roční dokumenty…")
                is ContentState.Error -> Box(Modifier.padding(16.dp)) {
                    ErrorCard(documentsState.message, onRetry = onRetryDocuments)
                }
                is ContentState.NotReady -> Box(Modifier.padding(16.dp)) {
                    Text(documentsState.message)
                }
                is ContentState.Ready -> {
                    if (documentsState.data.isEmpty()) {
                        EmptyState(
                            title = "Zatím žádné roční dokumenty",
                            subtitle = "Dokumenty vznikají na serveru po zpracování přednášek. Zkontroluj připojení a nastavení serveru.",
                            modifier = Modifier.padding(top = 40.dp)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(documentsState.data, key = { it.id }) { doc ->
                                DocumentCard(doc = doc, onClick = { onOpenDocument(doc.id) })
                            }
                        }
                    }
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCloseDocument) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Zpět na dokumenty")
            }
            val ready = documentState as? ContentState.Ready
            Column(Modifier.weight(1f)) {
                Text(
                    ready?.data?.let { docTitle(it) } ?: "Roční dokument",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (ready != null && !ready.data.subject.isNullOrBlank()) {
                    Text(
                        "Výpisky • ${ready.data.subject}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = onRetryDocument) {
                Icon(Icons.Default.Refresh, contentDescription = "Obnovit dokument")
            }
        }
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = { onDownload("pdf") }) { Text("Stáhnout PDF") }
            OutlinedButton(onClick = { onDownload("docx") }) { Text("Stáhnout DOCX") }
        }
        when (documentState) {
            ContentState.Loading -> LoadingBox(text = "Načítám dokument…")
            is ContentState.Error -> Box(Modifier.padding(16.dp)) {
                ErrorCard(documentState.message, onRetry = onRetryDocument)
            }
            is ContentState.NotReady -> Box(Modifier.padding(16.dp)) { Text(documentState.message) }
            is ContentState.Ready -> {
                val doc = documentState.data
                if (doc.themes.isEmpty()) {
                    EmptyState(
                        title = "Dokument zatím nemá témata",
                        subtitle = "Témata se sem přidají po zpracování prvních přednášek.",
                        modifier = Modifier.padding(top = 40.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(doc.themes) { theme -> ThemeBlock(theme) }
                    }
                }
            }
        }
    }
}

private fun docTitle(doc: YearDocumentDto): String {
    val subject = doc.subject.trim()
    val year = doc.year?.toString()
    return when {
        subject.isNotBlank() && year != null -> "$subject $year"
        subject.isNotBlank() -> subject
        !doc.title.isNullOrBlank() -> doc.title
        else -> "Roční dokument"
    }
}

@Composable
private fun DocumentCard(doc: DocumentSummaryDto, onClick: () -> Unit) {
    val title = doc.title?.takeIf { it.isNotBlank() }
        ?: listOfNotNull(doc.subject.takeIf { it.isNotBlank() }, doc.year?.toString()).joinToString(" ")
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val sub = buildList {
                    if (!doc.title.isNullOrBlank() && doc.title != title) add(doc.title)
                    if (!doc.updatedAt.isNullOrBlank()) add("Aktualizováno ${Formats.formatDateTime(doc.updatedAt)}")
                    doc.themeCount?.let { add("$it témat") }
                }.joinToString(" • ")
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
private fun HodinyTab(
    lectures: List<LectureEntity>,
    onOpenLecture: (String) -> Unit,
    onRefresh: () -> Unit
) {
    val visible = remember(lectures) {
        lectures.filter {
            it.serverId != null && (it.remote || it.completeSent) && Formats.isDoneStatus(it.status)
        }
    }
    val grouped = remember(visible) {
        visible.groupBy { it.subjectName.ifBlank { "Ostatní" } }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "hodiny-header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Hodiny", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Jednotlivé hodiny podle předmětu – jen výpisky z dané hodiny",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Obnovit")
                }
            }
        }
        if (visible.isEmpty()) {
            item(key = "hodiny-empty") {
                EmptyState(
                    title = "Zatím žádné hodiny",
                    subtitle = "Hodiny se načtou ze serveru (/api/lectures). Nahraj přednášku nebo obnov knihovnu.",
                    modifier = Modifier.padding(top = 40.dp)
                )
            }
        }
        grouped.forEach { (subject, list) ->
            item(key = "hodiny-subject-$subject") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            subject,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        list.firstNotNullOfOrNull { it.teacherName?.takeIf { t -> t.isNotBlank() } }?.let { teacher ->
                            Text(
                                "Vyučující: $teacher",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        "${list.size}×",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            val sorted = list.sortedByDescending { Formats.parseIsoMillis(it.recordedAt) ?: it.createdAt }
            items(sorted, key = { "hodiny-${it.id}" }) { lecture ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLecture(lecture.id) },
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
                            LectureStatusBadge(lecture, null)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            Formats.formatDateTime(lecture.recordedAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item(key = "hodiny-bottom") { Spacer(Modifier.height(12.dp)) }
    }
}
