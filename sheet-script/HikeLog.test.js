// Runs HikeLog.gs against a small in-memory stand-in for Google Sheets: node --test sheet-script/
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert/strict');
const { test, beforeEach } = require('node:test');

const source = fs.readFileSync(path.join(__dirname, 'HikeLog.gs'), 'utf8');
const labels = ['Berg', 'Gebiet', '', '', 'Strecke [km]', 'Höhenmeter [hm]', 'Zeit [h]', 'Datum', 'Wer'];
const hikeSheet = (name, area, ...hikes) => labels.map((l, i) => [l, i === 0 ? name : i === 1 ? area : '', ...hikes.slice(1).map(() => '')])
  .concat([hikes.map(() => ''), hikes.map(() => '')])
  .map((row, i) => (i === 7 ? [row[0], ...hikes] : i === 10 ? ['9:15 Uhr', ...hikes.map((_, k) => (k ? '9:15 Uhr start' : 'start'))] : row));

let nextId = 1;
class Sheet {
  constructor(name, cells) {
    Object.assign(this, { name, cells: cells.map(r => [...r]), id: nextId++, rows: 100, columns: Math.max(5, ...cells.map(r => r.length)) });
  }
  getName() { return this.name; }
  setName(n) { this.name = n; return this; }
  getSheetId() { return this.id; }
  showSheet() {}
  getMaxRows() { return this.rows; }
  getMaxColumns() { return this.columns; }
  insertColumnsAfter(_, n) { this.columns += n; }
  insertRowsAfter(_, n) { this.rows += n; }
  get(r, c) { return (this.cells[r - 1] || [])[c - 1] ?? ''; }
  set(r, c, v) {
    while (this.cells.length < r) this.cells.push([]);
    const row = this.cells[r - 1];
    while (row.length < c) row.push('');
    // Like Google Sheets: a leading apostrophe marks text and is not part of the value.
    row[c - 1] = typeof v === 'string' && v[0] === "'" ? v.slice(1) : v;
  }
  getLastRow() { return this.cells.reduce((m, row, i) => (row.some(v => v !== '') ? i + 1 : m), 0); }
  getLastColumn() { return Math.max(0, ...this.cells.map(row => row.reduce((m, v, i) => (v !== '' ? i + 1 : m), 0))); }
  copyTo(s) { const copy = new Sheet('Copy', this.cells); s.sheets.push(copy); return copy; }
  getRange(r, c, h = 1, w = 1) {
    assert(r + h - 1 <= this.rows && c + w - 1 <= this.columns, 'range is outside the sheet');
    const range = {
      getValue: () => this.get(r, c),
      setValue: v => (this.set(r, c, v), range),
      setFormula: v => (this.set(r, c, v), range),
      getValues: () => Array.from({ length: h }, (_, i) => Array.from({ length: w }, (_, j) => this.get(r + i, c + j))),
      setValues: values => {
        assert.equal(values.length, h);
        values.forEach((row, i) => { assert.equal(row.length, w); row.forEach((v, j) => this.set(r + i, c + j, v)); });
        return range;
      },
      setNumberFormat: () => range,
      setHorizontalAlignment: () => range,
    };
    return range;
  }
  column(c, from = 1, to = this.getLastRow()) { return Array.from({ length: to - from + 1 }, (_, i) => this.get(from + i, c)); }
}

let spreadsheet, props, context, locked;
beforeEach(() => {
  locked = false;
  props = {};
  spreadsheet = {
    sheets: [
      new Sheet('Übersicht', [['Übersicht'], [], ['Berg', 'Gebiet', 'Strecke [km]', 'Höhenmeter [hm]', 'Zeit [h]', 'Datum', 'Wer'], ['A', 'Allgäu'], ['B', 'Tirol', '', '', '', '', '', '', 'a note'], ['', '', '', '', '', '', '', '', 'another note']]),
      new Sheet('Template', labels.map((l, i) => [l, i ? '' : 'Template'])),
      new Sheet('Short name', hikeSheet('A longer name', 'Tirol', 'date 1')),
      new Sheet('Twice', hikeSheet('Twice', 'Allgäu', 'date 1', 'date 2')),
    ],
    getSheets() { return this.sheets; },
    getSheetByName(n) { return this.sheets.find(s => s.name === n) || null; },
    getUrl: () => 'https://docs.google.com/spreadsheets/d/ID/edit?usp=sharing',
    getId: () => 'ID', getName: () => 'Hikes', getSpreadsheetTimeZone: () => 'Europe/Berlin',
  };
  context = vm.createContext({
    console: { log() {} },
    SpreadsheetApp: { getActiveSpreadsheet: () => spreadsheet, openById: () => spreadsheet, flush() {} },
    PropertiesService: { getScriptProperties: () => ({ getProperty: k => props[k] ?? null, setProperty: (k, v) => { props[k] = v; } }) },
    LockService: { getScriptLock: () => ({ tryLock: () => !locked, releaseLock() {} }) },
    Utilities: { getUuid: () => '01234567-89ab-cdef-0123-456789abcdef', parseDate: s => 'DATE ' + s },
    ContentService: { MimeType: { JSON: 1 }, createTextOutput: text => ({ text, setMimeType() { return this; } }) },
  });
  vm.runInContext(source + '\nglobalThis.config = HIKE_LOG;', context);
  context.setUpHikeLog();
});

