package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.random.Random

data class SubjectsFetchResponse(
    val subjects: List<String>,
    val source: ConnectionSource,
    val latencyMs: Long
)

data class QuestionsFetchResponse(
    val questions: List<QuizQuestion>,
    val source: ConnectionSource
)

data class ResultsFetchResponse(
    val results: List<QuizResultRecord>,
    val source: ConnectionSource
)

data class SaveResultResponse(
    val syncedToSheet: Boolean,
    val message: String
)

/**
 * Native Google Sheets + Apps Script API client for MODQuest.
 * Matches the user's exact Google Sheet (`1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE`):
 * - Subject tabs: `IT`, `Science`, `English`, `Social Science`, `Hindi`, etc. (any tab except `Results`)
 * - Question columns (Row 2+, Cols A..G): [ID, Question, Option A, Option B, Option C, Option D, Correct Answer]
 * - Results tab columns: [Timestamp, Student Name, Subject, Score, Total Questions, Percentage, Status/Duration, Answers]
 */
class ModQuestApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) {

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val QUIZ_QUESTION_COUNT = 25

        // Known CBSE Class 10 subject tabs observed in the connected spreadsheet
        private val KNOWN_SUBJECT_CANDIDATES = listOf(
            "IT",
            "Science",
            "Social Science",
            "English",
            "Hindi",
            "Maths",
            "Mathematics",
            "Sanskrit"
        )
    }

    suspend fun fetchSubjects(
        scriptUrl: String,
        sheetId: String
    ): Result<SubjectsFetchResponse> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()

        // 1. Primary: Apps Script JSON API (`?action=subjects`)
        val appsScriptAttempt = fetchSubjectsFromAppsScript(scriptUrl)
        if (!appsScriptAttempt.isNullOrEmpty()) {
            return@withContext Result.success(
                SubjectsFetchResponse(
                    subjects = appsScriptAttempt,
                    source = ConnectionSource.APPS_SCRIPT_API,
                    latencyMs = System.currentTimeMillis() - startMs
                )
            )
        }

        // 2. Fallback A: Direct Google Sheet tab discovery via htmlview
        val htmlViewSubjects = fetchSubjectsFromPublicSheetHtmlView(sheetId)
        if (!htmlViewSubjects.isNullOrEmpty()) {
            return@withContext Result.success(
                SubjectsFetchResponse(
                    subjects = htmlViewSubjects,
                    source = ConnectionSource.PUBLIC_SHEET_READ,
                    latencyMs = System.currentTimeMillis() - startMs
                )
            )
        }

        // 3. Fallback B: Probe known CBSE Class 10 subject tabs via GViz JSON in parallel
        val probedSubjects = probeKnownSubjectTabs(sheetId)
        if (probedSubjects.isNotEmpty()) {
            return@withContext Result.success(
                SubjectsFetchResponse(
                    subjects = probedSubjects,
                    source = ConnectionSource.PUBLIC_SHEET_READ,
                    latencyMs = System.currentTimeMillis() - startMs
                )
            )
        }

        Result.failure(
            IllegalStateException(
                "Could not read subject tabs from Google Sheet ($sheetId). Deploy the JSON API snippet in Code.gs (see Sheet Sync tab) or share the sheet as 'Anyone with the link can view'."
            )
        )
    }

    suspend fun fetchRandomQuestions(
        scriptUrl: String,
        sheetId: String,
        subject: String
    ): Result<QuestionsFetchResponse> = withContext(Dispatchers.IO) {
        // 1. Primary: Apps Script JSON API (`?action=questions&subject=...`)
        val scriptResult = fetchQuestionsFromAppsScript(scriptUrl, subject)
        if (scriptResult != null) {
            return@withContext scriptResult.map {
                QuestionsFetchResponse(it, ConnectionSource.APPS_SCRIPT_API)
            }
        }

        // 2. Fallback: Direct Google Sheet GViz JSON + Fisher-Yates shuffle
        val gvizResult = fetchQuestionsFromPublicSheet(sheetId, subject)
        if (gvizResult != null) {
            return@withContext gvizResult.map {
                QuestionsFetchResponse(it, ConnectionSource.PUBLIC_SHEET_READ)
            }
        }

        Result.failure(
            IOException("Unable to load questions for \"$subject\". Check your internet connection or Apps Script deployment.")
        )
    }

    suspend fun fetchSheetResults(
        scriptUrl: String,
        sheetId: String
    ): Result<ResultsFetchResponse> = withContext(Dispatchers.IO) {
        // 1. Primary: Apps Script JSON API (`?action=results`)
        val scriptResults = fetchResultsFromAppsScript(scriptUrl)
        if (scriptResults != null) {
            return@withContext Result.success(
                ResultsFetchResponse(scriptResults, ConnectionSource.APPS_SCRIPT_API)
            )
        }

        // 2. Fallback: Direct Google Sheet `Results` tab GViz JSON
        val gvizResults = fetchResultsFromPublicSheet(sheetId)
        if (gvizResults != null) {
            return@withContext Result.success(
                ResultsFetchResponse(gvizResults, ConnectionSource.PUBLIC_SHEET_READ)
            )
        }

        Result.failure(
            IOException("Unable to fetch the 'Results' sheet. Deploy the updated Code.gs or share the sheet for read access.")
        )
    }

    suspend fun saveStudentResult(
        scriptUrl: String,
        studentName: String,
        subject: String,
        score: Int,
        total: Int,
        durationSeconds: Int
    ): SaveResultResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext SaveResultResponse(false, "Invalid Apps Script URL")

        val payload = JSONObject().apply {
            put("action", "saveResult")
            put("studentName", studentName)
            put("subject", subject)
            put("score", score)
            put("total", total)
            put("duration", formatDurationSeconds(durationSeconds))
        }.toString()

        val request = Request.Builder()
            .url(parsedUrl)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/plain, */*")
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty().trim()
                if (looksLikeHtml(body)) {
                    return@use SaveResultResponse(
                        syncedToSheet = false,
                        message = "Saved on device. Deploy doPost(e) in Code.gs (Sheet Sync tab) to write scores to the Results sheet."
                    )
                }
                if (response.isSuccessful && body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) {
                        return@use SaveResultResponse(false, "Sheet save error: $err")
                    }
                    val ok = obj.optBoolean("success", true)
                    return@use SaveResultResponse(
                        syncedToSheet = ok,
                        message = if (ok) "Score synced to Google Sheet 'Results' tab" else "Sheet did not confirm save"
                    )
                }
                SaveResultResponse(
                    syncedToSheet = response.isSuccessful,
                    message = if (response.isSuccessful) "Score synced to Google Sheet" else "HTTP ${response.code}"
                )
            }
        }.getOrElse { err ->
            SaveResultResponse(
                syncedToSheet = false,
                message = "Saved on device (${err.message ?: "Offline"})"
            )
        }
    }

    private fun fetchSubjectsFromAppsScript(scriptUrl: String): List<String>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "subjects")
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string().orEmpty().trim()
                if (body.isEmpty() || looksLikeHtml(body)) return@use null

                val array = when {
                    body.startsWith("[") -> JSONArray(body)
                    body.startsWith("{") -> {
                        val obj = JSONObject(body)
                        obj.optJSONArray("subjects") ?: obj.optJSONArray("data")
                    }
                    else -> null
                } ?: return@use null

                buildList<String> {
                    for (i in 0 until array.length()) {
                        val name = array.optString(i).trim()
                        if (name.isNotEmpty() && name != "Results" && !name.startsWith("Results_")) {
                            add(name)
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun fetchSubjectsFromPublicSheetHtmlView(sheetId: String): List<String>? {
        val url = "https://docs.google.com/spreadsheets/d/$sheetId/htmlview"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val html = response.body?.string().orEmpty()
                if (html.contains("accounts.google.com", ignoreCase = true) ||
                    html.contains("ServiceLogin", ignoreCase = true)
                ) {
                    return@use null
                }
                val regex = Regex("""items\.push\(\{name:\s*"([^"]+)"""")
                val matches = regex.findAll(html)
                    .map { unescapeJsString(it.groupValues[1]).trim() }
                    .filter { it.isNotEmpty() && it != "Results" && !it.startsWith("Results_") }
                    .distinct()
                    .toList()
                matches.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    private suspend fun probeKnownSubjectTabs(sheetId: String): List<String> = coroutineScope {
        KNOWN_SUBJECT_CANDIDATES.map { candidate ->
            async(Dispatchers.IO) {
                val base = "https://docs.google.com/spreadsheets/d/$sheetId/gviz/tq".toHttpUrlOrNull()
                    ?: return@async null
                val url = base.newBuilder()
                    .addQueryParameter("tqx", "out:json")
                    .addQueryParameter("sheet", candidate)
                    .addQueryParameter("tq", "select B limit 2")
                    .build()
                val req = Request.Builder().url(url).get().build()
                runCatching {
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body?.string().orEmpty()
                        if (body.contains("\"status\":\"ok\"") &&
                            !body.contains("accounts.google.com", ignoreCase = true)
                        ) {
                            candidate
                        } else null
                    }
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }

    private fun fetchQuestionsFromAppsScript(
        scriptUrl: String,
        subject: String
    ): Result<List<QuizQuestion>>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "questions")
            .addQueryParameter("subject", subject)
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string().orEmpty().trim()
                if (body.isEmpty() || looksLikeHtml(body)) return@use null

                if (body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) return@use Result.failure(IllegalStateException(err))
                    val arr = obj.optJSONArray("questions") ?: obj.optJSONArray("data")
                        ?: return@use Result.failure(IllegalStateException("Unexpected JSON format"))
                    return@use Result.success(parseQuestionsJsonArray(arr))
                }
                if (body.startsWith("[")) {
                    return@use Result.success(parseQuestionsJsonArray(JSONArray(body)))
                }
                null
            }
        }.getOrNull()
    }

    private fun fetchQuestionsFromPublicSheet(
        sheetId: String,
        subject: String
    ): Result<List<QuizQuestion>>? {
        val base = "https://docs.google.com/spreadsheets/d/$sheetId/gviz/tq".toHttpUrlOrNull()
            ?: return null
        val url = base.newBuilder()
            .addQueryParameter("tqx", "out:json")
            .addQueryParameter("sheet", subject)
            .build()
        val request = Request.Builder().url(url).get().build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string().orEmpty()
                if (raw.contains("accounts.google.com", ignoreCase = true)) return@use null

                val startIdx = raw.indexOf('{')
                val endIdx = raw.lastIndexOf('}')
                if (startIdx < 0 || endIdx <= startIdx) return@use null

                val root = JSONObject(raw.substring(startIdx, endIdx + 1))
                val table = root.optJSONObject("table") ?: return@use null
                val rows = table.optJSONArray("rows") ?: return@use null

                val validQuestions = mutableListOf<QuizQuestion>()
                for (i in 0 until rows.length()) {
                    val rowObj = rows.optJSONObject(i) ?: continue
                    val cells = rowObj.optJSONArray("c") ?: continue
                    if (cells.length() < 7) continue

                    val qText = extractGvizCell(cells, 1)
                    if (qText.isBlank()) continue
                    if (i == 0 && qText.equals("question", ignoreCase = true)) continue

                    val optA = extractGvizCell(cells, 2)
                    val optB = extractGvizCell(cells, 3)
                    val optC = extractGvizCell(cells, 4)
                    val optD = extractGvizCell(cells, 5)
                    val correct = extractGvizCell(cells, 6)

                    if (optA.isBlank() && optB.isBlank()) continue
                    validQuestions.add(
                        QuizQuestion(
                            id = validQuestions.size + 1,
                            question = qText,
                            options = listOf(optA, optB, optC, optD),
                            correctAnswer = correct
                        )
                    )
                }

                if (validQuestions.size < QUIZ_QUESTION_COUNT) {
                    return@use Result.failure(
                        IllegalStateException(
                            "Need MINIMUM $QUIZ_QUESTION_COUNT questions in \"$subject\"! Found only ${validQuestions.size}."
                        )
                    )
                }

                Result.success(fisherYatesShuffle(validQuestions).take(QUIZ_QUESTION_COUNT))
            }
        }.getOrNull()
    }

    private fun fetchResultsFromAppsScript(scriptUrl: String): List<QuizResultRecord>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "results")
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string().orEmpty().trim()
                if (body.isEmpty() || looksLikeHtml(body)) return@use null

                val arr = when {
                    body.startsWith("[") -> JSONArray(body)
                    body.startsWith("{") -> {
                        val obj = JSONObject(body)
                        obj.optJSONArray("results") ?: obj.optJSONArray("data")
                    }
                    else -> null
                } ?: return@use null

                buildList<QuizResultRecord> {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val student = obj.optString("studentName", obj.optString("student", "")).trim()
                        val subject = obj.optString("subject", "").trim()
                        if (student.isBlank() || subject.isBlank()) continue
                        val score = obj.optInt("score", 0)
                        val total = obj.optInt("total", 25).coerceAtLeast(1)
                        val rawPct = obj.optString("percentage", "").replace("%", "").trim().toIntOrNull()
                            ?: ((score.toDouble() / total) * 100.0).roundToInt()
                        val status = PerformanceStatus.fromRaw(obj.optString("status", ""), rawPct)
                        val tsRaw = obj.optString("timestamp", "")
                        add(
                            QuizResultRecord(
                                timestampEpochMs = parseResultTimestamp(tsRaw) ?: (i.toLong() + 1L),
                                timestampLabel = tsRaw,
                                studentName = student,
                                subject = subject,
                                score = score,
                                total = total,
                                percentage = rawPct,
                                status = status,
                                syncedToSheet = true
                            )
                        )
                    }
                }.reversed()
            }
        }.getOrNull()
    }

    private fun fetchResultsFromPublicSheet(sheetId: String): List<QuizResultRecord>? {
        val base = "https://docs.google.com/spreadsheets/d/$sheetId/gviz/tq".toHttpUrlOrNull()
            ?: return null
        val url = base.newBuilder()
            .addQueryParameter("tqx", "out:json")
            .addQueryParameter("sheet", "Results")
            .build()
        val request = Request.Builder().url(url).get().build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string().orEmpty()
                if (raw.contains("accounts.google.com", ignoreCase = true)) return@use null

                val startIdx = raw.indexOf('{')
                val endIdx = raw.lastIndexOf('}')
                if (startIdx < 0 || endIdx <= startIdx) return@use null

                val root = JSONObject(raw.substring(startIdx, endIdx + 1))
                val table = root.optJSONObject("table") ?: return@use null
                val rows = table.optJSONArray("rows") ?: return@use null

                buildList<QuizResultRecord> {
                    for (i in 0 until rows.length()) {
                        val rowObj = rows.optJSONObject(i) ?: continue
                        val cells = rowObj.optJSONArray("c") ?: continue
                        if (cells.length() < 6) continue

                        val tsLabel = extractGvizCell(cells, 0)
                        val student = extractGvizCell(cells, 1)
                        val subject = extractGvizCell(cells, 2)
                        if (student.isBlank() || student.equals("Student Name", ignoreCase = true) ||
                            student.equals("Student", ignoreCase = true)
                        ) continue

                        val score = extractGvizCell(cells, 3).toDoubleOrNull()?.toInt() ?: continue
                        val total = extractGvizCell(cells, 4).toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: 25
                        val pctStr = extractGvizCell(cells, 5).replace("%", "").trim()
                        val pct = pctStr.toDoubleOrNull()?.let { value ->
                            if (value in 0.0..1.0 && !extractGvizCell(cells, 5).contains("%")) {
                                (value * 100.0).roundToInt()
                            } else {
                                value.roundToInt()
                            }
                        } ?: ((score.toDouble() / total) * 100.0).roundToInt()
                        val rawStatus = if (cells.length() > 6) extractGvizCell(cells, 6) else ""
                        val status = PerformanceStatus.fromRaw(rawStatus, pct)

                        add(
                            QuizResultRecord(
                                timestampEpochMs = parseResultTimestamp(tsLabel) ?: (i.toLong() + 1L),
                                timestampLabel = tsLabel,
                                studentName = student,
                                subject = subject.ifBlank { "General" },
                                score = score,
                                total = total,
                                percentage = pct,
                                status = status,
                                syncedToSheet = true
                            )
                        )
                    }
                }.reversed()
            }
        }.getOrNull()
    }

    private fun parseQuestionsJsonArray(arr: JSONArray): List<QuizQuestion> {
        val list = mutableListOf<QuizQuestion>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val qText = item.optString("question", "").trim()
            if (qText.isBlank()) continue
            val optsArr = item.optJSONArray("options") ?: continue
            val opts = buildList<String> {
                for (j in 0 until optsArr.length()) {
                    add(optsArr.optString(j, "").trim())
                }
            }
            if (opts.size < 2) continue
            list.add(
                QuizQuestion(
                    id = item.optInt("id", i + 1),
                    question = qText,
                    options = opts,
                    correctAnswer = item.optString("correctAnswer", "").trim()
                )
            )
        }
        return list
    }

    private fun extractGvizCell(cells: JSONArray, index: Int): String {
        val cell = cells.optJSONObject(index) ?: return ""
        val formatted = cell.optString("f", "").takeIf { it.isNotBlank() && it != "null" }
        if (formatted != null) return formatted.trim()
        val value = cell.opt("v")
        if (value == null || value == JSONObject.NULL) return ""
        return value.toString().trim()
    }

    private fun parseResultTimestamp(raw: String): Long? {
        if (raw.isBlank()) return null
        val patterns = listOf(
            "M/d/yyyy H:mm:ss",
            "M/d/yyyy HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in patterns) {
            runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(raw)?.time
            }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun <T> fisherYatesShuffle(input: List<T>): List<T> {
        val copy = input.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = Random.nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    private fun looksLikeHtml(body: String): Boolean {
        val s = body.trimStart()
        return s.startsWith("<!DOCTYPE", ignoreCase = true) ||
            s.startsWith("<html", ignoreCase = true) ||
            s.contains("accounts.google.com", ignoreCase = true)
    }

    private fun unescapeJsString(raw: String): String =
        raw.replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\/", "/")
            .replace("\\\"", "\"")
}
