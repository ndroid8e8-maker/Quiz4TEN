package com.example.data

import java.security.SecureRandom
import java.util.Locale

data class QuizQuestion(
    val id: Int,
    val question: String,
    val options: List<String>,
    val correctAnswer: String
) {
    /**
     * Resolves the correct option index using exact match first,
     * then trimmed/case-insensitive match, then letter alias (A/B/C/D).
     */
    fun correctOptionIndex(): Int {
        val exact = options.indexOf(correctAnswer)
        if (exact >= 0) return exact

        val normalizedTarget = correctAnswer.trim().lowercase(Locale.US)
        val ciMatch = options.indexOfFirst { it.trim().lowercase(Locale.US) == normalizedTarget }
        if (ciMatch >= 0) return ciMatch

        return when (normalizedTarget) {
            "a", "a)", "option a", "1" -> 0
            "b", "b)", "option b", "2" -> 1
            "c", "c)", "option c", "3" -> 2
            "d", "d)", "option d", "4" -> 3
            else -> -1
        }
    }

    /**
     * Normalized deduplication key used to prevent repeating the same question
     * across consecutive attempts of the same subject.
     */
    fun dedupKey(): String {
        val normalized = question
            .trim()
            .lowercase(Locale.US)
            .replace(Regex("\\s+"), " ")
        return "${normalized.hashCode()}_${normalized.take(48)}"
    }

    /**
     * Returns a copy with options shuffled using SecureRandom while preserving
     * the resolved correctAnswer text so grading stays 100% accurate.
     */
    fun withShuffledOptions(random: SecureRandom): QuizQuestion {
        val resolvedIdx = correctOptionIndex()
        val resolvedCorrect = if (resolvedIdx in options.indices && options[resolvedIdx].isNotBlank()) {
            options[resolvedIdx]
        } else {
            correctAnswer
        }
        val validOptions = options.filter { it.isNotBlank() }.toMutableList()
        if (validOptions.size < 2) return this

        for (i in validOptions.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = validOptions[i]
            validOptions[i] = validOptions[j]
            validOptions[j] = tmp
        }
        return copy(options = validOptions, correctAnswer = resolvedCorrect)
    }
}

data class CustomPdfQuiz(
    val sheetName: String,
    val username: String,
    val subject: String,
    val questions: List<QuizQuestion>,
    val syncedToSheet: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Formats a Google Sheets-safe tab name in the required `username_subject` format.
 * Removes illegal sheet title characters ([: \ / ? * [ ]]) and keeps total length <= 95 chars.
 */
fun buildUserSubjectSheetName(username: String, subject: String): String {
    val illegalChars = Regex("[:\\\\/?*\\[\\]]")
    val cleanUser = username.trim()
        .replace(illegalChars, "")
        .replace(Regex("\\s+"), "_")
        .take(35)
        .ifBlank { "Student" }
    val cleanSubject = subject.trim()
        .replace(illegalChars, "")
        .replace(Regex("\\s+"), "_")
        .take(55)
        .ifBlank { "PDFQuiz" }
    return "${cleanUser}_${cleanSubject}".take(95)
}

enum class PerformanceStatus(val sheetLabel: String) {
    EXCELLENT("EXCELLENT"),
    GOOD("GOOD"),
    NEEDS_WORK("NEEDS WORK");

    companion object {
        fun fromPercentage(percentage: Int): PerformanceStatus = when {
            percentage >= 80 -> EXCELLENT
            percentage >= 60 -> GOOD
            else -> NEEDS_WORK
        }

        fun fromRaw(raw: String?, fallbackPercentage: Int): PerformanceStatus {
            val cleaned = raw?.trim()?.uppercase(Locale.US).orEmpty()
            return when {
                cleaned.contains("EXCELLENT") -> EXCELLENT
                cleaned.contains("GOOD") -> GOOD
                cleaned.contains("NEED") -> NEEDS_WORK
                else -> fromPercentage(fallbackPercentage)
            }
        }
    }
}

fun performanceMessageFor(percentage: Int): String = when {
    percentage >= 90 -> "SUPERSTAR! Perfect Performance!"
    percentage >= 80 -> "Excellent! Keep it up!"
    percentage >= 70 -> "Very Good! Great effort!"
    percentage >= 60 -> "Good Job! Practice more!"
    percentage >= 50 -> "Not bad! Keep learning!"
    else -> "Don't give up! Try again!"
}

data class QuizResultRecord(
    val timestampEpochMs: Long,
    val timestampLabel: String = "",
    val studentName: String,
    val subject: String,
    val score: Int,
    val total: Int,
    val percentage: Int,
    val status: PerformanceStatus,
    val durationSeconds: Int = 0,
    val syncedToSheet: Boolean = true
)

data class LeaderboardEntry(
    val rank: Int,
    val studentName: String,
    val bestScore: Int,
    val total: Int,
    val bestPercentage: Int,
    val attempts: Int,
    val bestSubject: String,
    val status: PerformanceStatus
)

enum class ConnectionSource(val label: String) {
    CONNECTING("Connecting…"),
    APPS_SCRIPT_API("Apps Script Connected"),
    PUBLIC_SHEET_READ("Google Sheet Connected"),
    DISCONNECTED("Setup Required")
}

data class ConnectionDiagnostic(
    val source: ConnectionSource = ConnectionSource.CONNECTING,
    val subjectsFound: Int = 0,
    val resultsFound: Int = 0,
    val latencyMs: Long? = null,
    val detailMessage: String = "Connecting to Google Sheet…"
)

fun formatDurationSeconds(totalSeconds: Int): String {
    if (totalSeconds <= 0) return "—"
    val mins = totalSeconds / 60
    val secs = totalSeconds % 60
    return if (mins > 0) "${mins}m %02ds".format(secs) else "${secs}s"
}