const post = body => JSON.parse(context.doPost({ postData: { contents: JSON.stringify(body) } }).text);
const day = (date, ...points) => ({ date, points: points.map(([time, text]) => ({ time, text })) });
const save = (id, mountain, extra = {}) => post({
  key: props.HL_KEY, action: 'hike',
  hike: {
    id, mountain, area: 'Allgäu', distanceKm: 12.5, ascentM: 900, hours: 6.5, participants: 'Me',
    days: [day('2026-07-18', ['07:15', 'car park'], [null, 'crowded'], ['13:45', 'summit'])], notes: 'nice weather\n1/2', ...extra,
  },
});
const snapshot = () => JSON.stringify(spreadsheet.sheets.map(s => [s.name, s.cells]));
const sheet = name => spreadsheet.getSheetByName(name);

test('rejects a wrong key without touching the spreadsheet', () => {
  const before = snapshot();
  const answer = post({ key: 'wrong', action: 'hike', hike: {} });
  assert.deepEqual([answer.ok, answer.retry], [false, false]);
  assert.equal(snapshot(), before);
});

test('asks for the setup when no key exists', () => {
  delete props.HL_KEY;
  assert.match(post({ action: 'info' }).message, /setUpHikeLog/);
});

test('lists mountains and areas', () => {
  const info = post({ key: props.HL_KEY, action: 'info' });
  assert.deepEqual(info.mountains, ['Short name', 'Twice']);
  assert.deepEqual(info.areas, ['Allgäu', 'Tirol']);
});

test('rejects a hike without a mountain', () => assert.equal(save('1', ' ').ok, false));

test('creates a sheet from the template for a new mountain', () => {
  assert.equal(save('1', 'New').newSheet, true);
  assert.deepEqual(sheet('New').column(1, 10), ['', '7:15 Uhr', '', '13:45 Uhr', '', 'nice weather', '1/2']);
  assert.deepEqual(sheet('New').column(2, 1, 13), ['New', 'Allgäu', '', '', 12.5, 900, 6.5, 'DATE 2026-07-18', 'Me', '', 'car park', 'crowded', 'summit']);
});

test('appends the overview row below the last entry of column A', () => {
  save('1', 'New');
  const overview = sheet('Übersicht');
  assert.equal(overview.get(6, 1), `=HYPERLINK("https://docs.google.com/spreadsheets/d/ID/edit#gid=${sheet('New').id}", "New")`);
  assert.deepEqual(overview.cells[5].slice(1), ['Allgäu', 12.5, 900, 6.5, 'DATE 2026-07-18', 'Me', '', 'another note']);
});

test('saves a repeated upload only once', () => {
  save('1', 'New');
  const before = snapshot();
  assert.equal(save('1', 'New').alreadySaved, true);
  assert.equal(snapshot(), before);
});

test('adds a column for a known mountain and keeps the others', () => {
  const before = [1, 2, 3].map(c => sheet('Twice').column(c));
  assert.equal(save('1', ' twice ').newSheet, false);
  assert.deepEqual([1, 2, 3].map(c => sheet('Twice').column(c, 1, 11)), before);
  assert.deepEqual(sheet('Twice').column(4, 5), [12.5, 900, 6.5, 'DATE 2026-07-18', 'Me', '', '7:15 Uhr car park', 'crowded', '13:45 Uhr summit', '', 'nice weather', '1/2']);
});

test('finds a sheet by the full name in B1', () => {
  save('1', 'A longer name');
  assert.equal(sheet('Short name').get(9, 3), 'Me');
});

test('adds columns when the sheet is full', () => {
  for (const id of ['1', '2', '3', '4']) assert.equal(save(id, 'Twice').ok, true);
  assert.equal(sheet('Twice').get(9, 7), 'Me');
});

test('separates the days of a longer hike', () => {
  save('1', 'Tour', { days: [day('2026-07-30', ['10:00', 'a']), day('2026-08-01', ['08:00', 'b'])], notes: '' });
  assert.deepEqual(sheet('Tour').column(1, 11), ['10:00 Uhr', '', '8:00 Uhr']);
  assert.deepEqual(sheet('Tour').column(2, 7, 8), ['2 d', '30.07. - 01.08.2026']);
});

test('writes formulas as text', () => assert.equal(context.hlText_('=X()'), "'=X()"));

test('never fills the template', () => {
  const before = JSON.stringify(sheet('Template').cells);
  save('1', 'Template');
  assert.equal(JSON.stringify(sheet('Template').cells), before);
});

test('asks for a retry while the spreadsheet is locked', () => {
  locked = true;
  assert.equal(save('1', 'New').retry, true);
});

test('runs an existing update function instead of appending', () => {
  let runs = 0;
  context.config.UPDATE_FUNCTION = 'update';
  context.update = () => { runs++; };
  save('1', 'New');
  assert.equal(runs, 1);
  assert.equal(sheet('Übersicht').get(6, 1), '');
});

test('keeps the hike when the update function fails', () => {
  context.config.UPDATE_FUNCTION = 'update';
  context.update = () => { throw new Error('broken'); };
  assert.match(save('1', 'New').warning, /broken/);
  assert.equal(save('1', 'New').alreadySaved, true);
});
