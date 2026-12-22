package com.surfy.actionrecorder.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A lecture as known locally. [id] is a local UUID for recordings created on this device,
 * or the server id for lectures fetched from GET /api/lectures. [serverId] is filled in
 * after the lecture has been created on the server via POST /api/lectures.
 */
@Entity(tableName = "lectures")
data class LectureEntity(
    @PrimaryKey val id: String,
    val serverId: String? = null,
    val year: Int = 2026,
    val subjectId: String = "",
    val subjectName: String = "",
    val teacherName: String? = null,
    val theme: String = "",
    val title: String = "",
    val recordedAt: String = "",
    val durationSec: Long = 0,
    /** Local lifecycle or normalized server status (recording, interrupted, recorded, uploaded, processing, done, error, ...). */
    val status: String = "recording",
    /** Raw status last reported by the server. */
    val serverStatus: String? = null,
    val error: String? = null,
    /** True when the lecture was fetched from the server (read-only remote entry). */
    val remote: Boolean = false,
    /** True once recording stopped and completion should be sent to the server. */
    val completeRequested: Boolean = false,
    /** True once POST /api/lectures/{id}/complete succeeded. */
    val completeSent: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "segments",
    indices = [
        Index(value = ["lectureId", "index"], unique = true),
        Index(value = ["lectureId"])
    ]
)
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val lectureId: String,
    val index: Int,
    val filePath: String,
    val fileName: String,
    /** "aac" (ADTS) or "m4a" (MPEG_4 fallback). */
    val format: String,
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val sha256: String = "",
    /** PENDING, UPLOADED or FAILED. */
    val uploadState: String = "PENDING",
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val uploadedAt: Long? = null
)

@Entity(tableName = "subjects")
data class SubjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val teacherId: String? = null,
    val teacherName: String? = null,
    val keytermsJson: String = "[]",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cache")
data class CacheEntity(
    @PrimaryKey val key: String,
    val json: String,
    val updatedAt: Long
)

/** Aggregate segment upload counts per lecture. */
data class LectureSegmentStats(
    val lectureId: String,
    val total: Int,
    val uploaded: Int,
    val failed: Int
)
