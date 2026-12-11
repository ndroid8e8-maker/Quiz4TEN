/**
 * MODQuest Unified Google Drive & Sheets Backend (Apps Script)
 *
 * All app data, spreadsheets, and uploaded PDF files are stored and accessed inside:
 *   https://drive.google.com/drive/folders/1TH7YstyaGoRj0ZqabRf_cGXsqvAGgBNb
 *
 * Files managed automatically inside that Drive folder:
 *   1. Main Quiz Bank & Results Spreadsheet ("MODQuest Quiz Bank" or existing QUIZ_SHEET_ID moved/linked into the folder)
 *      - Subject tabs (IT, Science, English, etc.)
 *      - PDF-generated quiz tabs (`username_subject`)
 *      - `Results` tab
 *   2. "MODQuest Registered Users" Spreadsheet
 *      - `Users` tab (User ID, Name, Mobile Number, Email, Points Balance, Total Earned, Total Spent, Quizzes Completed, Registered At, Last Updated)
 *      - `PointTransactions` tab (Timestamp, User ID, Name, Type, Amount, Balance After, Description)
 *      - `UploadedFiles` tab (Timestamp, Username, Subject, Sheet Name, File Name, Drive File URL)
 *   3. "Uploaded PDFs" Subfolder
 *      - Stores every PDF file uploaded by users for PDF-to-Quiz conversion.
 *
 * SETUP:
 *   1. Open your existing MODQuest Apps Script project and replace Code.gs with this file.
 *   2. Click Deploy -> Manage deployments -> Edit -> New version -> Deploy.
 *   3. Approve the Google Drive & Sheets permission prompt once.
 */

const TARGET_DRIVE_FOLDER_ID = '1TH7YstyaGoRj0ZqabRf_cGXsqvAGgBNb';
const LEGACY_QUIZ_SHEET_ID = '1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE';
const QUIZ_SPREADSHEET_NAME = 'MODQuest Quiz Bank';
const USERS_SPREADSHEET_NAME = 'MODQuest Registered Users';
const PDF_SUBFOLDER_NAME = 'Uploaded PDFs';

/**
 * RUN THIS FUNCTION ONCE in the Apps Script editor (click Run at the top).
 * It authorizes Google Drive & Sheets permissions and immediately creates:
 *   1. Quiz spreadsheet inside your target Drive folder
 *   2. "MODQuest Registered Users" spreadsheet (Users, PointTransactions, UploadedFiles tabs)
 *   3. "Uploaded PDFs" subfolder
 */
function setupModQuestDriveFolder() {
  const folder = getTargetFolder_(TARGET_DRIVE_FOLDER_ID);
  const quizSS = getOrCreateQuizSpreadsheet_(TARGET_DRIVE_FOLDER_ID);
  const usersSS = getOrCreateUsersSpreadsheet_(TARGET_DRIVE_FOLDER_ID, USERS_SPREADSHEET_NAME);
  const pdfFolder = getOrCreatePdfSubfolder_(TARGET_DRIVE_FOLDER_ID);

  let usersTab = usersSS.getSheetByName('Users');
  if (!usersTab) {
    usersTab = usersSS.getSheets()[0];
    usersTab.setName('Users');
  }
  ensureHeaderRow_(usersTab, [
    'User ID', 'Name', 'Mobile Number', 'Email',
    'Points Balance', 'Total Earned', 'Total Spent',
    'Quizzes Completed', 'Registered At', 'Last Updated'
  ]);

  let txTab = usersSS.getSheetByName('PointTransactions') || usersSS.insertSheet('PointTransactions');
  ensureHeaderRow_(txTab, [
    'Timestamp', 'User ID', 'Name', 'Type', 'Amount', 'Balance After', 'Description'
  ]);

  let filesTab = usersSS.getSheetByName('UploadedFiles') || usersSS.insertSheet('UploadedFiles');
  ensureHeaderRow_(filesTab, [
    'Timestamp', 'Username', 'Subject', 'Sheet Name', 'File Name', 'Drive File URL'
  ]);

  Logger.log('SUCCESS! Folder: ' + folder.getName() + ' (' + folder.getUrl() + ')');
  Logger.log('Quiz Sheet: ' + quizSS.getName() + ' -> ' + quizSS.getUrl());
  Logger.log('Users Sheet: ' + usersSS.getName() + ' -> ' + usersSS.getUrl());
  Logger.log('PDF Subfolder: ' + pdfFolder.getName() + ' -> ' + pdfFolder.getUrl());
}

