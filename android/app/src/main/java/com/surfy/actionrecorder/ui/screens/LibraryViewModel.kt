package com.surfy.actionrecorder.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.data.ApiResult
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LibraryUiState(
    val lectures: List<LectureEntity> = emptyList(),
    val stats: Map<String, LectureSegmentStats> = emptyMap(),
    val refreshing: Boolean = false,
    val message: String? = null
)

class LibraryViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    private val refreshing = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<LibraryUiState> = combine(
        repo.lectures,
        repo.segmentStats,
        refreshing,
        message
    ) { lectures, stats, ref, msg ->
        LibraryUiState(
            lectures = lectures,
            stats = stats.associateBy { it.lectureId },
            refreshing = ref,
            message = msg
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryUiState())

    init {
        refresh(silent = true)
    }

    fun refresh(silent: Boolean = false) {
        if (refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            runCatching { repo.refreshSubjects() }
            when (val res = repo.refreshLectures()) {
                is ApiResult.Ok -> if (!silent) message.value = "Načteno ${res.value} přednášek ze serveru"
                is ApiResult.Err -> {
                    if (container.settings.serverUrl().isNotBlank()) {
                        message.value = "Server: ${res.message}"
                    }
                }
            }
            refreshing.value = false
        }
    }

    fun recover(localId: String) {
        viewModelScope.launch {
            repo.recoverLecture(localId)
            message.value = "Nahrávka se odesílá"
        }
    }

    fun discard(localId: String) {
        viewModelScope.launch {
            repo.discardLecture(localId)
            message.value = "Nahrávka zahozena"
        }
    }

    fun retry(localId: String) {
        viewModelScope.launch {
            repo.retryLecture(localId)
            message.value = "Spouštím znovu…"
        }
    }

    fun consumeMessage() {
        message.value = null
    }
}
