package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.PerformanceStatus
import com.example.data.formatDurationSeconds
import com.example.ui.ModQuestStage
import com.example.ui.theme.QuizCorrectAccent
import com.example.ui.theme.QuizGoldAccent
import com.example.ui.theme.QuizWrongAccent

@Composable
fun ScoreSummaryScreen(
    summary: ModQuestStage.ScoreSummary,
    onPlayAgain: () -> Unit,
    onRetrySameSubject: () -> Unit,
    onRetryCloudSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onPlayAgain() }

    val record = summary.record
    var animateGauge by remember { mutableStateOf(false) }
    var showReview by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        animateGauge = true
    }

    val targetRatio = if (record.total == 0) 0f else record.score.toFloat() / record.total.toFloat()
    val animatedSweep by animateFloatAsState(
        targetValue = if (animateGauge) targetRatio * 360f else 0f,
        animationSpec = tween(durationMillis = 900),
        label = "score_ring_sweep"
    )

    val accentColor = when (record.status) {
        PerformanceStatus.EXCELLENT -> QuizCorrectAccent
        PerformanceStatus.GOOD -> QuizGoldAccent
        PerformanceStatus.NEEDS_WORK -> QuizWrongAccent
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "score_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accentColor.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "${record.subject.uppercase()} • ${record.status.sheetLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = accentColor,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }

                        // Animated Radial Score Gauge
                        Box(
                            modifier = Modifier.size(164.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val stroke = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
                                drawArc(
                                    color = trackColor,
                                    startAngle = 0f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    style = stroke
                                )
                                drawArc(
                                    color = accentColor,
                                    startAngle = -90f,
                                    sweepAngle = animatedSweep,
                                    useCenter = false,
                                    style = stroke
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "${record.score}/${record.total}",
                                    style = MaterialTheme.typography.displaySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("final_score_text")
                                )
                                Text(
                                    text = "${record.percentage}% Score",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = accentColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        // Points Earned Badge (+1 point per correct answer)
                        if (summary.pointsEarned > 0 || !summary.pointsStatusMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = QuizGoldAccent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, QuizGoldAccent.copy(alpha = 0.55f)),
                                modifier = Modifier.testTag("points_earned_badge")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Stars,
                                        contentDescription = null,
                                        tint = QuizGoldAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = summary.pointsStatusMessage
                                            ?: "+${summary.pointsEarned} Points Earned!",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        Text(
                            text = summary.tierMessage,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )

                        Text(
                            text = "Great session, ${record.studentName}!",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Quick Breakdown Chips
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ScoreStatPill(
                                label = "Correct",
                                value = record.score.toString(),
                                color = QuizCorrectAccent,
                                modifier = Modifier.weight(1f)
                            )
                            ScoreStatPill(
                                label = "Incorrect",
                                value = (record.total - record.score).toString(),
                                color = QuizWrongAccent,
                                modifier = Modifier.weight(1f)
                            )
                            ScoreStatPill(
                                label = "Time",
                                value = formatDurationSeconds(record.durationSeconds),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Google Sheets Result Sync Banner
            item(key = "sheet_sync_card") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (record.syncedToSheet) {
                        QuizCorrectAccent.copy(alpha = 0.12f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        1.dp,
                        if (record.syncedToSheet) QuizCorrectAccent.copy(alpha = 0.4f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (summary.isRetryingSave) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (record.syncedToSheet) Icons.Filled.CloudDone else Icons.Filled.CloudUpload,
                                contentDescription = null,
                                tint = if (record.syncedToSheet) QuizCorrectAccent else MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = summary.saveStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (!record.syncedToSheet && !summary.isRetryingSave) {
                            TextButton(onClick = onRetryCloudSave) {
                                Text(stringResource(R.string.action_retry_save))
                            }
                        }
                    }
                }
            }

            // Action Buttons
            item(key = "result_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onRetrySameSubject,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(vertical = 15.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("retry_subject_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Replay,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_retry_subject))
                    }

                    Button(
                        onClick = onPlayAgain,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(vertical = 15.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("play_again_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RocketLaunch,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_play_again))
                    }
                }
            }

            // Expandable Answer Review Toggle
            item(key = "review_toggle") {
                OutlinedButton(
                    onClick = { showReview = !showReview },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("toggle_review_button")
                ) {
                    Text(
                        if (showReview) stringResource(R.string.action_hide_review)
                        else stringResource(R.string.action_review_answers)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = if (showReview) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null
                    )
                }
            }

            if (showReview) {
                itemsIndexed(
                    items = summary.questions,
                    key = { idx, q -> "${q.id}_$idx" }
                ) { idx, q ->
                    val chosenIdx = summary.answers[idx]
                    val correctIdx = q.correctOptionIndex()
                    val isCorrect = chosenIdx == correctIdx

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isCorrect) Icons.Filled.CheckCircle else Icons.Filled.Cancel,
                                    contentDescription = null,
                                    tint = if (isCorrect) QuizCorrectAccent else QuizWrongAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Q${idx + 1}: ${q.question}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            val chosenText = chosenIdx?.let { q.options.getOrNull(it) } ?: "Unanswered"
                            val correctText = q.options.getOrNull(correctIdx) ?: q.correctAnswer
                            Text(
                                text = "Your answer: $chosenText",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isCorrect) QuizCorrectAccent else QuizWrongAccent
                            )
                            if (!isCorrect) {
                                Text(
                                    text = "Correct answer: $correctText",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = QuizCorrectAccent
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ScoreStatPill(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.1f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
