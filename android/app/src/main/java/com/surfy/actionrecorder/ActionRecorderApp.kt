package com.surfy.actionrecorder

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.surfy.actionrecorder.data.ApiClient
import com.surfy.actionrecorder.data.AppRepository
import com.surfy.actionrecorder.data.SettingsRepository
import com.surfy.actionrecorder.data.db.AppDatabase
import com.surfy.actionrecorder.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(val appContext: Context) {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, "action-recorder.db")
            .fallbackToDestructiveMigration()
            .build()
    }
    val settings: SettingsRepository by lazy { SettingsRepository(appContext) }
    val api: ApiClient by lazy { ApiClient(settings) }
    val repository: AppRepository by lazy {
        AppRepository(appContext, database, settings, api, applicationScope)
    }
}

class ActionRecorderApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NotificationHelper.createChannels(this)
        container.applicationScope.launch {
            runCatching { container.repository.initialize() }
        }
    }
}