function doGet(e) {
  try {
    const params = (e && e.parameter) ? e.parameter : {};
    const action = (params.action || '').toString().trim();
    const folderId = (params.driveFolderId || TARGET_DRIVE_FOLDER_ID).toString().trim();

    if (action === 'subjects') {
      return jsonResponse(handleGetSubjects(folderId));
    }
    if (action === 'questions') {
      const subject = (params.subject || '').toString().trim();
      const returnAll = String(params.all || '').toLowerCase() === 'true';
      return jsonResponse(handleGetQuestions(folderId, subject, returnAll));
    }
    if (action === 'results') {
      return jsonResponse(handleGetResults(folderId));
    }
    return jsonResponse({
      success: true,
      app: 'MODQuest',
      driveFolderId: folderId,
      message: 'MODQuest Drive API is active.'
    });
  } catch (err) {
    return jsonResponse({ success: false, error: err.message || String(err) });
  }
}

function doPost(e) {
  try {
    const raw = (e && e.postData && e.postData.contents) ? e.postData.contents : '{}';
    const data = JSON.parse(raw);
    const action = (data.action || 'saveResult').toString();
    const folderId = (data.driveFolderId || TARGET_DRIVE_FOLDER_ID).toString().trim();

    if (action === 'registerUser') {
      return jsonResponse(handleRegisterUser(folderId, data));
    }
    if (action === 'logPointTransaction') {
      return jsonResponse(handleLogPointTransaction(folderId, data));
    }
    if (action === 'uploadPdfFile') {
      return jsonResponse(handleUploadPdfFile(folderId, data));
    }
    if (action === 'createQuizSheet') {
      return jsonResponse(handleCreateQuizSheet(folderId, data));
    }
    if (action === 'addQuestion') {
      return jsonResponse(handleAddQuestion(folderId, data));
    }
    return jsonResponse(handleSaveResult(folderId, data));
  } catch (err) {
    return jsonResponse({ success: false, error: err.message || String(err) });
  }
}

// ============================================================
// DRIVE FOLDER & SPREADSHEET RESOLUTION (ALL IN TARGET FOLDER)
// ============================================================

function getTargetFolder_(folderId) {
  const id = (folderId || TARGET_DRIVE_FOLDER_ID).toString().trim();
  return DriveApp.getFolderById(id);
}

function getOrCreateQuizSpreadsheet_(folderId) {
  const props = PropertiesService.getScriptProperties();
  const folder = getTargetFolder_(folderId);
  const propKey = 'QUIZ_SS_ID_' + folder.getId();
  const cachedId = props.getProperty(propKey);

  if (cachedId) {
    try {
      const f = DriveApp.getFileById(cachedId);
      if (!f.isTrashed()) return SpreadsheetApp.openById(cachedId);
    } catch (_) {}
  }

  // 1. Check if the legacy Quiz spreadsheet already exists and move it into the target folder
  if (LEGACY_QUIZ_SHEET_ID) {
    try {
      const legacyFile = DriveApp.getFileById(LEGACY_QUIZ_SHEET_ID);
      if (!legacyFile.isTrashed()) {
        moveFileToFolderIfNeeded_(legacyFile, folder);
        props.setProperty(propKey, legacyFile.getId());
        return SpreadsheetApp.openById(legacyFile.getId());
      }
    } catch (_) {}
  }

  // 2. Look for an existing Quiz spreadsheet inside the target folder
  const files = folder.getFilesByName(QUIZ_SPREADSHEET_NAME);
  while (files.hasNext()) {
    const f = files.next();
    if (!f.isTrashed() && f.getMimeType() === MimeType.GOOGLE_SHEETS) {
      props.setProperty(propKey, f.getId());
      return SpreadsheetApp.openById(f.getId());
    }
  }

  // 3. Create a new Quiz spreadsheet inside the target folder
  const ss = SpreadsheetApp.create(QUIZ_SPREADSHEET_NAME);
  const newFile = DriveApp.getFileById(ss.getId());
  newFile.moveTo(folder);
  props.setProperty(propKey, ss.getId());
  return ss;
}

