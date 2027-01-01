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

// Access log configuration tab of the Access log page: for each host whether an access log is written, what is in it,
// how often a new file is started and how long the files are kept. The access logs are valves, and this page changes
// them like the Configuration page does.

import { BASE, api } from './api.js';
import { el, clear, table, toast, confirm, choiceField, numberField, focusPlace, focusAgain, busy, said }
    from './ui.js';
import { unsavedNotice } from './save.js';
import { choicesOf } from './pages/configsettings.js';
import { navigate } from './router.js';
import { t } from './i18n.js';
import { askBeforeLeaving } from './page.js';

const ACCESS_LOG = /AccessLogValve$/;

// The access log that a host without one gets
const NEW_LOG = { enabled: false, directory: 'logs', suffix: '.txt', rotatable: true, maxDays: -1 };
const NEVER = 'never';
const DAYS_MAX = 99999;

export async function accessLogConfigPanel(container) {
  // What the server has said last, and what was changed on the page since and not sent: by the id of the row, the
  // settings that are different.
  let logs = [];
  let edits = {};
  const isEdited = () => Object.keys(edits).length > 0;
  askBeforeLeaving(isEdited);

  const unsaved = el('div', { class: 'access-logs-notice', role: 'status' });
  const holder = el('div', {});
  const apply = el('button', { type: 'button', class: 'btn btn-primary', disabled: true },
      t('manager2.ui.config.apply'));
  apply.addEventListener('click', () => busy(apply, send).finally(showEdits));
  const link = el('a', { href: BASE + '/configuration', onclick: (event) => {
    if (event.ctrlKey || event.metaKey || event.shiftKey) return;
    event.preventDefault();
    navigate('/configuration');
  } }, t('manager2.ui.nav.configuration'));
  container.append(unsaved, el('div', { class: 'card' },
      el('h2', {}, t('manager2.ui.accesslog.settings')),
      el('p', { class: 'muted' }, t('manager2.ui.accesslog.settingsHelp')),
      holder,
      el('p', { class: 'hint' }, said('manager2.ui.accesslog.more', link)),
      el('div', { class: 'card-foot' }, apply)));

  function draw() {
    const place = focusPlace(holder);
    clear(holder);
    holder.append(table({
      columns: [
        { key: 'name', label: t('manager2.ui.accesslog.col.for'), render: nameOf },
        { key: 'enabled', label: t('manager2.ui.accesslog.col.on'), render: switchOf },
        { key: 'pattern', label: t('manager2.ui.accesslog.col.pattern'), render: patternOf },
        { key: 'fileDateFormat', label: t('manager2.ui.accesslog.col.newFile'), render: newFileOf },
        { key: 'maxDays', label: t('manager2.ui.accesslog.col.days'), render: daysOf },
      ],
      rows: logs,
      rowKey: (log) => log.key,
      empty: t('manager2.ui.accesslog.none'),
      stackable: true,
    }));
    showEdits();
    focusAgain(holder, place);
  }

  // A setting as the page has it: changed here, or else as the server has it.
  function now(log, name) {
    const changed = edits[log.key] || {};
    return name in changed ? changed[name] : log.values[name];
  }

  function edit(log, values) {
    const changed = edits[log.key] || (edits[log.key] = {});
    for (const [name, value] of Object.entries(values)) {
      if (value === log.values[name]) delete changed[name]; else changed[name] = value;
    }
    if (Object.keys(changed).length === 0) delete edits[log.key];
    showEdits();
  }

  function showEdits() {
    apply.disabled = !isEdited();
  }

  // ---------------- The cells ----------------

  /** The name of the files of an access log, with a star for the date. */
  function filesOf(log) {
    const { directory, prefix, suffix } = log.values;
    return (directory ? directory + '/' : '') + (prefix || '') + '*' + (suffix || '');
  }

  function titleOf(log) {
    return log.host === null ? t('manager2.ui.accesslog.allHosts') : log.host + (log.path || '');
  }

  function nameOf(log) {
    return el('div', {}, el('div', { class: 'app-name' }, titleOf(log)),
        el('div', { class: 'app-place' }, log.id === null ? t('manager2.ui.accesslog.noFile') : filesOf(log)));
  }

  function named(column, log) {
    return t('manager2.ui.accesslog.col.' + column) + ', ' + titleOf(log);
  }

  function switchOf(log) {
    const box = el('input', { type: 'checkbox', class: 'config-check', 'aria-label': named('on', log),
      checked: now(log, 'enabled') || null });
    box.addEventListener('change', () => {
      edit(log, { enabled: box.checked });
      // A host that has no access log has settings for one once it is to get one.
      if (log.id === null) draw();
    });
    return box;
  }

  // There is nothing to set for an access log that is not there.
  function missing(log) {
    return log.id === null && !now(log, 'enabled');
  }

  function patternOf(log) {
    if (missing(log)) return '-';
    const pattern = now(log, 'pattern') || '';
    const known = choicesOf({ type: 'valve', className: log.className }, { name: 'pattern', value: log.values.pattern });
    if (!known) {
      const text = el('input', { type: 'text', value: pattern, 'aria-label': named('pattern', log) });
      text.addEventListener('input', () => edit(log, { pattern: text.value }));
      return text;
    }
    const json = log.className.endsWith('.JsonAccessLogValve');
    const field = choiceField({
      choices: known.choices.filter((c) => c.value !== '')
          .map((c) => ({ value: c.value, label: json ? t('manager2.ui.accesslog.json', c.label) : c.label })),
      value: pattern, other: t('manager2.ui.config.otherValue'), name: named('pattern', log),
      placeholder: '%h %t "%r" %s', onChange: (value) => edit(log, { pattern: value }),
    });
    field.select.setAttribute('aria-label', named('pattern', log));
    return field.node;
  }

  function newFileOf(log) {
    if (missing(log)) return '-';
    const { choices } = choicesOf({ type: 'valve', className: log.className },
        { name: 'fileDateFormat', value: log.values.fileDateFormat });
    const field = choiceField({
      choices: choices.filter((c) => c.value !== '')
          .concat({ value: NEVER, label: t('manager2.ui.accesslog.newFile.never') }),
      value: now(log, 'rotatable') ? now(log, 'fileDateFormat') : NEVER,
      other: t('manager2.ui.config.otherValue'), name: named('newFile', log), placeholder: '.yyyy-MM-dd',
      onChange: (value) => edit(log, value === NEVER ? { rotatable: false, fileDateFormat: log.values.fileDateFormat }
          : { rotatable: true, fileDateFormat: value }),
    });
    field.select.setAttribute('aria-label', named('newFile', log));
    return field.node;
  }

  function daysOf(log) {
    if (missing(log)) return '-';
    const days = now(log, 'maxDays');
    const input = el('input', { type: 'text', class: 'log-days', autocomplete: 'off',
      placeholder: t('manager2.ui.logconfig.forever'), 'aria-label': named('days', log), dataset: { key: log.key },
      value: typeof days === 'number' && days <= 0 ? '' : String(days) });
    input.addEventListener('input', () => {
      const typed = input.value.trim();
      // What is no number stays as it was typed, and is refused when the changes are applied. Without a limit Tomcat
      // has -1 and takes 0 for the same.
      edit(log, { maxDays: typed === '' ? Math.min(-1, log.values.maxDays)
          : /^[1-9]\d{0,4}$/.test(typed) ? Number(typed) : typed });
      input.removeAttribute('aria-invalid');
    });
    return numberField(input, { name: named('days', log), min: 1, max: DAYS_MAX, first: 90 });
  }

  // ---------------- Apply ----------------

  async function send() {
    const changed = logs.filter((log) => edits[log.key]);
    const wrong = changed.find((log) => typeof now(log, 'maxDays') === 'string');
    if (wrong) {
      const input = Array.from(holder.querySelectorAll('.log-days')).find((i) => i.dataset.key === wrong.key);
      input.setAttribute('aria-invalid', 'true');
      input.focus();
      toast(t('manager2.ui.logconfig.daysWrong'), 'error');
      return;
    }
    // Fewer days than before: Tomcat deletes the older files, and that is for good.
    const shorter = changed.filter((log) => log.id !== null && now(log, 'maxDays') > 0
        && now(log, 'maxDays') !== log.values.maxDays
        && (log.values.maxDays <= 0 || now(log, 'maxDays') < log.values.maxDays));
    if (shorter.length > 0 && !(await confirm({
      title: t('manager2.ui.accesslog.deleteTitle'),
      message: el('div', { class: 'dialog-text' }, shorter.map((log) =>
          el('p', {}, said('manager2.ui.accesslog.deleteOld', filesOf(log), now(log, 'maxDays'))))),
      confirmLabel: t('manager2.ui.logconfig.deleteConfirm'),
      danger: true,
    }))) {
      return;
    }
    let failure = null;
    for (const log of changed) {
      try {
        const res = log.id === null
            ? await api('POST', '/api/config/child', { parent: log.parent.id, parentRef: log.parent.ref, type: 'valve',
              className: log.className, attributes: { ...log.values, ...edits[log.key] } })
            : await api('POST', '/api/config/attributes', { id: log.id, ref: log.ref, values: edits[log.key] });
        if (res.ok === false) {
          failure = Object.values(res.errors)[0];
          for (const name of res.changed) delete edits[log.key][name];
        } else {
          delete edits[log.key];
        }
      } catch (err) {
        failure = err.data && err.data.errors ? Object.values(err.data.errors)[0] : err.message;
      }
      if (failure) break;
    }
    if (failure) toast(failure, 'error'); else toast(t('manager2.ui.accesslog.changed'), 'ok');
    await load();
  }

  // ---------------- What the server has ----------------

  async function load() {
    let found;
    try {
      const answer = await api('GET', '/api/config/tree');
      found = findLogs(answer.tree);
      const nodes = await Promise.all(found.map((log) => (log.id === null ? null
          : api('GET', '/api/config/node/' + log.id.split('/').map(encodeURIComponent).join('/')))));
      nodes.forEach((node, i) => {
        if (node === null) return;
        found[i].className = node.className;
        found[i].values = Object.fromEntries(node.properties.map((p) => [p.name, p.value]));
      });
      clear(unsaved);
      if (answer.unsaved) unsaved.append(unsavedNotice(load));
    } catch (err) {
      toast(err.message, 'error');
      return;
    }
    logs = found;
    draw();
  }

  await load();
}

