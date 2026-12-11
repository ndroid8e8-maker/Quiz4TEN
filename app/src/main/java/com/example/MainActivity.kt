package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.ai.configureAppCheck
import com.example.firebase.UserPointsRepository
import com.example.firebase.signOutUser
import com.example.ui.ModQuestStage
import com.example.ui.ModQuestTab
import com.example.ui.ModQuestViewModel
import com.example.ui.ProfileLoadState
import com.example.ui.screens.ActiveQuizScreen
import com.example.ui.screens.AddQuestionModal
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.LeaderboardScreen
import com.example.ui.screens.MobileRegistrationScreen
import com.example.ui.screens.ModQuestIntroScreen
import com.example.ui.screens.PdfQuizModal
import com.example.ui.screens.PersistentPointsBar
import com.example.ui.screens.PointsWalletModal
import com.example.ui.screens.ScoreSummaryScreen
import com.example.ui.screens.StartQuizScreen
import com.example.ui.theme.ModQuestTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Configure Firebase App Check with launch intent before UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        setContent {
            ModQuestTheme {
                var showIntro by rememberSaveable { mutableStateOf(true) }
                Crossfade(
                    targetState = showIntro,
                    label = "app_intro_transition",
                    modifier = Modifier.fillMaxSize()
                ) { isIntro ->
                    if (isIntro) {
                        ModQuestIntroScreen(onFinished = { showIntro = false })
                    } else {
                        ModQuestAuthGate()
                    }
                }
            }
        }
    }
}

@Composable
private fun ModQuestAuthGate() {
    val auth = remember { Firebase.auth }
    var currentUser by remember { mutableStateOf(auth.currentUser) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            currentUser = firebaseAuth.currentUser
        }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    val signedInUser = currentUser
    if (signedInUser == null) {
        AuthScreen(
            onAuthSuccess = {
                currentUser = auth.currentUser
            }
        )
    } else {
        val uid = signedInUser.uid
        val googleName = signedInUser.displayName.orEmpty()
        key(uid) {
            AuthenticatedModQuestApp(
                uid = uid,
                googleDisplayName = googleName,
                onSignedOut = {
                    currentUser = auth.currentUser
                }
            )
        }
    }
}

private data class TabNavSpec(
    val tab: ModQuestTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
private fun AuthenticatedModQuestApp(
    uid: String,
    googleDisplayName: String,
    onSignedOut: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: ModQuestViewModel = viewModel(
        key = uid,
        factory = viewModelFactory {
            initializer {
                ModQuestViewModel(
                    appContext = appContext,
                    userId = uid,
                    pointsRepository = UserPointsRepository(appContext)
                )
            }
        }
    )

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val performSignOut: () -> Unit = {
        viewModel.closeWallet()
        signOutUser(
            credentialManager = credentialManager,
            scope = scope,
            onSignOutComplete = onSignedOut
        )
    }

    when (val profileState = uiState.profileState) {
        ProfileLoadState.Loading -> {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                containerColor = MaterialTheme.colorScheme.background
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    LoadingStageView(
                        headline = "Loading Your Account",
                        detail = "Syncing your MODQuest profile and points balance…"
                    )
                }
            }
        }

        is ProfileLoadState.Error -> {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                containerColor = MaterialTheme.colorScheme.background
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    ErrorStageView(
                        message = profileState.message,
                        onTryAgain = { viewModel.syncSheetInBackground(showToast = false) },
                        onBackHome = performSignOut,
                        secondaryActionLabel = "Sign Out"
                    )
                }
            }
        }

        ProfileLoadState.Unregistered -> {
            MobileRegistrationScreen(
                initialName = googleDisplayName.ifBlank { uiState.studentNameInput },
                isSaving = uiState.isRegistering,
                errorMessage = uiState.registrationError,
                onRegister = viewModel::registerUserProfile,
                onSignOut = performSignOut
            )
        }

        is ProfileLoadState.Registered -> {
            ModQuestRegisteredShell(
                viewModel = viewModel,
                uiState = uiState,
                profile = profileState.profile,
                onSignOut = performSignOut
            )
        }
    }
}