function getOrCreateUsersSpreadsheet_(folderId, customName) {
  const props = PropertiesService.getScriptProperties();
  const folder = getTargetFolder_(folderId);
  const name = (customName || USERS_SPREADSHEET_NAME).toString().trim();
  const propKey = 'USERS_SS_ID_' + folder.getId();
  const cachedId = props.getProperty(propKey);

  if (cachedId) {
    try {
      const f = DriveApp.getFileById(cachedId);
      if (!f.isTrashed()) {
        moveFileToFolderIfNeeded_(f, folder);
        return SpreadsheetApp.openById(cachedId);
      }
    } catch (_) {}
  }

  const files = folder.getFilesByName(name);
  while (files.hasNext()) {
    const f = files.next();
    if (!f.isTrashed() && f.getMimeType() === MimeType.GOOGLE_SHEETS) {
      props.setProperty(propKey, f.getId());
      return SpreadsheetApp.openById(f.getId());
    }
  }

  const ss = SpreadsheetApp.create(name);
  const newFile = DriveApp.getFileById(ss.getId());
  newFile.moveTo(folder);
  props.setProperty(propKey, ss.getId());
  return ss;
}

function getOrCreatePdfSubfolder_(folderId) {
  const folder = getTargetFolder_(folderId);
  const subfolders = folder.getFoldersByName(PDF_SUBFOLDER_NAME);
  while (subfolders.hasNext()) {
    const sub = subfolders.next();
    if (!sub.isTrashed()) return sub;
  }
  return folder.createFolder(PDF_SUBFOLDER_NAME);
}

function moveFileToFolderIfNeeded_(file, targetFolder) {
  const targetId = targetFolder.getId();
  const parents = file.getParents();
  while (parents.hasNext()) {
    if (parents.next().getId() === targetId) return;
  }
  try {
    file.moveTo(targetFolder);
  } catch (_) {
    // Ignore if user only has read-only ownership of a shared file
  }
}

// ============================================================
// READ HANDLERS (doGet)
// ============================================================

function handleGetSubjects(folderId) {
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  const subjects = ss.getSheets()
    .map(function(s) { return s.getName(); })
    .filter(function(name) {
      return name && name !== 'Results' && name.indexOf('Results_') !== 0;
    });
  return { success: true, subjects: subjects };
}

function handleGetQuestions(folderId, subject, returnAll) {
  if (!subject) return { success: false, error: 'Missing subject parameter' };
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  const sheet = ss.getSheetByName(subject);
  if (!sheet) return { success: false, error: 'Subject tab not found: ' + subject };

  const values = sheet.getDataRange().getValues();
  const questions = [];
  for (let i = 1; i < values.length; i++) {
    const row = values[i];
    const qText = String(row[1] || '').trim();
    if (!qText) continue;
    questions.push({
      id: Number(row[0]) || (questions.length + 1),
      question: qText,
      optionA: String(row[2] || '').trim(),
      optionB: String(row[3] || '').trim(),
      optionC: String(row[4] || '').trim(),
      optionD: String(row[5] || '').trim(),
      correctAnswer: String(row[6] || '').trim()
    });
  }
  return { success: true, questions: returnAll ? questions : questions.slice(0, 25) };
}

