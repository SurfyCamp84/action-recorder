package com.surfy.actionrecorder.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.data.ApiResult
import com.surfy.actionrecorder.data.LectureNotesDto
import com.surfy.actionrecorder.data.TranscriptDto
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import com.surfy.actionrecorder.data.db.SegmentEntity
import com.surfy.actionrecorder.ui.components.ContentState
import com.surfy.actionrecorder.util.FileOpener
import com.surfy.actionrecorder.util.Formats
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LectureDetailViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    private val localIdFlow = MutableStateFlow<String?>(null)
    private var loadedId: String? = null
    private var pollJob: Job? = null

    val lecture: StateFlow<LectureEntity?> = localIdFlow
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.lectureDao.observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val segments: StateFlow<List<SegmentEntity>> = localIdFlow
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.segmentDao.observeByLecture(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val stats: StateFlow<LectureSegmentStats?> = combine(localIdFlow, repo.segmentStats) { id, list ->
        list.firstOrNull { it.lectureId == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val notesState = MutableStateFlow<ContentState<LectureNotesDto>>(ContentState.Loading)
    val transcriptState = MutableStateFlow<ContentState<TranscriptDto>>(ContentState.Loading)

    var message by mutableStateOf<String?>(null)
    var busyDownload by mutableStateOf(false)
    var deleted by mutableStateOf(false)

    fun load(id: String) {
        if (loadedId == id) return
        loadedId = id
        localIdFlow.value = id
        notesState.value = ContentState.Loading
        transcriptState.value = ContentState.Loading
        deleted = false
        viewModelScope.launch {
            val lec = repo.lectureDao.getById(id) ?: return@launch
            if (lec.serverId != null) {
                refreshFromServer(showErrors = false)
                loadNotesInternal()
                loadTranscriptInternal()
            } else {
                notesState.value = ContentState.NotReady("Přednáška ještě není na serveru. Po nahrání se výpisky načtou automaticky.")
                transcriptState.value = ContentState.NotReady("Přepis bude dostupný po nahrání na server.")
            }
            startPolling(id)
        }
    }

    private fun startPolling(id: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(5000)
                val lec = repo.lectureDao.getById(id) ?: break
                val sid = lec.serverId
                if (sid == null) continue
                if (!lec.completeSent && !lec.remote) continue

                if (Formats.isErrorStatus(lec.status)) break
                if (Formats.isDoneStatus(lec.status)) {
                    if (notesState.value is ContentState.Ready) break
                    loadNotesInternal(silent = true)
                    if (notesState.value is ContentState.Ready) {
                        loadTranscriptInternal(silent = true)
                        break
                    }
                    continue
                }
                refreshFromServer(showErrors = false)
                val updated = repo.lectureDao.getById(id) ?: break
                if (Formats.isDoneStatus(updated.status)) {
                    loadNotesInternal(silent = true)
                    if (notesState.value is ContentState.Ready) {
                        loadTranscriptInternal(silent = true)
                        break
                    }
                }
            }
        }
    }

    private suspend fun refreshFromServer(showErrors: Boolean): Boolean {
        val id = loadedId ?: return false
        val lec = repo.lectureDao.getById(id) ?: return false
        if (lec.serverId == null) return false
        return when (val res = repo.refreshLectureFromServer(id)) {
            is ApiResult.Ok -> true
            is ApiResult.Err -> {
                if (showErrors) message = res.message
                false
            }
        }
    }

    private suspend fun loadNotesInternal(silent: Boolean = false) {
        val id = loadedId ?: return
        val lec = repo.lectureDao.getById(id) ?: return
        val sid = lec.serverId
        if (sid == null) {
            if (!silent) notesState.value = ContentState.NotReady("Přednáška ještě není na serveru.")
            return
        }
        if (!silent) notesState.value = ContentState.Loading
        when (val res = repo.fetchLectureNotes(sid)) {
            is ApiResult.Ok -> notesState.value = ContentState.Ready(res.value)
            is ApiResult.Err -> {
                if (res.code == 404) {
                    notesState.value = ContentState.NotReady("Výpisky ještě nejsou hotové.")
                } else if (!silent || notesState.value !is ContentState.Ready) {
                    notesState.value = ContentState.Error(res.message)
                }
            }
        }
    }

    private suspend fun loadTranscriptInternal(silent: Boolean = false) {
        val id = loadedId ?: return
        val lec = repo.lectureDao.getById(id) ?: return
        val sid = lec.serverId
        if (sid == null) {
            if (!silent) transcriptState.value = ContentState.NotReady("Přepis bude dostupný po nahrání na server.")
            return
        }
        if (!silent) transcriptState.value = ContentState.Loading
        when (val res = repo.fetchTranscript(sid)) {
            is ApiResult.Ok -> transcriptState.value = ContentState.Ready(res.value)
            is ApiResult.Err -> {
                if (res.code == 404) {
                    transcriptState.value = ContentState.NotReady("Přepis zatím není k dispozici.")
                } else if (!silent || transcriptState.value !is ContentState.Ready) {
                    transcriptState.value = ContentState.Error(res.message)
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            refreshFromServer(showErrors = true)
            val lec = repo.lectureDao.getById(loadedId ?: return@launch) ?: return@launch
            if (lec.serverId != null) {
                loadNotesInternal()
                loadTranscriptInternal()
            }
            startPolling(lec.id)
        }
    }

    fun reloadNotes() {
        viewModelScope.launch { loadNotesInternal() }
    }

    fun reloadTranscript() {
        viewModelScope.launch { loadTranscriptInternal() }
    }

    fun retryUpload() {
        val id = loadedId ?: return
        viewModelScope.launch {
            repo.retryLecture(id)
            message = "Odesílání spuštěno"
            startPolling(id)
        }
    }

    fun reprocess() {
        val id = loadedId ?: return
        viewModelScope.launch {
            when (val res = repo.reprocessLecture(id)) {
                is ApiResult.Ok -> {
                    message = "Přepracování naplánováno"
                    startPolling(id)
                }
                is ApiResult.Err -> message = res.message
            }
        }
    }

    fun deleteLocal() {
        val id = loadedId ?: return
        viewModelScope.launch {
            repo.discardLecture(id)
            deleted = true
        }
    }

    fun downloadNotesDocx() {
        val id = loadedId ?: return
        viewModelScope.launch {
            val lec = repo.lectureDao.getById(id) ?: return@launch
            val sid = lec.serverId
            if (sid == null) {
                message = "Přednáška ještě není na serveru."
                return@launch
            }
            busyDownload = true
            when (val res = repo.downloadLectureNotesDocx(sid, lec.title)) {
                is ApiResult.Ok -> {
                    message = "Uloženo: ${res.value.name}"
                    FileOpener.open(container.appContext, res.value, DOCX_MIME)
                }
                is ApiResult.Err -> message = res.message
            }
            busyDownload = false
        }
    }

    fun consumeMessage() {
        message = null
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }

    companion object {
        const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val PDF_MIME = "application/pdf"
    }
}