@Composable
private fun ModQuestRegisteredShell(
    viewModel: ModQuestViewModel,
    uiState: com.example.ui.ModQuestUiState,
    profile: com.example.firebase.UserProfile,
    onSignOut: () -> Unit
) {
    var activeTab by rememberSaveable { mutableStateOf(ModQuestTab.QUIZ) }
    val snackbarHostState = remember { SnackbarHostState() }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                viewModel.syncSheetInBackground(showToast = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val showChrome = !uiState.isFullScreenQuizFlow

    // Return to Quiz tab on back press from Leaderboard
    BackHandler(enabled = showChrome && activeTab != ModQuestTab.QUIZ) {
        activeTab = ModQuestTab.QUIZ
    }

    val navTabs = remember {
        listOf(
            TabNavSpec(
                tab = ModQuestTab.QUIZ,
                labelRes = R.string.nav_quiz,
                selectedIcon = Icons.Filled.Quiz,
                unselectedIcon = Icons.Outlined.Quiz,
                testTag = "nav_quiz"
            ),
            TabNavSpec(
                tab = ModQuestTab.LEADERBOARD,
                labelRes = R.string.nav_leaderboard,
                selectedIcon = Icons.Filled.EmojiEvents,
                unselectedIcon = Icons.Outlined.EmojiEvents,
                testTag = "nav_leaderboard"
            )
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            // Always-visible points balance bar across every screen (Quiz, ActiveQuiz, Score, Leaderboard)
            topBar = {
                PersistentPointsBar(
                    profile = profile,
                    onOpenWallet = viewModel::openWallet,
                    modifier = Modifier.statusBarsPadding()
                )
            },
            bottomBar = {
                if (showChrome && !useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp
                    ) {
                        navTabs.forEach { spec ->
                            val selected = activeTab == spec.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = spec.tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) spec.selectedIcon else spec.unselectedIcon,
                                        contentDescription = stringResource(spec.labelRes)
                                    )
                                },
                                label = { Text(stringResource(spec.labelRes)) },
                                modifier = Modifier.testTag(spec.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showChrome && useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        navTabs.forEach { spec ->
                            val selected = activeTab == spec.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = spec.tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) spec.selectedIcon else spec.unselectedIcon,
                                        contentDescription = stringResource(spec.labelRes)
                                    )
                                },
                                label = { Text(stringResource(spec.labelRes)) },
                                modifier = Modifier.testTag(spec.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    if (uiState.isFullScreenQuizFlow) {
                        Crossfade(
                            targetState = uiState.stage,
                            label = "quiz_flow_transition",
                            modifier = Modifier.fillMaxSize()
                        ) { stage ->
                            when (stage) {
                                is ModQuestStage.Loading -> LoadingStageView(
                                    headline = stage.headline,
                                    detail = stage.detail
                                )

                                is ModQuestStage.ActiveQuiz -> ActiveQuizScreen(
                                    quiz = stage,
                                    onSelectOption = viewModel::selectAnswer,
                                    onPrevious = viewModel::previousQuestion,
                                    onNextOrFinish = viewModel::nextQuestionOrFinish,
                                    onExitQuiz = viewModel::returnToStart
                                )

                                is ModQuestStage.ScoreSummary -> ScoreSummaryScreen(
                                    summary = stage,
                                    onPlayAgain = viewModel::returnToStart,
                                    onRetrySameSubject = {
                                        viewModel.startQuiz(overrideSubject = stage.record.subject)
                                    },
                                    onRetryCloudSave = viewModel::retrySaveCurrentResult
                                )

                                else -> Unit
                            }
                        }
                    } else {
                        Crossfade(
                            targetState = activeTab,
                            label = "tab_transition",
                            modifier = Modifier.fillMaxSize()
                        ) { tab ->
                            when (tab) {
                                ModQuestTab.QUIZ -> {
                                    val stage = uiState.stage
                                    if (stage is ModQuestStage.Error) {
                                        ErrorStageView(
                                            message = stage.message,
                                            onTryAgain = {
                                                if (stage.subject != null) {
                                                    viewModel.startQuiz(overrideSubject = stage.subject)
                                                } else {
                                                    viewModel.returnToStart()
                                                }
                                            },
                                            onBackHome = viewModel::returnToStart
                                        )
                                    } else {
                                        StartQuizScreen(
                                            uiState = uiState,
                                            onNameChange = viewModel::onStudentNameChanged,
                                            onSelectSubject = viewModel::onSubjectSelected,
                                            onStartQuiz = { viewModel.startQuiz() },
                                            onRefreshSubjects = { viewModel.syncSheetInBackground(showToast = false) },
                                            onOpenLeaderboard = { activeTab = ModQuestTab.LEADERBOARD },
                                            onOpenPdfQuiz = viewModel::openPdfQuizGenerator,
                                            onOpenAddQuestion = viewModel::openAddQuestionModal
                                        )
                                    }
                                }

                                ModQuestTab.LEADERBOARD -> LeaderboardScreen(
                                    uiState = uiState,
                                    onSelectSubjectFilter = viewModel::setLeaderboardSubjectFilter,
                                    onRefresh = { viewModel.syncSheetInBackground(showToast = false) }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (uiState.pdfQuizState.isOpen) {
            PdfQuizModal(
                state = uiState.pdfQuizState,
                userPoints = profile.points,
                onDismiss = viewModel::closePdfQuizGenerator,
                onUsernameChange = viewModel::onPdfUsernameChanged,
                onSubjectChange = viewModel::onPdfSubjectChanged,
                onQuestionCountChange = viewModel::onPdfQuestionCountSelected,
                onPdfPicked = viewModel::onPdfFilePicked,
                onGenerateQuiz = viewModel::generateQuizFromSelectedPdf,
                onStartGeneratedQuiz = viewModel::startGeneratedPdfQuiz
            )
        }

        if (uiState.addQuestionState.isOpen) {
            AddQuestionModal(
                state = uiState.addQuestionState,
                availableSubjects = uiState.subjects,
                userPoints = profile.points,
                onDismiss = viewModel::closeAddQuestionModal,
                onSubjectChange = viewModel::onAddQuestionSubjectChanged,
                onQuestionChange = viewModel::onAddQuestionTextChanged,
                onOptionChange = viewModel::onAddQuestionOptionChanged,
                onSelectCorrectIndex = viewModel::onAddQuestionCorrectIndexSelected,
                onSubmitQuestion = viewModel::submitNewQuestion
            )
        }

        if (uiState.isWalletOpen) {
            PointsWalletModal(
                profile = profile,
                transactions = uiState.pointTransactions,
                isDeletingAccount = uiState.isDeletingAccount,
                deleteAccountError = uiState.deleteAccountError,
                onDismiss = viewModel::closeWallet,
                onSignOut = onSignOut,
                onDeleteAccount = {
                    viewModel.deleteAccount(onAccountDeleted = onSignOut)
                }
            )
        }
    }
}

@Composable
private fun LoadingStageView(
    headline: String,
    detail: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 4.dp,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = headline,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ErrorStageView(
    message: String,
    onTryAgain: () -> Unit,
    onBackHome: () -> Unit,
    secondaryActionLabel: String = "Back Home"
) {
    BackHandler { onBackHome() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = "Could Not Load Quiz",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onBackHome,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(secondaryActionLabel)
                    }
                    Button(
                        onClick = onTryAgain,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.action_try_again))
                    }
                }
            }
        }
    }
}
