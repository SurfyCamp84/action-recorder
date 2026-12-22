package com.surfy.actionrecorder.data

data class SubjectDto(
    val id: String,
    val name: String,
    val teacherId: String?,
    val teacherName: String?,
    val keyterms: List<String>
)

data class SectionDto(
    val heading: String,
    val bullets: List<BulletDto>
)

data class BulletDto(
    val text: String,
    val subbullets: List<String>
)

data class ExamItemDto(
    val topic: String,
    val detail: String
)

data class ExamDto(
    val will: List<ExamItemDto>,
    val wont: List<ExamItemDto>
)

data class ThemeDocDto(
    val id: String?,
    val theme: String,
    val sections: List<SectionDto>,
    val summary: List<String>,
    val exam: ExamDto
)

data class YearDocumentDto(
    val id: String?,
    val year: Int?,
    val subject: String,
    val title: String?,
    val themes: List<ThemeDocDto>
)

data class DocumentSummaryDto(
    val id: String,
    val year: Int?,
    val subject: String,
    val title: String?,
    val updatedAt: String?,
    val themeCount: Int?
)

/**
 * Per-lecture pure notes for the Hodiny tab. Deliberately has NO summary/exam fields:
 * the server snapshot only feeds sections + metadata, so exam/summary/merged theme
 * content can never leak into this view.
 */
data class LectureNotesDto(
    val lectureId: String?,
    val title: String,
    val subject: String,
    val theme: String,
    val date: String,
    val sections: List<SectionDto>
)

data class TranscriptSegmentDto(
    val start: Double,
    val end: Double,
    val text: String
)

data class TranscriptDto(
    val segments: List<TranscriptSegmentDto>,
    val text: String
)

data class RemoteLectureDto(
    val id: String,
    val year: Int?,
    val subjectId: String?,
    val subjectName: String?,
    val teacherName: String?,
    val theme: String,
    val title: String,
    val recordedAt: String?,
    val durationSec: Long?,
    val status: String,
    val error: String?
)

data class HealthInfo(
    val status: String,
    val latencyMs: Long,
    val raw: String,
    val seedYear: Int? = null,
    val subjectCount: Int? = null
)
