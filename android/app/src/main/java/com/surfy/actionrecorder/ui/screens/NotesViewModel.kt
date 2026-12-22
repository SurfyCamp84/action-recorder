package com.surfy.actionrecorder.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.data.ApiResult
import com.surfy.actionrecorder.data.DocumentSummaryDto
import com.surfy.actionrecorder.data.LectureNotesDto
import com.surfy.actionrecorder.data.YearDocumentDto
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.ui.components.ContentState
import com.surfy.actionrecorder.util.FileOpener
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class NotesViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository

    val documentsState = MutableStateFlow<ContentState<List<DocumentSummaryDto>>>(ContentState.Loading)
    val documentState = MutableStateFlow<ContentState<YearDocumentDto>>(ContentState.Loading)
    val selectedDocumentId = MutableStateFlow<String?>(null)

    val allLectures: StateFlow<List<LectureEntity>> = repo.lectures
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val seedYear: StateFlow<Int> = container.settings.settings.map { it.seedYear }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 2026)

    var message by mutableStateOf<String?>(null)
    var refreshing by mutableStateOf(false)
    private var documentJob: Job? = null

    init {
        loadDocuments()
        viewModelScope.launch {
            runCatching { repo.refreshSubjects() }
            runCatching { repo.refreshLectures() }
        }
    }

    fun loadDocuments(forceLoading: Boolean = true) {
        viewModelScope.launch {
            if (forceLoading || documentsState.value !is ContentState.Ready) {
                documentsState.value = ContentState.Loading
            }
            val year = container.settings.snapshot().seedYear
            when (val res = repo.fetchDocuments(year)) {
                is ApiResult.Ok -> documentsState.value = ContentState.Ready(res.value)
                is ApiResult.Err -> documentsState.value = ContentState.Error(res.message)
            }
        }
    }

    fun openDocument(id: String) {
        selectedDocumentId.value = id
        loadDocument(id)
    }

    fun closeDocument() {
        selectedDocumentId.value = null
        documentJob?.cancel()
        documentJob = null
    }

    fun loadDocument(id: String) {
        documentJob?.cancel()
        documentState.value = ContentState.Loading
        documentJob = viewModelScope.launch {
            val res = repo.fetchYearDocument(id)
            if (selectedDocumentId.value != id) return@launch
            documentState.value = when (res) {
                is ApiResult.Ok -> ContentState.Ready(res.value)
                is ApiResult.Err -> ContentState.Error(res.message)
            }
        }
    }

    fun refreshAll() {
        if (refreshing) return
        viewModelScope.launch {
            refreshing = true
            runCatching { repo.refreshSubjects() }
            runCatching { repo.refreshLectures() }
            loadDocuments(forceLoading = false)
            selectedDocumentId.value?.let { loadDocument(it) }
            refreshing = false
        }
    }

    fun downloadDocument(format: String) {
        val id = selectedDocumentId.value ?: return
        viewModelScope.launch {
            when (val res = repo.downloadDocument(id, format)) {
                is ApiResult.Ok -> {
                    message = "Uloženo: ${res.value.name}"
                    val mime = if (format == "pdf") LectureDetailViewModel.PDF_MIME else LectureDetailViewModel.DOCX_MIME
                    FileOpener.open(container.appContext, res.value, mime)
                }
                is ApiResult.Err -> message = res.message
            }
        }
    }

    fun consumeMessage() {
        message = null
    }
}

class HodinyLectureViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    private val localIdFlow = MutableStateFlow<String?>(null)
    private var loadedId: String? = null

    val lecture: StateFlow<LectureEntity?> = localIdFlow
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.lectureDao.observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val allLectures: StateFlow<List<LectureEntity>> = repo.lectures
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notesState = MutableStateFlow<ContentState<LectureNotesDto>>(ContentState.Loading)
    var message by mutableStateOf<String?>(null)
    var busyDownload by mutableStateOf(false)

    fun load(id: String) {
        if (loadedId == id) return
        loadedId = id
        localIdFlow.value = id
        notesState.value = ContentState.Loading
        viewModelScope.launch {
            val lec = repo.lectureDao.getById(id) ?: return@launch
            val sid = lec.serverId
            if (sid == null) {
                notesState.value = ContentState.NotReady("Tato hodina ještě není na serveru.")
                return@launch
            }
            repo.refreshLectureFromServer(id)
            fetchNotes(sid)
        }
    }

    private suspend fun fetchNotes(serverId: String) {
        when (val res = repo.fetchLectureNotes(serverId)) {
            is ApiResult.Ok -> notesState.value = ContentState.Ready(res.value)
            is ApiResult.Err -> notesState.value = if (res.code == 404) {
                ContentState.NotReady("Výpisky této hodiny ještě nejsou hotové.")
            } else {
                ContentState.Error(res.message)
            }
        }
    }

    fun retry() {
        val id = loadedId ?: return
        viewModelScope.launch {
            notesState.value = ContentState.Loading
            val lec = repo.lectureDao.getById(id) ?: return@launch
            val sid = lec.serverId
            if (sid == null) {
                notesState.value = ContentState.NotReady("Tato hodina ještě není na serveru.")
                return@launch
            }
            repo.refreshLectureFromServer(id)
            fetchNotes(sid)
        }
    }

    fun downloadDocx() {
        val id = loadedId ?: return
        viewModelScope.launch {
            val lec = repo.lectureDao.getById(id) ?: return@launch
            val sid = lec.serverId ?: run {
                message = "Tato hodina ještě není na serveru."
                return@launch
            }
            busyDownload = true
            when (val res = repo.downloadLectureNotesDocx(sid, lec.title)) {
                is ApiResult.Ok -> {
                    message = "Uloženo: ${res.value.name}"
                    FileOpener.open(container.appContext, res.value, LectureDetailViewModel.DOCX_MIME)
                }
                is ApiResult.Err -> message = res.message
            }
            busyDownload = false
        }
    }

    fun consumeMessage() {
        message = null
    }
}
