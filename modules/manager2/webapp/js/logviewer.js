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

import { get, download, isAuthError } from './api.js';
import {
  el, clear, table, drawer, toast, labelFor as fieldLabel,
  focusPlace, focusAgain,
} from './ui.js';
import { formatBytes, formatMs, formatMicros } from './format.js';
import { t, numberFormatter } from './i18n.js';

const LINE_COUNTS = [500, 1000, 2500, 5000];
const STATUS_CLASSES = ['1xx', '2xx', '3xx', '4xx', '5xx'];

// The server decides which fields a file has. These descriptors only add
// presentation to fields it actually returns; they do not invent columns.
const COLUMN_DEFS = {
  time: { labelKey: 'manager2.ui.logviewer.col.time' },
  level: {
    labelKey: 'manager2.ui.logviewer.col.level',
    render: (row) => levelBadge(row.level),
  },
  thread: { labelKey: 'manager2.ui.logviewer.col.thread' },
  threadName: { labelKey: 'manager2.ui.logviewer.col.thread' },
  source: { labelKey: 'manager2.ui.logviewer.col.source' },
  message: { labelKey: 'manager2.ui.logviewer.col.message', wide: true },
  raw: { labelKey: 'manager2.ui.logviewer.col.raw', wide: true },
  throwable: { labelKey: 'manager2.ui.logviewer.col.throwable', wide: true },
  method: { labelKey: 'manager2.ui.logviewer.col.method' },
  host: { labelKey: 'manager2.ui.col.host' },
  remoteAddr: { labelKey: 'manager2.ui.logviewer.col.remoteAddr' },
  localAddr: { labelKey: 'manager2.ui.logviewer.col.localAddr' },
  localServerName: { labelKey: 'manager2.ui.logviewer.col.server' },
  user: { labelKey: 'manager2.ui.logviewer.col.user' },
  path: { labelKey: 'manager2.ui.col.path' },
  query: { labelKey: 'manager2.ui.logviewer.col.query' },
  request: { labelKey: 'manager2.ui.logviewer.col.request', wide: true },
  protocol: { labelKey: 'manager2.ui.logviewer.col.protocol' },
  statusCode: {
    labelKey: 'manager2.ui.logviewer.col.status',
    numeric: true,
    render: (row) => statusBadge(row.statusCode),
  },
  size: {
    labelKey: 'manager2.ui.logviewer.col.size',
    numeric: true,
    render: (row) => formatBytes(row.size),
  },
  byteSentNC: {
    labelKey: 'manager2.ui.logviewer.col.sizeNoContentLength',
    numeric: true,
    render: (row) => formatBytes(row.byteSentNC),
  },
  elapsedTime: {
    labelKey: 'manager2.ui.logviewer.col.elapsed',
    numeric: true,
    // AccessLogValve's %D value is expressed in microseconds.
    render: (row) => formatMicros(row.elapsedTime),
  },
  elapsedTimeS: {
    labelKey: 'manager2.ui.logviewer.col.elapsedSeconds',
    numeric: true,
    render: (row) => formatElapsed(row.elapsedTimeS, 's'),
  },
  firstByteTime: {
    labelKey: 'manager2.ui.logviewer.col.firstByte',
    numeric: true,
    render: (row) => formatMs(row.firstByteTime),
  },
  port: { labelKey: 'manager2.ui.logviewer.col.port', numeric: true },
  sessionId: { labelKey: 'manager2.ui.logviewer.col.session', mono: true },
  connectionStatus: { labelKey: 'manager2.ui.logviewer.col.connection' },
};

function levelBadge(level) {
  if (level === null || level === undefined || level === '') {
    return el('span', { class: 'muted' }, '-');
  }
  const name = String(level);
  const kind = name === 'SEVERE' ? 'danger'
      : name === 'WARNING' ? 'warn'
          : name === 'INFO' ? 'info' : 'plain';
  return el('span', { class: 'badge ' + kind }, name);
}

