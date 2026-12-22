package com.surfy.actionrecorder.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.data.ApiResult
import com.surfy.actionrecorder.data.AppSettings
import com.surfy.actionrecorder.data.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface HealthUi {
    data object Idle : HealthUi
    data object Testing : HealthUi
    data class Result(val ok: Boolean, val message: String) : HealthUi
}

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    private val settingsRepo = container.settings

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val subjectsCount: StateFlow<Int> = repo.subjects.map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val pendingCount: StateFlow<Int> = repo.pendingUploadCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    var serverUrlInput by mutableStateOf("")
        private set
    var tokenInput by mutableStateOf("")
        private set
    var health by mutableStateOf<HealthUi>(HealthUi.Idle)
        private set
    var message by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            val s = settingsRepo.snapshot()
            serverUrlInput = s.serverUrl
            tokenInput = s.token
        }
    }

    fun onServerUrlChange(value: String) {
        serverUrlInput = value
        health = HealthUi.Idle
    }

    fun onTokenChange(value: String) {
        tokenInput = value
        health = HealthUi.Idle
    }

    fun save() {
        val url = SettingsRepository.normalizeServerUrl(serverUrlInput)
        serverUrlInput = url
        viewModelScope.launch {
            if (!settingsRepo.saveServer(url, tokenInput)) {
                message = "Nastavení se nepodařilo uložit."
                return@launch
            }
            tokenInput = settingsRepo.token()
            message = "Nastavení uloženo"
            repo.reschedulePendingUploads(includeFailed = true)
            if (settingsRepo.isConfigured()) {
                repo.refreshSubjects()
                repo.refreshLectures()
            }
        }
    }

    fun testHealth() {
        val url = SettingsRepository.normalizeServerUrl(serverUrlInput)
        serverUrlInput = url
        viewModelScope.launch {
            health = HealthUi.Testing
            // Test the values currently in the fields without persisting them first.
            when (val res = container.api.testConnection(url, tokenInput)) {
                is ApiResult.Ok -> {
                    val info = res.value
                    info.seedYear?.let { settingsRepo.setSeedYear(it) }
                    val extras = buildList {
                        info.subjectCount?.let { add("předmětů: $it") }
                        info.seedYear?.let { add("rok: $it") }
                    }.joinToString(", ")
                    health = HealthUi.Result(
                        ok = true,
                        message = "Server odpovídá (${info.latencyMs} ms${if (extras.isNotBlank()) ", $extras" else ""})"
                    )
                    if (settingsRepo.isConfigured()) {
                        repo.refreshSubjects()
                        repo.refreshLectures()
                    }
                }
                is ApiResult.Err -> health = HealthUi.Result(false, res.message)
            }
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setWifiOnly(enabled)
            repo.reschedulePendingUploads()
        }
    }

    fun setSegmentMinutes(minutes: Int) {
        viewModelScope.launch { settingsRepo.setSegmentMinutes(minutes) }
    }

    fun refreshSubjects() {
        viewModelScope.launch {
            val ok = repo.refreshSubjects()
            message = if (ok) "Předměty aktualizovány" else "Nepodařilo se načíst předměty ze serveru"
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            repo.enqueuePendingUploads(includeFailed = true)
            message = "Odesílání naplánováno"
        }
    }

    fun resetOnboarding() {
        viewModelScope.launch { settingsRepo.setOnboardingDone(false) }
    }

    fun consumeMessage() {
        message = null
    }
}
