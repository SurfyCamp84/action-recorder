package com.surfy.actionrecorder.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T, val code: Int = 200) : ApiResult<T>
    data class Err(
        val message: String,
        val code: Int? = null,
        val isNetwork: Boolean = false,
        val isConfiguration: Boolean = false
    ) : ApiResult<Nothing>
}

class ApiClient(private val settings: SettingsRepository) {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    // No logging interceptor on purpose: the bearer token must never reach logcat.
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .build()

    private fun baseUrlOrNull(): String? =
        SettingsRepository.normalizeServerUrl(settings.serverUrl()).takeIf { it.isNotBlank() }

    private fun authHeaderOrNull(): String? =
        settings.token().takeIf { it.isNotBlank() }?.let { "Bearer $it" }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun buildRequest(
        path: String,
        method: String = "GET",
        body: RequestBody? = null,
        requireToken: Boolean = true,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        baseOverride: String? = null,
        tokenOverride: String? = null
    ): Pair<Request?, String?> {
        val base = (baseOverride ?: baseUrlOrNull())?.trimEnd('/')
            ?: return null to "Není nastavena adresa serveru. Otevři Nastavení."
        val token = (tokenOverride ?: settings.token()).trim()
        val auth = token.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
        if (requireToken && auth == null) return null to "Chybí device token. Otevři Nastavení."
        val url = (base + path).toHttpUrlOrNull()
            ?.newBuilder()
            ?.apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }
            ?.build()
            ?: return null to "Neplatná adresa serveru. Zkontroluj Nastavení."
        val builder = Request.Builder().url(url).method(method, body)
        if (auth != null) builder.header("Authorization", auth)
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return builder.build() to null
    }

    private fun extractError(body: String, code: Int): String {
        val text = body.trim()
        if (text.isNotEmpty()) {
            val parsed = runCatching {
                when (val el = JsonUtil.json.parseToJsonElement(text)) {
                    is JsonObject -> with(JsonUtil) { el.str("detail", "error", "message", "msg") }
                    is JsonPrimitive -> el.contentOrNull
                    else -> null
                }
            }.getOrNull()
            if (!parsed.isNullOrBlank()) return parsed.take(300)
            if (!text.startsWith("<")) return text.take(200)
        }
        return when (code) {
            401, 403 -> "Neautorizováno (HTTP $code) – zkontroluj device token"
            404 -> "Nenalezeno (HTTP 404)"
            409 -> "Konflikt (HTTP 409)"
            else -> "Chyba serveru (HTTP $code)"
        }
    }

    private suspend fun execute(req: Request): ApiResult<String> = withContext(Dispatchers.IO) {
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    ApiResult.Ok(body, resp.code)
                } else {
                    ApiResult.Err(extractError(body, resp.code), resp.code)
                }
            }
        } catch (e: IOException) {
            ApiResult.Err(
                "Nelze se spojit se serverem (${e.javaClass.simpleName}). Zkontroluj připojení k síti a adresu serveru.",
                null,
                true
            )
        } catch (e: Exception) {
            ApiResult.Err("Chyba požadavku: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ---- health ----

    suspend fun health(): ApiResult<HealthInfo> {
        val (req, err) = buildRequest("/api/health", requireToken = false)
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        val started = System.nanoTime()
        return when (val res = execute(req)) {
            is ApiResult.Ok -> ApiResult.Ok(
                JsonUtil.parseHealth(res.value, (System.nanoTime() - started) / 1_000_000),
                res.code
            )
            is ApiResult.Err -> res
        }
    }

    /** Authenticated connection test used by Settings without persisting anything. */
    suspend fun testConnection(serverUrl: String, token: String): ApiResult<HealthInfo> = withContext(Dispatchers.IO) {
        val base = SettingsRepository.normalizeServerUrl(serverUrl)
        if (base.isBlank()) return@withContext ApiResult.Err("Není nastavena adresa serveru. Otevři Nastavení.", isConfiguration = true)
        if (token.isBlank()) return@withContext ApiResult.Err("Chybí device token. Otevři Nastavení.", isConfiguration = true)
        val started = System.nanoTime()
        var healthInfo: HealthInfo? = null
        val (healthReq, herr) = buildRequest("/api/health", requireToken = false, baseOverride = base, tokenOverride = token)
        if (healthReq == null) return@withContext ApiResult.Err(herr!!, isConfiguration = true)
        when (val hres = execute(healthReq)) {
            is ApiResult.Err -> return@withContext hres
            is ApiResult.Ok -> {
                healthInfo = JsonUtil.parseHealth(hres.value, (System.nanoTime() - started) / 1_000_000)
                if (!healthInfo.status.equals("ok", ignoreCase = true)) {
                    return@withContext ApiResult.Err("Server hlásí stav „${healthInfo.status}“ – zkontroluj databázi a konfiguraci.")
                }
            }
        }
        val (subjReq, serr) = buildRequest("/api/subjects", requireToken = true, baseOverride = base, tokenOverride = token)
        if (subjReq == null) return@withContext ApiResult.Err(serr!!, isConfiguration = true)
        when (val sres = execute(subjReq)) {
            is ApiResult.Err -> sres
            is ApiResult.Ok -> {
                val subjects = JsonUtil.parseSubjects(sres.value)
                    ?: return@withContext ApiResult.Err("Neočekávaný formát odpovědi /api/subjects")
                val latency = (System.nanoTime() - started) / 1_000_000
                ApiResult.Ok(
                    (healthInfo ?: HealthInfo("ok", latency, "")).copy(
                        latencyMs = latency,
                        subjectCount = subjects.size
                    )
                )
            }
        }
    }

    // ---- subjects ----

    suspend fun getSubjects(): ApiResult<List<SubjectDto>> {
        val (req, err) = buildRequest("/api/subjects")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> JsonUtil.parseSubjects(res.value)
                ?.let { ApiResult.Ok(it, res.code) }
                ?: ApiResult.Err("Neočekávaný formát odpovědi /api/subjects")
            is ApiResult.Err -> res
        }
    }

    // ---- lectures ----

    suspend fun createLecture(
        localId: String,
        year: Int,
        subjectId: String,
        theme: String,
        title: String,
        recordedAt: String
    ): ApiResult<RemoteLectureDto> {
        val body = JsonUtil.lectureCreateBody(year, subjectId, theme, title, recordedAt).toRequestBody(jsonMedia)
        val (req, err) = buildRequest(
            path = "/api/lectures",
            method = "POST",
            body = body,
            extraHeaders = mapOf("Idempotency-Key" to "lecture-$localId")
        )
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> {
                val parsed = JsonUtil.parseLectureSingle(res.value)
                if (parsed != null) ApiResult.Ok(parsed, res.code)
                else ApiResult.Err("Server nevrátil ID přednášky")
            }
            is ApiResult.Err -> res
        }
    }

    suspend fun uploadSegment(
        serverLectureId: String,
        index: Int,
        file: File,
        fileName: String,
        mime: String,
        idempotencyKey: String
    ): ApiResult<String> {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, FileRequestBody(file, mime.toMediaType()))
            .build()
        val (req, err) = buildRequest(
            path = "/api/lectures/${enc(serverLectureId)}/segments/$index",
            method = "PUT",
            body = multipart,
            extraHeaders = mapOf("Idempotency-Key" to idempotencyKey)
        )
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> ApiResult.Ok(res.value, res.code)
            is ApiResult.Err -> res
        }
    }

    suspend fun completeLecture(serverLectureId: String, idempotencyKey: String): ApiResult<RemoteLectureDto?> {
        val (req, err) = buildRequest(
            path = "/api/lectures/${enc(serverLectureId)}/complete",
            method = "POST",
            body = "{}".toRequestBody(jsonMedia),
            extraHeaders = mapOf("Idempotency-Key" to idempotencyKey)
        )
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> {
                val dto = JsonUtil.parseLectureSingle(res.value)
                    ?: JsonUtil.parseCompleteResponse(res.value, serverLectureId)
                ApiResult.Ok(dto, res.code)
            }
            is ApiResult.Err -> res
        }
    }

    suspend fun reprocessLecture(serverLectureId: String): ApiResult<String> {
        val (req, err) = buildRequest(
            path = "/api/lectures/${enc(serverLectureId)}/reprocess",
            method = "POST",
            body = "{}".toRequestBody(jsonMedia)
        )
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> ApiResult.Ok(res.value, res.code)
            is ApiResult.Err -> res
        }
    }

    suspend fun getLectures(): ApiResult<List<RemoteLectureDto>> {
        val (req, err) = buildRequest("/api/lectures")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> JsonUtil.parseLectures(res.value)
                ?.let { ApiResult.Ok(it, res.code) }
                ?: ApiResult.Err("Neočekávaný formát odpovědi /api/lectures")
            is ApiResult.Err -> res
        }
    }

    suspend fun getLecture(serverLectureId: String): ApiResult<RemoteLectureDto> {
        val (req, err) = buildRequest("/api/lectures/${enc(serverLectureId)}")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return when (val res = execute(req)) {
            is ApiResult.Ok -> JsonUtil.parseLectureSingle(res.value)
                ?.let { ApiResult.Ok(it, res.code) }
                ?: ApiResult.Err("Neočekávaný formát odpovědi /api/lectures/{id}")
            is ApiResult.Err -> res
        }
    }

    suspend fun getTranscriptRaw(serverLectureId: String): ApiResult<String> {
        val (req, err) = buildRequest("/api/lectures/${enc(serverLectureId)}/transcript")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return execute(req)
    }

    suspend fun getLectureNotesRaw(serverLectureId: String): ApiResult<String> {
        val (req, err) = buildRequest("/api/lectures/${enc(serverLectureId)}/notes")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return execute(req)
    }

    // ---- yearly documents ----

    suspend fun getDocumentsRaw(year: Int): ApiResult<String> {
        val (req, err) = buildRequest("/api/documents", query = mapOf("year" to year.toString()))
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return execute(req)
    }

    suspend fun getDocumentRaw(documentId: String): ApiResult<String> {
        val (req, err) = buildRequest("/api/documents/${enc(documentId)}")
        if (req == null) return ApiResult.Err(err!!, isConfiguration = true)
        return execute(req)
    }

    /** Streams a download endpoint (PDF/DOCX) to [destFile]. */
    suspend fun download(path: String, query: Map<String, String> = emptyMap(), destFile: File): ApiResult<File> =
        withContext(Dispatchers.IO) {
            val (req, err) = buildRequest(path, query = query)
            if (req == null) return@withContext ApiResult.Err(err!!, isConfiguration = true)
            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        return@withContext ApiResult.Err(extractError(body, resp.code), resp.code)
                    }
                    val body = resp.body ?: return@withContext ApiResult.Err("Prázdná odpověď serveru")
                    destFile.parentFile?.mkdirs()
                    destFile.outputStream().use { out -> body.byteStream().copyTo(out) }
                    ApiResult.Ok(destFile, resp.code)
                }
            } catch (e: IOException) {
                runCatching { destFile.delete() }
                ApiResult.Err("Stahování se nezdařilo (${e.javaClass.simpleName})", null, true)
            } catch (e: Exception) {
                runCatching { destFile.delete() }
                ApiResult.Err("Stahování se nezdařilo: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    fun audioUrl(serverLectureId: String): String? {
        val base = baseUrlOrNull() ?: return null
        return "$base/api/lectures/${enc(serverLectureId)}/audio"
    }
}

private class FileRequestBody(
    private val file: File,
    private val contentType: MediaType?
) : RequestBody() {
    override fun contentType(): MediaType? = contentType
    override fun contentLength(): Long = file.length()
    override fun writeTo(sink: BufferedSink) {
        file.inputStream().source().use { source -> sink.writeAll(source) }
    }
}
