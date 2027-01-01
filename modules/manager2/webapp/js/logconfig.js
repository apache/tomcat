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

// Logging configuration tab of the Logs page: the levels of the loggers of the running server, the settings of the log
// files, and the text of conf/logging.properties for what the two do not cover.

import { api } from './api.js';
import { el, clear, table, toast, confirm, notice, focusPlace, focusAgain, busy, said,
    numberField } from './ui.js';
import { fileEditor } from './fileeditor.js';
import { t } from './i18n.js';
import { askBeforeLeaving } from './page.js';

const LEVELS = ['SEVERE', 'WARNING', 'INFO', 'CONFIG', 'FINE', 'FINER', 'FINEST', 'ALL', 'OFF'];

// The formats that can be chosen. A log file can have another one, which is then a choice as well.
const FORMATS = {
  'org.apache.juli.OneLineFormatter': 'manager2.ui.logconfig.format.text',
  'org.apache.juli.JsonFormatter': 'manager2.ui.logconfig.format.json',
};

// What a log file takes, in words. Every other level is "and above".
const MESSAGES = {
  ALL: 'manager2.ui.logconfig.messages.all',
  SEVERE: 'manager2.ui.logconfig.messages.only',
  OFF: 'manager2.ui.logconfig.messages.none',
};

// How many loggers a search lists.
const FOUND_MAX = 50;

// The loggers that Tomcat names after a host and after an application.
const CONTAINER = /^org\.apache\.catalina\.core\.ContainerBase\.\[[^\]]+\]\.\[([^\]]+)\](?:\.\[([^\]]+)\])?$/;

