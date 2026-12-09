/**
 * MODQuest Google Apps Script Backend
 *
 * Paste into your existing MODQuest Apps Script project and click
 * Deploy -> Manage deployments -> Edit -> New version -> Deploy.
 *
 * Features handled:
 *  - doGet: subjects, random/all questions, live Results
 *  - doPost actions:
 *      1. "registerUser"    -> Automatically finds or creates a separate Google Sheet
 *                              named "MODQuest Registered Users" in the SAME Google Drive
 *                              folder as your main quiz spreadsheet and upserts user rows.
 *      2. "createQuizSheet" -> Creates a `username_subject` tab for PDF-generated quizzes.
 *      3. "addQuestion"     -> Appends a user-submitted question to the target subject tab.
 *      4. default / "saveResult" -> Appends quiz score to the `Results` tab.
 */

const QUIZ_SHEET_ID = '1ahA1PBiUuosij_a8kqrfKNlx8Eci-ACtcUrWyvFaHtE';
const DEFAULT_USERS_SHEET_NAME = 'MODQuest Registered Users';
const USERS_TAB_NAME = 'Users';

function doPost(e) {
  try {
    const raw = (e && e.postData && e.postData.contents) ? e.postData.contents : '{}';
    const data = JSON.parse(raw);
    const action = (data.action || 'saveResult').toString();

    if (action === 'registerUser') {
      return jsonResponse(handleRegisterUser(data));
    }
    if (action === 'createQuizSheet') {
      return jsonResponse(handleCreateQuizSheet(data));
    }
    if (action === 'addQuestion') {
      return jsonResponse(handleAddQuestion(data));
    }
    return jsonResponse(handleSaveResult(data));
  } catch (err) {
    return jsonResponse({ success: false, error: err.message || String(err) });
  }
}

/**
 * Finds or creates a separate Google Sheet ("MODQuest Registered Users")
 * inside the exact same Google Drive folder as the main quiz spreadsheet,
 * then upserts the registered user row by User ID.
 */
function handleRegisterUser(data) {
  const lock = LockService.getScriptLock();
  lock.waitLock(15000);
  try {
    const quizSheetId = (data.quizSheetId || QUIZ_SHEET_ID).toString().trim();
    const targetName = (data.usersSpreadsheetName || DEFAULT_USERS_SHEET_NAME).toString().trim();
    const usersSpreadsheet = getOrCreateUsersSpreadsheetInSameFolder_(quizSheetId, targetName);

    let sheet = usersSpreadsheet.getSheetByName(USERS_TAB_NAME);
    if (!sheet) {
      sheet = usersSpreadsheet.getSheets()[0];
      sheet.setName(USERS_TAB_NAME);
    }

    const headers = [
      'User ID',
      'Name',
      'Mobile Number',
      'Email',
      'Points Balance',
      'Total Earned',
      'Total Spent',
      'Quizzes Completed',
      'Registered At',
      'Last Updated'
    ];

    if (sheet.getLastRow() === 0) {
      sheet.appendRow(headers);
      sheet.getRange(1, 1, 1, headers.length)
        .setFontWeight('bold')
        .setBackground('#13315C')
        .setFontColor('#FFFFFF');
      sheet.setFrozenRows(1);
    }

    const userId = String(data.userId || '').trim();
    if (!userId) {
      return { success: false, error: 'Missing userId' };
    }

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
      // Preserve original Registered At timestamp on updates
      const existingRegisteredAt = sheet.getRange(existingRowIndex, 9).getValue();
      if (existingRegisteredAt) {
        rowValues[8] = existingRegisteredAt;
      }
      sheet.getRange(existingRowIndex, 1, 1, rowValues.length).setValues([rowValues]);
    } else {
      sheet.appendRow(rowValues);
    }

    return {
      success: true,
      usersSheetId: usersSpreadsheet.getId(),
      usersSheetUrl: usersSpreadsheet.getUrl()
    };
  } finally {
    lock.releaseLock();
  }
}

function getOrCreateUsersSpreadsheetInSameFolder_(quizSheetId, spreadsheetName) {
  const props = PropertiesService.getScriptProperties();
  const propKey = 'USERS_DB_SHEET_ID_' + quizSheetId;
  const cachedId = props.getProperty(propKey);

  if (cachedId) {
    try {
      const existingFile = DriveApp.getFileById(cachedId);
      if (!existingFile.isTrashed()) {
        return SpreadsheetApp.openById(cachedId);
      }
    } catch (_) {
      // Fall through and locate or recreate
    }
  }

  // Locate the parent folder of the main Quiz spreadsheet
  const quizFile = DriveApp.getFileById(quizSheetId);
  const parents = quizFile.getParents();
  const folder = parents.hasNext() ? parents.next() : DriveApp.getRootFolder();

  // Reuse an existing spreadsheet with the same name in that folder if already created
  const files = folder.getFilesByName(spreadsheetName);
  while (files.hasNext()) {
    const f = files.next();
    if (!f.isTrashed() && f.getMimeType() === MimeType.GOOGLE_SHEETS) {
      props.setProperty(propKey, f.getId());
      return SpreadsheetApp.openById(f.getId());
    }
  }

  // Create a brand-new Google Sheet and move it into the exact same Drive folder
  const newSpreadsheet = SpreadsheetApp.create(spreadsheetName);
  const newFile = DriveApp.getFileById(newSpreadsheet.getId());
  newFile.moveTo(folder);
  props.setProperty(propKey, newSpreadsheet.getId());
  return newSpreadsheet;
}

function handleCreateQuizSheet(data) {
  const ss = SpreadsheetApp.openById(QUIZ_SHEET_ID);
  const sheetName = String(data.sheetName || 'user_subject').trim().substring(0, 90);
  const questions = Array.isArray(data.questions) ? data.questions : [];

  let sheet = ss.getSheetByName(sheetName);
  if (sheet) {
    sheet.clearContents();
  } else {
    sheet = ss.insertSheet(sheetName);
  }

  sheet.appendRow(['ID', 'Question', 'Option A', 'Option B', 'Option C', 'Option D', 'Correct Answer']);
  sheet.getRange(1, 1, 1, 7).setFontWeight('bold');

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

function handleAddQuestion(data) {
  const ss = SpreadsheetApp.openById(QUIZ_SHEET_ID);
  const subject = String(data.subject || 'General').trim().substring(0, 60);
  let sheet = ss.getSheetByName(subject);
  if (!sheet) {
    sheet = ss.insertSheet(subject);
    sheet.appendRow(['ID', 'Question', 'Option A', 'Option B', 'Option C', 'Option D', 'Correct Answer']);
    sheet.getRange(1, 1, 1, 7).setFontWeight('bold');
  }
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

function handleSaveResult(data) {
  const ss = SpreadsheetApp.openById(QUIZ_SHEET_ID);
  let sheet = ss.getSheetByName('Results');
  if (!sheet) {
    sheet = ss.insertSheet('Results');
    sheet.appendRow(['Timestamp', 'Student Name', 'Subject', 'Score', 'Total', 'Percentage', 'Status']);
  }
  const score = Number(data.score || 0);
  const total = Number(data.total || 25);
  const pct = total > 0 ? Math.round((score / total) * 100) : 0;
  const status = pct >= 80 ? 'Excellent' : (pct >= 60 ? 'Good' : 'Needs Work');
  sheet.appendRow([new Date(), String(data.studentName || ''), String(data.subject || ''), score, total, pct + '%', status]);
  return { success: true };
}

function jsonResponse(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
