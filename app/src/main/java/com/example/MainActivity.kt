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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.outlined.CloudSync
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.ModQuestStage
import com.example.ui.ModQuestTab
import com.example.ui.ModQuestViewModel
import com.example.ui.screens.ActiveQuizScreen
import com.example.ui.screens.LeaderboardScreen
import com.example.ui.screens.ScoreSummaryScreen
import com.example.ui.screens.SheetConnectScreen
import com.example.ui.screens.StartQuizScreen
import com.example.ui.theme.ModQuestTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ModQuestTheme {
                ModQuestApp()
            }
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
fun ModQuestApp(
    viewModel: ModQuestViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableStateOf(ModQuestTab.QUIZ) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val showChrome = !uiState.isFullScreenQuizFlow

    // Return to primary Quiz tab on back press from Leaderboard or Sheet Sync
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
            ),
            TabNavSpec(
                tab = ModQuestTab.SHEET_SYNC,
                labelRes = R.string.nav_sheet_sync,
                selectedIcon = Icons.Filled.CloudSync,
                unselectedIcon = Icons.Outlined.CloudSync,
                testTag = "nav_sheet_sync"
            )
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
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
                                    onRetryCloudSave = viewModel::retrySaveCurrentResult,
                                    onOpenSetup = {
                                        viewModel.returnToStart()
                                        activeTab = ModQuestTab.SHEET_SYNC
                                    }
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
                                            onBackHome = viewModel::returnToStart,
                                            onOpenSheetSync = {
                                                viewModel.returnToStart()
                                                activeTab = ModQuestTab.SHEET_SYNC
                                            }
                                        )
                                    } else {
                                        StartQuizScreen(
                                            uiState = uiState,
                                            onNameChange = viewModel::onStudentNameChanged,
                                            onSelectSubject = viewModel::onSubjectSelected,
                                            onStartQuiz = { viewModel.startQuiz() },
                                            onRefreshSubjects = { viewModel.refreshAllFromGoogleSheet(showToast = true) },
                                            onOpenSheetSync = { activeTab = ModQuestTab.SHEET_SYNC },
                                            onOpenLeaderboard = { activeTab = ModQuestTab.LEADERBOARD }
                                        )
                                    }
                                }

                                ModQuestTab.LEADERBOARD -> LeaderboardScreen(
                                    uiState = uiState,
                                    onSelectSubjectFilter = viewModel::setLeaderboardSubjectFilter,
                                    onRefresh = { viewModel.refreshAllFromGoogleSheet(showToast = true) },
                                    onOpenSheetSync = { activeTab = ModQuestTab.SHEET_SYNC }
                                )

                                ModQuestTab.SHEET_SYNC -> SheetConnectScreen(
                                    uiState = uiState,
                                    onSaveConnection = viewModel::saveConnectionSettings,
                                    onResetDefaults = viewModel::resetConnectionSettings,
                                    onSyncNow = { viewModel.refreshAllFromGoogleSheet(showToast = true) },
                                    onCopiedCodeToast = {
                                        viewModel.emitSnackbar("Android API Code.gs copied to clipboard")
                                    }
                                )
                            }
                        }
                    }
                }
            }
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
    onOpenSheetSync: () -> Unit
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
                        Text("Back Home")
                    }
                    Button(
                        onClick = onTryAgain,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.action_try_again))
                    }
                }
                OutlinedButton(
                    onClick = onOpenSheetSync,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Check Sheet Sync Settings")
                }
            }
        }
    }
}
