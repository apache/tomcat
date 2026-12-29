/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

// The table and the filters of the Logs and the Access log pages. What can be filtered by depends on the fields that
// the server found in the file: only what the format of the log has is offered.

import { api, BASE } from './api.js';
import { pageEnd } from './page.js';
import { el, clear, growingTable, drawer, iconButton, labelled, notice, requestText, toast, copyButton, focusPlace,
    focusAgain, formatBytes, formatMs, formatMicros, marked } from './ui.js';
import { t, numberFormatter } from './i18n.js';

// How many records are asked for at a time, and how many of them around one that is looked at.
const PAGE = 500;
const AROUND = 101;

// What a field is called, and how its value is written where that is not simply its text.
const FIELDS = {
  time: { labelKey: 'manager2.ui.logviewer.col.time' },
  level: { labelKey: 'manager2.ui.logviewer.col.level' },
  thread: { labelKey: 'manager2.ui.logviewer.col.thread' },
  source: { labelKey: 'manager2.ui.logviewer.col.source' },
  message: { labelKey: 'manager2.ui.logviewer.col.message' },
  raw: { labelKey: 'manager2.ui.logviewer.col.raw' },
  throwable: { labelKey: 'manager2.ui.logviewer.col.throwable' },
  method: { labelKey: 'manager2.ui.logviewer.col.method' },
  host: { labelKey: 'manager2.ui.logviewer.col.remoteAddr' },
  remoteAddr: { labelKey: 'manager2.ui.logviewer.col.remoteAddr' },
  localAddr: { labelKey: 'manager2.ui.logviewer.col.localAddr' },
  localServerName: { labelKey: 'manager2.ui.logviewer.col.server' },
  user: { labelKey: 'manager2.ui.logviewer.col.user' },
  path: { labelKey: 'manager2.ui.col.path' },
  query: { labelKey: 'manager2.ui.logviewer.col.query' },
  request: { labelKey: 'manager2.ui.logviewer.col.request' },
  protocol: { labelKey: 'manager2.ui.logviewer.col.protocol' },
  statusCode: { labelKey: 'manager2.ui.logviewer.col.status' },
  size: { labelKey: 'manager2.ui.logviewer.col.size', format: formatBytes },
  byteSentNC: { labelKey: 'manager2.ui.logviewer.col.sizeNoContentLength', format: formatBytes },
  // %D: the valve writes the time taken in microseconds.
  elapsedTime: { labelKey: 'manager2.ui.logviewer.col.elapsed', format: formatMicros },
  elapsedTimeS: { labelKey: 'manager2.ui.logviewer.col.elapsedSeconds' },
  firstByteTime: { labelKey: 'manager2.ui.logviewer.col.firstByte', format: formatMs },
  port: { labelKey: 'manager2.ui.logviewer.col.port' },
  sessionId: { labelKey: 'manager2.ui.logviewer.col.session' },
  threadName: { labelKey: 'manager2.ui.logviewer.col.thread' },
  connectionStatus: { labelKey: 'manager2.ui.logviewer.col.connection' },
};
const NUMBERS = new Set(['size', 'byteSentNC', 'elapsedTime', 'elapsedTimeS', 'firstByteTime', 'port']);

// The parts of the request line, which are one column and one text.
const REQUEST = ['request', 'method', 'path', 'query', 'protocol'];

function nameOf(field) {
  return FIELDS[field] ? t(FIELDS[field].labelKey) : field;
}

function missing(value) {
  return value === null || value === undefined || value === '';
}

function valueOf(record, field) {
  const value = record[field];
  if (missing(value)) return '-';
  const def = FIELDS[field];
  if (def && def.format && typeof value === 'number') return def.format(value);
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}

function whole(n) {
  return numberFormatter({ maximumFractionDigits: 0 }).format(n);
}

// ============================ Parts of a row ===========================

/**
 * The day and the time of day of a record. They are told apart by their place in the text and not read as a date: the
 * logs write them in several ways (23-Dec-2026 10:00:00.001, 2026-12-23T10:00:00.001Z, 23/Dec/2026:10:00:00 +0100),
 * and what is shown is what the log says. A time zone goes with the day.
 */
