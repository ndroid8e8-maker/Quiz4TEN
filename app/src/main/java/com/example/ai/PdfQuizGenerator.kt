package com.example.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.QuizQuestion
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException

private const val TAG = "PdfQuizGenerator"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_PDF_BYTES = 18 * 1024 * 1024 // Keep safely under 20 MB inline limit

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class PickedPdfInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long
)

class PdfQuizGenerator {

    private val quizResponseSchema = Schema.obj(
        properties = mapOf(
            "questions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "question" to Schema.string(
                            description = "Clear, self-contained multiple-choice question based strictly on the PDF content"
                        ),
                        "optionA" to Schema.string(description = "Option A text"),
                        "optionB" to Schema.string(description = "Option B text"),
                        "optionC" to Schema.string(description = "Option C text"),
                        "optionD" to Schema.string(description = "Option D text"),
                        "correctAnswer" to Schema.string(
                            description = "The exact text of the single correct option, matching one of optionA, optionB, optionC, or optionD verbatim"
                        )
                    )
                ),
                description = "List of unique multiple-choice quiz questions extracted from the PDF"
            )
        )
    )

    private fun buildGenerationConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = quizResponseSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildGenerationConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildGenerationConfig(ThinkingLevel.MINIMAL)
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun inspectPdf(context: Context, uri: Uri): PickedPdfInfo = withContext(Dispatchers.IO) {
        var name = "study_notes.pdf"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) {
                    cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        PickedPdfInfo(uri = uri, displayName = name, sizeBytes = size)
    }

    suspend fun generateQuizFromPdf(
        context: Context,
        pdfUri: Uri,
        subjectName: String,
        questionCount: Int
    ): List<QuizQuestion> {
        val pdfBytes = readPdfBytes(context, pdfUri)
        val clampedCount = questionCount.coerceIn(5, 25)

        val prompt = content {
            inlineData(pdfBytes, "application/pdf")
            text(
                """
                Read the attached PDF carefully and generate exactly $clampedCount distinct, high-quality multiple-choice quiz questions for the subject "$subjectName".
                Rules:
                1. Every question must be grounded strictly in facts, definitions, formulas, or concepts from the PDF.
                2. Every question must be unique (no duplicate or reworded questions).
                3. Provide 4 plausible, distinct options (optionA, optionB, optionC, optionD) with only one unambiguously correct answer.
                4. Keep questions and options concise and student-friendly.
                5. Set "correctAnswer" to the EXACT verbatim text of the correct option (matching one of optionA, optionB, optionC, or optionD).
                """.trimIndent()
            )
        }

        val rawJson = runWithFallback { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        if (rawJson.isBlank()) {
            throw IOException("Gemini returned an empty response for this PDF. Please try again.")
        }

        val parsed = parseGeneratedQuestions(rawJson)
        if (parsed.isEmpty()) {
            throw IOException("Could not extract valid quiz questions from this PDF. Try a clearer text-based PDF.")
        }
        return parsed
    }

    private suspend fun readPdfBytes(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open the selected PDF file.")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > MAX_PDF_BYTES) {
                    throw IOException("PDF is larger than 18 MB. Please select a smaller PDF document.")
                }
                out.write(buffer, 0, read)
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) {
                throw IOException("The selected PDF file is empty.")
            }
            bytes
        }
    }

    private fun parseGeneratedQuestions(rawJson: String): List<QuizQuestion> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("questions") ?: return emptyList()
        val seenKeys = mutableSetOf<String>()
        val result = mutableListOf<QuizQuestion>()

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val questionText = item.optString("question", "").trim()
            val optA = item.optString("optionA", "").trim()
            val optB = item.optString("optionB", "").trim()
            val optC = item.optString("optionC", "").trim()
            val optD = item.optString("optionD", "").trim()
            val rawCorrect = item.optString("correctAnswer", "").trim()

            if (questionText.isBlank()) continue
            val options = listOf(optA, optB, optC, optD)
            if (options.count { it.isNotBlank() } < 2) continue

            val candidate = QuizQuestion(
                id = result.size + 1,
                question = questionText,
                options = options,
                correctAnswer = rawCorrect
            )
            val resolvedIdx = candidate.correctOptionIndex()
            val resolvedCorrect = if (resolvedIdx in options.indices && options[resolvedIdx].isNotBlank()) {
                options[resolvedIdx]
            } else {
                // Fallback only if model returned a close substring match
                options.firstOrNull { opt ->
                    opt.isNotBlank() && (
                        opt.contains(rawCorrect, ignoreCase = true) ||
                            rawCorrect.contains(opt, ignoreCase = true)
                        )
                } ?: continue
            }

            val dedupKey = candidate.dedupKey()
            if (!seenKeys.add(dedupKey)) continue

            result.add(candidate.copy(id = result.size + 1, correctAnswer = resolvedCorrect))
        }
        return result
    }
}
