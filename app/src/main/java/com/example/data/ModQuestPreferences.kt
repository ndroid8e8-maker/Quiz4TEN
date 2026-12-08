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

private val Context.modQuestDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "modquest_prefs"
)

data class ModQuestConfig(
    val scriptUrl: String = ModQuestPreferences.DEFAULT_SCRIPT_URL,
    val sheetId: String = ModQuestPreferences.DEFAULT_SHEET_ID,
    val savedStudentName: String = "",
    val localResults: List<QuizResultRecord> = emptyList()
)

class ModQuestPreferences(private val context: Context) {

    companion object {
        const val DEFAULT_SCRIPT_URL =
            "https://script.google.com/macros/s/AKfycbxQoH8OrHzSXdNNoy-292dhdQC05JUPWDZijWBpjK3Dma8OOEVFxghANqqdXPyfXMeYMA/exec"
        const val DEFAULT_SHEET_ID = "1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE"

        private val KEY_SCRIPT_URL = stringPreferencesKey("modquest_script_url")
        private val KEY_SHEET_ID = stringPreferencesKey("modquest_sheet_id")
        private val KEY_STUDENT_NAME = stringPreferencesKey("modquest_student_name")
        private val KEY_RECENT_RESULTS = stringPreferencesKey("modquest_recent_results_json")
    }

    val configFlow: Flow<ModQuestConfig> = context.modQuestDataStore.data.map { prefs ->
        ModQuestConfig(
            scriptUrl = prefs[KEY_SCRIPT_URL]?.takeIf { it.isNotBlank() } ?: DEFAULT_SCRIPT_URL,
            sheetId = prefs[KEY_SHEET_ID]?.takeIf { it.isNotBlank() } ?: DEFAULT_SHEET_ID,
            savedStudentName = prefs[KEY_STUDENT_NAME].orEmpty(),
            localResults = decodeResults(prefs[KEY_RECENT_RESULTS].orEmpty())
        )
    }

    suspend fun getConfig(): ModQuestConfig = configFlow.first()

    suspend fun saveStudentName(name: String) {
        context.modQuestDataStore.edit { it[KEY_STUDENT_NAME] = name.trim().take(30) }
    }

    suspend fun saveConnectionSettings(scriptUrl: String, sheetId: String) {
        context.modQuestDataStore.edit {
            it[KEY_SCRIPT_URL] = scriptUrl.trim()
            it[KEY_SHEET_ID] = extractSheetId(sheetId)
        }
    }

    suspend fun resetDefaults() {
        context.modQuestDataStore.edit {
            it[KEY_SCRIPT_URL] = DEFAULT_SCRIPT_URL
            it[KEY_SHEET_ID] = DEFAULT_SHEET_ID
        }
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

    private fun extractSheetId(input: String): String {
        val trimmed = input.trim()
        val match = Regex("""/spreadsheets/d/([a-zA-Z0-9-_]+)""").find(trimmed)
        return match?.groupValues?.getOrNull(1) ?: trimmed.ifBlank { DEFAULT_SHEET_ID }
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