function statusBadge(status) {
  if (status === null || status === undefined || status === '') {
    return el('span', { class: 'muted' }, '-');
  }
  const number = Number(status);
  if (!Number.isFinite(number)) return String(status);
  const kind = number >= 500 ? 'danger'
      : number >= 400 ? 'warn'
          : number >= 300 ? 'info' : 'ok';
  return el('span', { class: 'badge ' + kind }, String(status));
}

// Relative column widths for the fixed-layout virtual log table. The weights
// are normalized over the columns actually present, so the global table width
// stays inside the card while long columns still get more room than badges,
// times and short identifiers.
const COLUMN_WEIGHTS = {
  time: 13, level: 6, thread: 8, source: 22, message: 40, raw: 40, throwable: 30,
  method: 5, host: 7, remoteAddr: 8, localAddr: 8, localServerName: 9, user: 9,
  path: 18, query: 14, request: 30, protocol: 6, statusCode: 5, size: 6,
  byteSentNC: 6, elapsedTime: 7, elapsedTimeS: 7, firstByteTime: 7, port: 4,
  sessionId: 14, connectionStatus: 8,
};

function columnWeights(columns) {
  const weights = columns.map((column) => {
    if (Object.prototype.hasOwnProperty.call(COLUMN_WEIGHTS, column.key)) {
      return COLUMN_WEIGHTS[column.key];
    }
    return column.wide ? 25 : 8;
  });
  const total = weights.reduce((sum, weight) => sum + weight, 0);
  return weights.map((weight) => ((weight / total) * 100).toFixed(2) + '%');
}

const KEYED_LABELS = {
  header: 'Header',
  cookie: 'Cookie',
  requestAttribute: 'Request attribute',
  sessionAttribute: 'Session attribute',
  responseHeader: 'Response header',
  identifier: 'Identifier',
  remoteAddr: 'Remote address',
  port: 'Port',
  time: 'Time',
};

function formatMicrosPrecise(value) {
  return Math.abs(value) < 1
      ? numberFormatter({ maximumFractionDigits: 3 }).format(value) + ' µs'
      : formatMicros(value);
}

function formatElapsed(value, unit) {
  if (value === null || value === undefined || value === '') return '-';
  const number = Number(value);
  if (!Number.isFinite(number)) return String(value);
  const absolute = Math.abs(number);
  if (unit === 'ns') {
    if (absolute < 1000) {
      return numberFormatter({ maximumFractionDigits: 3 }).format(number) + ' ns';
    }
    return formatMicrosPrecise(number / 1000);
  }
  if (unit === 'us') return formatMicrosPrecise(number);
  if (unit === 'ms') {
    return absolute < 1 ? formatMicrosPrecise(number * 1000) : formatMs(number);
  }
  if (unit === 's' || unit === 'fracsec') {
    return absolute < 0.001 ? formatMicrosPrecise(number * 1000000) : formatMs(number * 1000);
  }
  return String(value);
}

function definitionFor(key) {
  if (typeof key !== 'string') return null;
  if (COLUMN_DEFS[key]) return COLUMN_DEFS[key];
  const at = key.indexOf('-');
  if (at < 0) return null;
  const prefix = key.substring(0, at);
  const suffix = key.substring(at + 1);
  if (prefix === 'elapsedTime' && suffix) {
    return {
      label: t('manager2.ui.logviewer.col.elapsed') + ' (' + suffix + ')',
      numeric: true,
      render: (row) => formatElapsed(row[key], suffix),
    };
  }
  const label = KEYED_LABELS[prefix];
  if (!label || !suffix) return null;
  return { label: label + ' (' + suffix + ')', mono: true };
}

function fieldLabelFor(key) {
  const definition = definitionFor(key);
  if (!definition) return key;
  if (definition.labelKey) return t(definition.labelKey);
  return definition.label || key;
}

function displayText(value) {
  if (value === null || value === undefined) return '-';
  if (Array.isArray(value)) return value.map(displayText).join('\n');
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value);
    } catch (error) {
      return String(value);
    }
  }
  return String(value);
}

