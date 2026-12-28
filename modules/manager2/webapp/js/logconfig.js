/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { api, get, isAuthError } from './api.js';
import {
  el, clear, table, toast, confirm, focusPlace, focusAgain, busy,
} from './ui.js';
import { shortClassName } from './format.js';
import { setLeaveGuard } from './router.js';
import { t } from './i18n.js';

const LEVEL_NAMES = ['OFF', 'SEVERE', 'WARNING', 'INFO', 'CONFIG', 'FINE', 'FINER', 'FINEST', 'ALL'];

function lifecycleActive(lifecycle) {
  if (!lifecycle) return true;
  if (typeof lifecycle.active === 'function') return lifecycle.active();
  return !lifecycle.signal || !lifecycle.signal.aborted;
}

function requestOptions(lifecycle) {
  return lifecycle && lifecycle.signal ? { signal: lifecycle.signal } : {};
}

function errorText(error) {
  return error && error.message ? error.message : String(error);
}

function ignoredError(error, active) {
  return !active() || isAuthError(error) || Boolean(error && error.name === 'AbortError');
}

function handlerList(row) {
  const handlers = Array.isArray(row.handlers) ? row.handlers : [];
  if (handlers.length === 0) {
    return el('span', { class: row.useParentHandlers ? 'muted' : null }, row.useParentHandlers ? '-' : '');
  }
  const text = handlers.map((handler) => {
    const className = handler && handler.class ? String(handler.class) : '';
    const level = handler && handler.level ? handler.level : 'ALL';
    return shortClassName(className) + ' [' + level + ']';
  }).join(', ');
  return el('span', { class: 'mono' }, text);
}

/**
 * The logging.properties editor and the live JULI logger table.
 * The optional lifecycle is the fourth argument of the Logs route handler.
 */
