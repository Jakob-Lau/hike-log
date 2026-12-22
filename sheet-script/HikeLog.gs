/**
 * Receives finished hikes from the Hike Log app and writes them into this spreadsheet.
 *
 * Setup: run "setUpHikeLog" once (the key then appears in the execution log), then deploy the
 * project as a web app (execute as: me, access: anyone).
 *
 * Existing hikes are never overwritten. A new mountain gets its own sheet copied from the
 * template, a known mountain gets another column in its existing sheet.
 */
const HIKE_LOG = {
  // Names of the sheets in the spreadsheet.
  TEMPLATE: 'Template',
  OVERVIEW: 'Übersicht',
  // Name of an existing function that updates the overview, e.g. 'updateOverview'. It runs after
  // every hike. Leave empty if there is none.
  UPDATE_FUNCTION: '',
  // true: this script appends the overview row itself. Ignored when UPDATE_FUNCTION is set.
  APPEND_TO_OVERVIEW: true,
};

const HL_ROW = { MOUNTAIN: 1, AREA: 2, DISTANCE: 5, ASCENT: 6, DURATION: 7, DATE: 8, PARTICIPANTS: 9, POINTS: 11 };

/** Run once by hand. Running it again keeps the existing key. */
function setUpHikeLog() {
  const props = PropertiesService.getScriptProperties();
  props.setProperty('HL_SPREADSHEET', SpreadsheetApp.getActiveSpreadsheet().getId());
  let key = props.getProperty('HL_KEY');
  if (!key) {
    key = Utilities.getUuid().replace(/-/g, '').slice(0, 20);
    props.setProperty('HL_KEY', key);
  }
  console.log('Key for the app: ' + key);
}

function doGet() {
  return hlRespond_({ ok: true, message: 'Hike Log is running.' });
}

function doPost(e) {
  try {
    const request = JSON.parse(e.postData.contents);
    const props = PropertiesService.getScriptProperties();
    const key = props.getProperty('HL_KEY');
    if (!key) return hlReject_('Run setUpHikeLog in Apps Script first.');
    if (request.key !== key) return hlReject_('The key is wrong.');
    const spreadsheet = SpreadsheetApp.openById(props.getProperty('HL_SPREADSHEET'));

    if (request.action === 'info') return hlRespond_(hlInfo_(spreadsheet));
    if (request.action !== 'hike') return hlReject_('Unknown request.');

    const problem = hlValidate_(request.hike);
    if (problem) return hlReject_(problem);

    const lock = LockService.getScriptLock();
    if (!lock.tryLock(20000)) return hlRespond_({ ok: false, retry: true, message: 'The spreadsheet is busy.' });
    try {
      return hlRespond_(hlSave_(spreadsheet, props, request.hike));
    } finally {
      lock.releaseLock();
    }
  } catch (error) {
    // Unexpected failures, such as a short Google outage: the app tries again later.
    return hlRespond_({ ok: false, retry: true, message: String(error && error.message || error) });
  }
}

/** Names and areas, so that the app can suggest known mountains. */
function hlInfo_(spreadsheet) {
  const mountains = hlHikeSheets_(spreadsheet).map(function (s) { return s.getName(); });
  const areas = [];
  const overview = spreadsheet.getSheetByName(HIKE_LOG.OVERVIEW);
  if (overview && overview.getLastRow() > 3) {
    overview.getRange(4, 2, overview.getLastRow() - 3, 1).getValues().forEach(function (row) {
      const area = String(row[0]).trim();
      if (area && areas.indexOf(area) < 0) areas.push(area);
    });
  }
  return { ok: true, spreadsheet: spreadsheet.getName(), mountains: mountains, areas: areas };
}

function hlValidate_(hike) {
  if (!hike || !hike.id) return 'The hike is incomplete.';
  if (!hike.mountain || !String(hike.mountain).trim()) return 'The mountain is missing.';
  if (!Array.isArray(hike.days) || !hike.days.length) return 'The date is missing.';
  const valid = hike.days.every(function (d) { return /^\d{4}-\d{2}-\d{2}$/.test(d.date) && Array.isArray(d.points); });
  return valid ? null : 'The date or the waypoints are invalid.';
}

