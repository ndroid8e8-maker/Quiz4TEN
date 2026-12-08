package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.ModQuestStage
import com.example.ui.theme.QuizCorrectAccent
import com.example.ui.theme.QuizCorrectSoft
import com.example.ui.theme.QuizWrongAccent
import com.example.ui.theme.QuizWrongSoft

@Composable
fun ActiveQuizScreen(
    quiz: ModQuestStage.ActiveQuiz,
    onSelectOption: (Int) -> Unit,
    onPrevious: () -> Unit,
    onNextOrFinish: () -> Unit,
    onExitQuiz: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showExitConfirm by remember { mutableStateOf(false) }

    BackHandler {
        showExitConfirm = true
    }

    val question = quiz.currentQuestion
    val selectedIndex = quiz.currentSelectedIndex
    val correctIndex = question.correctOptionIndex()
    val isAnswered = selectedIndex != null
    val progressTarget = (quiz.currentIndex + 1).toFloat() / quiz.questions.size.coerceAtLeast(1)
    val animatedProgress by animateFloatAsState(
        targetValue = progressTarget,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 260f),
        label = "quiz_progress"
    )

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        // Focused Quiz Top Header
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = { showExitConfirm = true },
                        modifier = Modifier.testTag("quiz_exit_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Exit quiz"
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = quiz.subject,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Q%02d / %02d".format(quiz.currentIndex + 1, quiz.questions.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val mins = quiz.elapsedSeconds / 60
                        val secs = quiz.elapsedSeconds % 60
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = "%02d:%02d".format(mins, secs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = QuizCorrectAccent.copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "Correct count",
                                    tint = QuizCorrectAccent,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = quiz.correctCountSoFar.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = QuizCorrectAccent
                                )
                            }
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = { animatedProgress },
                    color = QuizCorrectAccent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .height(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            }
        }

        // Main Question & Options Area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Question Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Text(
                                    text = "Q${quiz.currentIndex + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                                )
                            }
                            if (isAnswered) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = "Answer Locked",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = question.question,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 19.sp,
                                lineHeight = 27.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Adaptive Option Cards (1 column on phones, 2 columns on tablets)
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val useTwoColumns = maxWidth >= 600.dp
                    if (useTwoColumns) {
                        val rows = question.options.withIndex().toList().chunked(2)
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            rows.forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    pair.forEach { (idx, optText) ->
                                        QuizOptionCard(
                                            optionIndex = idx,
                                            optionText = optText,
                                            selectedIndex = selectedIndex,
                                            correctIndex = correctIndex,
                                            onClick = { onSelectOption(idx) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            question.options.forEachIndexed { idx, optText ->
                                QuizOptionCard(
                                    optionIndex = idx,
                                    optionText = optText,
                                    selectedIndex = selectedIndex,
                                    correctIndex = correctIndex,
                                    onClick = { onSelectOption(idx) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                // Instant Feedback Banner
                AnimatedVisibility(
                    visible = isAnswered,
                    enter = fadeIn() + expandVertically()
                ) {
                    val isCorrect = selectedIndex == correctIndex
                    val correctLetter = ('a' + correctIndex.coerceAtLeast(0))
                    val correctText = question.options.getOrNull(correctIndex) ?: question.correctAnswer

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("quiz_feedback_banner"),
                        shape = MaterialTheme.shapes.medium,
                        color = if (isCorrect) QuizCorrectSoft else QuizWrongSoft,
                        border = BorderStroke(
                            1.dp,
                            if (isCorrect) QuizCorrectAccent.copy(alpha = 0.45f)
                            else QuizWrongAccent.copy(alpha = 0.45f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = if (isCorrect) Icons.Filled.EmojiEvents else Icons.Filled.Lightbulb,
                                contentDescription = null,
                                tint = if (isCorrect) QuizCorrectAccent else QuizWrongAccent,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = if (isCorrect) {
                                        stringResource(R.string.feedback_correct)
                                    } else {
                                        "Not quite right"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCorrect) Color(0xFF065F46) else Color(0xFF991B1B)
                                )
                                if (!isCorrect) {
                                    Text(
                                        text = "Correct answer is: $correctLetter) $correctText",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF7F1D1D)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        // Sticky Bottom Navigation Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (quiz.currentIndex > 0) {
                    OutlinedButton(
                        onClick = onPrevious,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                        modifier = Modifier.testTag("quiz_prev_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_previous))
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Button(
                    onClick = onNextOrFinish,
                    enabled = isAnswered,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (quiz.isLastQuestion) QuizCorrectAccent else MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier.testTag("quiz_next_button")
                ) {
                    Text(
                        text = if (quiz.isLastQuestion) {
                            stringResource(R.string.action_finish)
                        } else {
                            stringResource(R.string.action_next)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text(stringResource(R.string.exit_quiz_title)) },
            text = { Text(stringResource(R.string.exit_quiz_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showExitConfirm = false
                        onExitQuiz()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.action_leave))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) {
                    Text(stringResource(R.string.action_stay))
                }
            }
        )
    }
}

@Composable
private fun QuizOptionCard(
    optionIndex: Int,
    optionText: String,
    selectedIndex: Int?,
    correctIndex: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isAnswered = selectedIndex != null
    val isSelected = selectedIndex == optionIndex
    val isCorrectOption = optionIndex == correctIndex
    val letter = ('A' + optionIndex).toString()

    val targetBg = when {
        isSelected && isCorrectOption -> QuizCorrectAccent
        isSelected && !isCorrectOption -> QuizWrongAccent
        isAnswered && isCorrectOption -> QuizCorrectAccent.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surface
    }

    val targetBorder = when {
        isSelected && isCorrectOption -> QuizCorrectAccent
        isSelected && !isCorrectOption -> QuizWrongAccent
        isAnswered && isCorrectOption -> QuizCorrectAccent
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    val textColor = when {
        isSelected -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }

    val animatedBg by animateColorAsState(targetValue = targetBg, label = "option_bg")
    val animatedBorder by animateColorAsState(targetValue = targetBorder, label = "option_border")
    val alpha = if (isAnswered && !isSelected && !isCorrectOption) 0.52f else 1f

    Surface(
        modifier = modifier
            .alpha(alpha)
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = !isAnswered, onClick = onClick)
            .testTag("quiz_option_$optionIndex"),
        shape = MaterialTheme.shapes.medium,
        color = animatedBg,
        border = BorderStroke(
            width = if (isSelected || (isAnswered && isCorrectOption)) 2.dp else 1.dp,
            color = animatedBorder
        ),
        shadowElevation = if (isSelected) 3.dp else 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isSelected -> Color.White.copy(alpha = 0.24f)
                            isAnswered && isCorrectOption -> QuizCorrectAccent
                            else -> MaterialTheme.colorScheme.primaryContainer
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = letter,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        isSelected -> Color.White
                        isAnswered && isCorrectOption -> Color.White
                        else -> MaterialTheme.colorScheme.onPrimaryContainer
                    }
                )
            }

            Text(
                text = optionText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = textColor,
                modifier = Modifier.weight(1f)
            )

            if (isSelected && isCorrectOption) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Correct",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            } else if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Cancel,
                    contentDescription = "Incorrect",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            } else if (isAnswered && isCorrectOption) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Correct option",
                    tint = QuizCorrectAccent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