export async function logConfigPanel(container, lifecycle = null) {
  let stopped = false;
  if (!lifecycleActive(lifecycle)) return () => {};

  const state = {
    contexts: [],
    context: null,
    loggersAscending: true,
    modified: undefined,
    loaded: false,
    liveApply: true,
    dirty: false,
    saving: false,
  };
  let fileSerial = 0;
  let loggerSerial = 0;
  let editVersion = 0;
  let contextSignature = null;
  let unregisterGuard = () => {};
  const localCleanups = [];
  const active = () => !stopped && lifecycleActive(lifecycle);

  function listen(target, type, callback, options) {
    // Element-local listeners do not need page-lifetime cleanup registrations.
    // This is important for logger rows which are repeatedly replaced.
    target.addEventListener(type, callback, options);
  }

  function cleanup() {
    if (stopped) return;
    stopped = true;
    fileSerial++;
    loggerSerial++;
    unregisterGuard();
    for (const cleanupFn of localCleanups.splice(0)) cleanupFn();
  }

  const card = el('div', { class: 'card log-config' });
  const editor = el('textarea', {
    rows: '16', spellcheck: 'false', class: 'full-width',
    'aria-labelledby': 'logconfig-title',
  });
  const fileMissing = el('div', { class: 'muted', hidden: true },
      t('manager2.ui.logconfig.fileMissing'));
  const saveBtn = el('button', { type: 'button', class: 'btn btn-sm btn-primary' },
      t('manager2.ui.logconfig.save'));
  const applyBtn = el('button', { type: 'button', class: 'btn btn-sm' },
      t('manager2.ui.logconfig.apply'));
  const reloadBtn = el('button', { type: 'button', class: 'btn btn-sm' },
      t('manager2.ui.common.refresh'));
  const noteLine = el('div', { class: 'muted log-note', hidden: true });
  const statusLine = el('div', {
    class: 'muted log-status-line', role: 'status', 'aria-live': 'polite',
  });
  const contextSelect = el('select', { 'aria-labelledby': 'logconfig-loggers' });
  contextSelect.dataset.focusKey = 'logconfig-context';
  const loggerHolder = el('div', {});
  contextSelect.disabled = true;
  saveBtn.disabled = true;
  applyBtn.disabled = true;

  card.append(
      el('h2', { id: 'logconfig-title' }, t('manager2.ui.logconfig.title')),
      el('p', { class: 'muted' }, t('manager2.ui.logconfig.subtitle')),
      fileMissing,
      editor,
      el('div', { class: 'log-btns log-actions' }, saveBtn, applyBtn, reloadBtn),
      noteLine,
      statusLine,
      el('h3', { id: 'logconfig-loggers', class: 'log-subheading' },
          t('manager2.ui.logconfig.loggers')),
      contextSelect,
      loggerHolder);
  container.append(card);
  editor.addEventListener('input', () => {
    state.dirty = true;
    editVersion++;
  });
  unregisterGuard = setLeaveGuard(() => {
    if (!state.dirty) return true;
    return window.confirm(t('manager2.ui.common.unsavedChanges'));
  });
  if (lifecycle && typeof lifecycle.onCleanup === 'function') {
    lifecycle.onCleanup(unregisterGuard);
  }
  const beforeUnload = (event) => {
    if (!state.dirty) return;
    event.preventDefault();
    event.returnValue = '';
  };
  if (lifecycle && typeof lifecycle.listen === 'function') {
    lifecycle.listen(window, 'beforeunload', beforeUnload);
  } else {
    window.addEventListener('beforeunload', beforeUnload);
    localCleanups.push(() => window.removeEventListener('beforeunload', beforeUnload));
  }

  function renderContextOptions() {
    const signature = JSON.stringify(state.contexts.map((context) => context.id));
    if (signature === contextSignature) {
      if (!state.contexts.some((context) => context.id === state.context)) {
        state.context = state.contexts.length > 0 ? state.contexts[0].id : null;
      }
      contextSelect.value = state.context || '';
      return;
    }
    const place = focusPlace(card);
    contextSignature = signature;
    clear(contextSelect);
    if (state.contexts.length === 0) {
      state.context = null;
      contextSelect.disabled = true;
      contextSelect.append(el('option', { value: '' }, t('manager2.ui.common.noData')));
      if (place) focusAgain(card, place);
      return;
    }
    contextSelect.disabled = false;
    for (const context of state.contexts) {
      contextSelect.append(el('option', { value: context.id },
          t('manager2.ui.logconfig.context.' + context.id)));
    }
    if (!state.contexts.some((context) => context.id === state.context)) {
      state.context = state.contexts[0].id;
    }
    contextSelect.value = state.context || '';
    if (place) focusAgain(card, place);
  }

  function renderLoggers() {
    const place = focusPlace(loggerHolder);
    clear(loggerHolder);
    const context = state.contexts.find((candidate) => candidate.id === state.context);
    if (!context) {
      if (place) focusAgain(loggerHolder, place);
      return;
    }
    const source = Array.isArray(context.loggers) ? context.loggers : [];
    const rows = source.filter(Boolean).map((logger) => Object.assign({}, logger, {
      contextId: context.id,
    }));
    if (!state.loggersAscending) rows.reverse();
    loggerHolder.append(table({
      columns: [
        {
          key: 'name', label: t('manager2.ui.logconfig.col.logger'), sortable: true,
          render: (row) => row.name === '' ? t('manager2.ui.logconfig.root') : row.name,
        },
        {
          key: 'level', label: t('manager2.ui.logconfig.col.level'),
          render: (row) => levelEditor(row),
        },
        {
          key: 'effectiveLevel', label: t('manager2.ui.logconfig.col.effectiveLevel'),
          render: (row) => row.effectiveLevel || '-',
        },
        {
          key: 'handlers', label: t('manager2.ui.logconfig.col.handlers'), wide: true,
          render: handlerList,
        },
      ],
      rows,
      rowKey: (row) => row.name,
      sortKey: 'name',
      sortAsc: state.loggersAscending,
      onSort: () => {
        state.loggersAscending = !state.loggersAscending;
        renderLoggers();
      },
    }));
    if (place) focusAgain(loggerHolder, place);
  }

  function levelEditor(row) {
    const name = typeof row.name === 'string' ? row.name : '';
    if (name === '') return el('span', { class: 'muted' }, row.level || '-');
    const options = [{ value: 'INHERIT', label: t('manager2.ui.logconfig.inherit') }]
        .concat(LEVEL_NAMES.map((level) => ({ value: level, label: level })));
    const select = el('select', { 'aria-label': t('manager2.ui.logconfig.levelOf', name) },
        options.map((option) => el('option', { value: option.value }, option.label)));
    select.value = row.level || 'INHERIT';
    const setBtn = el('button', { type: 'button', class: 'btn btn-sm' },
        t('manager2.ui.logconfig.set'));
    listen(setBtn, 'click', async () => {
      const place = focusPlace(loggerHolder);
      setBtn.disabled = true;
      try {
        const result = await api('POST', '/api/logs/config/level', {
          context: row.contextId,
          name,
          level: select.value,
        }, requestOptions(lifecycle));
        if (!active()) return;
        statusLine.textContent = result && result.message ? result.message : '';
        await loadLoggers();
        if (setBtn.isConnected) setBtn.disabled = false;
        if (active()) focusAgain(loggerHolder, place);
      } catch (error) {
        if (!ignoredError(error, active)) toast(errorText(error), 'error');
        if (setBtn.isConnected) setBtn.disabled = false;
        if (active()) focusAgain(loggerHolder, place);
      }
    });
    return el('div', { class: 'log-btns' }, select, setBtn);
  }

  async function loadLoggers() {
    if (!active()) return false;
    const mine = ++loggerSerial;
    let data;
    try {
      data = await get('/api/logs/config', requestOptions(lifecycle));
    } catch (error) {
      if (!ignoredError(error, active) && mine === loggerSerial) toast(errorText(error), 'error');
      return false;
    }
    if (!active() || mine !== loggerSerial) return false;
    state.contexts = data && Array.isArray(data.contexts) ? data.contexts.filter(Boolean) : [];
    renderContextOptions();
    renderLoggers();
    return true;
  }

  async function load(propagateAuth = false) {
    if (!active()) return;
    const fileMine = ++fileSerial;
    const loggerMine = ++loggerSerial;
    let data;
    try {
      data = await get('/api/logs/config', requestOptions(lifecycle));
    } catch (error) {
      if (!active() || fileMine !== fileSerial) return;
      if (isAuthError(error)) {
        if (propagateAuth) throw error;
        return;
      }
      if (error && error.name === 'AbortError') return;
      toast(errorText(error), 'error');
      return;
    }
    if (!active() || fileMine !== fileSerial) return;

    const payload = data && typeof data === 'object' ? data : {};
    const file = payload.file && typeof payload.file === 'object' ? payload.file : {};
    // A refresh must never overwrite text which the administrator is editing
    // or which is currently being saved.
    if (!state.dirty && !state.saving) {
      state.modified = file.modified;
      state.liveApply = payload.liveApply !== false;
      editor.value = typeof file.text === 'string' ? file.text : '';
      editor.readOnly = false;
      fileMissing.hidden = Boolean(file.exists);
      noteLine.textContent = payload.note || '';
      noteLine.hidden = !payload.note;
      saveBtn.disabled = false;
      applyBtn.disabled = !state.liveApply;
      statusLine.textContent = '';
    }
    state.loaded = true;
    if (loggerMine === loggerSerial) {
      state.contexts = Array.isArray(payload.contexts) ? payload.contexts.filter(Boolean) : [];
      renderContextOptions();
      renderLoggers();
    }
  }

  listen(contextSelect, 'change', () => {
    state.context = contextSelect.value || null;
    renderLoggers();
  });
  listen(reloadBtn, 'click', () => { load(); });

  listen(saveBtn, 'click', () => {
    busy(saveBtn, async () => {
      const saveVersion = editVersion;
      state.saving = true;
      try {
        const result = await api('POST', '/api/logs/config/file', {
          text: editor.value,
          modified: state.modified,
        }, requestOptions(lifecycle));
        if (!active()) return;
        if (result && typeof result.modified === 'number') state.modified = result.modified;
        if (editVersion === saveVersion) state.dirty = false;
        const message = result && result.message ? result.message : '';
        statusLine.textContent = message;
        if (message) toast(message, 'ok');
      } catch (error) {
        if (!ignoredError(error, active)) toast(errorText(error), 'error');
      } finally {
        state.saving = false;
      }
    }).finally(() => {
      if (!stopped) saveBtn.disabled = !state.loaded;
    });
  });

  listen(applyBtn, 'click', async () => {
    if (!active() || applyBtn.disabled) return;
    const approved = await confirm({
      title: t('manager2.ui.logconfig.apply'),
      message: t('manager2.ui.logconfig.applyConfirm'),
      confirmLabel: t('manager2.ui.logconfig.apply'),
    });
    if (!approved || !active()) return;
    try {
      await busy(applyBtn, async () => {
        try {
          const result = await api('POST', '/api/logs/config/apply', {}, requestOptions(lifecycle));
          if (!active()) return;
          const message = result && result.message ? result.message : '';
          statusLine.textContent = message;
          if (message) toast(message, 'ok');
          await loadLoggers();
        } catch (error) {
          if (!ignoredError(error, active)) toast(errorText(error), 'error');
        }
      });
    } finally {
      if (!stopped) applyBtn.disabled = !state.loaded || !state.liveApply;
    }
  });

  try {
    await load(true);
  } catch (error) {
    cleanup();
    throw error;
  }
  return cleanup;
}
