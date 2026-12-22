package com.surfy.actionrecorder.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Tolerant JSON parsing for the homelab API. Handles string/number ids, missing optional
 * fields and a few common key aliases so the app keeps working across small server changes.
 */
object JsonUtil {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    private fun parseRoot(raw: String): JsonElement? =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()

    // ---- primitive helpers ----

    fun JsonElement?.asStringOrNull(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun JsonElement?.asIntOrNull(): Int? {
        val s = asStringOrNull() ?: return null
        return s.toIntOrNull() ?: s.toDoubleOrNull()?.toInt()
    }

    fun JsonElement?.asLongOrNull(): Long? {
        val s = asStringOrNull() ?: return null
        return s.toLongOrNull() ?: s.toDoubleOrNull()?.toLong()
    }

    fun JsonElement?.asDoubleOrNull(): Double? = asStringOrNull()?.toDoubleOrNull()

    fun JsonElement?.asBoolOrNull(): Boolean? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.booleanOrNull
    }

    fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    fun JsonElement?.asArr(): JsonArray? = this as? JsonArray

    fun JsonObject.str(vararg keys: String): String? {
        for (k in keys) {
            val v = this[k]?.asStringOrNull()
            if (v != null) return v
        }
        return null
    }

    fun JsonObject.int(vararg keys: String): Int? {
        for (k in keys) {
            val v = this[k]?.asIntOrNull()
            if (v != null) return v
        }
        return null
    }

    fun JsonObject.long(vararg keys: String): Long? {
        for (k in keys) {
            val v = this[k]?.asLongOrNull()
            if (v != null) return v
        }
        return null
    }

    fun JsonObject.dbl(vararg keys: String): Double? {
        for (k in keys) {
            val v = this[k]?.asDoubleOrNull()
            if (v != null) return v
        }
        return null
    }

    fun JsonObject.obj(vararg keys: String): JsonObject? {
        for (k in keys) {
            val v = this[k]?.asObj()
            if (v != null) return v
        }
        return null
    }

    fun JsonObject.arr(vararg keys: String): JsonArray? {
        for (k in keys) {
            val v = this[k]?.asArr()
            if (v != null) return v
        }
        return null
    }

    private fun subjectNameOf(o: JsonObject): String? {
        val subj = o["subject"] ?: return null
        return when (subj) {
            is JsonPrimitive -> subj.contentOrNull?.takeIf { it.isNotBlank() }
            is JsonObject -> subj.str("name", "title")
            else -> null
        }
    }

    // ---- outgoing bodies ----

    fun lectureCreateBody(
        year: Int,
        subjectId: String,
        theme: String,
        title: String,
        recordedAt: String
    ): String = buildJsonObject {
        put("year", year)
        // Server subject ids are integers; keep string ids (e.g. offline seed ids) as-is.
        val numericSubjectId = subjectId.toIntOrNull()
        if (numericSubjectId != null) put("subject_id", numericSubjectId) else put("subject_id", subjectId)
        put("theme", theme)
        put("title", title)
        put("recorded_at", recordedAt)
    }.toString()

    // ---- health ----

    fun parseHealth(raw: String, latencyMs: Long): HealthInfo {
        val o = parseRoot(raw)?.asObj()
        val status = o?.str("status", "state") ?: if (o != null) "ok" else "unknown"
        return HealthInfo(
            status = status,
            latencyMs = latencyMs,
            raw = raw.take(400),
            seedYear = o?.int("seed_year", "seedYear")
        )
    }

    // ---- subjects ----