function handleGetResults(folderId) {
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  const sheet = ss.getSheetByName('Results');
  if (!sheet) return { success: true, results: [] };

  const values = sheet.getDataRange().getValues();
  const results = [];
  for (let i = 1; i < values.length; i++) {
    const row = values[i];
    const studentName = String(row[1] || '').trim();
    if (!studentName) continue;
    results.push({
      timestamp: row[0] instanceof Date
        ? Utilities.formatDate(row[0], Session.getScriptTimeZone(), 'M/d/yyyy HH:mm:ss')
        : String(row[0] || ''),
      studentName: studentName,
      subject: String(row[2] || '').trim(),
      score: Number(row[3] || 0),
      total: Number(row[4] || 25),
      percentage: String(row[5] || '0%'),
      status: String(row[6] || '')
    });
  }
  results.reverse();
  return { success: true, results: results.slice(0, 150) };
}

// ============================================================
// WRITE HANDLERS (doPost)
// ============================================================

function handleRegisterUser(folderId, data) {
  const lock = LockService.getScriptLock();
  lock.waitLock(15000);
  try {
    const usersSS = getOrCreateUsersSpreadsheet_(folderId, data.usersSpreadsheetName);
    let sheet = usersSS.getSheetByName('Users');
    if (!sheet) {
      sheet = usersSS.getSheets()[0];
      sheet.setName('Users');
    }

    const headers = [
      'User ID', 'Name', 'Mobile Number', 'Email',
      'Points Balance', 'Total Earned', 'Total Spent',
      'Quizzes Completed', 'Registered At', 'Last Updated'
    ];
    ensureHeaderRow_(sheet, headers);

    const userId = String(data.userId || '').trim();
    if (!userId) return { success: false, error: 'Missing userId' };

    const nowStr = Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'M/d/yyyy HH:mm:ss');
    const rowValues = [
      userId,
      String(data.displayName || '').trim(),
      "'" + String(data.mobileNumber || '').trim(),
      String(data.email || '').trim(),
      Number(data.points || 0),
      Number(data.totalEarnedPoints || 0),
      Number(data.totalSpentPoints || 0),
      Number(data.quizzesCompleted || 0),
      String(data.registeredAt || nowStr),
      String(data.updatedAt || nowStr)
    ];

    const lastRow = sheet.getLastRow();
    let existingRowIndex = -1;
    if (lastRow >= 2) {
      const ids = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
      for (let i = 0; i < ids.length; i++) {
        if (String(ids[i][0]).trim() === userId) {
          existingRowIndex = i + 2;
          break;
        }
      }
    }

    if (existingRowIndex > 0) {
      const existingRegisteredAt = sheet.getRange(existingRowIndex, 9).getValue();
      if (existingRegisteredAt) rowValues[8] = existingRegisteredAt;
      sheet.getRange(existingRowIndex, 1, 1, rowValues.length).setValues([rowValues]);
    } else {
      sheet.appendRow(rowValues);
    }

    return {
      success: true,
      usersSheetId: usersSS.getId(),
      usersSheetUrl: usersSS.getUrl()
    };
  } finally {
    lock.releaseLock();
  }
}

function handleLogPointTransaction(folderId, data) {
  const lock = LockService.getScriptLock();
  lock.waitLock(15000);
  try {
    const usersSS = getOrCreateUsersSpreadsheet_(folderId);
    let sheet = usersSS.getSheetByName('PointTransactions');
    if (!sheet) {
      sheet = usersSS.insertSheet('PointTransactions');
    }
    ensureHeaderRow_(sheet, [
      'Timestamp', 'User ID', 'Name', 'Type', 'Amount', 'Balance After', 'Description'
    ]);
    sheet.appendRow([
      new Date(),
      String(data.userId || '').trim(),
      String(data.displayName || '').trim(),
      String(data.type || '').trim(),
      Number(data.amount || 0),
      Number(data.balanceAfter || 0),
      String(data.description || '').trim()
    ]);
    return { success: true };
  } finally {
    lock.releaseLock();
  }
}

