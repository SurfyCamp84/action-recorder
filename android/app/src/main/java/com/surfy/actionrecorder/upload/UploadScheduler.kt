package com.surfy.actionrecorder.upload

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.surfy.actionrecorder.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class UploadScheduler(
    private val context: Context,
    private val settings: SettingsRepository
) {
    private suspend fun constraints(): Constraints {
        val wifiOnly = settings.isWifiOnly()
        return Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
    }

    suspend fun enqueueSegment(localLectureId: String, index: Int) {
        val request = OneTimeWorkRequestBuilder<SegmentUploadWorker>()
            .setInputData(
                workDataOf(
                    SegmentUploadWorker.KEY_LECTURE_ID to localLectureId,
                    SegmentUploadWorker.KEY_INDEX to index
                )
            )
            .setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("upload")
            .addTag("lecture-$localLectureId")
            .build()
        withContext(Dispatchers.IO) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "segment-$localLectureId-$index",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    suspend fun enqueueComplete(localLectureId: String) {
        val request = OneTimeWorkRequestBuilder<CompleteLectureWorker>()
            .setInputData(workDataOf(CompleteLectureWorker.KEY_LECTURE_ID to localLectureId))
            .setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("complete")
            .addTag("lecture-$localLectureId")
            .build()
        withContext(Dispatchers.IO) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "complete-$localLectureId",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    suspend fun cancelForLecture(localLectureId: String) {
        withContext(Dispatchers.IO) {
            WorkManager.getInstance(context).cancelAllWorkByTag("lecture-$localLectureId")
        }
    }
}
