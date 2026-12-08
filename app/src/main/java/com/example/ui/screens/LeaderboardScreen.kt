package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Leaderboard
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.LeaderboardEntry
import com.example.data.PerformanceStatus
import com.example.data.QuizResultRecord
import com.example.ui.ModQuestUiState
import com.example.ui.theme.QuizCorrectAccent
import com.example.ui.theme.QuizGoldAccent
import com.example.ui.theme.QuizWrongAccent
import kotlin.math.roundToInt

private enum class LeaderboardMode {
    TOP_SCORERS,
    RECENT_ATTEMPTS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeaderboardScreen(
    uiState: ModQuestUiState,
    onSelectSubjectFilter: (String?) -> Unit,
    onRefresh: () -> Unit,
    onOpenSheetSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    var mode by remember { mutableStateOf(LeaderboardMode.TOP_SCORERS) }

    val availableSubjects = remember(uiState.subjects, uiState.sheetResults) {
        (uiState.subjects + uiState.sheetResults.map { it.subject })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }

    val filteredResults = uiState.filteredResults
    val avgPct = remember(filteredResults) {
        if (filteredResults.isEmpty()) 0
        else filteredResults.map { it.percentage }.average().roundToInt()
    }
    val topPct = remember(filteredResults) {
        filteredResults.maxOfOrNull { it.percentage } ?: 0
    }

    PullToRefreshBox(
        isRefreshing = uiState.isLoadingResults,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "lb_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Class 10 Leaderboard",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "Live rankings synced from your Google Sheet Results tab",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onRefresh,
                            modifier = Modifier.testTag("leaderboard_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Refresh leaderboard",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Class Summary KPI Strip
                item(key = "lb_summary") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LeaderboardStatCard(
                            label = "Attempts",
                            value = filteredResults.size.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        LeaderboardStatCard(
                            label = "Class Avg",
                            value = "$avgPct%",
                            accent = QuizGoldAccent,
                            modifier = Modifier.weight(1f)
                        )
                        LeaderboardStatCard(
                            label = "Top Score",
                            value = "$topPct%",
                            accent = QuizCorrectAccent,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Subject Filter Chips
                if (availableSubjects.isNotEmpty()) {
                    item(key = "lb_subject_filters") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = uiState.leaderboardSubjectFilter == null,
                                onClick = { onSelectSubjectFilter(null) },
                                label = { Text("All Subjects") },
                                modifier = Modifier.testTag("lb_filter_all")
                            )
                            availableSubjects.forEach { subj ->
                                val selected = uiState.leaderboardSubjectFilter.equals(subj, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectSubjectFilter(if (selected) null else subj) },
                                    label = { Text(subj) },
                                    modifier = Modifier.testTag("lb_filter_$subj")
                                )
                            }
                        }
                    }
                }

                // Mode Switcher: Top Scorers vs Recent Live Results
                item(key = "lb_mode_toggle") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilterChip(
                            selected = mode == LeaderboardMode.TOP_SCORERS,
                            onClick = { mode = LeaderboardMode.TOP_SCORERS },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Leaderboard,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text("Top Scorers (${uiState.leaderboardRankings.size})") },
                            modifier = Modifier.testTag("lb_mode_top")
                        )
                        FilterChip(
                            selected = mode == LeaderboardMode.RECENT_ATTEMPTS,
                            onClick = { mode = LeaderboardMode.RECENT_ATTEMPTS },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.History,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text("Live Results (${filteredResults.size})") },
                            modifier = Modifier.testTag("lb_mode_recent")
                        )
                    }
                }

                when {
                    uiState.isLoadingResults && filteredResults.isEmpty() -> {
                        item(key = "lb_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }

                    filteredResults.isEmpty() -> {
                        item(key = "lb_empty") {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.EmojiEvents,
                                        contentDescription = null,
                                        tint = QuizGoldAccent,
                                        modifier = Modifier.size(40.dp)
                                    )
                                    Text(
                                        text = "No Sheet Results Loaded Yet",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = uiState.resultsError
                                            ?: "Complete a quiz or connect your Google Sheet in the Sheet Sync tab to see live rankings.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                    Button(onClick = onOpenSheetSync) {
                                        Text("Open Sheet Sync")
                                    }
                                }
                            }
                        }
                    }

                    mode == LeaderboardMode.TOP_SCORERS -> {
                        val topThree = uiState.leaderboardRankings.take(3)
                        if (topThree.isNotEmpty()) {
                            item(key = "lb_podium") {
                                PodiumCard(topThree = topThree)
                            }
                        }
                        val rest = uiState.leaderboardRankings.drop(3)
                        items(
                            items = rest,
                            key = { "rank_${it.rank}_${it.studentName}" }
                        ) { entry ->
                            LeaderboardRankRow(entry = entry)
                        }
                    }

                    else -> {
                        items(
                            items = filteredResults.take(60),
                            key = { rec -> "${rec.timestampEpochMs}_${rec.studentName}_${rec.subject}_${rec.score}" }
                        ) { record ->
                            LiveResultHistoryRow(record = record)
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun LeaderboardStatCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = accent
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PodiumCard(topThree: List<LeaderboardEntry>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF1A2A7C),
                            Color(0xFF2842C4),
                            Color(0xFF0C684C)
                        )
                    )
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.EmojiEvents,
                        contentDescription = null,
                        tint = Color(0xFFFFD166),
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Top Performers",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    val ordered = when (topThree.size) {
                        3 -> listOf(topThree[1], topThree[0], topThree[2])
                        else -> topThree
                    }
                    ordered.forEach { entry ->
                        PodiumColumn(
                            entry = entry,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PodiumColumn(
    entry: LeaderboardEntry,
    modifier: Modifier = Modifier
) {
    val medalColor = when (entry.rank) {
        1 -> Color(0xFFFFD166)
        2 -> Color(0xFFDDE4F2)
        else -> Color(0xFFF0B27A)
    }
    val topPad = if (entry.rank == 1) 0.dp else 14.dp
    val initials = entry.studentName
        .split(" ")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercase() }
        .ifBlank { "?" }

    Surface(
        modifier = modifier.padding(top = topPad),
        shape = MaterialTheme.shapes.medium,
        color = Color.White.copy(alpha = if (entry.rank == 1) 0.2f else 0.12f),
        border = BorderStroke(1.dp, medalColor.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (entry.rank == 1) 46.dp else 38.dp)
                    .clip(CircleShape)
                    .background(medalColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF101828)
                )
            }
            Text(
                text = "#${entry.rank}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = medalColor
            )
            Text(
                text = entry.studentName,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = "${entry.bestScore}/${entry.total} (${entry.bestPercentage}%)",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFD6F7E8),
                fontWeight = FontWeight.Bold
            )
            Text(
                text = entry.bestSubject,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LeaderboardRankRow(entry: LeaderboardEntry) {
    val badgeColor = when (entry.status) {
        PerformanceStatus.EXCELLENT -> QuizCorrectAccent
        PerformanceStatus.GOOD -> QuizGoldAccent
        PerformanceStatus.NEEDS_WORK -> QuizWrongAccent
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${entry.rank}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.studentName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${entry.bestSubject} • ${entry.attempts} attempt(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${entry.bestScore}/${entry.total}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "${entry.bestPercentage}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveResultHistoryRow(record: QuizResultRecord) {
    val badgeColor = when (record.status) {
        PerformanceStatus.EXCELLENT -> QuizCorrectAccent
        PerformanceStatus.GOOD -> QuizGoldAccent
        PerformanceStatus.NEEDS_WORK -> QuizWrongAccent
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = record.studentName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${record.subject}${if (record.timestampLabel.isNotBlank()) " • ${record.timestampLabel}" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${record.score}/${record.total} (${record.percentage}%)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = record.status.sheetLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