function whenOf(record) {
  const match = /^([^\s\/:-]{1,5}[-\/][^\s\/:-]{1,5}[-\/]\d{2,4})[T :](\d{2}:\d{2}:\d{2}(?:[.,]\d+)?)\s*(\S*)$/
      .exec(record.time || '');
  if (!match) return { day: null, time: record.time || '-' };
  const zone = match[3] === 'Z' ? 'UTC' : match[3];
  return { day: match[1] + (zone ? ' ' + zone : ''), time: match[2] };
}

/** A level that needs looking at stands out, and the others do not: most messages are of level INFO. */
function levelMark(name, values) {
  if (!name) return el('span', { class: 'muted' }, '-');
  const value = values[name] || 0;
  if (value < 900) return el('span', { class: 'muted' }, name);
  return el('span', { class: 'badge ' + (value >= 1000 ? 'danger' : 'warn') }, name);
}

function statusMark(status) {
  if (missing(status)) return el('span', { class: 'muted' }, '-');
  const n = Number(status);
  if (!(n >= 400)) return el('span', { class: 'muted' }, String(status));
  return el('span', { class: 'badge ' + (n >= 500 ? 'danger' : 'warn') }, String(status));
}

/** A value that is cut off where it is too long for its column: all of it is its tooltip, and in the record. */
function short(text, full = text) {
  return el('span', { class: 'log-cut', title: full }, text);
}

/** The class without its package, and the method: org.apache.catalina.core.StandardContext.filterStart. */
function shortSource(source) {
  return source.split('.').slice(-2).join('.');
}

function linesOf(throwable) {
  return Array.isArray(throwable) ? throwable.map(String) : String(throwable || '').split(/\r?\n/);
}

/**
 * The line of a stack trace that says what went wrong at the bottom of it, which is what the message often leaves out
 * ("Error starting filter"). A list of lines is from a JSON log, which writes the causes without a word before them.
 * In the other logs a stack trace is indented.
 */
function causeOf(record) {
  const lines = linesOf(record.throwable).filter((line) => line.trim() !== '');
  const isCause = Array.isArray(record.throwable) ? (line) => !/^\s/.test(line) : (line) => /^\s*Caused by: /.test(line);
  const causes = lines.filter(isCause);
  const line = (causes.pop() || lines[0] || '').trim();
  return line === '' || line === record.message ? null : line;
}

function textCell(text, second = null) {
  return el('div', { class: 'log-text' }, el('div', {}, text),
      second ? el('div', { class: 'log-cause' }, second) : null);
}

function requestCell(record) {
  if (missing(record.path)) return textCell(record.request || record.raw || '-');
  return textCell(requestText(record.method, record.path, missing(record.query) ? null : record.query));
}

/** The request as the client sent it, as far as the log has it. */
function requestLine(record) {
  if (!missing(record.request)) return record.request;
  if (missing(record.path)) return null;
  return [record.method, record.path + (missing(record.query) ? '' : '?' + record.query), record.protocol]
      .filter((part) => !missing(part)).join(' ');
}

// ============================ Columns ==================================

function logColumns(fields, values) {
  return [
    { key: 'time', render: (r) => whenOf(r).time, short: true, muted: true },
    { key: 'level', render: (r) => levelMark(r.level, values), short: true },
    { key: 'message', render: (r) => textCell(missing(r.message) ? r.raw || '-' : r.message, causeOf(r)), wide: true },
    { key: 'source', render: (r) => (r.source ? short(shortSource(r.source), r.source) : '-'), short: true,
      muted: true },
    { key: 'thread', render: (r) => short(valueOf(r, 'thread')), short: true, muted: true, extra: true },
  ].filter((column) => fields.length === 0 || fields.includes(column.key));
}

/**
 * The columns of an access log: the short ones next to each other, then the request with the room that is left (behind
 * it, on a wide screen, they would be far away from it), and on very wide screens everything else that the format has.
 * A column that would have no value in any of its rows is left out.
 */
