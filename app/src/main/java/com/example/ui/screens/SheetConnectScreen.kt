package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.ConnectionSource
import com.example.data.ModQuestPreferences
import com.example.ui.ModQuestUiState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.QuizCorrectAccent

@Composable
fun SheetConnectScreen(
    uiState: ModQuestUiState,
    onSaveConnection: (scriptUrl: String, sheetId: String) -> Unit,
    onResetDefaults: () -> Unit,
    onSyncNow: () -> Unit,
    onCopiedCodeToast: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    var draftSheetId by remember { mutableStateOf(uiState.config.sheetId) }
    var draftScriptUrl by remember { mutableStateOf(uiState.config.scriptUrl) }
    var showCodeSnippet by remember { mutableStateOf(true) }

    LaunchedEffect(uiState.config.sheetId, uiState.config.scriptUrl) {
        draftSheetId = uiState.config.sheetId
        draftScriptUrl = uiState.config.scriptUrl
    }

    val diag = uiState.diagnostic
    val isConnected = diag.source == ConnectionSource.APPS_SCRIPT_API ||
        diag.source == ConnectionSource.PUBLIC_SHEET_READ

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "sync_header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Google Sheet Connection",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Direct two-way sync between MODQuest Android and your CBSE Class 10 spreadsheet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Live Diagnostics Card
            item(key = "diag_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(
                        1.dp,
                        if (isConnected) QuizCorrectAccent.copy(alpha = 0.4f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isConnected) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (isConnected) QuizCorrectAccent else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = diag.source.label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            diag.latencyMs?.let { ms ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = "${ms} ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = diag.detailMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            DiagnosticMiniTile(
                                label = "Subject Tabs",
                                value = diag.subjectsFound.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            DiagnosticMiniTile(
                                label = "Result Rows",
                                value = diag.resultsFound.toString(),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Button(
                            onClick = onSyncNow,
                            enabled = !uiState.isLoadingSubjects,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_sync_now_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Sync & Test Google Sheet")
                        }
                    }
                }
            }

            // Sheet ID & Apps Script URL Configuration Card
            item(key = "config_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.TableChart,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Connected Spreadsheet & Script",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }

                        OutlinedTextField(
                            value = draftSheetId,
                            onValueChange = { draftSheetId = it },
                            label = { Text("Google Sheet ID") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_id_input")
                        )

                        OutlinedTextField(
                            value = draftScriptUrl,
                            onValueChange = { draftScriptUrl = it },
                            label = { Text("Google Apps Script Web App URL") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("script_url_input")
                        )

                        val hasChanges = draftSheetId.trim() != uiState.config.sheetId ||
                            draftScriptUrl.trim() != uiState.config.scriptUrl

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { onSaveConnection(draftScriptUrl, draftSheetId) },
                                enabled = hasChanges,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Save & Reconnect")
                            }

                            if (uiState.config.sheetId != ModQuestPreferences.DEFAULT_SHEET_ID ||
                                uiState.config.scriptUrl != ModQuestPreferences.DEFAULT_SCRIPT_URL
                            ) {
                                OutlinedButton(onClick = onResetDefaults) {
                                    Icon(
                                        imageVector = Icons.Outlined.Restore,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Reset")
                                }
                            }
                        }
                    }
                }
            }

            // Apps Script JSON API Replacement Guide
            item(key = "code_gs_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Code,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Android API Code.gs",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            TextButton(onClick = { showCodeSnippet = !showCodeSnippet }) {
                                Text(if (showCodeSnippet) "Hide" else "Show")
                                Icon(
                                    imageVector = if (showCodeSnippet) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = null
                                )
                            }
                        }

                        Text(
                            text = "Paste these doGet(e) and doPost(e) handlers into your Apps Script (keeping your existing getAllSubjects, getRandomQuestions, and saveStudentResult functions) and deploy with Access: Anyone for full read/write sync with private sheets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        AnimatedVisibility(visible = showCodeSnippet) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Text(
                                        text = ANDROID_BRIDGE_CODE_GS,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = MonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp)
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(ANDROID_BRIDGE_CODE_GS))
                                        onCopiedCodeToast()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("copy_code_gs_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Copy Android API Code.gs")
                                }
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
private fun DiagnosticMiniTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private val ANDROID_BRIDGE_CODE_GS = """
function doGet(e) {
  var action = e && e.parameter ? e.parameter.action : '';
  if (action === 'subjects') return jsonOut({ subjects: getAllSubjects() });
  if (action === 'questions') {
    var data = getRandomQuestions(e.parameter.subject || '');
    return jsonOut(data && data.error ? data : { questions: data });
  }
  if (action === 'results') return jsonOut({ results: getAllResults() });
  return jsonOut({ status: 'ok', app: 'MODQuest API' });
}

function doPost(e) {
  try {
    var body = JSON.parse(e.postData.contents);
    if (body.action === 'saveResult') {
      return jsonOut(saveStudentResult(body.studentName, body.subject, body.score, body.total));
    }
    return jsonOut({ error: 'Unknown action' });
  } catch (err) {
    return jsonOut({ error: err.toString() });
  }
}

function getAllResults() {
  var ss = SpreadsheetApp.openById('1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE');
  var sheet = ss.getSheetByName('Results');
  if (!sheet || sheet.getLastRow() < 2) return [];
  var rows = sheet.getRange(2, 1, sheet.getLastRow() - 1, 7).getDisplayValues();
  return rows.map(function(r) {
    return { timestamp: r[0], studentName: r[1], subject: r[2], score: Number(r[3]), total: Number(r[4]), percentage: r[5], status: r[6] };
  });
}

function jsonOut(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
""".trimIndent()
