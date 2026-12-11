package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val Context.modQuestDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "modquest_prefs"
)

data class ModQuestConfig(
    val scriptUrl: String = ModQuestPreferences.DEFAULT_SCRIPT_URL,
    val sheetId: String = ModQuestPreferences.DEFAULT_SHEET_ID,
    val driveFolderId: String = ModQuestPreferences.DEFAULT_DRIVE_FOLDER_ID,
    val savedStudentName: String = "",
    val localResults: List<QuizResultRecord> = emptyList(),
    val customQuizzes: List<CustomPdfQuiz> = emptyList(),
    val seenQuestionKeysBySubject: Map<String, List<String>> = emptyMap()
)

class ModQuestPreferences(private val context: Context) {

    companion object {
        const val DEFAULT_SCRIPT_URL =
            "https://script.google.com/macros/s/AKfycbxQoH8OrHzSXdNNoy-292dhdQC05JUPWDZijWBpjK3Dma8OOEVFxghANqqdXPyfXMeYMA/exec"
        const val DEFAULT_SHEET_ID = "1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE"
        const val DEFAULT_DRIVE_FOLDER_ID = "1TH7YstyaGoRj0ZqabRf_cGXsqvAGgBNb"

        private val KEY_SCRIPT_URL = stringPreferencesKey("modquest_script_url")
        private val KEY_SHEET_ID = stringPreferencesKey("modquest_sheet_id")
        private val KEY_DRIVE_FOLDER_ID = stringPreferencesKey("modquest_drive_folder_id")
        private val KEY_STUDENT_NAME = stringPreferencesKey("modquest_student_name")
        private val KEY_RECENT_RESULTS = stringPreferencesKey("modquest_recent_results_json")
        private val KEY_CUSTOM_QUIZZES = stringPreferencesKey("modquest_custom_pdf_quizzes_json")
        private val KEY_SEEN_QUESTIONS = stringPreferencesKey("modquest_seen_questions_json")
        private val KEY_LAST_SYNCED_USER_SNAPSHOT = stringPreferencesKey("modquest_last_synced_user_snapshot")
    }

    val configFlow: Flow<ModQuestConfig> = context.modQuestDataStore.data.map { prefs ->
        ModQuestConfig(
            scriptUrl = prefs[KEY_SCRIPT_URL]?.takeIf { it.isNotBlank() } ?: DEFAULT_SCRIPT_URL,
            sheetId = prefs[KEY_SHEET_ID]?.takeIf { it.isNotBlank() } ?: DEFAULT_SHEET_ID,
            driveFolderId = prefs[KEY_DRIVE_FOLDER_ID]?.takeIf { it.isNotBlank() } ?: DEFAULT_DRIVE_FOLDER_ID,
            savedStudentName = prefs[KEY_STUDENT_NAME].orEmpty(),
            localResults = decodeResults(prefs[KEY_RECENT_RESULTS].orEmpty()),
            customQuizzes = decodeCustomQuizzes(prefs[KEY_CUSTOM_QUIZZES].orEmpty()),
            seenQuestionKeysBySubject = decodeSeenQuestions(prefs[KEY_SEEN_QUESTIONS].orEmpty())
        )
    }

    suspend fun getConfig(): ModQuestConfig = configFlow.first()

    suspend fun saveStudentName(name: String) {
        context.modQuestDataStore.edit { it[KEY_STUDENT_NAME] = name.trim().take(30) }
    }

    suspend fun getLastSyncedUserSnapshot(): String {
        return context.modQuestDataStore.data.first()[KEY_LAST_SYNCED_USER_SNAPSHOT].orEmpty()
    }

    suspend fun saveLastSyncedUserSnapshot(snapshot: String) {
        context.modQuestDataStore.edit { it[KEY_LAST_SYNCED_USER_SNAPSHOT] = snapshot }
    }

    suspend fun appendResult(record: QuizResultRecord) {
        context.modQuestDataStore.edit { prefs ->
            val current = decodeResults(prefs[KEY_RECENT_RESULTS].orEmpty()).toMutableList()
            current.add(0, record)
            prefs[KEY_RECENT_RESULTS] = encodeResults(current.take(25))
        }
    }

    suspend fun markResultSynced(timestampEpochMs: Long) {
        context.modQuestDataStore.edit { prefs ->
            val updated = decodeResults(prefs[KEY_RECENT_RESULTS].orEmpty()).map { item ->
                if (item.timestampEpochMs == timestampEpochMs) item.copy(syncedToSheet = true)
                else item
            }
            prefs[KEY_RECENT_RESULTS] = encodeResults(updated)
        }
    }

    suspend fun saveSeenQuestionKeys(subject: String, seenKeys: List<String>) {
        val normalizedSubject = subject.trim().lowercase(Locale.US)
        if (normalizedSubject.isEmpty()) return
        context.modQuestDataStore.edit { prefs ->
            val current = decodeSeenQuestions(prefs[KEY_SEEN_QUESTIONS].orEmpty()).toMutableMap()
            current[normalizedSubject] = seenKeys.distinct().takeLast(500)
            prefs[KEY_SEEN_QUESTIONS] = encodeSeenQuestions(current)
        }
    }

    suspend fun getSeenQuestionKeys(subject: String): List<String> {
        val normalizedSubject = subject.trim().lowercase(Locale.US)
        return getConfig().seenQuestionKeysBySubject[normalizedSubject].orEmpty()
    }