function hlSave_(spreadsheet, props, hike) {
  const marker = 'HL_ID_' + hike.id;
  const savedIn = props.getProperty(marker);
  if (savedIn) return { ok: true, alreadySaved: true, sheet: savedIn };

  const mountain = String(hike.mountain).trim();
  let sheet = hlFindSheet_(spreadsheet, mountain);
  const isNew = !sheet;
  if (isNew) sheet = hlCreateSheet_(spreadsheet, mountain);
  const column = hlFreeColumn_(sheet);

  if (!String(sheet.getRange(HL_ROW.MOUNTAIN, 2).getValue()).trim()) sheet.getRange(HL_ROW.MOUNTAIN, 2).setValue(hlText_(mountain));
  if (hike.area && !String(sheet.getRange(HL_ROW.AREA, 2).getValue()).trim()) {
    sheet.getRange(HL_ROW.AREA, 2).setValue(hlText_(hike.area));
  }

  const date = hlDate_(hike.days.map(function (d) { return d.date; }), spreadsheet.getSpreadsheetTimeZone());
  const duration = hike.days.length > 1 ? hike.days.length + ' d' : hlNumber_(hike.hours);
  sheet.getRange(HL_ROW.DATE, column).setNumberFormat('dd.mm.yyyy').setHorizontalAlignment('left');
  sheet.getRange(HL_ROW.DISTANCE, column, 5, 1).setValues([
    [hlNumber_(hike.distanceKm)], [hlNumber_(hike.ascentM)], [duration], [date], [hlText_(hike.participants)],
  ]);

  const rows = hlRows_(hike, column === 2);
  if (rows.length) {
    const range = column === 2
      ? sheet.getRange(HL_ROW.POINTS, 1, rows.length, 2)
      : sheet.getRange(HL_ROW.POINTS, column, rows.length, 1);
    range.setValues(rows);
  }
  SpreadsheetApp.flush();
  // From here on the hike counts as saved, so that a retry does not duplicate it.
  props.setProperty(marker, sheet.getName());

  const result = { ok: true, sheet: sheet.getName(), newSheet: isNew };
  try {
    if (HIKE_LOG.UPDATE_FUNCTION) {
      globalThis[HIKE_LOG.UPDATE_FUNCTION]();
    } else if (HIKE_LOG.APPEND_TO_OVERVIEW) {
      hlAppendToOverview_(spreadsheet, sheet, hike, duration, date);
    }
  } catch (error) {
    result.warning = 'Saved, but the overview was not updated: ' + error.message;
  }
  return result;
}

/**
 * Builds the rows from row 11 on in the layout that the spreadsheet already uses.
 * First hike of a sheet: time in column A, text in column B. Further hikes: "9:15 Uhr text" in one cell.
 */
function hlRows_(hike, twoColumns) {
  const rows = [];
  const blank = function () { return twoColumns ? ['', ''] : ['']; };
  hike.days.forEach(function (day, i) {
    if (i > 0) rows.push(blank());
    day.points.forEach(function (p) {
      const time = p.time ? hlTime_(p.time) : '';
      const text = String(p.text || '').trim();
      rows.push(twoColumns ? [time, hlText_(text)] : [hlText_((time + ' ' + text).trim())]);
    });
  });
  const notes = String(hike.notes || '').split('\n').map(function (n) { return n.trim(); }).filter(String);
  if (notes.length) {
    if (rows.length) rows.push(blank());
    notes.forEach(function (n) { rows.push(twoColumns ? [hlText_(n), ''] : [hlText_(n)]); });
  }
  return rows;
}

