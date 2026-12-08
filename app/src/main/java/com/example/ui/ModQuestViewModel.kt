package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ConnectionDiagnostic
import com.example.data.ConnectionSource
import com.example.data.LeaderboardEntry
import com.example.data.ModQuestApiClient
import com.example.data.ModQuestConfig
import com.example.data.ModQuestPreferences
import com.example.data.PerformanceStatus
import com.example.data.QuizQuestion
import com.example.data.QuizResultRecord
import com.example.data.performanceMessageFor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class ModQuestTab {
    QUIZ,
    LEADERBOARD,
    SHEET_SYNC
}

sealed interface ModQuestStage {
    data object Start : ModQuestStage
    data class Loading(val headline: String, val detail: String) : ModQuestStage
    data class ActiveQuiz(
        val studentName: String,
        val subject: String,
        val questions: List<QuizQuestion>,
        val currentIndex: Int = 0,
        val answers: Map<Int, Int> = emptyMap(),
        val elapsedSeconds: Int = 0
    ) : ModQuestStage {
        val currentQuestion: QuizQuestion get() = questions[currentIndex]
        val currentSelectedIndex: Int? get() = answers[currentIndex]
        val isCurrentAnswered: Boolean get() = currentSelectedIndex != null
        val isLastQuestion: Boolean get() = currentIndex == questions.lastIndex
        val correctCountSoFar: Int
            get() = answers.count { (qIdx, selectedIdx) ->
                questions.getOrNull(qIdx)?.correctOptionIndex() == selectedIdx
            }
    }

    data class ScoreSummary(
        val record: QuizResultRecord,
        val tierMessage: String,
        val saveStatusMessage: String,
        val isRetryingSave: Boolean = false,
        val questions: List<QuizQuestion>,
        val answers: Map<Int, Int>
    ) : ModQuestStage

    data class Error(val message: String, val subject: String? = null) : ModQuestStage
}

data class ModQuestUiState(
    val config: ModQuestConfig = ModQuestConfig(),
    val studentNameInput: String = "",
    val selectedSubject: String = "",
    val subjects: List<String> = emptyList(),
    val isLoadingSubjects: Boolean = true,
    val subjectLoadError: String? = null,
    val sheetResults: List<QuizResultRecord> = emptyList(),
    val isLoadingResults: Boolean = false,
    val resultsError: String? = null,
    val leaderboardSubjectFilter: String? = null,
    val leaderboardRankings: List<LeaderboardEntry> = emptyList(),
    val filteredResults: List<QuizResultRecord> = emptyList(),
    val diagnostic: ConnectionDiagnostic = ConnectionDiagnostic(),
    val stage: ModQuestStage = ModQuestStage.Start
) {
    val canStartQuiz: Boolean
        get() = studentNameInput.trim().isNotEmpty() &&
            selectedSubject.isNotBlank() &&
            !isLoadingSubjects

    val isFullScreenQuizFlow: Boolean
        get() = stage is ModQuestStage.ActiveQuiz ||
            stage is ModQuestStage.Loading ||
            stage is ModQuestStage.ScoreSummary
}

class ModQuestViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = ModQuestPreferences(application)
    private val apiClient = ModQuestApiClient()

    private val internalState = MutableStateFlow(InternalState())
    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var timerJob: Job? = null

    val uiState: StateFlow<ModQuestUiState> = combine(
        preferences.configFlow,
        internalState
    ) { config, internal ->
        val effectiveName = if (internal.hasEditedName) {
            internal.studentNameInput
        } else {
            config.savedStudentName
        }

        // Merge live sheet results with any unsynced local attempts so user's new scores show immediately
        val mergedResults = buildList<QuizResultRecord> {
            addAll(config.localResults.filter { !it.syncedToSheet })
            addAll(internal.sheetResults)
        }

        val subjectFilter = internal.leaderboardSubjectFilter
        val filtered = if (subjectFilter == null) {
            mergedResults
        } else {
            mergedResults.filter { it.subject.equals(subjectFilter, ignoreCase = true) }
        }

        val rankings = computeLeaderboard(filtered)

        ModQuestUiState(
            config = config,
            studentNameInput = effectiveName,
            selectedSubject = internal.selectedSubject,
            subjects = internal.subjects,
            isLoadingSubjects = internal.isLoadingSubjects,
            subjectLoadError = internal.subjectLoadError,
            sheetResults = mergedResults,
            isLoadingResults = internal.isLoadingResults,
            resultsError = internal.resultsError,
            leaderboardSubjectFilter = subjectFilter,
            leaderboardRankings = rankings,
            filteredResults = filtered,
            diagnostic = internal.diagnostic,
            stage = internal.stage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ModQuestUiState()
    )

    init {
        refreshAllFromGoogleSheet(showToast = false)
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
    }

    fun refreshAllFromGoogleSheet(showToast: Boolean = true) {
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isLoadingSubjects = true,
                    isLoadingResults = true,
                    subjectLoadError = null,
                    resultsError = null,
                    diagnostic = it.diagnostic.copy(
                        source = ConnectionSource.CONNECTING,
                        detailMessage = "Connecting to Google Sheet…"
                    )
                )
            }

            val cfg = preferences.getConfig()
            val subjectsRes = apiClient.fetchSubjects(cfg.scriptUrl, cfg.sheetId)
            val resultsRes = apiClient.fetchSheetResults(cfg.scriptUrl, cfg.sheetId)

            val subjects = subjectsRes.getOrNull()?.subjects.orEmpty()
            val results = resultsRes.getOrNull()?.results.orEmpty()

            val detectedSource = subjectsRes.getOrNull()?.source
                ?: resultsRes.getOrNull()?.source
                ?: ConnectionSource.DISCONNECTED

            val latency = subjectsRes.getOrNull()?.latencyMs

            val detailMsg = when {
                subjectsRes.isSuccess && resultsRes.isSuccess ->
                    "Connected (${detectedSource.label}) • ${subjects.size} subject(s) & ${results.size} result row(s) live."
                subjectsRes.isSuccess ->
                    "Loaded ${subjects.size} subject(s) via ${detectedSource.label}."
                else ->
                    subjectsRes.exceptionOrNull()?.message
                        ?: "Could not reach Google Sheet. Check Sheet Sync settings."
            }

            internalState.update { current ->
                val keepSelected = current.selectedSubject.takeIf { it in subjects }.orEmpty()
                current.copy(
                    subjects = subjects,
                    selectedSubject = keepSelected,
                    isLoadingSubjects = false,
                    subjectLoadError = subjectsRes.exceptionOrNull()?.message,
                    sheetResults = results,
                    isLoadingResults = false,
                    resultsError = resultsRes.exceptionOrNull()?.message,
                    diagnostic = ConnectionDiagnostic(
                        source = detectedSource,
                        subjectsFound = subjects.size,
                        resultsFound = results.size,
                        latencyMs = latency,
                        detailMessage = detailMsg
                    )
                )
            }

            if (showToast) {
                _snackbarEvents.tryEmit(detailMsg)
            }
        }
    }

    fun onStudentNameChanged(value: String) {
        internalState.update { it.copy(studentNameInput = value.take(30), hasEditedName = true) }
    }

    fun onSubjectSelected(subject: String) {
        internalState.update { it.copy(selectedSubject = subject) }
    }

    fun setLeaderboardSubjectFilter(subject: String?) {
        internalState.update { it.copy(leaderboardSubjectFilter = subject) }
    }

    fun startQuiz(overrideSubject: String? = null) {
        val snapshot = uiState.value
        val name = snapshot.studentNameInput.trim()
        val subject = (overrideSubject ?: snapshot.selectedSubject).trim()
        if (name.isEmpty() || subject.isEmpty()) return

        timerJob?.cancel()

        viewModelScope.launch {
            preferences.saveStudentName(name)
            internalState.update {
                it.copy(
                    selectedSubject = subject,
                    stage = ModQuestStage.Loading(
                        headline = "Preparing $subject Quiz",
                        detail = "Shuffling 25 random questions from your Google Sheet…"
                    )
                )
            }
            val cfg = preferences.getConfig()
            val result = apiClient.fetchRandomQuestions(cfg.scriptUrl, cfg.sheetId, subject)
            result.fold(
                onSuccess = { fetched ->
                    if (fetched.questions.isEmpty()) {
                        internalState.update {
                            it.copy(
                                stage = ModQuestStage.Error(
                                    message = "No valid questions found in \"$subject\".",
                                    subject = subject
                                )
                            )
                        }
                    } else {
                        internalState.update {
                            it.copy(
                                diagnostic = it.diagnostic.copy(source = fetched.source),
                                stage = ModQuestStage.ActiveQuiz(
                                    studentName = name,
                                    subject = subject,
                                    questions = fetched.questions,
                                    currentIndex = 0,
                                    answers = emptyMap(),
                                    elapsedSeconds = 0
                                )
                            )
                        }
                        startQuizTimer()
                    }
                },
                onFailure = { err ->
                    internalState.update {
                        it.copy(
                            stage = ModQuestStage.Error(
                                message = err.message ?: "Failed to load questions.",
                                subject = subject
                            )
                        )
                    }
                }
            )
        }
    }

    private fun startQuizTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                internalState.update { state ->
                    val quiz = state.stage as? ModQuestStage.ActiveQuiz ?: return@update state
                    state.copy(stage = quiz.copy(elapsedSeconds = quiz.elapsedSeconds + 1))
                }
            }
        }
    }

    fun selectAnswer(optionIndex: Int) {
        internalState.update { state ->
            val quiz = state.stage as? ModQuestStage.ActiveQuiz ?: return@update state
            if (quiz.answers.containsKey(quiz.currentIndex)) return@update state
            state.copy(
                stage = quiz.copy(answers = quiz.answers + (quiz.currentIndex to optionIndex))
            )
        }
    }

    fun previousQuestion() {
        internalState.update { state ->
            val quiz = state.stage as? ModQuestStage.ActiveQuiz ?: return@update state
            if (quiz.currentIndex <= 0) return@update state
            state.copy(stage = quiz.copy(currentIndex = quiz.currentIndex - 1))
        }
    }

    fun nextQuestionOrFinish() {
        val quiz = internalState.value.stage as? ModQuestStage.ActiveQuiz ?: return
        if (!quiz.isCurrentAnswered) return

        if (quiz.currentIndex < quiz.questions.lastIndex) {
            internalState.update {
                it.copy(stage = quiz.copy(currentIndex = quiz.currentIndex + 1))
            }
        } else {
            finishAndSaveQuiz(quiz)
        }
    }

    private fun finishAndSaveQuiz(quiz: ModQuestStage.ActiveQuiz) {
        timerJob?.cancel()
        viewModelScope.launch {
            val total = quiz.questions.size
            val score = quiz.correctCountSoFar
            val percentage = if (total == 0) 0 else ((score.toDouble() / total) * 100.0).roundToInt()
            val status = PerformanceStatus.fromPercentage(percentage)
            val tierMessage = performanceMessageFor(percentage)

            internalState.update {
                it.copy(
                    stage = ModQuestStage.Loading(
                        headline = "Calculating Results",
                        detail = "Saving ${quiz.studentName}'s score ($score/$total) to the Results sheet…"
                    )
                )
            }

            val cfg = preferences.getConfig()
            val saveOutcome = apiClient.saveStudentResult(
                scriptUrl = cfg.scriptUrl,
                studentName = quiz.studentName,
                subject = quiz.subject,
                score = score,
                total = total,
                durationSeconds = quiz.elapsedSeconds
            )

            val now = System.currentTimeMillis()
            val tsLabel = SimpleDateFormat("M/d/yyyy HH:mm:ss", Locale.US).format(Date(now))
            val record = QuizResultRecord(
                timestampEpochMs = now,
                timestampLabel = tsLabel,
                studentName = quiz.studentName,
                subject = quiz.subject,
                score = score,
                total = total,
                percentage = percentage,
                status = status,
                durationSeconds = quiz.elapsedSeconds,
                syncedToSheet = saveOutcome.syncedToSheet
            )
            preferences.appendResult(record)

            internalState.update {
                it.copy(
                    stage = ModQuestStage.ScoreSummary(
                        record = record,
                        tierMessage = tierMessage,
                        saveStatusMessage = saveOutcome.message,
                        questions = quiz.questions,
                        answers = quiz.answers
                    )
                )
            }

            // Refresh live Results leaderboard in the background if cloud save succeeded
            if (saveOutcome.syncedToSheet) {
                val updatedResults = apiClient.fetchSheetResults(cfg.scriptUrl, cfg.sheetId).getOrNull()?.results
                if (updatedResults != null) {
                    internalState.update { it.copy(sheetResults = updatedResults) }
                }
            }
        }
    }

    fun retrySaveCurrentResult() {
        val summary = internalState.value.stage as? ModQuestStage.ScoreSummary ?: return
        if (summary.isRetryingSave || summary.record.syncedToSheet) return

        viewModelScope.launch {
            internalState.update { it.copy(stage = summary.copy(isRetryingSave = true)) }
            val cfg = preferences.getConfig()
            val outcome = apiClient.saveStudentResult(
                scriptUrl = cfg.scriptUrl,
                studentName = summary.record.studentName,
                subject = summary.record.subject,
                score = summary.record.score,
                total = summary.record.total,
                durationSeconds = summary.record.durationSeconds
            )
            if (outcome.syncedToSheet) {
                preferences.markResultSynced(summary.record.timestampEpochMs)
            }
            internalState.update {
                it.copy(
                    stage = summary.copy(
                        record = summary.record.copy(syncedToSheet = outcome.syncedToSheet),
                        saveStatusMessage = outcome.message,
                        isRetryingSave = false
                    )
                )
            }
            _snackbarEvents.tryEmit(outcome.message)
        }
    }

    fun returnToStart() {
        timerJob?.cancel()
        internalState.update { it.copy(stage = ModQuestStage.Start) }
    }

    fun saveConnectionSettings(scriptUrl: String, sheetId: String) {
        val trimmedUrl = scriptUrl.trim()
        val trimmedSheet = sheetId.trim()
        if (!trimmedUrl.startsWith("https://", ignoreCase = true)) {
            _snackbarEvents.tryEmit("Enter a valid HTTPS Google Apps Script URL.")
            return
        }
        if (trimmedSheet.isBlank()) {
            _snackbarEvents.tryEmit("Enter a valid Google Sheet ID.")
            return
        }
        viewModelScope.launch {
            preferences.saveConnectionSettings(trimmedUrl, trimmedSheet)
            _snackbarEvents.tryEmit("Connection settings saved. Syncing Google Sheet…")
            refreshAllFromGoogleSheet(showToast = true)
        }
    }

    fun resetConnectionSettings() {
        viewModelScope.launch {
            preferences.resetDefaults()
            _snackbarEvents.tryEmit("Restored default MODQuest Google Sheet settings")
            refreshAllFromGoogleSheet(showToast = true)
        }
    }

    fun emitSnackbar(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private fun computeLeaderboard(records: List<QuizResultRecord>): List<LeaderboardEntry> {
        if (records.isEmpty()) return emptyList()
        return records
            .filter { it.studentName.trim().length > 1 && it.studentName.trim() != ".." }
            .groupBy { it.studentName.trim().lowercase(Locale.US) }
            .values
            .map { studentAttempts ->
                val best = studentAttempts.maxWith(
                    compareBy<QuizResultRecord> { it.percentage }.thenBy { it.score }
                )
                val displayName = studentAttempts
                    .map { it.studentName.trim() }
                    .firstOrNull { it.any(Char::isUpperCase) }
                    ?: best.studentName.trim()
                LeaderboardEntry(
                    rank = 0,
                    studentName = displayName,
                    bestScore = best.score,
                    total = best.total,
                    bestPercentage = best.percentage,
                    attempts = studentAttempts.size,
                    bestSubject = best.subject,
                    status = best.status
                )
            }
            .sortedWith(
                compareByDescending<LeaderboardEntry> { it.bestPercentage }
                    .thenByDescending { it.bestScore }
                    .thenByDescending { it.attempts }
                    .thenBy { it.studentName.lowercase(Locale.US) }
            )
            .mapIndexed { idx, entry -> entry.copy(rank = idx + 1) }
    }

    private data class InternalState(
        val studentNameInput: String = "",
        val hasEditedName: Boolean = false,
        val selectedSubject: String = "",
        val subjects: List<String> = emptyList(),
        val isLoadingSubjects: Boolean = true,
        val subjectLoadError: String? = null,
        val sheetResults: List<QuizResultRecord> = emptyList(),
        val isLoadingResults: Boolean = false,
        val resultsError: String? = null,
        val leaderboardSubjectFilter: String? = null,
        val diagnostic: ConnectionDiagnostic = ConnectionDiagnostic(),
        val stage: ModQuestStage = ModQuestStage.Start
    )
}
