package com.surfy.actionrecorder.upload

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.surfy.actionrecorder.ActionRecorderApp
import com.surfy.actionrecorder.data.UploadOutcome
import com.surfy.actionrecorder.util.NetworkUtils

/** Uploads one finalized audio segment, creating the remote lecture first when needed. */
class SegmentUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ActionRecorderApp ?: return Result.failure()
        val container = app.container
        val lectureId = inputData.getString(KEY_LECTURE_ID) ?: return Result.failure()
        val index = inputData.getInt(KEY_INDEX, -1)
        if (index < 0) return Result.failure()

        if (container.settings.isWifiOnly() && !NetworkUtils.isUnmetered(applicationContext)) {
            return Result.retry()
        }

        return when (container.repository.uploadSegmentNow(lectureId, index)) {
            is UploadOutcome.Success -> Result.success()
            is UploadOutcome.Retry -> Result.retry()
            is UploadOutcome.Failure -> Result.failure()
        }
    }

    companion object {
        const val KEY_LECTURE_ID = "lectureId"
        const val KEY_INDEX = "index"
    }
}

/** Calls POST /api/lectures/{id}/complete once all segments are uploaded. */
class CompleteLectureWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ActionRecorderApp ?: return Result.failure()
        val container = app.container
        val lectureId = inputData.getString(KEY_LECTURE_ID) ?: return Result.failure()

        if (container.settings.isWifiOnly() && !NetworkUtils.isUnmetered(applicationContext)) {
            return Result.retry()
        }

        return when (container.repository.completeLectureNow(lectureId)) {
            is UploadOutcome.Success -> Result.success()
            is UploadOutcome.Retry -> Result.retry()
            is UploadOutcome.Failure -> Result.failure()
        }
    }

    companion object {
        const val KEY_LECTURE_ID = "lectureId"
    }
}
