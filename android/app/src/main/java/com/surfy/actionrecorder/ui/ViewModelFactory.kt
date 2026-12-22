package com.surfy.actionrecorder.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.ui.screens.HodinyLectureViewModel
import com.surfy.actionrecorder.ui.screens.LectureDetailViewModel
import com.surfy.actionrecorder.ui.screens.LibraryViewModel
import com.surfy.actionrecorder.ui.screens.NotesViewModel
import com.surfy.actionrecorder.ui.screens.RecordViewModel
import com.surfy.actionrecorder.ui.screens.SettingsViewModel

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val vm: ViewModel = when {
            modelClass.isAssignableFrom(RecordViewModel::class.java) -> RecordViewModel(container)
            modelClass.isAssignableFrom(LibraryViewModel::class.java) -> LibraryViewModel(container)
            modelClass.isAssignableFrom(LectureDetailViewModel::class.java) -> LectureDetailViewModel(container)
            modelClass.isAssignableFrom(NotesViewModel::class.java) -> NotesViewModel(container)
            modelClass.isAssignableFrom(HodinyLectureViewModel::class.java) -> HodinyLectureViewModel(container)
            modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(container)
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
        return vm as T
    }
}
