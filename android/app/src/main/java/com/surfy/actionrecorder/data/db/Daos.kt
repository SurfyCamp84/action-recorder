package com.surfy.actionrecorder.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LectureDao {
    @Query("SELECT * FROM lectures ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<LectureEntity>>

    @Query("SELECT * FROM lectures ORDER BY createdAt DESC")
    suspend fun getAll(): List<LectureEntity>

    @Query("SELECT * FROM lectures WHERE id = :id")
    fun observeById(id: String): Flow<LectureEntity?>

    @Query("SELECT * FROM lectures WHERE id = :id")
    suspend fun getById(id: String): LectureEntity?

    @Query("SELECT * FROM lectures WHERE serverId = :serverId LIMIT 1")
    suspend fun getByServerId(serverId: String): LectureEntity?

    @Query("SELECT * FROM lectures WHERE status = :status")
    suspend fun getByStatus(status: String): List<LectureEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(lecture: LectureEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(lectures: List<LectureEntity>)

    @Update
    suspend fun update(lecture: LectureEntity)

    @Query("DELETE FROM lectures WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE lectures SET serverId = :serverId, updatedAt = :now WHERE id = :id")
    suspend fun setServerId(id: String, serverId: String, now: Long)

    @Query("UPDATE lectures SET subjectId = :subjectId, updatedAt = :now WHERE id = :id")
    suspend fun setSubjectId(id: String, subjectId: String, now: Long)

    @Query("UPDATE lectures SET serverId = NULL, completeSent = 0, status = 'recorded', error = NULL, updatedAt = :now WHERE id = :id")
    suspend fun clearRemoteLink(id: String, now: Long)

    @Query("UPDATE lectures SET status = :status, error = :error, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: String, status: String, error: String?, now: Long)

    @Query("UPDATE lectures SET status = :status, serverStatus = :serverStatus, error = :error, completeSent = :completeSent, updatedAt = :now WHERE id = :id")
    suspend fun setServerResult(id: String, status: String, serverStatus: String?, error: String?, completeSent: Boolean, now: Long)

    @Query("UPDATE lectures SET status = 'recorded', completeRequested = 1, durationSec = :durationSec, error = NULL, updatedAt = :now WHERE id = :id")
    suspend fun markRecordingStopped(id: String, durationSec: Long, now: Long)

    @Query("UPDATE lectures SET status = 'recorded', completeRequested = 1, error = NULL, updatedAt = :now WHERE id = :id")
    suspend fun markCompleteRequested(id: String, now: Long)

    @Query("UPDATE lectures SET error = NULL, updatedAt = :now WHERE id = :id")
    suspend fun clearError(id: String, now: Long)

    @Query("UPDATE lectures SET error = :error, updatedAt = :now WHERE id = :id")
    suspend fun setError(id: String, error: String?, now: Long)
}

@Dao
interface SegmentDao {
    @Query("SELECT * FROM segments WHERE lectureId = :lectureId ORDER BY `index` ASC")
    fun observeByLecture(lectureId: String): Flow<List<SegmentEntity>>

    @Query("SELECT * FROM segments WHERE lectureId = :lectureId ORDER BY `index` ASC")
    suspend fun getByLecture(lectureId: String): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE lectureId = :lectureId AND `index` = :index LIMIT 1")
    suspend fun getByIndex(lectureId: String, index: Int): SegmentEntity?

    @Query("SELECT MAX(`index`) FROM segments WHERE lectureId = :lectureId")
    suspend fun maxIndex(lectureId: String): Int?

    @Query("SELECT * FROM segments WHERE uploadState != 'UPLOADED' ORDER BY lectureId, `index`")
    suspend fun getPending(): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE lectureId = :lectureId AND uploadState != 'UPLOADED'")
    suspend fun getNotUploaded(lectureId: String): List<SegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(segment: SegmentEntity): Long

    @Query("UPDATE segments SET uploadState = :state, lastError = :error, attempts = :attempts, uploadedAt = :uploadedAt WHERE id = :id")
    suspend fun updateUploadState(id: Long, state: String, error: String?, attempts: Int, uploadedAt: Long?)

    @Query("UPDATE segments SET durationMs = :durationMs, sizeBytes = :size, sha256 = :sha256 WHERE id = :id")
    suspend fun updateFileInfo(id: Long, durationMs: Long, size: Long, sha256: String)

    @Query("DELETE FROM segments WHERE lectureId = :lectureId")
    suspend fun deleteByLecture(lectureId: String)

    @Query("UPDATE segments SET uploadState = 'PENDING', lastError = NULL, attempts = 0 WHERE lectureId = :lectureId AND uploadState != 'UPLOADED'")
    suspend fun resetFailedForLecture(lectureId: String)

    @Query("UPDATE segments SET uploadState = 'PENDING', lastError = NULL, attempts = 0, uploadedAt = NULL WHERE lectureId = :lectureId")
    suspend fun resetAllForLecture(lectureId: String)

    @Query("SELECT lectureId, COUNT(*) AS total, SUM(CASE WHEN uploadState = 'UPLOADED' THEN 1 ELSE 0 END) AS uploaded, SUM(CASE WHEN uploadState = 'FAILED' THEN 1 ELSE 0 END) AS failed FROM segments GROUP BY lectureId")
    fun observeStats(): Flow<List<LectureSegmentStats>>

    @Query("SELECT COUNT(*) FROM segments WHERE uploadState != 'UPLOADED'")
    fun observePendingCount(): Flow<Int>
}

@Dao
interface SubjectDao {
    @Query("SELECT * FROM subjects ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<SubjectEntity>>

    @Query("SELECT * FROM subjects ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAll(): List<SubjectEntity>

    @Query("SELECT * FROM subjects WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SubjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(subjects: List<SubjectEntity>)

    @Query("DELETE FROM subjects WHERE id LIKE 'seed-%'")
    suspend fun deleteSeeds()

    @Query("SELECT COUNT(*) FROM subjects")
    suspend fun count(): Int
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache WHERE key = :key LIMIT 1")
    suspend fun get(key: String): CacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: CacheEntity)

    @Query("DELETE FROM cache WHERE key = :key")
    suspend fun delete(key: String)
}
