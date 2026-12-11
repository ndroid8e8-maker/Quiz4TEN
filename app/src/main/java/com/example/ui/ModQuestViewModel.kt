package com.example.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.PdfQuizGenerator
import com.example.data.ConnectionDiagnostic
import com.example.data.ConnectionSource
import com.example.data.CustomPdfQuiz
import com.example.data.LeaderboardEntry
import com.example.data.ModQuestApiClient
import com.example.data.ModQuestConfig
import com.example.data.ModQuestPreferences
import com.example.data.PerformanceStatus
import com.example.data.QuizQuestion
import com.example.data.QuizResultRecord
import com.example.data.buildUserSubjectSheetName
import com.example.data.performanceMessageFor
import com.example.firebase.PointTransaction
import com.example.firebase.SubmittedQuestion
import com.example.firebase.UserPointsRepository
import com.example.firebase.UserProfile
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val TAG = "ModQuestViewModel"

enum class ModQuestTab {
    QUIZ,
    LEADERBOARD
}

sealed interface ProfileLoadState {
    data object Loading : ProfileLoadState
    data object Unregistered : ProfileLoadState
    data class Registered(val profile: UserProfile) : ProfileLoadState
    data class Error(val message: String) : ProfileLoadState
}

data class AddQuestionUiState(
    val isOpen: Boolean = false,
    val subjectInput: String = "",
    val questionInput: String = "",
    val optionA: String = "",
    val optionB: String = "",
    val optionC: String = "",
    val optionD: String = "",
    val correctIndex: Int = 0,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null
) {
    val canSubmit: Boolean
        get() = !isSubmitting &&
            subjectInput.trim().isNotEmpty() &&
            questionInput.trim().length >= 5 &&
            optionA.trim().isNotEmpty() &&
            optionB.trim().isNotEmpty() &&
            optionC.trim().isNotEmpty() &&
            optionD.trim().isNotEmpty() &&
            correctIndex in 0..3

    val selectedCorrectAnswer: String
        get() = listOf(optionA, optionB, optionC, optionD)
            .getOrElse(correctIndex) { optionA }
            .trim()
}

data class PdfQuizUiState(
    val isOpen: Boolean = false,
    val usernameInput: String = "",
    val subjectInput: String = "",
    val questionCount: Int = 15,
    val selectedPdfUri: Uri? = null,
    val selectedPdfName: String = "",
    val selectedPdfSizeBytes: Long = -1L,
    val isGenerating: Boolean = false,
    val progressMessage: String = "",
    val errorMessage: String? = null,
    val generatedSheetName: String? = null,
    val generatedQuestions: List<QuizQuestion> = emptyList(),
    val sheetSyncSucceeded: Boolean = false,
    val sheetStatusMessage: String? = null
) {
    val previewSheetName: String
        get() = buildUserSubjectSheetName(usernameInput, subjectInput)

    val canGenerate: Boolean
        get() = !isGenerating &&
            selectedPdfUri != null &&
            usernameInput.trim().isNotEmpty() &&
            subjectInput.trim().isNotEmpty()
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
        val pointsEarned: Int = 0,
        val pointsStatusMessage: String? = null,
        val questions: List<QuizQuestion>,
        val answers: Map<Int, Int>
    ) : ModQuestStage

    data class Error(val message: String, val subject: String? = null) : ModQuestStage
}

data class ModQuestUiState(
    val config: ModQuestConfig = ModQuestConfig(),
    val profileState: ProfileLoadState = ProfileLoadState.Loading,
    val userProfile: UserProfile? = null,
    val pointTransactions: List<PointTransaction> = emptyList(),
    val submittedQuestions: List<SubmittedQuestion> = emptyList(),
    val isWalletOpen: Boolean = false,
    val isDeletingAccount: Boolean = false,
    val deleteAccountError: String? = null,
    val isRegistering: Boolean = false,
    val registrationError: String? = null,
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
    val stage: ModQuestStage = ModQuestStage.Start,
    val pdfQuizState: PdfQuizUiState = PdfQuizUiState(),
    val addQuestionState: AddQuestionUiState = AddQuestionUiState()
) {
    val userPoints: Long
        get() = userProfile?.points ?: 0L

    val canStartQuiz: Boolean
        get() = studentNameInput.trim().isNotEmpty() &&
            selectedSubject.isNotBlank() &&
            !isLoadingSubjects

    val isFullScreenQuizFlow: Boolean
        get() = stage is ModQuestStage.ActiveQuiz ||
            stage is ModQuestStage.Loading ||
            stage is ModQuestStage.ScoreSummary
}

