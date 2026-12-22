package com.surfy.actionrecorder.data

import android.content.Context
import com.surfy.actionrecorder.data.db.AppDatabase
import com.surfy.actionrecorder.data.db.CacheEntity
import com.surfy.actionrecorder.data.db.LectureEntity
import com.surfy.actionrecorder.data.db.LectureSegmentStats
import com.surfy.actionrecorder.data.db.SegmentEntity
import com.surfy.actionrecorder.data.db.SubjectEntity
import com.surfy.actionrecorder.recording.RecordingStateHolder
import com.surfy.actionrecorder.upload.UploadScheduler
import com.surfy.actionrecorder.util.FileOpener
import com.surfy.actionrecorder.util.Formats
import com.surfy.actionrecorder.util.Hashing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

sealed interface UploadOutcome {
    data object Success : UploadOutcome
    data class Retry(val message: String) : UploadOutcome
    data class Failure(val message: String) : UploadOutcome
}

class AppRepository(
    private val appContext: Context,
    val db: AppDatabase,
    val settings: SettingsRepository,
    val api: ApiClient,
    private val scope: CoroutineScope
) {
    val lectureDao = db.lectureDao()
    val segmentDao = db.segmentDao()
    val subjectDao = db.subjectDao()
    val cacheDao = db.cacheDao()

    private val scheduler = UploadScheduler(appContext, settings)
    private val lectureMutex = Mutex()

    val lectures: Flow<List<LectureEntity>> = lectureDao.observeAll()
    val subjects: Flow<List<SubjectEntity>> = subjectDao.observeAll()
    val segmentStats: Flow<List<LectureSegmentStats>> = segmentDao.observeStats()
    val pendingUploadCount: Flow<Int> = segmentDao.observePendingCount()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun recordingsDir(lectureId: String): File = File(File(appContext.filesDir, "recordings"), lectureId)

    // ---------------------------------------------------------------------
    // Startup / subjects
    // ---------------------------------------------------------------------

    suspend fun initialize() {
        if (subjectDao.count() == 0) seedSubjects()
        recoverInterruptedRecordings()
        enqueuePendingUploads()
        if (settings.isConfigured()) {
            refreshSubjects()
            refreshLectures()
        }
    }

    suspend fun seedSubjects() {
        val now = System.currentTimeMillis()
        val seeds = listOf(
            Triple("seed-01-cesky-jazyk", "Český jazyk a literatura", "Posoldová Petra"),
            Triple("seed-02-anglicky-jazyk", "Anglický jazyk", "Kvisová Tereza"),
            Triple("seed-03-anglicky-jazyk-konverzace", "Anglický jazyk konverzace", "Weiglhofer Frederick"),
            Triple("seed-04-nemecky-jazyk", "Německý jazyk", "Větrovská Marta"),
            Triple("seed-05-matematika", "Matematika", "Maček Jiří"),
            Triple("seed-06-informatika", "Informatika", "Porschová Andrea"),
            Triple("seed-07-dejepis", "Dějepis", "Kolářová Věra"),
            Triple("seed-08-zsv", "Základy společenských věd", "Nováková Tamara"),
            Triple("seed-09-fyzika", "Fyzika", "Kopecký Jan"),
            Triple("seed-10-chemie", "Chemie", "Horníková Daniela"),
            Triple("seed-11-biologie", "Biologie", "Dandová Dagmar"),
            Triple("seed-12-geografie", "Geografie", "Kozáková Martina"),
            Triple("seed-13-vytvarna-vychova", "Výtvarná výchova", "Kučerová Kateřina"),
            Triple("seed-14-telesna-vychova", "Tělesná výchova", "Procházka Martin")
        )
        subjectDao.upsertAll(
            seeds.map { (id, name, teacher) ->
                SubjectEntity(
                    id = id,
                    name = name,
                    teacherId = null,
                    teacherName = teacher,
                    keytermsJson = "[]",
                    updatedAt = now
                )
            }
        )
    }

    /** Returns true when the remote list was fetched and cached. */
    suspend fun refreshSubjects(): Boolean {
        return when (val res = api.getSubjects()) {
            is ApiResult.Ok -> {
                val remote = res.value
                if (remote.isNotEmpty()) {
                    subjectDao.deleteSeeds()
                    val now = System.currentTimeMillis()
                    subjectDao.upsertAll(
                        remote.map { dto ->
                            SubjectEntity(
                                id = dto.id,
                                name = dto.name,
                                teacherId = dto.teacherId,
                                teacherName = dto.teacherName,
                                keytermsJson = buildJsonArray {
                                    dto.keyterms.forEach { add(JsonPrimitive(it)) }
                                }.toString(),
                                updatedAt = now
                            )
                        }
                    )
                }
                true
            }
            is ApiResult.Err -> {
                if (subjectDao.count() == 0) seedSubjects()
                false
            }
        }
    }

    // ---------------------------------------------------------------------
    // Recording lifecycle
    // ---------------------------------------------------------------------

    suspend fun createLocalLecture(subject: SubjectEntity, title: String, theme: String): LectureEntity {
        val now = System.currentTimeMillis()
        val isoNow = Instant.now().toString()
        val lecture = LectureEntity(
            id = UUID.randomUUID().toString(),
            year = settings.snapshot().seedYear,
            subjectId = subject.id,
            subjectName = subject.name,
            teacherName = subject.teacherName,
            theme = theme.trim(),
            title = title.trim().ifBlank { "Přednáška – ${subject.name} – ${Formats.formatDate(isoNow)}" },
            recordedAt = isoNow,
            status = "recording",
            createdAt = now,
            updatedAt = now
        )
        lectureDao.upsert(lecture)
        return lecture
    }

    /** Called when a segment closes (rotation or stop). Hashes the file and queues upload. */
    suspend fun saveFinalizedSegment(
        lectureId: String,
        index: Int,
        file: File,
        format: String,
        durationMs: Long
    ): SegmentEntity? {
        if (!file.exists() || file.length() == 0L) return null
        val size = file.length()
        val sha = runCatching { Hashing.sha256Hex(file) }.getOrDefault("")
        val segment = SegmentEntity(
            lectureId = lectureId,
            index = index,
            filePath = file.absolutePath,
            fileName = file.name,
            format = format,
            durationMs = durationMs.coerceAtLeast(0),
            sizeBytes = size,
            sha256 = sha,
            uploadState = "PENDING",
            createdAt = System.currentTimeMillis()
        )
        val id = segmentDao.upsert(segment)
        return segment.copy(id = id)
    }

    suspend fun enqueueSegmentUpload(lectureId: String, index: Int) {
        scheduler.enqueueSegment(lectureId, index)
    }

    suspend fun markRecordingStopped(lectureId: String, durationSec: Long) {
        lectureDao.markRecordingStopped(lectureId, durationSec, System.currentTimeMillis())
    }

    suspend fun markRecordingFailed(lectureId: String, message: String) {
        lectureDao.setStatus(lectureId, "error", message, System.currentTimeMillis())
    }

    suspend fun enqueueCompleteIfReady(lectureId: String) {
        val lecture = lectureDao.getById(lectureId) ?: return
        if (!lecture.completeRequested || lecture.completeSent) return
        val all = segmentDao.getByLecture(lectureId)
        if (all.isEmpty()) return
        if (all.all { it.uploadState == "UPLOADED" }) {
            scheduler.enqueueComplete(lectureId)
        }
    }

    private suspend fun enqueueForLecture(lectureId: String, includeFailed: Boolean = false) {
        val lecture = lectureDao.getById(lectureId) ?: return
        if (lecture.status == "recording") return
        if (includeFailed) segmentDao.resetFailedForLecture(lectureId)
        val segments = segmentDao.getByLecture(lectureId)
        segments.filter { it.uploadState != "UPLOADED" && it.uploadState != "FAILED" }
            .forEach { scheduler.enqueueSegment(lectureId, it.index) }
        if (lecture.completeRequested && !lecture.completeSent) {
            if (segments.isNotEmpty() && segments.all { it.uploadState == "UPLOADED" }) {
                scheduler.enqueueComplete(lectureId)
            }
        }
    }

    /**
     * Re-enqueues all pending uploads; also used after changing Wi-Fi-only / connectivity.
     * [includeFailed] is for explicit user actions (Save / "Odeslat vše") so permanently failed
     * segments are retried after the user fixes the URL or token.
     */
    suspend fun enqueuePendingUploads(includeFailed: Boolean = false) {
        val allLectures = lectureDao.getAll()
        for (lecture in allLectures) {
            if (lecture.remote) continue
            if (lecture.status == "interrupted" || lecture.status == "recording") continue
            enqueueForLecture(lecture.id, includeFailed)
        }
    }

    suspend fun reschedulePendingUploads(includeFailed: Boolean = false) {
        enqueuePendingUploads(includeFailed)
    }

    // ---------------------------------------------------------------------
    // Recovery of unfinalized segments
    // ---------------------------------------------------------------------

    /**
     * On app start any lecture still marked "recording" was interrupted by a process kill.
     * Scan its directory, register unfinalized segment files and mark the lecture interrupted
     * so the UI can offer "Obnovit a odeslat" / "Zahodit".
     */
    suspend fun recoverInterruptedRecordings() {
        val now = System.currentTimeMillis()
        val activeId = RecordingStateHolder.state.value.lectureId
        val stale = lectureDao.getByStatus("recording")
        for (lecture in stale) {
            if (lecture.id == activeId) continue
            // Grace window for a lecture just created while the app is starting up.
            if (now - lecture.createdAt < 10_000) continue
            recoverLectureFiles(lecture)
            lectureDao.setStatus(
                lecture.id,
                "interrupted",
                "Nahrávání bylo přerušeno. Můžeš nahrávku obnovit a odeslat, nebo ji zahodit.",
                now
            )
        }
    }

    private val segmentFileRegex = Regex("^segment-(\\d+)\\.(aac|m4a)$")

    suspend fun recoverLectureFiles(lecture: LectureEntity) {
        val dir = recordingsDir(lecture.id)
        val existing = segmentDao.getByLecture(lecture.id).associateBy { it.index }
        val filesByIndex = mutableMapOf<Int, File>()
        if (dir.isDirectory) {
            dir.listFiles()?.forEach { f ->
                val m = segmentFileRegex.matchEntire(f.name) ?: return@forEach
                val idx = m.groupValues[1].toIntOrNull() ?: return@forEach
                if (f.length() > 0) filesByIndex[idx] = f
            }
        }
        for ((index, file) in filesByIndex) {
            val seg = existing[index]
            if (seg == null) {
                val format = if (file.extension.lowercase() == "aac") "aac" else "m4a"
                val size = file.length()
                val sha = runCatching { Hashing.sha256Hex(file) }.getOrDefault("")
                segmentDao.upsert(
                    SegmentEntity(
                        lectureId = lecture.id,
                        index = index,
                        filePath = file.absolutePath,
                        fileName = file.name,
                        format = format,
                        durationMs = Formats.estimateDurationMs(size),
                        sizeBytes = size,
                        sha256 = sha,
                        uploadState = "PENDING",
                        createdAt = file.lastModified()
                    )
                )
            } else if (seg.sizeBytes != file.length() || seg.sha256.isBlank()) {
                val size = file.length()
                val sha = runCatching { Hashing.sha256Hex(file) }.getOrDefault(seg.sha256)
                val duration = if (seg.durationMs > 0) seg.durationMs else Formats.estimateDurationMs(size)
                segmentDao.updateFileInfo(seg.id, duration, size, sha)
            }
        }
    }

    /** User confirmed recovery of an interrupted lecture: queue all segments + completion. */
    suspend fun recoverLecture(localId: String) {
        val lecture = lectureDao.getById(localId) ?: return
        recoverLectureFiles(lecture)
        val segments = segmentDao.getByLecture(localId)
        if (segments.isEmpty()) {
            lectureDao.setStatus(localId, "error", "Žádný audio soubor k odeslání.", System.currentTimeMillis())
            return
        }
        segmentDao.resetFailedForLecture(localId)
        lectureDao.markCompleteRequested(localId, System.currentTimeMillis())
        enqueueForLecture(localId)
    }

    suspend fun discardLecture(localId: String) {
        scheduler.cancelForLecture(localId)
        val lecture = lectureDao.getById(localId)
        if (lecture != null && !lecture.remote) {
            recordingsDir(localId).deleteRecursively()
            segmentDao.deleteByLecture(localId)
            lectureDao.deleteById(localId)
        }
    }

    suspend fun retryLecture(localId: String) {
        val lecture = lectureDao.getById(localId) ?: return
        val now = System.currentTimeMillis()
        val segments = segmentDao.getByLecture(localId)
        if (segments.isEmpty()) {
            lectureDao.setStatus(localId, "error", "Nahrávka neobsahuje žádný audio segment.", now)
            return
        }
        segmentDao.resetFailedForLecture(localId)
        lectureDao.clearError(localId, now)
        if (lecture.completeSent) {
            // Server-side processing error: re-queue the lecture instead of re-uploading.
            when (val res = reprocessLecture(localId)) {
                is ApiResult.Ok -> Unit
                is ApiResult.Err -> lectureDao.setStatus(localId, "error", res.message, System.currentTimeMillis())
            }
            return
        }
        if (lecture.status != "recording") {
            lectureDao.markCompleteRequested(localId, now)
        }
        enqueueForLecture(localId)
    }

    suspend fun reprocessLecture(localId: String): ApiResult<String> {
        val lecture = lectureDao.getById(localId) ?: return ApiResult.Err("Přednáška nenalezena")
        val serverId = lecture.serverId ?: return ApiResult.Err("Přednáška zatím není na serveru")
        val res = api.reprocessLecture(serverId)
        if (res is ApiResult.Ok) {
            lectureDao.setStatus(localId, "processing", null, System.currentTimeMillis())
        }
        return res
    }

    // ---------------------------------------------------------------------
    // Remote lecture sync
    // ---------------------------------------------------------------------

    suspend fun refreshLectures(): ApiResult<Int> {
        return when (val res = api.getLectures()) {
            is ApiResult.Ok -> {
                mergeRemoteLectures(res.value)
                ApiResult.Ok(res.value.size)
            }
            is ApiResult.Err -> res
        }
    }

    suspend fun mergeRemoteLectures(remote: List<RemoteLectureDto>) {
        val now = System.currentTimeMillis()
        val subjectNames = subjectDao.getAll().associate { it.id to it.name }
        for (r in remote) {
            val existing = lectureDao.getByServerId(r.id)
            if (existing != null) {
                val authoritative = existing.remote || existing.completeSent
                val normalized = Formats.normalizeRemoteStatus(r.status)
                val updated = existing.copy(
                    year = r.year ?: existing.year,
                    subjectId = r.subjectId ?: existing.subjectId,
                    subjectName = r.subjectName?.takeIf { it.isNotBlank() }
                        ?: subjectNames[r.subjectId]
                        ?: existing.subjectName,
                    teacherName = r.teacherName ?: existing.teacherName,
                    theme = if (authoritative && r.theme.isNotBlank()) r.theme else existing.theme,
                    title = if (authoritative && r.title.isNotBlank()) r.title else existing.title,
                    recordedAt = r.recordedAt?.takeIf { it.isNotBlank() } ?: existing.recordedAt,
                    durationSec = r.durationSec?.takeIf { it > 0 } ?: existing.durationSec,
                    status = if (authoritative) normalized else existing.status,
                    serverStatus = r.status,
                    error = if (authoritative) r.error else existing.error,
                    updatedAt = now
                )
                if (updated != existing) lectureDao.update(updated)
            } else {
                val byId = lectureDao.getById(r.id)
                if (byId != null && byId.remote) {
                    val updated = byId.copy(
                        year = r.year ?: byId.year,
                        subjectId = r.subjectId ?: byId.subjectId,
                        subjectName = r.subjectName?.takeIf { it.isNotBlank() }
                            ?: subjectNames[r.subjectId] ?: byId.subjectName,
                        teacherName = r.teacherName ?: byId.teacherName,
                        theme = r.theme.ifBlank { byId.theme },
                        title = r.title.ifBlank { byId.title },
                        recordedAt = r.recordedAt?.takeIf { it.isNotBlank() } ?: byId.recordedAt,
                        durationSec = r.durationSec?.takeIf { it > 0 } ?: byId.durationSec,
                        status = Formats.normalizeRemoteStatus(r.status),
                        serverStatus = r.status,
                        error = r.error,
                        updatedAt = now
                    )
                    if (updated != byId) lectureDao.update(updated)
                } else {
                    lectureDao.upsert(
                        LectureEntity(
                            id = r.id,
                            serverId = r.id,
                            year = r.year ?: 2026,
                            subjectId = r.subjectId ?: "",
                            subjectName = r.subjectName?.takeIf { it.isNotBlank() }
                                ?: subjectNames[r.subjectId] ?: "Ostatní",
                            teacherName = r.teacherName,
                            theme = r.theme,
                            title = r.title.ifBlank { "Přednáška" },
                            recordedAt = r.recordedAt ?: "",
                            durationSec = r.durationSec ?: 0,
                            status = Formats.normalizeRemoteStatus(r.status),
                            serverStatus = r.status,
                            error = r.error,
                            remote = true,
                            completeRequested = true,
                            completeSent = true,
                            createdAt = Formats.parseIsoMillis(r.recordedAt) ?: now,
                            updatedAt = now
                        )
                    )
                }
            }
        }
    }

    suspend fun refreshLectureFromServer(localId: String): ApiResult<LectureEntity?> {
        val lecture = lectureDao.getById(localId) ?: return ApiResult.Err("Přednáška nenalezena")
        val serverId = lecture.serverId ?: return ApiResult.Err("Přednáška zatím není na serveru")
        return when (val res = api.getLecture(serverId)) {
            is ApiResult.Ok -> {
                mergeRemoteLectures(listOf(res.value))
                ApiResult.Ok(lectureDao.getById(localId))
            }
            is ApiResult.Err -> res
        }
    }

    // ---------------------------------------------------------------------
    // Remote lecture creation + uploads
    // ---------------------------------------------------------------------

    private suspend fun resolveSubjectId(lecture: LectureEntity): String {
        val cached = subjectDao.getAll()
        cached.firstOrNull { it.id == lecture.subjectId && !it.id.startsWith("seed-") }?.let { return it.id }
        if (settings.isConfigured()) refreshSubjects()
        val fresh = subjectDao.getAll()
        val byName = fresh.firstOrNull { it.name.trim().equals(lecture.subjectName.trim(), ignoreCase = true) }
        return byName?.id ?: lecture.subjectId
    }

    /** Creates the lecture on the server once; safe to call concurrently. Returns the server id. */
    suspend fun ensureRemoteLecture(localId: String): ApiResult<String> {
        lectureDao.getById(localId)?.serverId?.let { return ApiResult.Ok(it) }
        return lectureMutex.withLock {
            val lecture = lectureDao.getById(localId) ?: return@withLock ApiResult.Err("Přednáška nenalezena")
            lecture.serverId?.let { return@withLock ApiResult.Ok(it) }
            val subjectId = resolveSubjectId(lecture)
            if (subjectId.startsWith("seed-")) {
                return@withLock ApiResult.Err(
                    "Předmět se ještě nepodařilo spárovat se serverem (načítám předměty).",
                    null,
                    true
                )
            }
            when (val res = api.createLecture(
                localId = lecture.id,
                year = lecture.year,
                subjectId = subjectId,
                theme = lecture.theme,
                title = lecture.title,
                recordedAt = lecture.recordedAt
            )) {
                is ApiResult.Ok -> {
                    val now = System.currentTimeMillis()
                    lectureDao.setServerId(lecture.id, res.value.id, now)
                    if (subjectId != lecture.subjectId) lectureDao.setSubjectId(lecture.id, subjectId, now)
                    ApiResult.Ok(res.value.id)
                }
                is ApiResult.Err -> res
            }
        }
    }

    private fun isRetryable(err: ApiResult.Err): Boolean {
        if (err.isConfiguration) return false
        val code = err.code
        return err.isNetwork || code == null || code == 408 || code == 429 || code >= 500
    }

    /** Server lost/never had the lecture (DB reset): drop the stale id, re-upload all segments and recreate it. */
    private suspend fun resetRemoteLecture(localId: String) {
        val now = System.currentTimeMillis()
        lectureDao.clearRemoteLink(localId, now)
        segmentDao.resetAllForLecture(localId)
        enqueueForLecture(localId)
    }

    suspend fun uploadSegmentNow(localId: String, index: Int): UploadOutcome {
        val lecture = lectureDao.getById(localId) ?: return UploadOutcome.Success
        val segment = segmentDao.getByIndex(localId, index) ?: return UploadOutcome.Success
        if (segment.uploadState == "UPLOADED") {
            enqueueCompleteIfReady(localId)
            return UploadOutcome.Success
        }
        val file = File(segment.filePath)
        if (!file.exists() || file.length() == 0L) {
            val msg = "Soubor segmentu ${segment.fileName} chybí"
            segmentDao.updateUploadState(segment.id, "FAILED", msg, segment.attempts + 1, null)
            return UploadOutcome.Failure(msg)
        }
        val serverId = when (val ensure = ensureRemoteLecture(localId)) {
            is ApiResult.Ok -> ensure.value
            is ApiResult.Err -> {
                val retryable = isRetryable(ensure)
                segmentDao.updateUploadState(
                    segment.id,
                    if (retryable) "PENDING" else "FAILED",
                    ensure.message,
                    segment.attempts + 1,
                    null
                )
                return if (retryable) UploadOutcome.Retry(ensure.message) else UploadOutcome.Failure(ensure.message)
            }
        }
        val mime = if (segment.format == "aac") "audio/aac" else "audio/mp4"
        val idemKey = "seg-${lecture.id}-${segment.index}-${segment.sha256.take(16).ifBlank { "x" }}"
        return when (val res = api.uploadSegment(serverId, segment.index, file, segment.fileName, mime, idemKey)) {
            is ApiResult.Ok -> {
                segmentDao.updateUploadState(segment.id, "UPLOADED", null, segment.attempts + 1, System.currentTimeMillis())
                enqueueCompleteIfReady(localId)
                UploadOutcome.Success
            }
            is ApiResult.Err -> {
                if (res.code == 404) {
                    resetRemoteLecture(localId)
                    return UploadOutcome.Retry("Přednáška na serveru nebyla nalezena, vytvářím ji znovu.")
                }
                val retryable = isRetryable(res)
                segmentDao.updateUploadState(
                    segment.id,
                    if (retryable) "PENDING" else "FAILED",
                    res.message,
                    segment.attempts + 1,
                    null
                )
                if (retryable) UploadOutcome.Retry(res.message) else UploadOutcome.Failure(res.message)
            }
        }
    }

    suspend fun completeLectureNow(localId: String): UploadOutcome {
        val lecture = lectureDao.getById(localId) ?: return UploadOutcome.Success
        if (lecture.completeSent) return UploadOutcome.Success
        val all = segmentDao.getByLecture(localId)
        if (all.isEmpty()) {
            val msg = "Nahrávka neobsahuje žádný audio segment"
            lectureDao.setStatus(localId, "error", msg, System.currentTimeMillis())
            return UploadOutcome.Failure(msg)
        }
        val notUploaded = all.filter { it.uploadState != "UPLOADED" }
        if (notUploaded.isNotEmpty()) {
            return if (notUploaded.any { it.uploadState == "FAILED" }) {
                UploadOutcome.Failure("Některé segmenty se nepodařilo nahrát")
            } else {
                UploadOutcome.Retry("Čeká se na nahrání segmentů")
            }
        }
        val serverId = when (val ensure = ensureRemoteLecture(localId)) {
            is ApiResult.Ok -> ensure.value
            is ApiResult.Err -> {
                return if (isRetryable(ensure)) UploadOutcome.Retry(ensure.message)
                else {
                    lectureDao.setStatus(localId, "error", ensure.message, System.currentTimeMillis())
                    UploadOutcome.Failure(ensure.message)
                }
            }
        }
        return when (val res = api.completeLecture(serverId, "complete-${lecture.id}")) {
            is ApiResult.Ok -> {
                val now = System.currentTimeMillis()
                val dto = res.value
                val serverStatus = dto?.status
                val normalized = Formats.normalizeRemoteStatus(serverStatus ?: "uploaded")
                lectureDao.setServerResult(
                    id = localId,
                    status = normalized,
                    serverStatus = serverStatus,
                    error = dto?.error,
                    completeSent = true,
                    now = now
                )
                UploadOutcome.Success
            }
            is ApiResult.Err -> {
                if (res.code == 404) {
                    resetRemoteLecture(localId)
                    return UploadOutcome.Retry("Přednáška na serveru nebyla nalezena, odesílám ji znovu.")
                }
                if (isRetryable(res)) {
                    UploadOutcome.Retry(res.message)
                } else {
                    lectureDao.setStatus(localId, "error", res.message, System.currentTimeMillis())
                    UploadOutcome.Failure(res.message)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Notes / documents / transcript with offline cache
    // ---------------------------------------------------------------------

    suspend fun cachePut(key: String, raw: String) {
        cacheDao.upsert(CacheEntity(key, raw, System.currentTimeMillis()))
    }

    suspend fun cacheGet(key: String): String? = cacheDao.get(key)?.json

    suspend fun fetchDocuments(year: Int = 2026): ApiResult<List<DocumentSummaryDto>> {
        val key = "documents-$year"
        return when (val res = api.getDocumentsRaw(year)) {
            is ApiResult.Ok -> {
                val parsed = JsonUtil.parseDocumentList(res.value)
                if (parsed != null) {
                    cachePut(key, res.value)
                    ApiResult.Ok(parsed)
                } else {
                    ApiResult.Err("Neočekávaný formát seznamu dokumentů")
                }
            }
            is ApiResult.Err -> {
                val cached = cacheGet(key)?.let { JsonUtil.parseDocumentList(it) }
                if (cached != null) ApiResult.Ok(cached) else res
            }
        }
    }

    suspend fun fetchYearDocument(documentId: String): ApiResult<YearDocumentDto> {
        val key = "document-$documentId"
        return when (val res = api.getDocumentRaw(documentId)) {
            is ApiResult.Ok -> {
                val parsed = JsonUtil.parseYearDocument(res.value)
                if (parsed != null) {
                    cachePut(key, res.value)
                    ApiResult.Ok(parsed)
                } else {
                    ApiResult.Err("Neočekávaný formát dokumentu")
                }
            }
            is ApiResult.Err -> {
                val cached = cacheGet(key)?.let { JsonUtil.parseYearDocument(it) }
                if (cached != null) ApiResult.Ok(cached) else res
            }
        }
    }

    suspend fun fetchLectureNotes(serverLectureId: String): ApiResult<LectureNotesDto> {
        val key = "lecture-notes-$serverLectureId"
        return when (val res = api.getLectureNotesRaw(serverLectureId)) {
            is ApiResult.Ok -> {
                val parsed = JsonUtil.parseLectureNotes(res.value)
                if (parsed != null) {
                    cachePut(key, res.value)
                    ApiResult.Ok(parsed)
                } else {
                    ApiResult.Err("Neočekávaný formát výpisků")
                }
            }
            is ApiResult.Err -> {
                val cached = cacheGet(key)?.let { JsonUtil.parseLectureNotes(it) }
                if (cached != null) ApiResult.Ok(cached) else res
            }
        }
    }

    suspend fun fetchTranscript(serverLectureId: String): ApiResult<TranscriptDto> {
        val key = "transcript-$serverLectureId"
        return when (val res = api.getTranscriptRaw(serverLectureId)) {
            is ApiResult.Ok -> {
                val parsed = JsonUtil.parseTranscript(res.value)
                if (parsed != null) {
                    cachePut(key, res.value)
                    ApiResult.Ok(parsed)
                } else {
                    ApiResult.Err("Přepis je prázdný nebo nemá očekávaný formát")
                }
            }
            is ApiResult.Err -> {
                val cached = cacheGet(key)?.let { JsonUtil.parseTranscript(it) }
                if (cached != null) ApiResult.Ok(cached) else res
            }
        }
    }

    // ---------------------------------------------------------------------
    // Downloads
    // ---------------------------------------------------------------------

    suspend fun downloadDocument(documentId: String, format: String): ApiResult<File> {
        val ext = if (format == "pdf") "pdf" else "docx"
        val dest = File(FileOpener.downloadsDir(appContext), "document-${Formats.sanitizeFileName(documentId)}.$ext")
        return api.download(
            path = "/api/documents/${enc(documentId)}/download",
            query = mapOf("format" to ext),
            destFile = dest
        )
    }

    suspend fun downloadLectureNotesDocx(serverLectureId: String, title: String): ApiResult<File> {
        val name = "vypisky-${Formats.sanitizeFileName(title.ifBlank { serverLectureId })}.docx"
        val dest = File(FileOpener.downloadsDir(appContext), name)
        return api.download(
            path = "/api/lectures/${enc(serverLectureId)}/notes.docx",
            destFile = dest
        )
    }
}