export async function logConfigPanel(container) {
  // What the server has said last, and what was changed on the page since and not sent: by the id of the log file, the
  // settings that are different.
  const state = { data: null, find: '', edits: {} };
  const isEdited = () => Object.keys(state.edits).length > 0;
  askBeforeLeaving(isEdited);

  const noteHolder = el('div', {});
  const levelHolder = el('div', {});
  const levelState = el('div', { role: 'status' });
  const logHolder = el('div', {});
  container.append(noteHolder);

  // ---------------- Log levels ----------------
  const find = el('input', {
    type: 'text', class: 'logger-find', autocomplete: 'off', placeholder: t('manager2.ui.logconfig.find'),
    'aria-label': t('manager2.ui.logconfig.find'),
  });
  find.addEventListener('input', () => { state.find = find.value.trim(); drawLevels(); });
  container.append(el('div', { class: 'card' },
      el('div', { class: 'card-title-row' }, el('h2', {}, t('manager2.ui.logconfig.levels')), find),
      el('p', { class: 'muted' }, t('manager2.ui.logconfig.levelsHelp')),
      levelHolder, levelState));

  function drawLevels() {
    const place = focusPlace(levelHolder);
    // The root logger is the first of the list. After it the ones that the page has words for, then the others.
    const all = state.data.loggers.filter((l) => labelOf(l.name)).concat(state.data.loggers.filter((l) => !labelOf(l.name)));
    const wanted = state.find.toLowerCase();
    // Without a search the ones that have a level of their own: hundreds of others only pass theirs on.
    let rows = wanted === '' ? all.filter((l) => l.level !== null || l.unsaved)
        : all.filter((l) => l.name.toLowerCase().includes(wanted) || (labelOf(l.name) || '').toLowerCase().includes(wanted));
    const found = rows.length;
    rows = rows.slice(0, FOUND_MAX);
    // A logger that no class has asked for yet can be given a level as well. Its name has to be typed in full.
    if (/^[\w$-]+(\.[\w$-]+)+$/.test(state.find) && !all.some((l) => l.name === state.find)) {
      rows.push({ name: state.find, level: null, inherited: null, used: false, unsaved: false });
    }
    clear(levelHolder);
    levelHolder.append(table({
      columns: [
        { key: 'name', label: t('manager2.ui.logconfig.col.logger'), wide: true, render: loggerName },
        { key: 'level', label: t('manager2.ui.logconfig.col.level'), render: levelChoice },
      ],
      rows,
      rowKey: (l) => l.name,
      empty: t('manager2.ui.logconfig.noLogger'),
      stackable: true,
    }));
    if (found > FOUND_MAX) {
      levelHolder.append(el('p', { class: 'hint' }, t('manager2.ui.logconfig.found', FOUND_MAX, found)));
    }
    focusAgain(levelHolder, place);
  }

  function drawUnsaved() {
    const place = focusPlace(levelState);
    clear(levelState);
    if (!state.data.loggers.some((l) => l.unsaved)) return;
    // The two buttons are gone once they have done their work. The keyboard goes on at the search.
    const run = (button, url) => busy(button, () => send(url, {})).then(() => {
      if (!button.isConnected && document.activeElement === document.body) find.focus({ preventScroll: true });
    });
    const save = el('button', { type: 'button', class: 'btn btn-sm btn-primary' }, t('manager2.ui.logconfig.saveLevels'));
    save.addEventListener('click', () => run(save, '/api/logs/config/levels'));
    const undo = el('button', { type: 'button', class: 'btn btn-sm' }, t('manager2.ui.logconfig.undoLevels'));
    undo.addEventListener('click', () => run(undo, '/api/logs/config/apply'));
    const bar = notice('warn', t('manager2.ui.logconfig.unsaved'));
    bar.classList.add('with-actions');
    // Only the log manager of Tomcat can be told to read its file again.
    bar.append(el('div', { class: 'log-btns' }, save, state.data.liveApply ? undo : null));
    levelState.append(bar);
    focusAgain(levelState, place);
  }

  function loggerName(logger) {
    const label = labelOf(logger.name);
    return el('div', { class: 'logger-name' },
        label ? el('span', {}, label) : el('code', {}, logger.name),
        logger.name === '' ? el('span', { class: 'hint' }, t('manager2.ui.logconfig.rootHelp')) : null,
        logger.unsaved ? el('span', { class: 'badge warn' }, t('manager2.ui.logconfig.notSaved')) : null,
        logger.used ? null : el('span', { class: 'hint' }, t('manager2.ui.logconfig.notUsed')));
  }

  // The number of the last choice: the answers to the ones before it are not drawn.
  let chosen = 0;

  function levelChoice(logger) {
    // The levels of others that the page does not offer: a number, or one that a library has made
    const known = logger.level !== null && !LEVELS.includes(logger.level) ? [logger.level] : [];
    const options = known.concat(LEVELS).map((l) => el('option', { value: l }, l));
    // The root logger has nobody to take a level from.
    if (logger.name !== '') {
      options.unshift(el('option', { value: 'INHERIT' }, logger.inherited
          ? t('manager2.ui.logconfig.inherited', logger.inherited) : t('manager2.ui.logconfig.inherit')));
    }
    const select = el('select', { 'aria-label': t('manager2.ui.logconfig.levelOf', labelOf(logger.name) || logger.name) },
        options);
    select.value = logger.level || 'INHERIT';
    select.addEventListener('change', async () => {
      const mine = ++chosen;
      try {
        await api('POST', '/api/logs/config/level', { name: logger.name, level: select.value });
      } catch (err) {
        toast(err.message, 'error');
      }
      if (mine === chosen) await loadLevels();
    });
    return select;
  }

  // ---------------- Log files ----------------
  const applyLogs = el('button', { type: 'button', class: 'btn btn-primary' }, t('manager2.ui.logconfig.applyLogs'));
  applyLogs.addEventListener('click', () => busy(applyLogs, sendLogs).finally(showEdits));
  const logCard = el('div', { class: 'card' },
      el('h2', {}, t('manager2.ui.logconfig.logs')),
      el('p', { class: 'muted' }, t('manager2.ui.logconfig.logsHelp')),
      logHolder, el('div', { class: 'card-foot' }, applyLogs));
  container.append(logCard);

  function drawLogs() {
    clear(logHolder);
    logHolder.append(table({
      columns: [
        { key: 'name', label: t('manager2.ui.logconfig.col.log'), render: (log) => el('strong', {}, logName(log)) },
        { key: 'level', label: t('manager2.ui.logconfig.col.messages'), render: (log) => logLevel(log) },
        { key: 'days', label: t('manager2.ui.logconfig.col.days'), render: (log) => (log.dated ? logDays(log) : '-') },
        { key: 'format', label: t('manager2.ui.logconfig.col.format'), render: (log) => logFormat(log) },
      ],
      rows: state.data.logs,
      rowKey: (log) => log.id,
      empty: t('manager2.ui.logconfig.noLogs'),
      stackable: true,
    }));
    showEdits();
  }

  // A setting of a log file as the page has it: changed here, or else as the server has it.
  function now(log, name) {
    const edits = state.edits[log.id] || {};
    return name in edits ? edits[name] : log[name];
  }

  function edit(log, name, value) {
    const edits = state.edits[log.id] || (state.edits[log.id] = {});
    if (value === log[name]) delete edits[name];
    else edits[name] = value;
    if (Object.keys(edits).length === 0) delete state.edits[log.id];
    showEdits();
  }

  function showEdits() {
    applyLogs.disabled = !isEdited();
  }

  function choice(log, name, options, label) {
    const select = el('select', { 'aria-label': label + ', ' + logName(log) },
        options.map((o) => el('option', { value: o.value }, o.label)));
    select.value = now(log, name);
    select.addEventListener('change', () => edit(log, name, select.value));
    return select;
  }

  // The level of a log file is the least that a message needs to get into it. The choices say so in words.
  function logLevel(log) {
    const levels = ['ALL'].concat(LEVELS.filter((l) => l !== 'ALL'));
    if (!levels.includes(log.level)) levels.unshift(log.level);
    return choice(log, 'level', levels.map((l) => ({
      value: l, label: t(MESSAGES[l] || 'manager2.ui.logconfig.messages.above', l),
    })), t('manager2.ui.logconfig.col.messages'));
  }

  function logFormat(log) {
    const options = Object.entries(FORMATS).map(([value, key]) => ({ value, label: t(key) }));
    if (!(log.format in FORMATS)) {
      options.unshift({ value: log.format, label: log.format.substring(log.format.lastIndexOf('.') + 1) });
    }
    return choice(log, 'format', options, t('manager2.ui.logconfig.col.format'));
  }

  function logDays(log) {
    const input = el('input', {
      type: 'text', class: 'log-days', autocomplete: 'off', placeholder: t('manager2.ui.logconfig.forever'),
      'aria-label': t('manager2.ui.logconfig.col.days') + ', ' + logName(log), dataset: { id: log.id },
    });
    const days = now(log, 'days');
    input.value = days === null ? '' : String(days);
    input.addEventListener('input', () => {
      const typed = input.value.trim();
      // What is no number stays as it was typed, and is refused when the changes are applied.
      edit(log, 'days', typed === '' ? null : /^[1-9]\d{0,4}$/.test(typed) ? Number(typed) : typed);
      input.removeAttribute('aria-invalid');
    });
    return numberField(input, { name: input.getAttribute('aria-label'), min: 1, max: 99999, first: 90 });
  }

  async function sendLogs() {
    const changed = state.data.logs.filter((log) => state.edits[log.id]);
    const wrong = changed.find((log) => typeof now(log, 'days') === 'string');
    if (wrong) {
      const input = Array.from(logHolder.querySelectorAll('.log-days')).find((i) => i.dataset.id === wrong.id);
      input.setAttribute('aria-invalid', 'true');
      input.focus();
      toast(t('manager2.ui.logconfig.daysWrong'), 'error');
      return;
    }
    // Fewer days than before: the older files are deleted as soon as the change is in use, and that is for good.
    const shorter = changed.filter((log) => now(log, 'days') !== null && now(log, 'days') !== log.days
        && (log.days === null || now(log, 'days') < log.days));
    if (shorter.length > 0) {
      const ok = await confirm({
        title: t('manager2.ui.logconfig.deleteTitle'),
        message: el('div', { class: 'dialog-text' }, shorter.map((log) =>
            el('p', {}, said('manager2.ui.logconfig.deleteOld', logName(log), now(log, 'days'))))),
        confirmLabel: t('manager2.ui.logconfig.deleteConfirm'),
        danger: true,
      });
      if (!ok) return;
    }
    const logs = changed.map((log) => Object.assign({ id: log.id }, state.edits[log.id]));
    await send('/api/logs/config/logs', { logs, modified: state.data.file.modified }, () => { state.edits = {}; });
  }

  // ---------------- The text of the file ----------------
  const editor = fileEditor({
    title: t('manager2.ui.logconfig.text'),
    help: t('manager2.ui.logconfig.textHelp'),
    saveLabel: t('manager2.ui.logconfig.saveText'),
    save: (text, modified, done) => send('/api/logs/config/file', { text, modified, apply: true }, done),
  });
  container.append(editor.node);

  // ---------------- What the server has ----------------
  /**
   * Send a change, and show what the server has afterwards.
   *
   * @param {string} url the address
   * @param {object} body what to send
   * @param {function} done what to do on the page when the server has taken it
   */
  async function send(url, body, done = () => {}) {
    try {
      const res = await api('POST', url, body);
      done();
      toast(res.message, 'ok');
    } catch (err) {
      toast(err.message, 'error');
      // Somebody else has changed the file. What it says now is shown, and what was typed here is still there.
      if (err.code !== 'FILE_CHANGED') return;
    }
    await load();
  }

  async function load() {
    try {
      state.data = await api('GET', '/api/logs/config');
    } catch (err) {
      toast(err.message, 'error');
      return;
    }
    clear(noteHolder);
    if (!state.data.file.exists) {
      noteHolder.append(notice('warn', said('manager2.ui.logconfig.fileMissing', state.data.file.path)));
    }
    if (state.data.note) noteHolder.append(notice('info', state.data.note));
    drawLevels();
    drawUnsaved();
    drawLogs();
    editor.show(state.data.file);
  }

  // The levels alone: what was typed for the log files and into the text is left as it is.
  async function loadLevels() {
    try {
      state.data.loggers = (await api('GET', '/api/logs/config')).loggers;
    } catch (err) {
      toast(err.message, 'error');
      return;
    }
    drawLevels();
    drawUnsaved();
  }

  await load();
}

/**
 * What a logger is for, in words, or null when its name is all there is to say.
 */
function labelOf(name) {
  if (name === '') return t('manager2.ui.logconfig.root');
  const [, host, app] = CONTAINER.exec(name) || [];
  if (app) return t('manager2.ui.logconfig.application', app);
  return host ? t('manager2.ui.logconfig.host', host) : null;
}

function logName(log) {
  if (log.type === 'console') return t('manager2.ui.logconfig.console');
  // "catalina." is the beginning of the names of the files, and a class name is long.
  return log.type === 'file' ? log.name.replace(/[._-]+$/, '') || log.id : log.name.substring(log.name.lastIndexOf('.') + 1);
}