function accessColumns(fields, records) {
  const used = (field) => fields.includes(field) && records.some((r) => !missing(r[field]));
  const first = (...candidates) => candidates.find(used);
  const plain = (field, more = {}) => ({
    key: field, short: true, numeric: NUMBERS.has(field), muted: true,
    render: (r) => (NUMBERS.has(field) ? valueOf(r, field) : short(valueOf(r, field))), ...more,
  });
  const columns = [];
  if (fields.includes('time')) columns.push({ ...plain('time'), render: (r) => whenOf(r).time });
  if (fields.includes('statusCode')) {
    columns.push({ ...plain('statusCode', { place: 'status' }), render: (r) => statusMark(r.statusCode) });
  }
  const main = [first('size', 'byteSentNC'), first('elapsedTime', 'elapsedTimeS'), first('user'),
    first('remoteAddr', 'host')].filter(Boolean);
  main.forEach((field) => columns.push(plain(field)));
  // Also the place of the text of a line that could not be read.
  const key = fields.some((field) => REQUEST.includes(field)) ? 'request' : 'raw';
  columns.push({ key, wide: true, render: requestCell });
  const shown = [...columns.map((column) => column.key), ...REQUEST];
  // The same address again is not worth a column.
  const again = (field) => field === 'host' && records.every((r) => missing(r.host) || r.host === r.remoteAddr);
  fields.filter((field) => !shown.includes(field) && used(field) && !again(field))
      .forEach((field) => columns.push(plain(field, { extra: true })));
  return columns;
}

function columnsOf(kind, fields, records, values) {
  const columns = kind === 'log' ? logColumns(fields, values) : accessColumns(fields, records);
  for (const column of columns) {
    column.label = nameOf(column.key);
    column.place = column.place || column.key;
  }
  // The first column is the way of the keyboard to the whole record, which a click on the row opens.
  if (columns.length > 0) columns[0].rowAction = 'dialog';
  return columns;
}

// ============================ One record ===============================

/**
 * A stack trace for reading: without the indentation that all of its lines have, and each line on its own, so that the
 * rest of a long one is set in below its beginning.
 */
function traceLines(throwable) {
  const lines = linesOf(throwable).map((line) => line.trimEnd()).filter((line) => line !== '');
  const indentation = Math.min(...lines.map((line) => line.search(/\S/)));
  return lines.map((line) => el('span', { class: 'log-trace-line' + (/^\s+at /.test(line) ? ' at' : '') },
      line.slice(indentation).trimStart() + '\n'));
}

/** The record as text: a message the way the log has it, a request with the name of each value. */
function recordText(kind, record) {
  if (!missing(record.raw)) return record.raw;
  if (kind === 'log') {
    const line = [record.time, record.level, record.thread ? '[' + record.thread + ']' : null, record.source,
      record.message].filter((part) => !missing(part)).join(' ');
    return [line, ...(record.throwable ? linesOf(record.throwable) : [])].join('\n');
  }
  return [requestLine(record), ...Object.keys(record).filter((field) => !hidden(record, field))
      .map((field) => nameOf(field) + ': ' + valueOf(record, field))].filter(Boolean).join('\n');
}

/** Whether a field is not in the list of the values of a record: it has none, or is shown as text above the list. */
function hidden(record, field) {
  return missing(record[field]) || REQUEST.includes(field)
      || ['message', 'raw', 'throwable', 'position', 'logicalUserName'].includes(field);
}

/**
 * Show all of a record in a drawer.
 *
 * @param {string} kind 'log' or 'access'
 * @param {object} record the record
 * @param {object} values the number of each level, by its name
 * @param {function|null} onAround show what is before and after the record in the file
 */