class ModQuestViewModel(
    appContext: Context,
    private val userId: String,
    private val pointsRepository: UserPointsRepository
) : ViewModel() {

    @SuppressLint("StaticFieldLeak")
    private val context: Context = appContext.applicationContext
    private val preferences = ModQuestPreferences(context)
    private val apiClient = ModQuestApiClient()
    private val pdfQuizGenerator = PdfQuizGenerator()

    private val internalState = MutableStateFlow(InternalState())
    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 6)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var timerJob: Job? = null
    private var syncJob: Job? = null
    private var pdfGenerationJob: Job? = null

    private val profileStateFlow: StateFlow<ProfileLoadState> =
        pointsRepository.observeUserProfile(userId)
            .map<UserProfile?, ProfileLoadState> { profile ->
                if (profile == null) ProfileLoadState.Unregistered
                else ProfileLoadState.Registered(profile)
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                emit(
                    ProfileLoadState.Error(
                        firestoreError?.localizedMessage
                            ?: error.localizedMessage
                            ?: "Unable to load your MODQuest profile."
                    )
                )
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = ProfileLoadState.Loading
            )

    private val transactionsFlow: StateFlow<List<PointTransaction>> =
        pointsRepository.observePointTransactions(userId)
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                Log.w(TAG, "Failed observing point transactions", error)
                emit(emptyList())
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

    private val submittedQuestionsFlow: StateFlow<List<SubmittedQuestion>> =
        pointsRepository.observeSubmittedQuestions(userId)
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                Log.w(TAG, "Failed observing submitted questions", error)
                emit(emptyList())
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

    val uiState: StateFlow<ModQuestUiState> = combine(
        preferences.configFlow,
        profileStateFlow,
        transactionsFlow,
        submittedQuestionsFlow,
        internalState
    ) { config, profileState, transactions, submittedQuestions, internal ->
        val profile = (profileState as? ProfileLoadState.Registered)?.profile
        val effectiveName = when {
            internal.hasEditedName -> internal.studentNameInput
            !profile?.displayName.isNullOrBlank() -> profile!!.displayName
            else -> config.savedStudentName
        }

        // Merge live Google Sheet tabs with locally generated PDF quizzes (`username_subject`)
        // and any custom subjects from user-submitted questions
        val mergedSubjects = buildList<String> {
            val seenLower = mutableSetOf<String>()
            internal.subjects.forEach { subj ->
                if (seenLower.add(subj.trim().lowercase(Locale.US))) add(subj)
            }
            config.customQuizzes.forEach { custom ->
                if (seenLower.add(custom.sheetName.trim().lowercase(Locale.US))) {
                    add(custom.sheetName)
                }
            }
            submittedQuestions.forEach { q ->
                val subj = q.subject.trim()
                if (subj.isNotEmpty() && seenLower.add(subj.lowercase(Locale.US))) {
                    add(subj)
                }
            }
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
            profileState = profileState,
            userProfile = profile,
            pointTransactions = transactions,
            submittedQuestions = submittedQuestions,
            isWalletOpen = internal.isWalletOpen,
            isDeletingAccount = internal.isDeletingAccount,
            deleteAccountError = internal.deleteAccountError,
            isRegistering = internal.isRegistering,
            registrationError = internal.registrationError,
            studentNameInput = effectiveName,
            selectedSubject = internal.selectedSubject,
            subjects = mergedSubjects,
            isLoadingSubjects = internal.isLoadingSubjects && mergedSubjects.isEmpty(),
            subjectLoadError = if (mergedSubjects.isEmpty()) internal.subjectLoadError else null,
            sheetResults = mergedResults,
            isLoadingResults = internal.isLoadingResults,
            resultsError = internal.resultsError,
            leaderboardSubjectFilter = subjectFilter,
            leaderboardRankings = rankings,
            filteredResults = filtered,
            diagnostic = internal.diagnostic,
            stage = internal.stage,
            pdfQuizState = internal.pdfQuizState,
            addQuestionState = internal.addQuestionState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ModQuestUiState()
    )

    init {
        syncSheetInBackground(showToast = false)
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        syncJob?.cancel()
        pdfGenerationJob?.cancel()
    }

    // --- Registration & Wallet Actions ---

    fun registerUserProfile(displayName: String, mobileNumber: String) {
        if (internalState.value.isRegistering) return
        viewModelScope.launch {
            internalState.update { it.copy(isRegistering = true, registrationError = null) }
            val result = pointsRepository.registerUser(displayName, mobileNumber)
            result.onSuccess {
                val cleanName = displayName.trim().take(30)
                val normalizedMobile = UserPointsRepository.normalizeMobileNumber(mobileNumber)
                preferences.saveStudentName(cleanName)
                internalState.update {
                    it.copy(
                        isRegistering = false,
                        registrationError = null,
                        studentNameInput = cleanName,
                        hasEditedName = false
                    )
                }
                // Immediately record the newly registered user in the separate Users Google Sheet
                viewModelScope.launch {
                    val cfg = preferences.getConfig()
                    syncRegisteredUserToGoogleSheet(
                        cfg = cfg,
                        displayName = cleanName,
                        mobileNumber = normalizedMobile,
                        points = 0L,
                        totalEarnedPoints = 0L,
                        totalSpentPoints = 0L,
                        quizzesCompleted = 0L,
                        registeredAtEpochMs = System.currentTimeMillis(),
                        force = true
                    )
                }
                _snackbarEvents.tryEmit("Registration complete! Earn +1 point for every correct answer.")
            }.onFailure { err ->
                internalState.update {
                    it.copy(
                        isRegistering = false,
                        registrationError = err.localizedMessage ?: "Registration failed. Please try again."
                    )
                }
            }
        }
    }

    fun openWallet() {
        internalState.update { it.copy(isWalletOpen = true, deleteAccountError = null) }
    }

    fun closeWallet() {
        internalState.update { it.copy(isWalletOpen = false, deleteAccountError = null) }
    }

    fun deleteAccount(onAccountDeleted: () -> Unit) {
        if (internalState.value.isDeletingAccount) return
        viewModelScope.launch {
            internalState.update { it.copy(isDeletingAccount = true, deleteAccountError = null) }
            val result = pointsRepository.deleteUserAccountData()
            result.onSuccess {
                preferences.clearUserData()
                internalState.update {
                    it.copy(
                        isDeletingAccount = false,
                        isWalletOpen = false,
                        deleteAccountError = null
                    )
                }
                onAccountDeleted()
            }.onFailure { err ->
                internalState.update {
                    it.copy(
                        isDeletingAccount = false,
                        deleteAccountError = err.localizedMessage
                            ?: "Unable to delete account right now. Check your internet connection and try again."
                    )
                }
            }
        }
    }

    // --- Background Google Sheets Sync ---

    fun syncSheetInBackground(
        showToast: Boolean = false,
        skipPendingTimestampMs: Long? = null
    ) {
        if (syncJob?.isActive == true && skipPendingTimestampMs == null) return
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            internalState.update {
                it.copy(
                    isLoadingSubjects = it.subjects.isEmpty(),
                    isLoadingResults = true,
                    subjectLoadError = null,
                    resultsError = null,
                    diagnostic = it.diagnostic.copy(
                        source = ConnectionSource.CONNECTING,
                        detailMessage = "Syncing with Google Sheet…"
                    )
                )
            }

            val cfg = preferences.getConfig()

            // Background flush for pending local quiz results, custom PDF tabs, user-added questions,
            // and the registered user's record in the separate Users Google Sheet
            flushPendingLocalResults(cfg, skipPendingTimestampMs)
            flushPendingCustomQuizzes(cfg)
            flushPendingSubmittedQuestions(cfg)
            syncCurrentProfileIfRegistered(cfg)

            val subjectsRes = apiClient.fetchSubjects(cfg.scriptUrl, cfg.sheetId, cfg.driveFolderId)
            val resultsRes = apiClient.fetchSheetResults(cfg.scriptUrl, cfg.sheetId, cfg.driveFolderId)

            val subjects = subjectsRes.getOrNull()?.subjects ?: internalState.value.subjects
            val results = resultsRes.getOrNull()?.results ?: internalState.value.sheetResults

            val detectedSource = subjectsRes.getOrNull()?.source
                ?: resultsRes.getOrNull()?.source
                ?: if (subjects.isNotEmpty()) internalState.value.diagnostic.source else ConnectionSource.DISCONNECTED

            val latency = subjectsRes.getOrNull()?.latencyMs

            val detailMsg = when {
                subjectsRes.isSuccess && resultsRes.isSuccess ->
                    "Synced ${subjects.size} subject(s) & ${results.size} result(s)"
                subjectsRes.isSuccess ->
                    "Synced ${subjects.size} subject(s)"
                else ->
                    subjectsRes.exceptionOrNull()?.message
                        ?: "Unable to reach Google Sheet right now."
            }

            internalState.update { current ->
                val validCustomNames = cfg.customQuizzes.map { it.sheetName }.toSet()
                val submittedSubjects = submittedQuestionsFlow.value.map { it.subject.trim() }.toSet()
                val keepSelected = current.selectedSubject.takeIf {
                    it in subjects || it in validCustomNames || it in submittedSubjects
                }.orEmpty()
                current.copy(
                    subjects = subjects,
                    selectedSubject = keepSelected,
                    isLoadingSubjects = false,
                    subjectLoadError = if (subjects.isEmpty()) subjectsRes.exceptionOrNull()?.message else null,
                    sheetResults = results,
                    isLoadingResults = false,
                    resultsError = if (results.isEmpty()) resultsRes.exceptionOrNull()?.message else null,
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

    private suspend fun flushPendingLocalResults(
        cfg: ModQuestConfig,
        skipTimestampMs: Long? = null
    ) {
        val pending = cfg.localResults.filter {
            !it.syncedToSheet && it.timestampEpochMs != skipTimestampMs
        }
        for (item in pending) {
            val outcome = apiClient.saveStudentResult(
                scriptUrl = cfg.scriptUrl,
                studentName = item.studentName,
                subject = item.subject,
                score = item.score,
                total = item.total,
                durationSeconds = item.durationSeconds,
                driveFolderId = cfg.driveFolderId
            )
            if (outcome.syncedToSheet) {
                preferences.markResultSynced(item.timestampEpochMs)
            }
        }
    }

    private suspend fun flushPendingCustomQuizzes(cfg: ModQuestConfig) {
        val pending = cfg.customQuizzes.filter { !it.syncedToSheet }
        for (quiz in pending) {
            val outcome = apiClient.createQuizSheet(
                scriptUrl = cfg.scriptUrl,
                sheetName = quiz.sheetName,
                username = quiz.username,
                subject = quiz.subject,
                questions = quiz.questions,
                driveFolderId = cfg.driveFolderId
            )
            if (outcome.syncedToSheet) {
                preferences.markCustomQuizSynced(quiz.sheetName)
            }
        }
    }

    private suspend fun flushPendingSubmittedQuestions(cfg: ModQuestConfig) {
        val submitter = uiState.value.userProfile?.displayName
            ?.ifBlank { uiState.value.studentNameInput }
            .orEmpty()
            .ifBlank { "Student" }
        val pending = submittedQuestionsFlow.value.filter { !it.syncedToSheet && it.id.isNotBlank() }
        for (q in pending) {
            val outcome = apiClient.addQuestionToSheet(
                scriptUrl = cfg.scriptUrl,
                subject = q.subject,
                question = q.question,
                optionA = q.optionA,
                optionB = q.optionB,
                optionC = q.optionC,
                optionD = q.optionD,
                correctAnswer = q.correctAnswer,
                submittedBy = submitter,
                driveFolderId = cfg.driveFolderId
            )
            if (outcome.syncedToSheet) {
                pointsRepository.markSubmittedQuestionSynced(q.id)
            }
        }
    }

    private suspend fun syncCurrentProfileIfRegistered(
        cfg: ModQuestConfig,
        force: Boolean = false
    ) {
        val profile = (profileStateFlow.value as? ProfileLoadState.Registered)?.profile ?: return
        syncRegisteredUserToGoogleSheet(
            cfg = cfg,
            displayName = profile.displayName,
            mobileNumber = profile.mobileNumber,
            points = profile.points,
            totalEarnedPoints = profile.totalEarnedPoints,
            totalSpentPoints = profile.totalSpentPoints,
            quizzesCompleted = profile.quizzesCompleted,
            registeredAtEpochMs = profile.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
            force = force
        )
    }

    private suspend fun syncRegisteredUserToGoogleSheet(
        cfg: ModQuestConfig,
        displayName: String,
        mobileNumber: String,
        points: Long,
        totalEarnedPoints: Long,
        totalSpentPoints: Long,
        quizzesCompleted: Long,
        registeredAtEpochMs: Long,
        force: Boolean = false
    ) {
        if (userId.isBlank() || displayName.isBlank() || mobileNumber.isBlank()) return
        val email = Firebase.auth.currentUser?.email.orEmpty()
        val snapshotKey = "$userId|$displayName|$mobileNumber|$email|$points|$totalEarnedPoints|$totalSpentPoints|$quizzesCompleted"
        if (!force && preferences.getLastSyncedUserSnapshot() == snapshotKey) return

        val formatter = SimpleDateFormat("M/d/yyyy HH:mm:ss", Locale.US)
        val registeredLabel = formatter.format(Date(registeredAtEpochMs))
        val updatedLabel = formatter.format(Date())

        val outcome = apiClient.syncRegisteredUserToSheet(
            scriptUrl = cfg.scriptUrl,
            quizSheetId = cfg.sheetId,
            userId = userId,
            displayName = displayName,
            mobileNumber = mobileNumber,
            email = email,
            points = points,
            totalEarnedPoints = totalEarnedPoints,
            totalSpentPoints = totalSpentPoints,
            quizzesCompleted = quizzesCompleted,
            registeredAt = registeredLabel,
            updatedAt = updatedLabel,
            driveFolderId = cfg.driveFolderId
        )
        if (outcome.syncedToSheet) {
            preferences.saveLastSyncedUserSnapshot(snapshotKey)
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

    // --- Add Question Actions (Costs 10 Points) ---

    fun openAddQuestionModal() {
        val defaultSubject = uiState.value.selectedSubject
            .ifBlank { uiState.value.subjects.firstOrNull().orEmpty() }
        internalState.update { current ->
            current.copy(
                addQuestionState = AddQuestionUiState(
                    isOpen = true,
                    subjectInput = defaultSubject
                )
            )
        }
    }

    fun closeAddQuestionModal() {
        internalState.update {
            it.copy(addQuestionState = AddQuestionUiState(isOpen = false))
        }
    }

    fun onAddQuestionSubjectChanged(value: String) {
        internalState.update {
            it.copy(
                addQuestionState = it.addQuestionState.copy(
                    subjectInput = value.take(60),
                    errorMessage = null,
                    successMessage = null
                )
            )
        }
    }

    fun onAddQuestionTextChanged(value: String) {
        internalState.update {
            it.copy(
                addQuestionState = it.addQuestionState.copy(
                    questionInput = value.take(400),
                    errorMessage = null,
                    successMessage = null
                )
            )
        }
    }

    fun onAddQuestionOptionChanged(index: Int, value: String) {
        val trimmed = value.take(150)
        internalState.update { current ->
            val st = current.addQuestionState
            val updated = when (index) {
                0 -> st.copy(optionA = trimmed)
                1 -> st.copy(optionB = trimmed)
                2 -> st.copy(optionC = trimmed)
                3 -> st.copy(optionD = trimmed)
                else -> st
            }.copy(errorMessage = null, successMessage = null)
            current.copy(addQuestionState = updated)
        }
    }

    fun onAddQuestionCorrectIndexSelected(index: Int) {
        if (index !in 0..3) return
        internalState.update {
            it.copy(
                addQuestionState = it.addQuestionState.copy(
                    correctIndex = index,
                    errorMessage = null,
                    successMessage = null
                )
            )
        }
    }

    fun submitNewQuestion() {
        val st = internalState.value.addQuestionState
        if (!st.canSubmit) return

        val balance = uiState.value.userPoints
        if (balance < UserPointsRepository.COST_ADD_QUESTION) {
            internalState.update {
                it.copy(
                    addQuestionState = it.addQuestionState.copy(
                        errorMessage = "You need ${UserPointsRepository.COST_ADD_QUESTION} points to add a question (current balance: $balance pts)."
                    )
                )
            }
            return
        }

        val subject = st.subjectInput.trim()
        val question = st.questionInput.trim()
        val optA = st.optionA.trim()
        val optB = st.optionB.trim()
        val optC = st.optionC.trim()
        val optD = st.optionD.trim()
        val correctAns = st.selectedCorrectAnswer
        val submitter = uiState.value.userProfile?.displayName
            ?.ifBlank { uiState.value.studentNameInput }
            .orEmpty()
            .ifBlank { "Student" }

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    addQuestionState = it.addQuestionState.copy(
                        isSubmitting = true,
                        errorMessage = null,
                        successMessage = null
                    )
                )
            }

            val result = pointsRepository.submitQuestionWithPoints(
                subject = subject,
                question = question,
                optionA = optA,
                optionB = optB,
                optionC = optC,
                optionD = optD,
                correctAnswer = correctAns
            )

            result.onSuccess { saved ->
                // Sync the new question to Google Sheets in background
                val cfg = preferences.getConfig()
                val sheetOutcome = apiClient.addQuestionToSheet(
                    scriptUrl = cfg.scriptUrl,
                    subject = saved.subject,
                    question = saved.question,
                    optionA = saved.optionA,
                    optionB = saved.optionB,
                    optionC = saved.optionC,
                    optionD = saved.optionD,
                    correctAnswer = saved.correctAnswer,
                    submittedBy = submitter,
                    driveFolderId = cfg.driveFolderId
                )
                if (sheetOutcome.syncedToSheet && saved.id.isNotBlank()) {
                    pointsRepository.markSubmittedQuestionSynced(saved.id)
                }
                val updatedBalance = (balance - UserPointsRepository.COST_ADD_QUESTION).coerceAtLeast(0L)
                apiClient.logPointTransactionToSheet(
                    scriptUrl = cfg.scriptUrl,
                    userId = userId,
                    displayName = submitter,
                    type = "SPEND_ADD_QUESTION",
                    amount = -UserPointsRepository.COST_ADD_QUESTION,
                    balanceAfter = updatedBalance,
                    description = "Added question to ${saved.subject}",
                    driveFolderId = cfg.driveFolderId
                )
                syncCurrentProfileIfRegistered(cfg)

                val statusText = if (sheetOutcome.syncedToSheet) {
                    "Question added to \"$subject\" (-10 pts) & synced to Google Sheet!"
                } else {
                    "Question added to \"$subject\" (-10 pts) & ready in your quizzes!"
                }

                internalState.update { current ->
                    current.copy(
                        selectedSubject = subject,
                        addQuestionState = AddQuestionUiState(
                            isOpen = true,
                            subjectInput = subject,
                            successMessage = statusText
                        )
                    )
                }
                _snackbarEvents.tryEmit(statusText)
            }.onFailure { err ->
                internalState.update {
                    it.copy(
                        addQuestionState = it.addQuestionState.copy(
                            isSubmitting = false,
                            errorMessage = err.localizedMessage ?: "Failed to add question."
                        )
                    )
                }
            }
        }
    }

    // --- PDF-to-Quiz Generator Actions (Costs 100 Points) ---

    fun openPdfQuizGenerator() {
        val currentName = uiState.value.studentNameInput.trim()
        internalState.update { current ->
            current.copy(
                pdfQuizState = PdfQuizUiState(
                    isOpen = true,
                    usernameInput = currentName,
                    subjectInput = "",
                    questionCount = 15
                )
            )
        }
    }

    fun closePdfQuizGenerator() {
        pdfGenerationJob?.cancel()
        internalState.update {
            it.copy(pdfQuizState = PdfQuizUiState(isOpen = false))
        }
    }

    fun onPdfUsernameChanged(value: String) {
        internalState.update {
            it.copy(
                pdfQuizState = it.pdfQuizState.copy(
                    usernameInput = value.take(30),
                    errorMessage = null
                )
            )
        }
    }

    fun onPdfSubjectChanged(value: String) {
        internalState.update {
            it.copy(
                pdfQuizState = it.pdfQuizState.copy(
                    subjectInput = value.take(45),
                    errorMessage = null
                )
            )
        }
    }

    fun onPdfQuestionCountSelected(count: Int) {
        internalState.update {
            it.copy(
                pdfQuizState = it.pdfQuizState.copy(
                    questionCount = count.coerceIn(5, 25),
                    errorMessage = null
                )
            )
        }
    }

    fun onPdfFilePicked(uri: Uri) {
        viewModelScope.launch {
            val info = runCatching {
                pdfQuizGenerator.inspectPdf(context, uri)
            }.getOrNull() ?: return@launch

            val suggestedSubject = info.displayName
                .substringBeforeLast('.')
                .replace(Regex("[_\\-]+"), " ")
                .trim()
                .take(40)

            internalState.update { current ->
                val pdf = current.pdfQuizState
                current.copy(
                    pdfQuizState = pdf.copy(
                        selectedPdfUri = info.uri,
                        selectedPdfName = info.displayName,
                        selectedPdfSizeBytes = info.sizeBytes,
                        subjectInput = pdf.subjectInput.ifBlank { suggestedSubject },
                        errorMessage = null,
                        generatedSheetName = null,
                        generatedQuestions = emptyList(),
                        sheetStatusMessage = null
                    )
                )
            }
        }
    }

    fun generateQuizFromSelectedPdf() {
        val pdfState = internalState.value.pdfQuizState
        val uri = pdfState.selectedPdfUri
        val username = pdfState.usernameInput.trim()
        val subject = pdfState.subjectInput.trim()

        if (uri == null || username.isEmpty() || subject.isEmpty() || pdfState.isGenerating) {
            return
        }

        val currentPoints = uiState.value.userPoints
        if (currentPoints < UserPointsRepository.COST_PDF_UPLOAD) {
            internalState.update { current ->
                current.copy(
                    pdfQuizState = current.pdfQuizState.copy(
                        errorMessage = "You need ${UserPointsRepository.COST_PDF_UPLOAD} points to upload a PDF (current balance: $currentPoints pts)."
                    )
                )
            }
            return
        }

        val targetSheetName = buildUserSubjectSheetName(username, subject)
        pdfGenerationJob?.cancel()
        pdfGenerationJob = viewModelScope.launch {
            internalState.update { current ->
                current.copy(
                    studentNameInput = username,
                    hasEditedName = true,
                    pdfQuizState = current.pdfQuizState.copy(
                        isGenerating = true,
                        progressMessage = "Reading PDF & generating ${pdfState.questionCount} quiz questions with Gemini…",
                        errorMessage = null,
                        generatedSheetName = null,
                        generatedQuestions = emptyList(),
                        sheetStatusMessage = null
                    )
                )
            }

            preferences.saveStudentName(username)

            try {
                val generated = pdfQuizGenerator.generateQuizFromPdf(
                    context = context,
                    pdfUri = uri,
                    subjectName = subject,
                    questionCount = pdfState.questionCount
                )

                // Atomically deduct 100 points only after Gemini successfully builds valid questions
                internalState.update { current ->
                    current.copy(
                        pdfQuizState = current.pdfQuizState.copy(
                            progressMessage = "Redeeming ${UserPointsRepository.COST_PDF_UPLOAD} points…"
                        )
                    )
                }

                val spendResult = pointsRepository.spendPointsForPdfUpload(targetSheetName)
                if (spendResult.isFailure) {
                    val msg = spendResult.exceptionOrNull()?.localizedMessage
                        ?: "Could not redeem ${UserPointsRepository.COST_PDF_UPLOAD} points for PDF upload."
                    internalState.update { current ->
                        current.copy(
                            pdfQuizState = current.pdfQuizState.copy(
                                isGenerating = false,
                                progressMessage = "",
                                errorMessage = msg
                            )
                        )
                    }
                    return@launch
                }

                internalState.update { current ->
                    current.copy(
                        pdfQuizState = current.pdfQuizState.copy(
                            progressMessage = "Creating Google Sheet tab \"$targetSheetName\"…"
                        )
                    )
                }

                val cfg = preferences.getConfig()
                val newBalance = spendResult.getOrDefault((currentPoints - UserPointsRepository.COST_PDF_UPLOAD).coerceAtLeast(0L))
                val sheetOutcome = apiClient.createQuizSheet(
                    scriptUrl = cfg.scriptUrl,
                    sheetName = targetSheetName,
                    username = username,
                    subject = subject,
                    questions = generated,
                    driveFolderId = cfg.driveFolderId
                )

                val finalSheetName = sheetOutcome.sheetName.ifBlank { targetSheetName }

                // Archive the actual uploaded PDF file inside the user's Google Drive folder
                internalState.update { current ->
                    current.copy(
                        pdfQuizState = current.pdfQuizState.copy(
                            progressMessage = "Saving PDF file to your Google Drive folder…"
                        )
                    )
                }
                val pdfUploadOutcome = apiClient.uploadPdfFileToDrive(
                    context = context,
                    scriptUrl = cfg.scriptUrl,
                    pdfUri = uri,
                    fileName = pdfState.selectedPdfName,
                    username = username,
                    subject = subject,
                    sheetName = finalSheetName,
                    driveFolderId = cfg.driveFolderId
                )
                apiClient.logPointTransactionToSheet(
                    scriptUrl = cfg.scriptUrl,
                    userId = userId,
                    displayName = uiState.value.userProfile?.displayName?.ifBlank { username } ?: username,
                    type = "SPEND_PDF_UPLOAD",
                    amount = -UserPointsRepository.COST_PDF_UPLOAD,
                    balanceAfter = newBalance,
                    description = "Uploaded PDF Quiz: $finalSheetName",
                    driveFolderId = cfg.driveFolderId
                )

                val customQuiz = CustomPdfQuiz(
                    sheetName = finalSheetName,
                    username = username,
                    subject = subject,
                    questions = generated,
                    syncedToSheet = sheetOutcome.syncedToSheet,
                    createdAtEpochMs = System.currentTimeMillis()
                )
                preferences.saveCustomQuiz(customQuiz)

                val combinedStatus = buildString {
                    append(sheetOutcome.message)
                    if (pdfUploadOutcome.uploaded) {
                        append(" • PDF saved to Drive")
                    }
                    append(" (-100 pts)")
                }

                internalState.update { current ->
                    current.copy(
                        selectedSubject = finalSheetName,
                        pdfQuizState = current.pdfQuizState.copy(
                            isGenerating = false,
                            progressMessage = "",
                            generatedSheetName = finalSheetName,
                            generatedQuestions = generated,
                            sheetSyncSucceeded = sheetOutcome.syncedToSheet,
                            sheetStatusMessage = combinedStatus
                        )
                    )
                }

                _snackbarEvents.tryEmit("PDF Quiz ready! Redeemed 100 points.")
                // Refresh live Google Sheet tabs in background so new sheet is indexed
                syncSheetInBackground(showToast = false)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "PDF quiz generation timed out", e)
                internalState.update { current ->
                    current.copy(
                        pdfQuizState = current.pdfQuizState.copy(
                            isGenerating = false,
                            progressMessage = "",
                            errorMessage = "Quiz generation timed out. No points were deducted. Try a smaller PDF or fewer questions."
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "PDF quiz generation failed", e)
                internalState.update { current ->
                    current.copy(
                        pdfQuizState = current.pdfQuizState.copy(
                            isGenerating = false,
                            progressMessage = "",
                            errorMessage = e.localizedMessage ?: "Failed to generate quiz from PDF. No points were deducted."
                        )
                    )
                }
            }
        }
    }

    fun startGeneratedPdfQuiz() {
        val sheetName = internalState.value.pdfQuizState.generatedSheetName ?: return
        val username = internalState.value.pdfQuizState.usernameInput.trim()
        internalState.update {
            it.copy(
                studentNameInput = username.ifBlank { it.studentNameInput },
                hasEditedName = true,
                selectedSubject = sheetName,
                pdfQuizState = PdfQuizUiState(isOpen = false)
            )
        }
        startQuiz(overrideSubject = sheetName)
    }

    // --- Quiz Flow Actions ---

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
                        detail = "Selecting fresh non-repeating questions & shuffling choices…"
                    )
                )
            }
            val cfg = preferences.getConfig()
            val seenKeys = preferences.getSeenQuestionKeys(subject)
            val localCustom = cfg.customQuizzes.firstOrNull {
                it.sheetName.equals(subject, ignoreCase = true)
            }
            val userAddedForSubject = submittedQuestionsFlow.value
                .filter { it.subject.equals(subject, ignoreCase = true) }
                .mapIndexed { idx, sq ->
                    QuizQuestion(
                        id = 100_000 + idx,
                        question = sq.question,
                        options = listOf(sq.optionA, sq.optionB, sq.optionC, sq.optionD),
                        correctAnswer = sq.correctAnswer
                    )
                }

            val remoteResult = apiClient.fetchRandomQuestions(
                scriptUrl = cfg.scriptUrl,
                sheetId = cfg.sheetId,
                subject = subject,
                previouslySeenKeys = seenKeys,
                driveFolderId = cfg.driveFolderId
            )

            if (remoteResult.isSuccess) {
                val fetched = remoteResult.getOrThrow()
                val combinedPool = if (userAddedForSubject.isNotEmpty()) {
                    apiClient.selectNonRepeatingQuestions(
                        allQuestions = fetched.questions + userAddedForSubject,
                        previouslySeenKeys = seenKeys
                    )
                } else null

                val finalQuestions = combinedPool?.questions ?: fetched.questions
                val finalSeenKeys = combinedPool?.updatedSeenKeys ?: fetched.updatedSeenKeys

                if (finalQuestions.isNotEmpty()) {
                    preferences.saveSeenQuestionKeys(subject, finalSeenKeys)
                    internalState.update {
                        it.copy(
                            diagnostic = it.diagnostic.copy(source = fetched.source),
                            stage = ModQuestStage.ActiveQuiz(
                                studentName = name,
                                subject = subject,
                                questions = finalQuestions,
                                currentIndex = 0,
                                answers = emptyMap(),
                                elapsedSeconds = 0
                            )
                        )
                    }
                    startQuizTimer()
                    return@launch
                }
            }

            val fallbackPool = buildList {
                if (localCustom != null) addAll(localCustom.questions)
                addAll(userAddedForSubject)
            }
            if (fallbackPool.isNotEmpty()) {
                val dealt = apiClient.selectNonRepeatingQuestions(
                    allQuestions = fallbackPool,
                    previouslySeenKeys = seenKeys
                )
                preferences.saveSeenQuestionKeys(subject, dealt.updatedSeenKeys)
                internalState.update {
                    it.copy(
                        stage = ModQuestStage.ActiveQuiz(
                            studentName = name,
                            subject = subject,
                            questions = dealt.questions,
                            currentIndex = 0,
                            answers = emptyMap(),
                            elapsedSeconds = 0
                        )
                    )
                }
                startQuizTimer()
                return@launch
            }

            val err = remoteResult.exceptionOrNull()
            internalState.update {
                it.copy(
                    stage = ModQuestStage.Error(
                        message = err?.message ?: "No valid questions found in \"$subject\".",
                        subject = subject
                    )
                )
            }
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
                syncedToSheet = false
            )
            preferences.appendResult(record)

            // Show score summary immediately while crediting Firebase points & syncing Google Sheet
            internalState.update {
                it.copy(
                    stage = ModQuestStage.ScoreSummary(
                        record = record,
                        tierMessage = tierMessage,
                        saveStatusMessage = "Syncing score to Google Sheet…",
                        isRetryingSave = true,
                        pointsEarned = score,
                        pointsStatusMessage = if (score > 0) "Crediting +$score points to your balance…" else null,
                        questions = quiz.questions,
                        answers = quiz.answers
                    )
                )
            }

            // Award +1 point per correct answer atomically in Firestore
            val earnResult = pointsRepository.earnQuizPoints(
                correctCount = score,
                subject = quiz.subject,
                totalQuestions = total
            )
            val pointsMsg = earnResult.fold(
                onSuccess = { newBal ->
                    if (score > 0) "+$score pts added! New balance: $newBal pts"
                    else "Quiz logged (0 correct answers = +0 pts)"
                },
                onFailure = { err ->
                    "Could not credit points: ${err.localizedMessage ?: "Check connection"}"
                }
            )

            internalState.update { current ->
                val summary = current.stage as? ModQuestStage.ScoreSummary
                if (summary != null && summary.record.timestampEpochMs == now) {
                    current.copy(
                        stage = summary.copy(
                            pointsEarned = if (earnResult.isSuccess) score else 0,
                            pointsStatusMessage = pointsMsg
                        )
                    )
                } else current
            }

            val cfg = preferences.getConfig()
            earnResult.onSuccess { newBal ->
                apiClient.logPointTransactionToSheet(
                    scriptUrl = cfg.scriptUrl,
                    userId = userId,
                    displayName = quiz.studentName,
                    type = "EARN_QUIZ",
                    amount = score.toLong(),
                    balanceAfter = newBal,
                    description = "${quiz.subject} Quiz ($score/$total correct)",
                    driveFolderId = cfg.driveFolderId
                )
            }
            val saveOutcome = apiClient.saveStudentResult(
                scriptUrl = cfg.scriptUrl,
                studentName = quiz.studentName,
                subject = quiz.subject,
                score = score,
                total = total,
                durationSeconds = quiz.elapsedSeconds,
                driveFolderId = cfg.driveFolderId
            )

            if (saveOutcome.syncedToSheet) {
                preferences.markResultSynced(now)
            }

            internalState.update { current ->
                val summary = current.stage as? ModQuestStage.ScoreSummary
                if (summary != null && summary.record.timestampEpochMs == now) {
                    current.copy(
                        stage = summary.copy(
                            record = summary.record.copy(syncedToSheet = saveOutcome.syncedToSheet),
                            saveStatusMessage = saveOutcome.message,
                            isRetryingSave = false
                        )
                    )
                } else {
                    current
                }
            }

            // Refresh live subjects, Results leaderboard, and flush any older pending items in background
            syncSheetInBackground(showToast = false, skipPendingTimestampMs = now)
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
                durationSeconds = summary.record.durationSeconds,
                driveFolderId = cfg.driveFolderId
            )
            if (outcome.syncedToSheet) {
                preferences.markResultSynced(summary.record.timestampEpochMs)
            }
            internalState.update { current ->
                val latest = current.stage as? ModQuestStage.ScoreSummary ?: return@update current
                if (latest.record.timestampEpochMs != summary.record.timestampEpochMs) return@update current
                current.copy(
                    stage = latest.copy(
                        record = latest.record.copy(syncedToSheet = outcome.syncedToSheet),
                        saveStatusMessage = outcome.message,
                        isRetryingSave = false
                    )
                )
            }
            if (outcome.syncedToSheet) {
                syncSheetInBackground(showToast = false)
            }
            _snackbarEvents.tryEmit(outcome.message)
        }
    }

    fun returnToStart() {
        timerJob?.cancel()
        internalState.update { it.copy(stage = ModQuestStage.Start) }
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
        val stage: ModQuestStage = ModQuestStage.Start,
        val pdfQuizState: PdfQuizUiState = PdfQuizUiState(),
        val addQuestionState: AddQuestionUiState = AddQuestionUiState(),
        val isWalletOpen: Boolean = false,
        val isDeletingAccount: Boolean = false,
        val deleteAccountError: String? = null,
        val isRegistering: Boolean = false,
        val registrationError: String? = null
    )
}