/**
 * The access logs of the server, and the hosts that have none: neither one of their own nor the one of their engine,
 * which is for all hosts.
 */
function findLogs(tree) {
  const logs = [];
  const children = (node, type) => (node.children || []).filter((child) => child.type === type);
  const own = (node, host, path) => children(node, 'valve').filter((valve) => ACCESS_LOG.test(valve.name))
      .map((valve) => ({ key: valve.ref, id: valve.id, ref: valve.ref, host, path }));
  for (const service of children(tree, 'service')) {
    for (const engine of children(service, 'engine')) {
      const forAll = own(engine, null, '');
      logs.push(...forAll);
      for (const host of children(engine, 'host')) {
        const forHost = own(host, host.name, '');
        logs.push(...forHost);
        if (forHost.length === 0 && forAll.length === 0) {
          logs.push({ key: 'new ' + host.ref, id: null, parent: host, host: host.name, path: '',
            className: 'org.apache.catalina.valves.AccessLogValve',
            values: { ...NEW_LOG, prefix: host.name + '_access_log', fileDateFormat: '.yyyy-MM-dd',
              pattern: '%h %l %u %t "%r" %s %b' } });
        }
        for (const context of children(host, 'context')) logs.push(...own(context, host.name, context.name));
      }
    }
  }
  return logs;
}