function hlAppendToOverview_(spreadsheet, sheet, hike, duration, date) {
  const overview = spreadsheet.getSheetByName(HIKE_LOG.OVERVIEW);
  if (!overview) throw new Error('The sheet "' + HIKE_LOG.OVERVIEW + '" is missing.');
  // Other columns can hold unrelated notes, so only column A decides where the list ends.
  const columnA = overview.getRange(1, 1, overview.getMaxRows(), 1).getValues();
  let row = columnA.length;
  while (row > 3 && !String(columnA[row - 1][0]).trim()) row--;
  row++;
  if (row > overview.getMaxRows()) overview.insertRowsAfter(overview.getMaxRows(), 1);
  const name = String(sheet.getRange(HL_ROW.MOUNTAIN, 2).getValue()).replace(/"/g, '""');
  const link = spreadsheet.getUrl().replace(/\/edit.*$/, '') + '/edit#gid=' + sheet.getSheetId();
  overview.getRange(row, 1).setFormula('=HYPERLINK("' + link + '", "' + name + '")');
  overview.getRange(row, 6).setNumberFormat('dd.mm.yyyy');
  overview.getRange(row, 2, 1, 6).setValues([[
    sheet.getRange(HL_ROW.AREA, 2).getValue(), hlNumber_(hike.distanceKm), hlNumber_(hike.ascentM), duration, date, hlText_(hike.participants),
  ]]);
}

function hlHikeSheets_(spreadsheet) {
  return spreadsheet.getSheets().filter(function (s) {
    return s.getName() !== HIKE_LOG.TEMPLATE && s.getName() !== HIKE_LOG.OVERVIEW;
  });
}

function hlFindSheet_(spreadsheet, mountain) {
  const wanted = hlNormalize_(mountain);
  const sheets = hlHikeSheets_(spreadsheet);
  return sheets.find(function (s) { return hlNormalize_(s.getName()) === wanted; })
    || sheets.find(function (s) { return hlNormalize_(s.getRange(HL_ROW.MOUNTAIN, 2).getValue()) === wanted; })
    || null;
}

function hlCreateSheet_(spreadsheet, mountain) {
  const template = spreadsheet.getSheetByName(HIKE_LOG.TEMPLATE);
  if (!template) throw new Error('The sheet "' + HIKE_LOG.TEMPLATE + '" is missing.');
  let name = mountain.slice(0, 90);
  // Only the template and the overview can still have this name.
  if (spreadsheet.getSheetByName(name)) name += ' (2)';
  const sheet = template.copyTo(spreadsheet).setName(name);
  sheet.showSheet();
  sheet.getRange(HL_ROW.MOUNTAIN, 2).setValue(hlText_(mountain));
  return sheet;
}

/** The column after the last one that holds anything from row 4 on, starting with column B. */
function hlFreeColumn_(sheet) {
  const width = sheet.getLastColumn();
  let last = 1;
  if (width >= 2 && sheet.getLastRow() >= 4) {
    sheet.getRange(4, 2, sheet.getLastRow() - 3, width - 1).getValues().forEach(function (row) {
      row.forEach(function (v, i) { if (String(v).trim() !== '') last = Math.max(last, i + 2); });
    });
  }
  let free = last + 1;
  // Text in column A next to an empty column B would be overwritten.
  if (free === 2 && sheet.getLastRow() >= HL_ROW.POINTS) free = 3;
  if (free > sheet.getMaxColumns()) sheet.insertColumnsAfter(sheet.getMaxColumns(), 1);
  return free;
}

/** One day: a real date. Several days: text such as "14. - 16.09.2023". */
function hlDate_(days, timeZone) {
  if (days.length === 1) return Utilities.parseDate(days[0], timeZone, 'yyyy-MM-dd');
  const a = days[0].split('-');
  const b = days[days.length - 1].split('-');
  let from = a[2] + '.';
  if (a[0] !== b[0]) from += a[1] + '.' + a[0];
  else if (a[1] !== b[1]) from += a[1] + '.';
  return from + ' - ' + b[2] + '.' + b[1] + '.' + b[0];
}

/** "07:15" becomes "7:15 Uhr", the notation used in the spreadsheet. */
function hlTime_(time) {
  return String(time).replace(/^0(\d)/, '$1') + ' Uhr';
}

function hlNumber_(v) {
  return typeof v === 'number' && isFinite(v) ? v : '';
}

/** Keeps Google Sheets from turning input such as "=..." or "1/2" into formulas or dates. */
function hlText_(v) {
  const text = String(v == null ? '' : v).trim();
  return /^[=+'\-]|^[\d\s.,:\/]+$/.test(text) ? "'" + text : text;
}

function hlNormalize_(v) {
  return String(v).trim().toLowerCase().replace(/\s+/g, ' ');
}

function hlReject_(message) {
  return hlRespond_({ ok: false, retry: false, message: message });
}

function hlRespond_(data) {
  return ContentService.createTextOutput(JSON.stringify(data)).setMimeType(ContentService.MimeType.JSON);
}