function showRecord(kind, record, values, onAround) {
  const text = (content) => el('pre', { class: 'block whole' }, content);
  const main = kind === 'log' ? record.message : requestLine(record);
  const mark = { level: () => levelMark(record.level, values), statusCode: () => statusMark(record.statusCode) };
  const around = onAround ? el('button', { type: 'button', class: 'btn', onclick: () => { close(); onAround(); } },
      t(kind === 'log' ? 'manager2.ui.logviewer.around.messages' : 'manager2.ui.logviewer.around.requests')) : null;
  const list = el('dl', { class: 'kv log-values' }, Object.keys(record).filter((field) => !hidden(record, field))
      .map((field) => [el('dt', {}, nameOf(field)),
        el('dd', {}, mark[field] ? mark[field]() : valueOf(record, field))]));
  const close = drawer({
    wide: true,
    title: t(kind === 'log' ? 'manager2.ui.logviewer.record.message' : 'manager2.ui.logviewer.record.request'),
    content: [
      missing(main) ? null : text(main),
      missing(record.raw) ? null : text(record.raw),
      list,
      el('div', { class: 'log-record-actions' }, copyButton(() => recordText(kind, record)), around),
      record.throwable
          ? [el('h3', {}, nameOf('throwable')), text(traceLines(record.throwable))] : null,
    ],
  });
}

// ============================ Controls =================================

function select(options, value, onChange) {
  const node = el('select', {}, options.map((option) => el('option', { value: option.value }, option.label)));
  node.value = value;
  node.addEventListener('change', () => onChange(node.value));
  return node;
}

function textInput(placeholder, onInput, initial) {
  const node = el('input', { type: 'text', placeholder, autocomplete: 'off' });
  node.value = initial || '';
  let timer = 0;
  node.addEventListener('input', () => {
    clearTimeout(timer);
    timer = setTimeout(() => onInput(node.value.trim()), 300);
  });
  return node;
}

function counted(label, count) {
  return count ? label + ' (' + whole(count) + ')' : label;
}

/** The levels to choose from: each stands for itself and for what is more severe. */
function levelOptions(levels, total, chosen) {
  const options = [];
  levels.forEach((level, at) => {
    // Everything is what the first choice is for.
    if (level.atLeast === total && level.name !== chosen) return;
    options.push({ value: level.name, label: counted(
        at === 0 || level.atLeast === undefined ? level.name : t('manager2.ui.logconfig.messages.above', level.name),
        level.atLeast === undefined ? level.count : level.atLeast) });
  });
  return withChosen([{ value: '', label: t('manager2.ui.logviewer.allMessages') }, ...options], chosen);
}

function statusOptions(counts, chosen) {
  const errors = (counts['4xx'] || 0) + (counts['5xx'] || 0);
  const options = [{ value: '', label: t('manager2.ui.common.all') },
    { value: 'errors', label: counted(t('manager2.ui.logviewer.errors'), errors) }];
  for (const name of ['5xx', '4xx', '3xx', '2xx', '1xx']) {
    if (counts[name]) options.push({ value: name, label: counted(name, counts[name]) });
  }
  return withChosen(options, chosen);
}

/** What is filtered by is there to choose also when nothing in the file has it: that is why nothing is shown. */
function withChosen(options, chosen) {
  return !chosen || options.some((option) => option.value === chosen)
      ? options : [...options, { value: chosen, label: chosen }];
}

// ============================ Files ====================================

/** What a log is of: the text before the date, and before "_access_log" for an access log. */
function groupOf(kind, name) {
  return kind === 'log' ? name.split('.')[0] : name.split(/[._-]?access_log/)[0];
}

function groupName(kind, group) {
  if (kind === 'access') return group || '-';
  if (group === 'catalina') return t('manager2.ui.logviewer.group.server');
  if (group === 'localhost') return t('manager2.ui.logviewer.group.applications');
  return group;
}

/**
 * The file to begin with: the log of the server, whichever file was written to last. That was the log of the
 * applications one time and the log of the server another time.
 */
function firstFile(kind, files) {
  const server = files.filter((file) => groupOf(kind, file.name) === 'catalina');
  // catalina.out has the same messages and whatever else was printed to the console, of all days
  return (server.find((file) => !file.name.endsWith('.out')) || server[0] || files[0]).name;
}