    suspend fun saveCustomQuiz(quiz: CustomPdfQuiz) {
        context.modQuestDataStore.edit { prefs ->
            val current = decodeCustomQuizzes(prefs[KEY_CUSTOM_QUIZZES].orEmpty())
                .filterNot { it.sheetName.equals(quiz.sheetName, ignoreCase = true) }
                .toMutableList()
            current.add(0, quiz)
            prefs[KEY_CUSTOM_QUIZZES] = encodeCustomQuizzes(current.take(20))
        }
    }

    suspend fun markCustomQuizSynced(sheetName: String) {
        context.modQuestDataStore.edit { prefs ->
            val updated = decodeCustomQuizzes(prefs[KEY_CUSTOM_QUIZZES].orEmpty()).map { item ->
                if (item.sheetName.equals(sheetName, ignoreCase = true)) {
                    item.copy(syncedToSheet = true)
                } else {
                    item
                }
            }
            prefs[KEY_CUSTOM_QUIZZES] = encodeCustomQuizzes(updated)
        }
    }

    suspend fun clearUserData() {
        context.modQuestDataStore.edit { prefs ->
            prefs.remove(KEY_STUDENT_NAME)
            prefs.remove(KEY_RECENT_RESULTS)
            prefs.remove(KEY_CUSTOM_QUIZZES)
            prefs.remove(KEY_SEEN_QUESTIONS)
            prefs.remove(KEY_LAST_SYNCED_USER_SNAPSHOT)
        }
    }

    private fun encodeSeenQuestions(map: Map<String, List<String>>): String {
        val root = JSONObject()
        map.forEach { (subject, keys) ->
            val arr = JSONArray()
            keys.forEach { arr.put(it) }
            root.put(subject, arr)
        }
        return root.toString()
    }

    private fun decodeSeenQuestions(raw: String): Map<String, List<String>> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<String>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val subject = keys.next()
                val arr = root.optJSONArray(subject) ?: continue
                val list = buildList<String> {
                    for (i in 0 until arr.length()) {
                        val key = arr.optString(i, "")
                        if (key.isNotBlank()) add(key)
                    }
                }
                result[subject] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun encodeCustomQuizzes(list: List<CustomPdfQuiz>): String {
        val arr = JSONArray()
        list.forEach { quiz ->
            val qArr = JSONArray()
            quiz.questions.forEach { q ->
                val optsArr = JSONArray()
                q.options.forEach { optsArr.put(it) }
                qArr.put(
                    JSONObject().apply {
                        put("id", q.id)
                        put("q", q.question)
                        put("opts", optsArr)
                        put("ans", q.correctAnswer)
                    }
                )
            }
            arr.put(
                JSONObject().apply {
                    put("sheetName", quiz.sheetName)
                    put("username", quiz.username)
                    put("subject", quiz.subject)
                    put("synced", quiz.syncedToSheet)
                    put("createdAt", quiz.createdAtEpochMs)
                    put("questions", qArr)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeCustomQuizzes(raw: String): List<CustomPdfQuiz> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList<CustomPdfQuiz> {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sheetName = obj.optString("sheetName", "").trim()
                    if (sheetName.isBlank()) continue
                    val qArr = obj.optJSONArray("questions") ?: continue
                    val questions = buildList<QuizQuestion> {
                        for (j in 0 until qArr.length()) {
                            val qObj = qArr.optJSONObject(j) ?: continue
                            val qText = qObj.optString("q", "").trim()
                            if (qText.isBlank()) continue
                            val optsArr = qObj.optJSONArray("opts") ?: continue
                            val opts = buildList<String> {
                                for (k in 0 until optsArr.length()) {
                                    add(optsArr.optString(k, ""))
                                }
                            }
                            if (opts.size < 2) continue
                            add(
                                QuizQuestion(
                                    id = qObj.optInt("id", j + 1),
                                    question = qText,
                                    options = opts,
                                    correctAnswer = qObj.optString("ans", "")
                                )
                            )
                        }
                    }
                    if (questions.isEmpty()) continue
                    add(
                        CustomPdfQuiz(
                            sheetName = sheetName,
                            username = obj.optString("username", ""),
                            subject = obj.optString("subject", sheetName),
                            questions = questions,
                            syncedToSheet = obj.optBoolean("synced", false),
                            createdAtEpochMs = obj.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeResults(list: List<QuizResultRecord>): String {
        val arr = JSONArray()
        list.forEach { rec ->
            arr.put(
                JSONObject().apply {
                    put("ts", rec.timestampEpochMs)
                    put("tsLabel", rec.timestampLabel)
                    put("student", rec.studentName)
                    put("subject", rec.subject)
                    put("score", rec.score)
                    put("total", rec.total)
                    put("pct", rec.percentage)
                    put("status", rec.status.name)
                    put("duration", rec.durationSeconds)
                    put("synced", rec.syncedToSheet)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeResults(raw: String): List<QuizResultRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList<QuizResultRecord> {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pct = obj.optInt("pct", 0)
                    add(
                        QuizResultRecord(
                            timestampEpochMs = obj.optLong("ts", 0L),
                            timestampLabel = obj.optString("tsLabel", ""),
                            studentName = obj.optString("student", ""),
                            subject = obj.optString("subject", ""),
                            score = obj.optInt("score", 0),
                            total = obj.optInt("total", 25),
                            percentage = pct,
                            status = runCatching {
                                PerformanceStatus.valueOf(obj.optString("status"))
                            }.getOrElse { PerformanceStatus.fromPercentage(pct) },
                            durationSeconds = obj.optInt("duration", 0),
                            syncedToSheet = obj.optBoolean("synced", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