function recordDrawer(row, lifecycle = null) {
  const content = el('div', { class: 'record-detail' });
  for (const [key, value] of Object.entries(row || {})) {
    // This field is an implementation detail of the identd directive and is
    // not useful to an administrator reading the record.
    if (key === 'logicalUserName' || value === null || value === undefined) continue;
    const label = fieldLabelFor(key);
    if (key === 'message' || key === 'raw' || key === 'throwable' || Array.isArray(value)) {
      content.append(
          el('h3', { class: 'record-section-title' }, label),
          el('pre', { class: 'block' }, displayText(value)));
    } else {
      content.append(el('p', { class: 'record-field' },
          el('strong', {}, label + ': '),
          el('code', {}, displayText(value))));
    }
  }
  let unregister = () => {};
  const close = drawer({
    title: t('manager2.ui.logviewer.recordTitle'), content,
    onClose: () => unregister(),
  });
  if (lifecycle && typeof lifecycle.onCleanup === 'function') unregister = lifecycle.onCleanup(close);
}

function columnsFor(fields) {
  // The raw request line duplicates the derived method/path/protocol
  // columns and is intentionally kept in the record drawer instead. If it is
  // the only field, loadFile() falls back to the raw record when available.
  const visible = fields.filter((key) => key !== 'logicalUserName' && key !== 'request');
  const columns = visible.map((key) => {
    const definition = definitionFor(key) || {};
    const column = {
      key,
      label: fieldLabelFor(key),
      numeric: definition.numeric ? true : null,
      muted: !definition.render && !definition.numeric ? true : null,
      wide: definition.wide ? true : null,
    };
    if (definition.render) column.render = definition.render;
    else if (definition.mono) {
      column.render = (row) => el('code', {}, displayText(row[key]));
    }
    return column;
  });
  if (columns.length > 0) columns[0].rowAction = 'dialog';
  return columns;
}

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

/**
 * Render the common server-log and access-log browser.
 *
 * The optional third argument is the PageLifecycle supplied to a route
 * handler. The returned function is also suitable for a router which collects
 * page cleanups itself.
 */
