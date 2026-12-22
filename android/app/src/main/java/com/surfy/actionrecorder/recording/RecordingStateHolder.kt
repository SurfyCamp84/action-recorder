package com.surfy.actionrecorder.recording

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class RecordingUiState(
    val active: Boolean = false,
    val lectureId: String? = null,
    val startedAtElapsed: Long = 0L,
    val elapsedMs: Long = 0L,
    val segmentIndex: Int = 0,
    val segmentDurationMs: Long = 300_000L,
    val level: Float = 0f,
    val micSilenced: Boolean = false,
    val batteryLevel: Int? = null,
    val batteryLow: Boolean = false,
    val warning: String? = null,
    val error: String? = null,
    val stopping: Boolean = false
)

/** Process-wide state shared between RecordingService and the Compose UI. */
object RecordingStateHolder {
    private val _state = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = _state.asStateFlow()

    fun update(transform: (RecordingUiState) -> RecordingUiState) {
        _state.update(transform)
    }

    fun start(lectureId: String, firstSegmentIndex: Int, segmentDurationMs: Long, startedAtElapsed: Long) {
        _state.value = RecordingUiState(
            active = true,
            lectureId = lectureId,
            startedAtElapsed = startedAtElapsed,
            elapsedMs = 0L,
            segmentIndex = firstSegmentIndex,
            segmentDurationMs = segmentDurationMs
        )
    }

    fun onSegmentStarted(index: Int, segmentDurationMs: Long) {
        _state.update {
            it.copy(active = true, segmentIndex = index, segmentDurationMs = segmentDurationMs)
        }
    }

    fun setMicSilenced(silenced: Boolean) {
        _state.update { it.copy(micSilenced = silenced) }
    }

    /** Stop was requested; keep active=true until the final segment is saved so Start stays blocked. */
    fun beginStopping() {
        _state.update { it.copy(stopping = true, warning = null) }
    }

    fun fail(message: String) {
        _state.value = RecordingUiState(active = false, error = message)
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun reset() {
        _state.value = RecordingUiState()
    }
}
