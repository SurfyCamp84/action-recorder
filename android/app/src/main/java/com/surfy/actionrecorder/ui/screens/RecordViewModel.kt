package com.surfy.actionrecorder.ui.screens

import android.Manifest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.data.AppSettings
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.SubjectEntity
import com.surfy.actionrecorder.recording.RecordingService
import com.surfy.actionrecorder.recording.RecordingStateHolder
import com.surfy.actionrecorder.ui.components.hasPermission
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class RecordViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository

    val subjects: StateFlow<List<SubjectEntity>> = repo.subjects
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = container.settings.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val recordingState = RecordingStateHolder.state

    val activeLecture: StateFlow<LectureEntity?> = RecordingStateHolder.state
        .map { it.lectureId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.lectureDao.observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    var selectedSubjectId by mutableStateOf<String?>(null)
        private set
    private var selectedSubjectName: String? = null

    var title by mutableStateOf("")
    var theme by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var starting by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            // Refresh subjects in the background; seed list is already cached locally.
            runCatching { repo.refreshSubjects() }
        }
    }

    fun selectSubject(subject: SubjectEntity) {
        selectedSubjectId = subject.id
        selectedSubjectName = subject.name
    }

    /** Resolves the selection by id, falling back to name after seed subjects are replaced by server subjects. */
    fun resolveSelected(subjects: List<SubjectEntity>): SubjectEntity? {
        val id = selectedSubjectId
        if (id != null) {
            subjects.firstOrNull { it.id == id }?.let { return it }
        }
        val name = selectedSubjectName ?: return null
        return subjects.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }
    }

    fun startRecording() {
        val subject = resolveSelected(subjects.value)
        if (subject == null) {
            message = "Nejdřív vyber předmět."
            return
        }
        if (!settings.value.consentAcknowledged) {
            message = "Potvrď souhlas s nahráváním přednášky."
            return
        }
        if (starting || RecordingStateHolder.state.value.active || RecordingStateHolder.state.value.stopping) return
        if (!hasPermission(container.appContext, Manifest.permission.RECORD_AUDIO)) {
            message = "Chybí oprávnění k mikrofonu. Povol ho tlačítkem výše."
            return
        }
        val t = title.trim()
        val th = theme.trim()
        RecordingStateHolder.clearError()
        starting = true
        viewModelScope.launch {
            try {
                val lecture = repo.createLocalLecture(subject, t, th)
                title = ""
                theme = ""
                try {
                    RecordingService.start(container.appContext, lecture.id)
                } catch (e: Exception) {
                    val msg = "Nepodařilo se spustit nahrávání: ${e.message ?: e.javaClass.simpleName}"
                    runCatching { repo.markRecordingFailed(lecture.id, msg) }
                    message = msg
                    return@launch
                }
                // Create the lecture on the server right away when possible; offline it is created on first upload.
                container.applicationScope.launch {
                    runCatching { repo.ensureRemoteLecture(lecture.id) }
                }
                // Keep Start disabled until the service reports active/error (or a short timeout).
                withTimeoutOrNull(5000) {
                    RecordingStateHolder.state.first { it.active || it.error != null || it.stopping }
                }
            } finally {
                starting = false
            }
        }
    }

    fun stopRecording() {
        RecordingService.stop(container.appContext)
    }

    fun setConsent(checked: Boolean) {
        viewModelScope.launch { container.settings.setConsentAcknowledged(checked) }
    }

    fun clearRecordingError() {
        RecordingStateHolder.clearError()
    }

    fun consumeMessage() {
        message = null
    }
}