    fun parseSubjects(raw: String): List<SubjectDto>? {
        val root = parseRoot(raw) ?: return null
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("subjects", "items")
            else -> null
        } ?: return null
        return arr.mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o.str("id", "subject_id") ?: return@mapNotNull null
            val name = o.str("name", "subject", "title") ?: id
            val teacherObj = o.obj("teacher")
            val teacherId = o.str("teacher_id", "teacherId") ?: teacherObj?.str("id")
            val teacherName = o.str("teacher_name", "teacherName", "teacher")
                ?: teacherObj?.str("name")
            val keyterms: List<String> = when (val k = o["keyterms"] ?: o["key_terms"]) {
                is JsonArray -> k.mapNotNull { it.asStringOrNull() }
                is JsonPrimitive -> k.contentOrNull?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                else -> emptyList()
            }
            SubjectDto(id, name, teacherId, teacherName, keyterms)
        }
    }

    // ---- lectures ----

    private fun parseLectureObj(o: JsonObject): RemoteLectureDto? {
        val id = o.str("id", "lecture_id", "uuid") ?: return null
        val subjObj = o.obj("subject")
        val subjectName = o.str("subject_name", "subjectName")
            ?: subjectNameOf(o)
            ?: subjObj?.str("name")
        val subjectId = o.str("subject_id", "subjectId") ?: subjObj?.str("id")
        val teacherName = o.str("teacher_name", "teacherName", "teacher")
            ?: subjObj?.str("teacher_name", "teacherName", "teacher")
            ?: o.obj("teacher")?.str("name")
        val theme = o.str("theme", "theme_name", "themeName")
            ?: o.obj("theme")?.str("name", "theme")
            ?: ""
        val title = o.str("title", "name") ?: ""
        val recordedAt = o.str("recorded_at", "recordedAt", "date", "created_at", "createdAt")
        val duration = o.long("duration", "duration_sec", "duration_seconds", "durationSec")
        val status = o.str("status", "state") ?: "uploaded"
        val error = o.str("error", "error_message", "errorMessage")
        return RemoteLectureDto(
            id = id,
            year = o.int("year"),
            subjectId = subjectId,
            subjectName = subjectName,
            teacherName = teacherName,
            theme = theme,
            title = title,
            recordedAt = recordedAt,
            durationSec = duration,
            status = status,
            error = error
        )
    }

    fun parseLectures(raw: String): List<RemoteLectureDto>? {
        val root = parseRoot(raw) ?: return null
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("lectures", "items")
            else -> null
        } ?: return null
        return arr.mapNotNull { el -> el.asObj()?.let { parseLectureObj(it) } }
    }

    fun parseLectureSingle(raw: String): RemoteLectureDto? {
        val root = parseRoot(raw) ?: return null
        val o = root.asObj() ?: return null
        val src = o.obj("lecture", "data") ?: o
        return parseLectureObj(src)
    }

    /**
     * POST /api/lectures/{id}/complete may answer {"lecture_id": "...", "status": "queued",
     * "job_id": 1} without a full lecture object. Parse status/error from that shape.
     */
    fun parseCompleteResponse(raw: String, lectureId: String): RemoteLectureDto? {
        val root = parseRoot(raw)?.asObj() ?: return null
        val src = root.obj("lecture", "data") ?: root
        val status = src.str("status", "state") ?: "queued"
        return RemoteLectureDto(
            id = src.str("id", "lecture_id") ?: lectureId,
            year = src.int("year"),
            subjectId = src.str("subject_id", "subjectId"),
            subjectName = src.str("subject_name", "subjectName"),
            teacherName = src.str("teacher_name", "teacherName"),
            theme = src.str("theme", "theme_name") ?: "",
            title = src.str("title") ?: "",
            recordedAt = src.str("recorded_at"),
            durationSec = src.long("duration"),
            status = status,
            error = src.str("error", "error_message")
        )
    }

    // ---- notes / sections / exam ----

    fun parseStringList(el: JsonElement?): List<String> {
        val arr = el.asArr() ?: return emptyList()
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }
                is JsonObject -> item.str("text", "title", "content")
                else -> null
            }
        }
    }

    fun parseBullets(el: JsonElement?): List<BulletDto> {
        val arr = el.asArr() ?: return emptyList()
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }
                    ?.let { BulletDto(it, emptyList()) }
                is JsonObject -> {
                    val text = item.str("text", "title", "content", "body")
                    val subs = parseStringList(
                        item["subbullets"] ?: item["sub_bullets"] ?: item["sub"]
                    )
                    if (text.isNullOrBlank() && subs.isEmpty()) null
                    else BulletDto(text ?: "", subs)
                }
                else -> null
            }
        }
    }

    fun parseSections(el: JsonElement?): List<SectionDto> {
        val arr = el.asArr() ?: return emptyList()
        return arr.mapNotNull { item ->
            val o = item.asObj() ?: return@mapNotNull null
            val heading = o.str("heading", "title", "name") ?: ""
            val bullets = parseBullets(o["bullets"] ?: o["items"] ?: o["points"])
            if (heading.isBlank() && bullets.isEmpty()) null else SectionDto(heading, bullets)
        }
    }

    private fun parseExamItems(el: JsonElement?): List<ExamItemDto> {
        val arr = el.asArr() ?: return emptyList()
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }
                    ?.let { ExamItemDto(it, "") }
                is JsonObject -> {
                    val topic = item.str("topic", "title", "text", "name") ?: return@mapNotNull null
                    val detail = item.str("detail", "description", "note") ?: ""
                    ExamItemDto(topic, detail)
                }
                else -> null
            }
        }
    }

    fun parseExam(el: JsonElement?): ExamDto {
        val o = el.asObj() ?: return ExamDto(emptyList(), emptyList())
        return ExamDto(
            will = parseExamItems(o["will"] ?: o["bude"] ?: o["will_be"]),
            wont = parseExamItems(o["wont"] ?: o["will_not"] ?: o["nebude"] ?: o["wont_be"])
        )
    }

    /** Per-lecture pure notes. Only sections + metadata are read; summary/exam are ignored on purpose. */
    fun parseLectureNotes(raw: String): LectureNotesDto? {
        val root = parseRoot(raw)?.asObj() ?: return null
        val src = root.obj("notes", "lecture_notes", "data") ?: root
        val sections = parseSections(src["sections"])
        return LectureNotesDto(
            lectureId = src.str("lecture_id", "lectureId", "id") ?: root.str("lecture_id", "lectureId"),
            title = src.str("title", "name") ?: "",
            subject = subjectNameOf(src) ?: src.str("subject_name") ?: "",
            theme = src.str("theme", "theme_name") ?: src.obj("theme")?.str("name") ?: "",
            date = src.str("date", "recorded_at", "created_at") ?: "",
            sections = sections
        )
    }

    // ---- yearly documents ----

    private fun parseTheme(o: JsonObject, index: Int): ThemeDocDto {
        val nested = o.obj("document", "doc", "notes")
        val src = nested ?: o
        val themeName = src.str("theme", "name", "title")
            ?: o.str("theme_name", "name")
            ?: "Téma ${index + 1}"
        return ThemeDocDto(
            id = o.str("id", "theme_id") ?: src.str("id"),
            theme = themeName,
            sections = parseSections(src["sections"]),
            summary = parseStringList(src["summary"]),
            exam = parseExam(src["exam"])
        )
    }

    fun parseYearDocument(raw: String): YearDocumentDto? {
        val root = parseRoot(raw)?.asObj() ?: return null
        val src = root.obj("document", "data") ?: root
        val themes = src.arr("themes")?.mapIndexedNotNull { idx, el ->
            el.asObj()?.let { parseTheme(it, idx) }
        } ?: emptyList()
        return YearDocumentDto(
            id = root.str("id") ?: src.str("id"),
            year = src.int("year") ?: root.int("year"),
            subject = subjectNameOf(src) ?: src.str("subject_name") ?: root.str("subject_name") ?: "",
            title = src.str("title", "name") ?: root.str("title"),
            themes = themes
        )
    }

    fun parseDocumentList(raw: String): List<DocumentSummaryDto>? {
        val root = parseRoot(raw) ?: return null
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("documents", "items", "docs")
            else -> null
        } ?: return null
        return arr.mapNotNull { el ->
            val o = el.asObj() ?: return@mapNotNull null
            val id = o.str("id", "document_id") ?: return@mapNotNull null
            val subject = subjectNameOf(o) ?: o.str("subject_name") ?: o.str("title", "name") ?: "Dokument"
            val title = o.str("title", "name")
            val themesCount = o.arr("themes")?.size
            DocumentSummaryDto(
                id = id,
                year = o.int("year"),
                subject = subject,
                title = title,
                updatedAt = o.str("updated_at", "updatedAt", "created_at", "createdAt"),
                themeCount = o.int("theme_count", "themes_count") ?: themesCount
            )
        }
    }

    // ---- transcript ----

    fun parseTranscript(raw: String): TranscriptDto? {
        val root = parseRoot(raw)?.asObj() ?: return null
        val src = root.obj("transcript", "data") ?: root
        val segs = src.arr("segments")?.mapNotNull { el ->
            val s = el.asObj() ?: return@mapNotNull null
            val text = s.str("text", "content") ?: return@mapNotNull null
            TranscriptSegmentDto(
                start = s.dbl("start", "start_time", "start_sec") ?: 0.0,
                end = s.dbl("end", "end_time", "end_sec") ?: 0.0,
                text = text
            )
        } ?: emptyList()
        val text = src.str("text", "full_text") ?: segs.joinToString(" ") { it.text }
        if (segs.isEmpty() && text.isBlank()) return null
        return TranscriptDto(segments = segs, text = text)
    }
}