function fileOptions(kind, files) {
  const option = (file) => el('option', { value: file.name },
      // The format where it is not the usual one: next to every name it only cut the names off.
      file.name + (file.format && file.format !== 'text' ? ' (' + file.format + ')' : ''));
  const groups = new Map();
  for (const file of files) {
    const group = groupOf(kind, file.name);
    groups.set(group, [...(groups.get(group) || []), file]);
  }
  if (groups.size < 2) return files.map(option);
  const known = ['catalina', 'localhost'];
  const place = (group) => (known.includes(group) ? known.indexOf(group) : known.length);
  return Array.from(groups).sort((a, b) => place(a[0]) - place(b[0]))
      .map(([group, members]) => el('optgroup', { label: groupName(kind, group) }, members.map(option)));
}

// ============================ The page =================================

/**
 * Show the log files or the access log files: which file, the filters and the records.
 *
 * @param {HTMLElement} container
 * @param {object} opts { kind: 'log'|'access', listUrl, fileUrl }
 */
export async function logView(container, opts) {
  const kind = opts.kind;

  const controls = el('div', { class: 'card log-controls of-' + kind });
  // The line that says how much is shown. It changes when a filter does, and a screen reader reads it then
  // (role="status"): the table changed without a word for who does not see it.
  const summary = el('span', { role: 'status' });
  const back = el('button', { type: 'button', class: 'btn btn-sm', hidden: true, onclick: () => leaveAround() },
      t('manager2.ui.logviewer.back'));
  const clearButton = el('button', { type: 'button', class: 'btn btn-sm', hidden: true, onclick: () => {
    state.filters = {};
    filtersBuiltFor = null;
    // The button goes away with the filters, and the keyboard would be nowhere.
    fileSelect.focus();
    return loadFile();
  } }, t('manager2.ui.logviewer.clearFilters'));
  const statusLine = el('div', { class: 'log-status' }, summary, back, clearButton);
  const remarks = el('div', { class: 'log-remarks' });
  const result = el('div', { class: 'card log-result' });
  container.append(controls, statusLine, remarks, result);

  const state = {
    files: [],
    file: null,
    filters: {},
    // The place of the record that is looked at with the ones around it, or null
    around: null,
    records: [],
    data: null,
  };
  // The table of the records, and the names of its columns
  let rows = null;
  // A link to the page can name the file and the level or the status to begin with.
  const asked = new URLSearchParams(window.location.search);
  if (asked.has('file')) state.file = asked.get('file');
  if (asked.has('level') && kind === 'log') state.filters.level = asked.get('level');
  if (asked.has('status') && kind === 'access') state.filters.status = asked.get('status');

  // The number of the last request for a file. The answer to an older request is not shown: what was chosen
  // since is what the page is waiting for.
  let requested = 0;
  // What the filter controls were last built from (see buildFilters).
  let filtersBuiltFor = null;

  // ---- controls ----

  const fileSelect = el('select', {});
  const refreshButton = iconButton('refresh', t('manager2.ui.common.refresh'), () => loadList());
  const downloadButton = iconButton('download', t('manager2.ui.common.download'), () => download());
  downloadButton.disabled = true;
  const filterHolder = el('div', { class: 'log-filters' });

  // The whole file, as it is. A link that is there for a moment only keeps the page where it is: the server answers
  // with Content-Disposition: attachment, and the browser saves the file.
  async function download() {
    if (!state.file) return;
    // The browser follows the link by itself and saves whatever comes back under the name of the log: once the
    // session had ended, that was the login page. So the server is asked for the list of files first, the way
    // every other request is made, and that way leads to the login when nobody is signed in.
    try {
      await api('GET', opts.listUrl);
    } catch (err) {
      toast(err.message, 'error');
      return;
    }
    const path = kind === 'log' ? '/api/logs/download' : '/api/access-log/download';
    const a = el('a', { href: BASE + path + '?name=' + encodeURIComponent(state.file), download: state.file });
    document.body.append(a);
    a.click();
    a.remove();
  }

  fileSelect.addEventListener('change', () => {
    state.file = fileSelect.value;
    state.around = null;
    // What was looked for is looked for in the other file as well, unless that has nothing to look at for it: the
    // filter would be at work without being seen.
    if (kind === 'access') {
      const fields = (state.files.find((file) => file.name === state.file) || {}).fields || [];
      const needs = { method: ['method', 'request'], status: ['statusCode'], user: ['user'], session: ['sessionId'] };
      for (const [name, candidates] of Object.entries(needs)) {
        if (!candidates.some((field) => fields.includes(field))) delete state.filters[name];
      }
    }
    loadFile();
  });

  controls.append(
      el('div', { class: 'field log-field-file' }, labelled(t('manager2.ui.logviewer.file'), fileSelect)),
      el('div', { class: 'log-btns' }, refreshButton, downloadButton),
      filterHolder);

  function setFilter(name, value) {
    state.filters[name] = value;
    return loadFile();
  }

  // The filters of the file that is shown. They keep their values when they are built again.
  function buildFilters(fields, data) {
    // The controls depend on the file: on its fields, and on the levels, methods and status counts found in it.
    // While these stay the same the controls are left as they are. Built anew for every answer, the box that is
    // being typed into would be replaced by another one after each pause, and the keyboard would be talking to
    // nothing.
    const own = kind === 'access' && (data.own > 0 || Boolean(state.filters.own));
    const builtFor = JSON.stringify([state.file, fields, data.levels || null, data.methods || null,
      data.statusClasses || null, own]);
    if (builtFor === filtersBuiltFor) return;
    filtersBuiltFor = builtFor;
    // When they do have to be built anew, the control that has the focus gets it back.
    const place = focusPlace(filterHolder);
    clear(filterHolder);
    const chosen = state.filters;
    const add = (label, control, more = '') => {
      filterHolder.append(el('div', { class: 'field' + more }, labelled(label, control)));
    };
    const has = (...names) => names.some((name) => fields.includes(name));

    if (kind === 'log' && (data.levels || []).length > 0) {
      add(t('manager2.ui.logviewer.severity'), select(levelOptions(data.levels, data.total, chosen.level),
          chosen.level || '', (v) => setFilter('level', v)), ' log-field-choice');
    }
    if (kind === 'access' && has('statusCode')) {
      add(nameOf('statusCode'), select(statusOptions(data.statusClasses || {}, chosen.status), chosen.status || '',
          (v) => setFilter('status', v)), ' log-field-choice');
    }
    if (kind === 'access' && has('method', 'request')) {
      const methods = (data.methods || []).map((method) => ({ value: method.name, label: method.name }));
      add(nameOf('method'), select(withChosen([{ value: '', label: t('manager2.ui.common.all') }, ...methods],
          chosen.method), chosen.method || '', (v) => setFilter('method', v)), ' log-field-method');
    }
    if (kind === 'access' && has('user')) {
      add(nameOf('user'), textInput(t('manager2.ui.logviewer.filterByUser'), (v) => setFilter('user', v), chosen.user));
    }
    if (kind === 'access' && has('sessionId')) {
      add(t('manager2.ui.logviewer.sessionId'), textInput(t('manager2.ui.logviewer.filterBySessionId'),
          (v) => setFilter('session', v), chosen.session));
    }
    add(t('manager2.ui.logviewer.search'), textInput(t('manager2.ui.logviewer.searchPlaceholder'),
        (v) => setFilter('search', v), chosen.search), ' log-field-search');
    if (own) {
      const box = el('input', { type: 'checkbox', onchange: () => setFilter('own', box.checked ? 'false' : '') });
      box.checked = Boolean(chosen.own);
      filterHolder.append(el('label', { class: 'check log-own' }, box, t('manager2.ui.logviewer.hideOwn')));
    }
    focusAgain(filterHolder, place);
  }

  // ---- what is shown ----

  function number(n) {
    if (n === 1) return t(kind === 'log' ? 'manager2.ui.logviewer.messages.one' : 'manager2.ui.logviewer.requests.one');
    return t(kind === 'log' ? 'manager2.ui.logviewer.messages' : 'manager2.ui.logviewer.requests', whole(n));
  }

  /** How much is shown, each number once: what was found only where a filter leaves something out. */
  function summaryOf(data, shown) {
    if (state.around !== null) return t('manager2.ui.logviewer.aroundTheMarked', number(shown));
    if (data.matched !== data.total) {
      return shown < data.matched
          ? t('manager2.ui.logviewer.summaryNewestMatching', whole(shown), whole(data.matched), number(data.total))
          : t('manager2.ui.logviewer.summaryMatching', whole(data.matched), number(data.total));
    }
    return shown < data.total ? t('manager2.ui.logviewer.summaryNewest', whole(shown), number(data.total))
        : number(data.total);
  }

  function filtered() {
    return Object.values(state.filters).some((value) => value);
  }

  // The identd field (%l) is always "-": nothing has answered that question for decades.
  function fieldsOf(data) {
    return (data.fields || []).filter((field) => field !== 'logicalUserName');
  }

  /** What is above the records: the filters, how much is shown, and what there is to say about the file. */
  function showHead() {
    const { data, records } = state;
    const looking = state.around !== null;
    filterHolder.hidden = looking;
    if (!looking) buildFilters(fieldsOf(data), data);
    summary.textContent = summaryOf(data, records.length);
    back.hidden = !looking;
    clearButton.hidden = looking || !filtered();

    clear(remarks);
    if (data.patternProblem) remarks.append(notice('warn', data.patternProblem));
    if (data.unparsed > 0 && !data.patternProblem) {
      remarks.append(el('p', {}, t('manager2.ui.logviewer.unread', whole(data.unparsed))));
    }
    if (data.truncated) remarks.append(el('p', {}, t('manager2.ui.logviewer.truncated', formatBytes(data.readBytes))));
  }

  function columnsNow() {
    const values = Object.fromEntries((state.data.levels || []).map((level) => [level.name, level.value]));
    return { values, columns: columnsOf(kind, fieldsOf(state.data), state.records, values) };
  }

  const keysOf = (columns) => columns.map((column) => column.key).join(' ');

  function show() {
    const { data, records } = state;
    const looking = state.around !== null;
    showHead();
    clear(result);
    if (records.length === 0) {
      result.append(el('div', { class: 'empty' },
          t(data.total === 0 && !filtered() ? 'manager2.ui.logviewer.emptyFile' : 'manager2.ui.logviewer.noMatches')));
      return;
    }
    const { values, columns } = columnsNow();
    rows = growingTable({
      columns,
      rows: records,
      rowKey: (record) => record.position,
      group: (record) => whenOf(record).day,
      marked: (record) => record.position === state.around,
      // What is around a record is next to it already when nothing is left out.
      onRowClick: (record) => showRecord(kind, record, values,
          filtered() && !looking ? () => showAround(record.position) : null),
    });
    rows.columns = keysOf(columns);
    rows.node.classList.add('log-table');
    result.append(rows.node, older);
    showOlder();
  }

  // The older ones come by themselves before the end of the table is seen. The button is for when that has failed.
  const olderButton = el('button', { type: 'button', class: 'btn', onclick: () => loadOlder(true) });
  const older = el('div', { class: 'log-older' }, olderButton);
  const nearEnd = new IntersectionObserver((entries) => {
    if (entries.some((entry) => entry.isIntersecting)) loadOlder();
  }, { root: container.closest('.content'), rootMargin: '0px 0px 1000px' });
  pageEnd().addEventListener('abort', () => nearEnd.disconnect());

  function showOlder() {
    nearEnd.disconnect();
    older.hidden = state.around !== null || !(state.data.older > 0);
    if (older.hidden) return;
    olderButton.textContent = t('manager2.ui.logviewer.older', whole(state.data.older));
    // Looked at anew: when the end is still in view, there is room for more.
    nearEnd.observe(older);
  }

  /** Bring a record into view, with the keyboard on it. */
  function goTo(position) {
    const row = result.querySelector('[data-row="' + position + '"]');
    if (!row) return;
    row.scrollIntoView({ block: 'center', behavior: 'instant' });
    row.querySelector('[role="button"]').focus({ preventScroll: true });
  }

  function showAround(position) {
    state.around = position;
    return loadFile(position);
  }

  function leaveAround() {
    const position = state.around;
    state.around = null;
    return loadFile(position);
  }

  // ---- loading ----

  function failed(err) {
    summary.textContent = '';
    back.hidden = true;
    clearButton.hidden = !filtered();
    clear(remarks);
    clear(result);
    result.append(el('div', { class: 'empty', role: 'alert' }, marked(err.message)));
  }

  async function loadList() {
    let data;
    try {
      data = await api('GET', opts.listUrl);
    } catch (err) {
      failed(err);
      return;
    }
    state.files = data.logs || [];
    clear(fileSelect);
    fileSelect.disabled = state.files.length === 0;
    downloadButton.disabled = state.files.length === 0;
    if (state.files.length === 0) {
      fileSelect.append(el('option', { value: '' }, t('manager2.ui.logviewer.noFiles')));
      failed(new Error(t(kind === 'log'
          ? 'manager2.ui.logviewer.noLogFiles' : 'manager2.ui.logviewer.noAccessLogFiles')));
      return;
    }
    fileSelect.append(...fileOptions(kind, state.files));
    // The same file as before when it is still there.
    if (!state.files.some((file) => file.name === state.file)) {
      state.file = firstFile(kind, state.files);
      state.around = null;
    }
    fileSelect.value = state.file;
    await loadFile();
  }

  /**
   * Ask for records of the file. The answer is null when it is not wanted any more, or when there was none.
   *
   * @param {object} params which ones
   * @param {function} onError what to do when there is no answer
   */
  async function ask(params, onError) {
    // A request that is made while another one runs is not dropped: it is the one that counts, and the answer
    // to the older one is.
    const mine = ++requested;
    let data = null;
    try {
      data = await api('GET', opts.fileUrl + '?' + new URLSearchParams({ name: state.file, ...params }));
    } catch (err) {
      if (mine === requested) onError(err);
    }
    return mine === requested ? data : null;
  }

  function chosenFilters() {
    return Object.fromEntries(Object.entries(state.filters).filter(([, value]) => value));
  }

  async function loadFile(position = null) {
    if (!state.file) return;
    // What is shown stays until there is something else to show. Emptied at every letter that is typed into the
    // search, the table flickered and the page jumped.
    result.setAttribute('aria-busy', 'true');
    if (!result.firstChild) {
      result.append(el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
    }
    const mine = requested + 1;
    const data = await ask(state.around !== null ? { lines: AROUND, around: state.around }
        : { lines: PAGE, ...chosenFilters() }, failed);
    if (mine === requested) result.removeAttribute('aria-busy');
    if (!data) return;
    state.data = data;
    state.records = data.records || [];
    show();
    if (position !== null) goTo(position);
  }

  // The number of the request for older ones that is on its way, and whether the button was used for it
  let olderAsked = 0;
  let pressed = false;

  async function loadOlder(byButton = false) {
    // What was asked for after a change of the filters is the answer that counts, and not the rest of what is shown.
    if (result.hasAttribute('aria-busy')) return;
    pressed = pressed || byButton;
    if (olderAsked === requested) return;
    olderAsked = requested + 1;
    const last = state.records[state.records.length - 1];
    // The rows that are there stay when there is no answer, and the button is there to ask again.
    const data = await ask({ lines: PAGE, ...chosenFilters(), before: last.position }, (err) => {
      nearEnd.disconnect();
      toast(err.message, 'error');
    });
    const wasPressed = pressed;
    olderAsked = 0;
    pressed = false;
    if (!data) return;
    const added = data.records || [];
    state.data = data;
    state.records = state.records.concat(added);
    const onButton = wasPressed || (document.activeElement === olderButton && !(data.older > 0));
    if (keysOf(columnsNow().columns) === rows.columns) {
      showHead();
      rows.add(added);
      showOlder();
    } else {
      // One of the new ones has a value that none had before, and the table gets a column for it.
      const place = focusPlace(result);
      show();
      focusAgain(result, place);
    }
    // The button has moved on to the end of the new rows, or is gone: the keyboard goes on with the first of them.
    // It is not moved for rows that came by themselves.
    const next = onButton && added.length > 0
        ? result.querySelector('[data-row="' + added[0].position + '"] [role="button"]') : null;
    if (next) next.focus({ preventScroll: true });
  }

  await loadList();
}