function handleUploadPdfFile(folderId, data) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const b64 = String(data.fileBase64 || '');
    if (!b64) return { success: false, error: 'Missing fileBase64' };

    const bytes = Utilities.base64Decode(b64);
    const fileName = String(data.fileName || 'quiz.pdf').trim();
    const mimeType = String(data.mimeType || 'application/pdf');
    const blob = Utilities.newBlob(bytes, mimeType, fileName);

    const pdfFolder = getOrCreatePdfSubfolder_(folderId);
    const createdFile = pdfFolder.createFile(blob);

    // Record the uploaded PDF metadata & Drive URL in UploadedFiles tab
    const usersSS = getOrCreateUsersSpreadsheet_(folderId);
    let filesSheet = usersSS.getSheetByName('UploadedFiles');
    if (!filesSheet) {
      filesSheet = usersSS.insertSheet('UploadedFiles');
    }
    ensureHeaderRow_(filesSheet, [
      'Timestamp', 'Username', 'Subject', 'Sheet Name', 'File Name', 'Drive File URL'
    ]);
    filesSheet.appendRow([
      new Date(),
      String(data.username || '').trim(),
      String(data.subject || '').trim(),
      String(data.sheetName || '').trim(),
      createdFile.getName(),
      createdFile.getUrl()
    ]);

    return {
      success: true,
      fileId: createdFile.getId(),
      fileUrl: createdFile.getUrl()
    };
  } finally {
    lock.releaseLock();
  }
}

function handleCreateQuizSheet(folderId, data) {
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  const sheetName = String(data.sheetName || 'user_subject').trim().substring(0, 90);
  const questions = Array.isArray(data.questions) ? data.questions : [];

  let sheet = ss.getSheetByName(sheetName);
  if (sheet) {
    sheet.clearContents();
  } else {
    sheet = ss.insertSheet(sheetName);
  }

  ensureHeaderRow_(sheet, ['ID', 'Question', 'Option A', 'Option B', 'Option C', 'Option D', 'Correct Answer']);

  const rows = questions.map(function(q, idx) {
    return [
      q.id || (idx + 1),
      String(q.question || ''),
      String(q.optionA || ''),
      String(q.optionB || ''),
      String(q.optionC || ''),
      String(q.optionD || ''),
      String(q.correctAnswer || '')
    ];
  });
  if (rows.length > 0) {
    sheet.getRange(2, 1, rows.length, 7).setValues(rows);
  }

  return { success: true, sheetName: sheetName, count: rows.length };
}

function handleAddQuestion(folderId, data) {
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  const subject = String(data.subject || 'General').trim().substring(0, 60);
  let sheet = ss.getSheetByName(subject);
  if (!sheet) {
    sheet = ss.insertSheet(subject);
  }
  ensureHeaderRow_(sheet, ['ID', 'Question', 'Option A', 'Option B', 'Option C', 'Option D', 'Correct Answer']);

  const nextId = Math.max(1, sheet.getLastRow());
  sheet.appendRow([
    nextId,
    String(data.question || ''),
    String(data.optionA || ''),
    String(data.optionB || ''),
    String(data.optionC || ''),
    String(data.optionD || ''),
    String(data.correctAnswer || '')
  ]);
  return { success: true, subject: subject, id: nextId };
}

function handleSaveResult(folderId, data) {
  const ss = getOrCreateQuizSpreadsheet_(folderId);
  let sheet = ss.getSheetByName('Results');
  if (!sheet) {
    sheet = ss.insertSheet('Results');
  }
  ensureHeaderRow_(sheet, ['Timestamp', 'Student Name', 'Subject', 'Score', 'Total', 'Percentage', 'Status']);

  const score = Number(data.score || 0);
  const total = Number(data.total || 25);
  const pct = total > 0 ? Math.round((score / total) * 100) : 0;
  const status = pct >= 80 ? 'Excellent' : (pct >= 60 ? 'Good' : 'Needs Work');
  sheet.appendRow([new Date(), String(data.studentName || ''), String(data.subject || ''), score, total, pct + '%', status]);
  return { success: true };
}

function ensureHeaderRow_(sheet, headers) {
  if (sheet.getLastRow() === 0) {
    sheet.appendRow(headers);
    sheet.getRange(1, 1, 1, headers.length)
      .setFontWeight('bold')
      .setBackground('#13315C')
      .setFontColor('#FFFFFF');
    sheet.setFrozenRows(1);
  }
}

function jsonResponse(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