export async function logPage(container, opts, lifecycle = null) {
  let stopped = false;
  if (!lifecycleActive(lifecycle)) return () => {};

  const state = {
    files: [],
    file: null,
    lines: 500,
    filters: Object.create(null),
    fields: [],
    showAll: false,
    kind: opts.kind === 'access' ? 'access' : 'log',
  };
  let requestSerial = 0;
  let listSerial = 0;
  let fileController = null;
  let filterTimer = 0;
  let filtersSignature = null;
  let downloading = false;

  const active = () => !stopped && lifecycleActive(lifecycle);

  function listen(target, type, callback, options) {
    // These controls belong to the page DOM. Direct listeners allow replaced
    // controls to be garbage-collected instead of retaining them in lifecycle
    // cleanup closures until navigation.
    target.addEventListener(type, callback, options);
  }

  function later(callback, delay) {
    if (lifecycle && typeof lifecycle.setTimeout === 'function') {
      return lifecycle.setTimeout(callback, delay);
    }
    return setTimeout(callback, delay);
  }

  function cancelFilterTimer() {
    if (!filterTimer) return;
    if (lifecycle && typeof lifecycle.cancelTimeout === 'function') lifecycle.cancelTimeout(filterTimer);
    else clearTimeout(filterTimer);
    filterTimer = 0;
  }

  function invalidateFileRequest() {
    requestSerial++;
    if (fileController) {
      fileController.abort();
      fileController = null;
    }
  }

  function cleanup() {
    if (stopped) return;
    stopped = true;
    invalidateFileRequest();
    listSerial++;
    cancelFilterTimer();
  }

  const head = el('div', { class: 'page-head' },
      el('h1', {}, opts.title),
      el('p', {}, opts.subtitle));
  const controls = el('div', { class: 'card log-controls' });
  const statusLine = el('div', {
    class: 'muted log-status', role: 'status', 'aria-live': 'polite',
  });
  const tableHolder = el('div', { class: 'card log-table-card' });
  const filterHolder = el('div', { class: 'log-filters' });
  container.append(head, controls, statusLine, tableHolder);

  const fileSelect = el('select', {});
  fileSelect.disabled = true;
  const linesSelect = el('select', {}, LINE_COUNTS.map((count) =>
      el('option', { value: String(count) }, String(count))));
  linesSelect.value = String(state.lines);

  const refreshBtn = el('button', { type: 'button', class: 'btn btn-sm' },
      t('manager2.ui.common.refresh'));
  const downloadBtn = el('button', { type: 'button', class: 'btn btn-sm' },
      t('manager2.ui.common.download'));
  downloadBtn.disabled = true;

  function field(label, control, extraClass = '') {
    return el('div', { class: 'field log-field' + (extraClass ? ' ' + extraClass : '') },
        fieldLabel(control, label), control);
  }

  function selectControl(options, value, onChange) {
    const control = el('select', {}, options.map((option) =>
        el('option', { value: option.value }, option.label)));
    control.value = value;
    listen(control, 'change', () => onChange(control.value));
    return control;
  }

  function updateDownloadButton() {
    downloadBtn.disabled = downloading || !state.file;
  }

  function showEmpty(message) {
    tableHolder.removeAttribute('aria-busy');
    clear(tableHolder);
    tableHolder.append(el('div', { class: 'empty' }, message));
  }

  function showLoading() {
    tableHolder.removeAttribute('aria-busy');
    clear(tableHolder);
    tableHolder.append(el('div', {
      class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading'),
    }));
  }

  function applyFilter(key, value) {
    state.filters[key] = value;
    cancelFilterTimer();
    loadFile();
  }

  function addSelect(label, options, key, extraClass = '') {
    const control = selectControl(options, state.filters[key] || '', (value) => {
      applyFilter(key, value);
    });
    control.dataset.focusKey = 'filter-' + key;
    filterHolder.append(field(label, control, extraClass));
  }

  function addText(label, placeholder, key, extraClass = '') {
    const control = el('input', {
      type: 'text', placeholder, autocomplete: 'off',
    });
    control.dataset.focusKey = 'filter-' + key;
    control.value = state.filters[key] || '';
    let composing = false;
    const queueUpdate = () => {
      // Keep the value in state immediately, so a metadata-driven redraw does
      // not erase text which is waiting for its debounce timer.
      state.filters[key] = control.value.trim();
      invalidateFileRequest();
      cancelFilterTimer();
      // Keep the current rows visible while the user types. The table becomes
      // busy without collapsing and jumping the phone viewport on every key.
      tableHolder.setAttribute('aria-busy', 'true');
      filterTimer = later(() => {
        filterTimer = 0;
        if (active()) loadFile();
      }, 300);
    };
    listen(control, 'input', () => {
      if (composing) return;
      queueUpdate();
    });
    // Do not reload in the middle of an IME composition sequence.
    listen(control, 'compositionstart', () => { composing = true; });
    listen(control, 'compositionend', () => {
      composing = false;
      queueUpdate();
    });
    filterHolder.append(field(label, control, extraClass));
  }

  function buildFilters(fields, metadata) {
    const levels = metadata.levels && typeof metadata.levels === 'object'
        ? Object.keys(metadata.levels) : [];
    const methods = (Array.isArray(metadata.methods) ? metadata.methods : [])
        .map((method) => typeof method === 'string' ? method : method && method.name)
        .filter(Boolean);
    const statusClasses = metadata.statusClasses && typeof metadata.statusClasses === 'object'
        ? Object.keys(metadata.statusClasses) : [];
    const signature = JSON.stringify([
      state.file,
      fields,
      levels,
      methods,
      statusClasses,
    ]);
    if (signature === filtersSignature) return;
    filtersSignature = signature;

    const place = focusPlace(filterHolder);
    clear(filterHolder);
    if (fields.length === 0) {
      if (place) focusAgain(filterHolder, place);
      return;
    }

    if (state.kind === 'log') {
      const levels = Object.keys(metadata.levels || {});
      if (fields.includes('level') && levels.length > 0) {
        addSelect(t('manager2.ui.logviewer.severity'), [
          { value: '', label: t('manager2.ui.logviewer.allSeverities') },
          ...levels.map((level) => ({ value: level, label: level })),
        ], 'level');
      }
    } else {
      if (fields.includes('method') || fields.includes('request')) {
        const methods = (Array.isArray(metadata.methods) ? metadata.methods : [])
            .map((method) => typeof method === 'string' ? method : method && method.name)
            .filter(Boolean);
        addSelect(t('manager2.ui.logviewer.col.method'), [
          { value: '', label: t('manager2.ui.common.all') },
          ...methods.map((method) => ({ value: method, label: method })),
        ], 'method');
      }
      if (fields.includes('statusCode')) {
        const counts = metadata.statusClasses || {};
        addSelect(t('manager2.ui.logviewer.col.status'), [
          { value: '', label: t('manager2.ui.common.all') },
          ...STATUS_CLASSES.map((statusClass) => ({
            value: statusClass,
            label: statusClass + (counts[statusClass] ? ' (' + counts[statusClass] + ')' : ''),
          })),
        ], 'status');
      }
      if (fields.includes('user')) {
        addText(t('manager2.ui.logviewer.col.user'), t('manager2.ui.logviewer.filterByUser'), 'user');
      }
      if (fields.includes('sessionId')) {
        addText(t('manager2.ui.logviewer.sessionId'), t('manager2.ui.logviewer.filterBySessionId'),
            'session');
      }
    }

    addText(t('manager2.ui.logviewer.search'), t('manager2.ui.logviewer.searchPlaceholder'),
        'search', 'log-field-search');
    if (place) focusAgain(filterHolder, place);
  }

  function renderRecords(records, columns) {
    tableHolder.removeAttribute('aria-busy');
    clear(tableHolder);
    const rowHeight = 32;
    const indexes = new Map(records.map((record, index) => [record, index]));
    if (records.length <= 200 || state.showAll) {
      const result = table({
        columns, rows: records,
        onRowClick: (record) => recordDrawer(record, lifecycle),
        rowKey: (record) => String(indexes.get(record)),
        empty: t('manager2.ui.logviewer.noMatches'),
      });
      result.classList.add('log-table');
      tableHolder.append(result);
      return;
    }

    tableHolder.append(el('div', { class: 'virtual-controls' },
        el('button', {
          type: 'button', class: 'btn btn-sm virtual-show-all',
          onclick: () => {
            state.showAll = true;
            renderRecords(records, columns);
          },
        }, t('manager2.ui.common.showAll')),
        el('span', { class: 'muted virtual-note' },
            t('manager2.ui.logviewer.virtualHint', records.length))));
    const outer = el('div', {
      class: 'table-wrap log-table virtual-table',
      tabindex: '0', role: 'region', 'aria-label': t('manager2.ui.logviewer.tableRegion'),
    });
    tableHolder.append(outer);
    let frame = 0;

    const renderWindow = () => {
      const scrollTop = outer.scrollTop;
      const visibleCount = Math.max(10, Math.ceil((outer.clientHeight || 400) / rowHeight) + 4);
      const start = Math.max(0, Math.floor(scrollTop / rowHeight) - 2);
      const end = Math.min(records.length, start + visibleCount + 4);
      const result = table({
        columns, rows: records.slice(start, end),
        onRowClick: (record) => recordDrawer(record, lifecycle),
        rowKey: (record) => String(indexes.get(record)),
        empty: t('manager2.ui.logviewer.noMatches'),
        columnWidths: columnWeights(columns),
      });
      result.classList.add('log-table');
      const tableNode = result.querySelector('table');
      tableNode.setAttribute('aria-rowcount', String(records.length));
      const tbody = result.querySelector('tbody');
      if (start > 0) {
        const spacer = el('tr', { class: 'virtual-spacer', 'aria-hidden': 'true' },
            el('td', { colspan: columns.length }));
        spacer.firstChild.style.height = (start * rowHeight) + 'px';
        tbody.prepend(spacer);
      }
      if (end < records.length) {
        const spacer = el('tr', { class: 'virtual-spacer', 'aria-hidden': 'true' },
            el('td', { colspan: columns.length }));
        spacer.firstChild.style.height = ((records.length - end) * rowHeight) + 'px';
        tbody.append(spacer);
      }
      Array.from(tbody.querySelectorAll('tr[data-row]')).forEach((row, index) => {
        row.setAttribute('aria-rowindex', String(start + index + 1));
      });
      outer.replaceChildren(result);
      outer.scrollTop = scrollTop;
    };

    const scrollWindow = (delta) => {
      const maximum = Math.max(0, outer.scrollHeight - outer.clientHeight);
      outer.scrollTop = Math.max(0, Math.min(maximum, outer.scrollTop + delta));
      renderWindow();
    };
    outer.addEventListener('keydown', (event) => {
      if (event.target !== outer || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
      const page = Math.max(rowHeight, outer.clientHeight - rowHeight * 2);
      switch (event.key) {
        case 'ArrowDown': scrollWindow(rowHeight); break;
        case 'ArrowUp': scrollWindow(-rowHeight); break;
        case 'PageDown': scrollWindow(page); break;
        case 'PageUp': scrollWindow(-page); break;
        case 'Home': outer.scrollTop = 0; renderWindow(); break;
        case 'End': outer.scrollTop = outer.scrollHeight; renderWindow(); break;
        default: return;
      }
      event.preventDefault();
    });
    outer.addEventListener('scroll', () => {
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        renderWindow();
      });
    });
    renderWindow();
  }

  async function loadFile(propagateAuth = false) {
    if (!active() || !state.file) return;
    if (fileController) fileController.abort();
    const controller = new AbortController();
    fileController = controller;
    const file = state.file;
    const mine = ++requestSerial;
    const filterSignature = JSON.stringify(state.filters);
    const params = new URLSearchParams();
    params.set('name', file);
    params.set('lines', String(state.lines));
    for (const [key, value] of Object.entries(state.filters)) {
      if (value !== null && value !== undefined && value !== '') params.set(key, String(value));
    }
    const separator = opts.fileUrl.includes('?') ? '&' : '?';
    showLoading();

    let data;
    try {
      const signal = lifecycle && lifecycle.signal && typeof AbortSignal.any === 'function'
          ? AbortSignal.any([lifecycle.signal, controller.signal]) : controller.signal;
      data = await get(opts.fileUrl + separator + params.toString(), { signal });
    } catch (error) {
      if (!active() || mine !== requestSerial) return;
      if (isAuthError(error)) {
        if (propagateAuth) throw error;
        return;
      }
      if (error && error.name === 'AbortError') return;
      showEmpty(errorText(error));
      return;
    }
    if (fileController === controller) fileController = null;
    if (!active() || mine !== requestSerial || state.file !== file
        || filterSignature !== JSON.stringify(state.filters)) return;

    const payload = data && typeof data === 'object' ? data : {};
    state.fields = (Array.isArray(payload.fields) ? payload.fields : [])
        .filter((fieldName) => fieldName !== 'logicalUserName');
    buildFilters(state.fields, payload);
    const statusSelect = filterHolder.querySelector('[data-focus-key="filter-status"]');
    if (statusSelect) {
      const counts = payload.statusClasses || {};
      for (const option of statusSelect.options) {
        if (STATUS_CLASSES.includes(option.value)) {
          option.textContent = option.value
              + (counts[option.value] ? ' (' + counts[option.value] + ')' : '');
        }
      }
    }

    const records = Array.isArray(payload.records) ? payload.records : [];
    const matchedNumber = Number(payload.matched);
    const matched = Number.isFinite(matchedNumber) ? matchedNumber : records.length;
    const totalNumber = Number(payload.total);
    const total = Number.isFinite(totalNumber) ? totalNumber : records.length;
    let summary = matched === 1
        ? t('manager2.ui.logviewer.summarySingular', records.length, matched, total)
        : t('manager2.ui.logviewer.summaryPlural', records.length, matched, total);
    if (payload.truncated) {
      const readBytes = Number(payload.readBytes) || 0;
      const mib = Math.round(readBytes / 1024 / 1024 * 10) / 10;
      summary += ' - ' + t('manager2.ui.logviewer.truncated', mib);
    }
    statusLine.textContent = summary;

    let columns = columnsFor(state.fields);
    if (columns.length === 0 && records.some((record) => record && record.raw !== undefined)) {
      columns = columnsFor(['raw']);
    }
    if (records.length === 0 || columns.length === 0) {
      showEmpty(t('manager2.ui.logviewer.noMatches'));
      return;
    }
    renderRecords(records, columns);
  }

  async function loadList(propagateAuth = false) {
    if (!active()) return;
    if (fileController) {
      fileController.abort();
      fileController = null;
    }
    const mine = ++listSerial;
    // A refresh also invalidates a file response which may still be arriving.
    requestSerial++;
    cancelFilterTimer();
    let data;
    try {
      data = await get(opts.listUrl, requestOptions(lifecycle));
    } catch (error) {
      if (!active() || mine !== listSerial) return;
      if (isAuthError(error)) {
        if (propagateAuth) throw error;
        return;
      }
      if (error && error.name === 'AbortError') return;
      showEmpty(errorText(error));
      return;
    }
    if (!active() || mine !== listSerial) return;

    const files = data && Array.isArray(data.logs) ? data.logs : [];
    state.files = files.filter((file) => file && typeof file.name === 'string');
    clear(fileSelect);
    if (state.files.length === 0) {
      state.file = null;
      state.fields = [];
      state.filters = Object.create(null);
      filtersSignature = null;
      fileSelect.disabled = true;
      fileSelect.append(el('option', { value: '' }, t('manager2.ui.logviewer.noFiles')));
      updateDownloadButton();
      clear(filterHolder);
      statusLine.textContent = '';
      showEmpty(t(state.kind === 'log'
          ? 'manager2.ui.logviewer.noLogFiles'
          : 'manager2.ui.logviewer.noAccessLogFiles'));
      return;
    }

    fileSelect.disabled = false;
    for (const file of state.files) {
      const label = file.name + (file.format ? '  (' + file.format + ')' : '');
      fileSelect.append(el('option', { value: file.name }, label));
    }
    if (!state.files.some((file) => file.name === state.file)) {
      state.file = state.files[0].name;
      state.filters = Object.create(null);
      filtersSignature = null;
    }
    fileSelect.value = state.file;
    updateDownloadButton();
    await loadFile(propagateAuth);
  }

  async function downloadRaw() {
    const file = state.file;
    if (!file || downloading || !active()) return;
    downloading = true;
    updateDownloadButton();
    const path = opts.downloadUrl || (state.kind === 'log'
        ? '/api/logs/download' : '/api/access-log/download');
    const separator = path.includes('?') ? '&' : '?';
    try {
      // download() checks for a login/error page before creating a blob, so an
      // expired session can never be saved as though it were a log file.
      await download(path + separator + 'name=' + encodeURIComponent(file), file,
          requestOptions(lifecycle));
    } catch (error) {
      if (!ignoredError(error, active)) toast(errorText(error), 'error');
    } finally {
      downloading = false;
      if (!stopped) updateDownloadButton();
    }
  }

  listen(fileSelect, 'change', () => {
    state.file = fileSelect.value || null;
    state.filters = Object.create(null);
    filtersSignature = null;
    cancelFilterTimer();
    loadFile();
  });
  listen(linesSelect, 'change', () => {
    state.lines = Number(linesSelect.value) || 500;
    cancelFilterTimer();
    loadFile();
  });
  listen(refreshBtn, 'click', () => { loadList(); });
  listen(downloadBtn, 'click', () => { downloadRaw(); });

  controls.append(
      field(t('manager2.ui.logviewer.file'), fileSelect),
      field(t('manager2.ui.logviewer.maxLines'), linesSelect),
      filterHolder,
      el('div', { class: 'field log-field log-field-btn' },
          el('div', { class: 'log-btns' }, refreshBtn, downloadBtn)));

  try {
    await loadList(true);
  } catch (error) {
    cleanup();
    throw error;
  }
  return cleanup;
}
