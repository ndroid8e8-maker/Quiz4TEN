package com.example.data

import android.content.Context
import android.net.Uri
import android.util.Base64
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
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class SubjectsFetchResponse(
    val subjects: List<String>,
    val source: ConnectionSource,
    val latencyMs: Long
)

data class QuestionsFetchResponse(
    val questions: List<QuizQuestion>,
    val updatedSeenKeys: List<String>,
    val totalBankSize: Int,
    val source: ConnectionSource
)

data class DealtQuizQuestions(
    val questions: List<QuizQuestion>,
    val updatedSeenKeys: List<String>,
    val totalBankSize: Int
)

data class ResultsFetchResponse(
    val results: List<QuizResultRecord>,
    val source: ConnectionSource
)

data class SaveResultResponse(
    val syncedToSheet: Boolean,
    val message: String
)

data class CreateSheetResponse(
    val syncedToSheet: Boolean,
    val sheetName: String,
    val message: String
)

data class UserSheetSyncResponse(
    val syncedToSheet: Boolean,
    val usersSheetId: String? = null,
    val usersSheetUrl: String? = null,
    val message: String
)

data class DriveFileUploadResponse(
    val uploaded: Boolean,
    val fileId: String? = null,
    val fileUrl: String? = null,
    val message: String
)

/**
 * Native Google Drive + Sheets Apps Script API client for MODQuest.
 * All app data, spreadsheets, and uploaded PDF files are stored and accessed in the user's
 * Google Drive folder (`1TH7YstyaGoRj0ZqabRf_cGXsqvAGgBNb`).
 */
class ModQuestApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()
) {

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val QUIZ_QUESTION_COUNT = 25
        private const val MAX_DRIVE_PDF_UPLOAD_BYTES = 12 * 1024 * 1024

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
        sheetId: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): Result<SubjectsFetchResponse> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()

        // 1. Primary: Apps Script JSON API (`?action=subjects&driveFolderId=...`)
        val appsScriptAttempt = fetchSubjectsFromAppsScript(scriptUrl, driveFolderId)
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
                "Could not read subject tabs from Google Sheet. Check your internet connection and sheet sharing permissions."
            )
        )
    }

    suspend fun fetchRandomQuestions(
        scriptUrl: String,
        sheetId: String,
        subject: String,
        previouslySeenKeys: List<String> = emptyList(),
        targetCount: Int = QUIZ_QUESTION_COUNT,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): Result<QuestionsFetchResponse> = withContext(Dispatchers.IO) {
        // 1. Try Apps Script JSON API (`?action=questions&subject=...&all=true&driveFolderId=...`)
        val scriptResult = fetchQuestionsFromAppsScript(scriptUrl, subject, driveFolderId)
        val scriptQuestions = scriptResult?.getOrNull().orEmpty()

        // 2. Also fetch full bank from public Google Sheet when Apps Script didn't respond
        //    or returned a pre-sliced subset (<= 25) so non-repeating deck sees the ENTIRE pool.
        val gvizResult = if (scriptQuestions.size <= QUIZ_QUESTION_COUNT) {
            fetchQuestionsFromPublicSheet(sheetId, subject)
        } else {
            null
        }
        val gvizQuestions = gvizResult?.getOrNull().orEmpty()

        val chosenBank: Pair<List<QuizQuestion>, ConnectionSource>? = when {
            gvizQuestions.size > scriptQuestions.size -> gvizQuestions to ConnectionSource.PUBLIC_SHEET_READ
            scriptQuestions.isNotEmpty() -> scriptQuestions to ConnectionSource.APPS_SCRIPT_API
            gvizQuestions.isNotEmpty() -> gvizQuestions to ConnectionSource.PUBLIC_SHEET_READ
            else -> null
        }

        if (chosenBank != null) {
            val (bank, source) = chosenBank
            val dealt = selectNonRepeatingQuestions(
                allQuestions = bank,
                previouslySeenKeys = previouslySeenKeys,
                targetCount = targetCount
            )
            return@withContext Result.success(
                QuestionsFetchResponse(
                    questions = dealt.questions,
                    updatedSeenKeys = dealt.updatedSeenKeys,
                    totalBankSize = dealt.totalBankSize,
                    source = source
                )
            )
        }

        val err = scriptResult?.exceptionOrNull() ?: gvizResult?.exceptionOrNull()
        Result.failure(
            err ?: IOException("Unable to load questions for \"$subject\". Check your internet connection.")
        )
    }

    /**
     * Non-repeating SecureRandom question deck:
     * - Deduplicates questions in the bank.
     * - Prioritizes unseen questions first (cryptographically shuffled).
     * - Only after exhausting all unseen questions does it roll over to the oldest-seen
     *   questions so consecutive attempts avoid repeats.
     * - Also shuffles option order (A/B/C/D) for every question while keeping grading exact.
     */
    fun selectNonRepeatingQuestions(
        allQuestions: List<QuizQuestion>,
        previouslySeenKeys: List<String>,
        targetCount: Int = QUIZ_QUESTION_COUNT
    ): DealtQuizQuestions {
        val random = SecureRandom()
        val uniqueBank = LinkedHashMap<String, QuizQuestion>()
        for (q in allQuestions) {
            val key = q.dedupKey()
            if (!uniqueBank.containsKey(key)) {
                uniqueBank[key] = q
            }
        }
        val dedupedList = uniqueBank.values.toList()
        if (dedupedList.isEmpty()) {
            return DealtQuizQuestions(emptyList(), emptyList(), 0)
        }

        val desired = targetCount.coerceAtMost(dedupedList.size)
        val seenOrderIndex = previouslySeenKeys.withIndex().associate { it.value to it.index }
        val seenSet = seenOrderIndex.keys

        val unseen = dedupedList.filter { it.dedupKey() !in seenSet }
        val seen = dedupedList.filter { it.dedupKey() in seenSet }

        val shuffledUnseen = fisherYatesShuffle(unseen, random)
        val selected = mutableListOf<QuizQuestion>()
        val nextSeenHistory: List<String>

        if (shuffledUnseen.size >= desired) {
            selected.addAll(shuffledUnseen.take(desired))
            val dealtKeys = selected.map { it.dedupKey() }
            // Keep valid existing history + newly dealt keys
            val validOldHistory = previouslySeenKeys.filter { uniqueBank.containsKey(it) }
            nextSeenHistory = (validOldHistory + dealtKeys).distinct()
        } else {
            // Take every remaining unseen question first
            selected.addAll(shuffledUnseen)
            val remainingNeeded = desired - selected.size

            // Fill remainder from oldest-seen questions first so the immediately previous quiz doesn't repeat
            val oldestFirst = seen.sortedBy { seenOrderIndex[it.dedupKey()] ?: Int.MAX_VALUE }
            // Split oldest half vs most-recent batch and shuffle within the oldest pool for freshness
            val preferredOldPool = oldestFirst.take(
                (remainingNeeded + 5).coerceAtMost(oldestFirst.size)
            )
            val shuffledOld = fisherYatesShuffle(preferredOldPool, random)
            selected.addAll(shuffledOld.take(remainingNeeded))

            if (selected.size < desired) {
                val alreadyPicked = selected.map { it.dedupKey() }.toSet()
                val leftover = fisherYatesShuffle(
                    seen.filter { it.dedupKey() !in alreadyPicked },
                    random
                )
                selected.addAll(leftover.take(desired - selected.size))
            }

            // Fresh cycle starts with just this newly dealt quiz
            nextSeenHistory = selected.map { it.dedupKey() }
        }

        // Final shuffle of the dealt batch + per-question option shuffling (A/B/C/D)
        val finalQuestions = fisherYatesShuffle(selected, random).mapIndexed { index, q ->
            q.withShuffledOptions(random).copy(id = index + 1)
        }

        return DealtQuizQuestions(
            questions = finalQuestions,
            updatedSeenKeys = nextSeenHistory,
            totalBankSize = dedupedList.size
        )
    }

    suspend fun fetchSheetResults(
        scriptUrl: String,
        sheetId: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): Result<ResultsFetchResponse> = withContext(Dispatchers.IO) {
        // 1. Primary: Apps Script JSON API (`?action=results&driveFolderId=...`)
        val scriptResults = fetchResultsFromAppsScript(scriptUrl, driveFolderId)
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
        durationSeconds: Int,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): SaveResultResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext SaveResultResponse(false, "Invalid Apps Script URL")

        val payload = JSONObject().apply {
            put("action", "saveResult")
            put("driveFolderId", driveFolderId)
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
                        message = "Saved on device. Will auto-sync when the Apps Script JSON write endpoint is active."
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

    /**
     * Creates a dedicated tab named `username_subject` in the connected Google Sheet
     * containing columns: [ID, Question, Option A, Option B, Option C, Option D, Correct Answer].
     */
    suspend fun createQuizSheet(
        scriptUrl: String,
        sheetName: String,
        username: String,
        subject: String,
        questions: List<QuizQuestion>,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): CreateSheetResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext CreateSheetResponse(false, sheetName, "Invalid Apps Script URL")

        val questionsArr = JSONArray()
        questions.forEachIndexed { idx, q ->
            val opts = q.options
            questionsArr.put(
                JSONObject().apply {
                    put("id", idx + 1)
                    put("question", q.question)
                    put("optionA", opts.getOrElse(0) { "" })
                    put("optionB", opts.getOrElse(1) { "" })
                    put("optionC", opts.getOrElse(2) { "" })
                    put("optionD", opts.getOrElse(3) { "" })
                    put("correctAnswer", q.correctAnswer)
                }
            )
        }

        val payload = JSONObject().apply {
            put("action", "createQuizSheet")
            put("driveFolderId", driveFolderId)
            put("sheetName", sheetName)
            put("username", username)
            put("subject", subject)
            put("questions", questionsArr)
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
                    return@use CreateSheetResponse(
                        syncedToSheet = false,
                        sheetName = sheetName,
                        message = "Quiz ready on device. Add the createQuizSheet handler to Apps Script doPost(e) to auto-create the \"$sheetName\" tab."
                    )
                }
                if (response.isSuccessful && body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) {
                        return@use CreateSheetResponse(false, sheetName, "Google Sheet error: $err")
                    }
                    val ok = obj.optBoolean("success", true)
                    val finalTab = obj.optString("sheetName", sheetName).ifBlank { sheetName }
                    return@use CreateSheetResponse(
                        syncedToSheet = ok,
                        sheetName = finalTab,
                        message = if (ok) {
                            "Created Google Sheet tab \"$finalTab\" (${questions.size} questions)"
                        } else {
                            "Google Sheet did not confirm tab creation"
                        }
                    )
                }
                CreateSheetResponse(
                    syncedToSheet = response.isSuccessful,
                    sheetName = sheetName,
                    message = if (response.isSuccessful) {
                        "Created Google Sheet tab \"$sheetName\""
                    } else {
                        "Saved locally (HTTP ${response.code})"
                    }
                )
            }
        }.getOrElse { err ->
            CreateSheetResponse(
                syncedToSheet = false,
                sheetName = sheetName,
                message = "Saved on device (${err.message ?: "Offline"}). Will sync \"$sheetName\" in background."
            )
        }
    }

    /**
     * Appends a single user-contributed question to a subject tab in Google Sheets via Apps Script.
     */
    suspend fun addQuestionToSheet(
        scriptUrl: String,
        subject: String,
        question: String,
        optionA: String,
        optionB: String,
        optionC: String,
        optionD: String,
        correctAnswer: String,
        submittedBy: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): SaveResultResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext SaveResultResponse(false, "Invalid Apps Script URL")

        val payload = JSONObject().apply {
            put("action", "addQuestion")
            put("driveFolderId", driveFolderId)
            put("subject", subject)
            put("question", question)
            put("optionA", optionA)
            put("optionB", optionB)
            put("optionC", optionC)
            put("optionD", optionD)
            put("correctAnswer", correctAnswer)
            put("submittedBy", submittedBy)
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
                        message = "Saved in Firebase. Add the addQuestion handler in Apps Script doPost(e) to append to Google Sheets."
                    )
                }
                if (response.isSuccessful && body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) {
                        return@use SaveResultResponse(false, "Google Sheet error: $err")
                    }
                    val ok = obj.optBoolean("success", true)
                    return@use SaveResultResponse(
                        syncedToSheet = ok,
                        message = if (ok) "Question added to \"$subject\" sheet" else "Sheet did not confirm save"
                    )
                }
                SaveResultResponse(
                    syncedToSheet = response.isSuccessful,
                    message = if (response.isSuccessful) "Question synced to Google Sheet" else "HTTP ${response.code}"
                )
            }
        }.getOrElse { err ->
            SaveResultResponse(
                syncedToSheet = false,
                message = "Saved in Firebase (${err.message ?: "Offline"})"
            )
        }
    }

    /**
     * Upserts a registered user's record (name, mobile number, email, points, quiz count)
     * into a separate Google Sheet ("MODQuest Registered Users") stored in the same Google Drive
     * folder as the main quiz spreadsheet via the Apps Script Web App.
     */
    suspend fun syncRegisteredUserToSheet(
        scriptUrl: String,
        quizSheetId: String,
        userId: String,
        displayName: String,
        mobileNumber: String,
        email: String,
        points: Long,
        totalEarnedPoints: Long,
        totalSpentPoints: Long,
        quizzesCompleted: Long,
        registeredAt: String,
        updatedAt: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID,
        usersSpreadsheetName: String = "MODQuest Registered Users"
    ): UserSheetSyncResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext UserSheetSyncResponse(false, message = "Invalid Apps Script URL")

        val payload = JSONObject().apply {
            put("action", "registerUser")
            put("driveFolderId", driveFolderId)
            put("usersSpreadsheetName", usersSpreadsheetName)
            put("quizSheetId", quizSheetId)
            put("userId", userId)
            put("displayName", displayName)
            put("mobileNumber", mobileNumber)
            put("email", email)
            put("points", points)
            put("totalEarnedPoints", totalEarnedPoints)
            put("totalSpentPoints", totalSpentPoints)
            put("quizzesCompleted", quizzesCompleted)
            put("registeredAt", registeredAt)
            put("updatedAt", updatedAt)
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
                    return@use UserSheetSyncResponse(
                        syncedToSheet = false,
                        message = "Saved in Firebase. Deploy the registerUser handler in Apps Script doPost(e) to sync to your Drive folder."
                    )
                }
                if (response.isSuccessful && body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) {
                        return@use UserSheetSyncResponse(false, message = "Users sheet error: $err")
                    }
                    val ok = obj.optBoolean("success", true)
                    val sheetId = obj.optString("usersSheetId", "").takeIf { it.isNotBlank() }
                    val sheetUrl = obj.optString("usersSheetUrl", "").takeIf { it.isNotBlank() }
                    return@use UserSheetSyncResponse(
                        syncedToSheet = ok,
                        usersSheetId = sheetId,
                        usersSheetUrl = sheetUrl,
                        message = if (ok) "Synced user profile to $usersSpreadsheetName" else "Users sheet did not confirm save"
                    )
                }
                UserSheetSyncResponse(
                    syncedToSheet = response.isSuccessful,
                    message = if (response.isSuccessful) "Synced to $usersSpreadsheetName" else "HTTP ${response.code}"
                )
            }
        }.getOrElse { err ->
            UserSheetSyncResponse(
                syncedToSheet = false,
                message = "Users sheet sync pending (${err.message ?: "Offline"})"
            )
        }
    }

    /**
     * Logs a point earn/spend transaction into the `PointTransactions` tab of
     * `MODQuest Registered Users` inside the configured Google Drive folder.
     */
    suspend fun logPointTransactionToSheet(
        scriptUrl: String,
        userId: String,
        displayName: String,
        type: String,
        amount: Long,
        balanceAfter: Long,
        description: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): SaveResultResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext SaveResultResponse(false, "Invalid Apps Script URL")

        val payload = JSONObject().apply {
            put("action", "logPointTransaction")
            put("driveFolderId", driveFolderId)
            put("userId", userId)
            put("displayName", displayName)
            put("type", type)
            put("amount", amount)
            put("balanceAfter", balanceAfter)
            put("description", description)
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
                    return@use SaveResultResponse(false, "Deploy Apps Script backend to log point transactions to Drive.")
                }
                val ok = if (response.isSuccessful && body.startsWith("{")) {
                    JSONObject(body).optBoolean("success", true)
                } else {
                    response.isSuccessful
                }
                SaveResultResponse(ok, if (ok) "Logged transaction to Drive" else "HTTP ${response.code}")
            }
        }.getOrElse { err ->
            SaveResultResponse(false, err.message ?: "Offline")
        }
    }

    /**
     * Uploads the user's selected PDF document into the `Uploaded PDFs` subfolder inside
     * the configured Google Drive folder (`1TH7YstyaGoRj0ZqabRf_cGXsqvAGgBNb`).
     */
    suspend fun uploadPdfFileToDrive(
        context: Context,
        scriptUrl: String,
        pdfUri: Uri,
        fileName: String,
        username: String,
        subject: String,
        sheetName: String,
        driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID
    ): DriveFileUploadResponse = withContext(Dispatchers.IO) {
        val parsedUrl = scriptUrl.trim().toHttpUrlOrNull()
            ?: return@withContext DriveFileUploadResponse(false, message = "Invalid Apps Script URL")

        val pdfBytes = runCatching {
            context.contentResolver.openInputStream(pdfUri)?.use { it.readBytes() }
        }.getOrNull()
            ?: return@withContext DriveFileUploadResponse(false, message = "Could not read PDF file for Drive upload")

        if (pdfBytes.isEmpty()) {
            return@withContext DriveFileUploadResponse(false, message = "PDF file is empty")
        }
        if (pdfBytes.size > MAX_DRIVE_PDF_UPLOAD_BYTES) {
            return@withContext DriveFileUploadResponse(
                uploaded = false,
                message = "PDF exceeds 12 MB Drive upload limit; quiz questions were still saved."
            )
        }

        val cleanFileName = fileName.trim().ifBlank { "${sheetName}.pdf" }
        val finalFileName = if (cleanFileName.endsWith(".pdf", ignoreCase = true)) {
            cleanFileName
        } else {
            "$cleanFileName.pdf"
        }

        val payload = JSONObject().apply {
            put("action", "uploadPdfFile")
            put("driveFolderId", driveFolderId)
            put("fileName", "${sheetName}_$finalFileName")
            put("mimeType", "application/pdf")
            put("username", username)
            put("subject", subject)
            put("sheetName", sheetName)
            put("fileBase64", Base64.encodeToString(pdfBytes, Base64.NO_WRAP))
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
                    return@use DriveFileUploadResponse(
                        uploaded = false,
                        message = "Deploy the uploadPdfFile handler in Apps Script to archive PDF files in Drive."
                    )
                }
                if (response.isSuccessful && body.startsWith("{")) {
                    val obj = JSONObject(body)
                    val err = obj.optString("error", "")
                    if (err.isNotBlank()) {
                        return@use DriveFileUploadResponse(false, message = "Drive upload error: $err")
                    }
                    val ok = obj.optBoolean("success", true)
                    return@use DriveFileUploadResponse(
                        uploaded = ok,
                        fileId = obj.optString("fileId", "").takeIf { it.isNotBlank() },
                        fileUrl = obj.optString("fileUrl", "").takeIf { it.isNotBlank() },
                        message = if (ok) "PDF archived to your Google Drive folder" else "Drive did not confirm upload"
                    )
                }
                DriveFileUploadResponse(
                    uploaded = response.isSuccessful,
                    message = if (response.isSuccessful) "PDF archived to Google Drive" else "HTTP ${response.code}"
                )
            }
        }.getOrElse { err ->
            DriveFileUploadResponse(false, message = "Drive PDF upload skipped (${err.message ?: "Offline"})")
        }
    }

    private fun fetchSubjectsFromAppsScript(
        scriptUrl: String,
        driveFolderId: String
    ): List<String>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "subjects")
            .addQueryParameter("driveFolderId", driveFolderId)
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
        subject: String,
        driveFolderId: String
    ): Result<List<QuizQuestion>>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "questions")
            .addQueryParameter("subject", subject)
            .addQueryParameter("all", "true")
            .addQueryParameter("driveFolderId", driveFolderId)
            .addQueryParameter("_ts", System.currentTimeMillis().toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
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

                if (validQuestions.isEmpty()) {
                    return@use Result.failure(
                        IllegalStateException(
                            "No valid questions found in \"$subject\"."
                        )
                    )
                }

                // Return the FULL valid bank so non-repeating SecureRandom selection draws across all rows
                Result.success(validQuestions)
            }
        }.getOrNull()
    }

    private fun fetchResultsFromAppsScript(
        scriptUrl: String,
        driveFolderId: String
    ): List<QuizResultRecord>? {
        val base = scriptUrl.trim().toHttpUrlOrNull() ?: return null
        val url = base.newBuilder()
            .addQueryParameter("action", "results")
            .addQueryParameter("driveFolderId", driveFolderId)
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

    private fun <T> fisherYatesShuffle(
        input: List<T>,
        random: SecureRandom = SecureRandom()
    ): List<T> {
        val copy = input.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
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
