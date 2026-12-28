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

import { api, get, isAuthError } from '../api.js';
import {
  el, clear, table, stateBadge, toast, modal, confirm, actionMenu,
  labelFor, hintFor, busy, focusPlace, focusAgain, closeMenus,
  filterInput, applyRowFilter, searchText,
} from '../ui.js';
import { parseList } from '../format.js';
import { t } from '../i18n.js';

function request(lifecycle, method, path, body) {
  return api(method, path, body, { signal: lifecycle.signal });
}

function messageOf(result) {
  if (result && result.message !== null && result.message !== undefined) return String(result.message);
  return typeof result === 'string' ? result : '';
}

function errorText(error) {
  return error && error.message ? error.message : String(error);
}

function ignoredError(error, lifecycle) {
  return !lifecycle.active() || isAuthError(error) || (error && error.name === 'AbortError');
}

function reportError(error, lifecycle) {
  if (ignoredError(error, lifecycle)) return;
  toast(errorText(error), 'error');
}

function showError(node, error) {
  clear(node);
  node.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
}

function field(labelText, control, { wide = false } = {}) {
  return el('div', { class: 'field' + (wide ? ' span-2' : '') }, labelFor(control, labelText), control);
}

function checkField(labelText, control, help, { wide = false } = {}) {
  const label = labelFor(control, labelText);
  label.classList.add('check');
  label.prepend(control);
  const nodes = [label];
  if (help) {
    const hintNode = el('span', { class: 'hint' }, help);
    hintFor(control, hintNode);
    nodes.push(hintNode);
  }
  return el('div', { class: 'field' + (wide ? ' span-2' : '') }, nodes);
}

function runWithBusy(action, control = document.activeElement) {
  if (control && control.tagName === 'BUTTON' && control.isConnected && !control.disabled) {
    if (document.activeElement !== control) control.focus({ preventScroll: true });
    return busy(control, action);
  }
  return action();
}

function busyActionMenu(actions) {
  let running = false;
  const wrapped = actions.map((action) => ({
    ...action,
    onclick: () => {
      if (running) return undefined;
      running = true;
      // Keep the opener enabled until confirm() has captured it. The actual
      // mutation is wrapped by runWithBusy() after confirmation.
      return Promise.resolve().then(action.onclick).finally(() => {
        running = false;
      });
    },
  }));
  return actionMenu(wrapped);
}

export async function hosts(container, params, path, lifecycle) {
  let saveButton;
  let filterText = '';
  let searchIndex = new Map();
  const pollStatus = el('span', { class: 'muted poll-status', role: 'status', 'aria-live': 'polite' });
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.hosts.title')),
          el('p', {}, t('manager2.ui.hosts.subtitle')),
          pollStatus,
          el('span', { class: 'head-spacer' }),
          saveButton = el('button', {
            type: 'button', class: 'btn', onclick: () => persist(saveButton),
          }, t('manager2.ui.hosts.save')),
          el('button', {
            type: 'button', class: 'btn btn-primary', onclick: () => addHostModal(),
          }, t('manager2.ui.hosts.add'))));
  const wrap = el('div', { class: 'card' },
      el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
  const listFilter = filterInput(t('manager2.ui.common.filter'), filterText, 'hosts-filter', (value) => {
    filterText = value;
    applyRowFilter(wrap, filterText, searchIndex);
  });
  view.append(listFilter, wrap);
  container.append(view);

  let shown = null;
  let loading = null;
  let again = false;

  async function fetchAndRender() {
    let data;
    try {
      data = await get('/api/hosts', { signal: lifecycle.signal });
    } catch (error) {
      if (ignoredError(error, lifecycle)) return;
      if (shown === null) showError(wrap, error);
      else if (lifecycle.active()) pollStatus.textContent = t('manager2.ui.common.staleData');
      return;
    }
    if (!lifecycle.active()) return;
    pollStatus.textContent = '';
    const hostRows = Array.isArray(data) ? data : data && Array.isArray(data.hosts) ? data.hosts : [];
    const snapshot = JSON.stringify(hostRows);
    if (snapshot === shown) return;
    shown = snapshot;

    const place = focusPlace(wrap);
    closeMenus();
    clear(wrap);
    searchIndex = new Map(hostRows.map((host) => [String(host.name),
      searchText(host.name, host.aliases, host.appBase)]));
    wrap.append(table({
      columns: [
        { key: 'name', label: t('manager2.ui.col.name') },
        {
          key: 'aliases', label: t('manager2.ui.col.aliases'), muted: true,
          render: (host) => (host.aliases || []).join(', ') || '-',
        },
        {
          key: 'appBase', label: t('manager2.ui.hosts.appBase'), muted: true,
          render: (host) => el('code', {}, host.appBase || '-'),
        },
        {
          key: 'state', label: t('manager2.ui.col.state'),
          render: (host) => stateBadge(host.started ? 'STARTED' : 'STOPPED'),
        },
        {
          key: 'self', label: t('manager2.ui.hosts.selfColumn'),
          render: (host) => host.self
              ? el('span', { class: 'badge plain' }, t('manager2.ui.hosts.thisHost'))
              : el('span', { class: 'muted' }, '-'),
        },
        {
          key: 'actions', label: t('manager2.ui.col.actions'),
          render: (host) => busyActionMenu([
            host.started
                ? {
                  label: t('manager2.ui.common.stop'), disabled: host.self,
                  onclick: () => startStop(host, 'stop'),
                }
                : {
                  label: t('manager2.ui.common.start'), class: 'btn-primary', disabled: host.self,
                  onclick: () => startStop(host, 'start'),
                },
            {
              label: t('manager2.ui.common.remove'), class: 'btn-danger', disabled: host.self,
              title: host.self ? t('manager2.ui.hosts.cannotRemoveSelf') : t('manager2.ui.common.remove'),
              onclick: () => removeHost(host),
            },
          ]),
        },
      ],
      rows: hostRows,
      rowKey: (host) => host.name,
      empty: t('manager2.ui.hosts.empty'),
      stackable: true,
    }));
    applyRowFilter(wrap, filterText, searchIndex);
    focusAgain(wrap, place);
  }

  function load() {
    if (!lifecycle.active()) return Promise.resolve();
    if (loading) {
      again = true;
      return loading;
    }
    loading = (async () => {
      do {
        again = false;
        await fetchAndRender();
      } while (again && lifecycle.active());
    })().finally(() => {
      loading = null;
    });
    return loading;
  }

  async function startStop(host, action) {
    // The own-host row is protected in the UI as well as by the API.
    if (host.self) return;
    const control = document.activeElement;
    const ok = action === 'stop'
        ? await confirm({
          title: t('manager2.ui.hosts.stopConfirmTitle'),
          message: t('manager2.ui.hosts.stopConfirm', host.name),
          confirmLabel: t('manager2.ui.common.stop'),
          danger: false,
        })
        : true;
    if (!ok || !lifecycle.active()) return;
    try {
      const result = await runWithBusy(() => request(lifecycle, 'POST',
          '/api/hosts/' + encodeURIComponent(host.name) + '/' + action), control);
      if (!lifecycle.active()) return;
      toast(messageOf(result), 'ok');
    } catch (error) {
      if (ignoredError(error, lifecycle)) return;
      reportError(error, lifecycle);
    }
    if (lifecycle.active()) await load().catch((error) => reportError(error, lifecycle));
  }

  async function removeHost(host) {
    if (host.self) return;
    const control = document.activeElement;
    const ok = await confirm({
      title: t('manager2.ui.hosts.removeConfirmTitle'),
      message: t('manager2.ui.hosts.removeConfirm', host.name),
      confirmLabel: t('manager2.ui.common.remove'),
      danger: true,
      requireText: host.name,
    });
    if (!ok || !lifecycle.active()) return;
    try {
      const result = await runWithBusy(
          () => request(lifecycle, 'DELETE', '/api/hosts/' + encodeURIComponent(host.name)), control);
      if (!lifecycle.active()) return;
      toast(messageOf(result), 'ok');
    } catch (error) {
      if (ignoredError(error, lifecycle)) return;
      reportError(error, lifecycle);
    }
    if (lifecycle.active()) await load().catch((error) => reportError(error, lifecycle));
  }

  async function persist(button) {
    const ok = await confirm({
      title: t('manager2.ui.hosts.save'),
      message: t('manager2.ui.config.storeWarning'),
      confirmLabel: t('manager2.ui.hosts.save'),
      danger: false,
    });
    if (!ok || !lifecycle.active()) return;
    try {
      const result = await runWithBusy(() => request(lifecycle, 'POST', '/api/hosts/persist'), button);
      if (!lifecycle.active()) return;
      toast(messageOf(result), 'ok');
    } catch (error) {
      reportError(error, lifecycle);
    }
  }

  function addHostModal() {
    const controls = {
      name: el('input', {
        type: 'text', required: true, placeholder: t('manager2.ui.hosts.namePlaceholder'), id: 'h-name',
      }),
      aliases: el('input', { type: 'text', placeholder: t('manager2.ui.hosts.aliasesPlaceholder'), id: 'h-aliases' }),
      appBase: el('input', { type: 'text', placeholder: '${catalina.base}/webapps', id: 'h-appbase' }),
      manager: el('input', { type: 'checkbox', id: 'h-manager' }),
      autoDeploy: el('input', { type: 'checkbox', checked: true, id: 'h-autodeploy' }),
      deployOnStartup: el('input', { type: 'checkbox', checked: true, id: 'h-deployonstartup' }),
      deployXML: el('input', { type: 'checkbox', checked: true, id: 'h-deployxml' }),
      unpackWARs: el('input', { type: 'checkbox', checked: true, id: 'h-unpackwars' }),
      copyXML: el('input', { type: 'checkbox', id: 'h-copyxml' }),
    };
    controls.name.addEventListener('input', () => controls.name.removeAttribute('aria-invalid'));

    const body = el('div', { class: 'form-grid' },
        field(t('manager2.ui.col.name'), controls.name),
        field(t('manager2.ui.hosts.aliasesLabel'), controls.aliases),
        field(t('manager2.ui.hosts.appBase'), controls.appBase, { wide: true }),
        checkField(t('manager2.ui.hosts.managerWebapp'), controls.manager,
            t('manager2.ui.hosts.managerWebappHelp')),
        checkField(t('manager2.ui.hosts.autoDeploy'), controls.autoDeploy, t('manager2.ui.hosts.autoDeploy')),
        checkField(t('manager2.ui.hosts.deployOnStartup'), controls.deployOnStartup,
            t('manager2.ui.hosts.deployOnStartup')),
        checkField(t('manager2.ui.hosts.deployXml'), controls.deployXML, t('manager2.ui.hosts.deployXml')),
        checkField(t('manager2.ui.hosts.unpackWars'), controls.unpackWARs, t('manager2.ui.hosts.unpackWars')),
        checkField(t('manager2.ui.hosts.copyXml'), controls.copyXML, t('manager2.ui.hosts.copyXmlHelp'), { wide: true }));

    let unregister = () => {};
    const close = modal({
      title: t('manager2.ui.hosts.addTitle'),
      content: body,
      onClose: () => unregister(),
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.common.add'),
          class: 'btn-primary',
          onClick: async (close) => {
            const name = controls.name.value.trim();
            if (!name) {
              controls.name.setAttribute('aria-invalid', 'true');
              controls.name.focus();
              toast(t('manager2.ui.hosts.nameMissing'), 'warn');
              return;
            }
            controls.name.removeAttribute('aria-invalid');
            const payload = {
              name,
              manager: controls.manager.checked,
              autoDeploy: controls.autoDeploy.checked,
              deployOnStartup: controls.deployOnStartup.checked,
              deployXML: controls.deployXML.checked,
              unpackWARs: controls.unpackWARs.checked,
              copyXML: controls.copyXML.checked,
            };
            const aliases = parseList(controls.aliases.value);
            if (aliases.length > 0) payload.aliases = aliases;
            const appBase = controls.appBase.value.trim();
            if (appBase) payload.appBase = appBase;
            try {
              const result = await request(lifecycle, 'POST', '/api/hosts', payload);
              if (!lifecycle.active()) return;
              toast(messageOf(result), 'ok');
              close();
              await load();
            } catch (error) {
              reportError(error, lifecycle);
            }
          },
        },
      ],
    });
    unregister = lifecycle.onCleanup(() => close());
  }

  await load();
  const stopPolling = lifecycle.poll(load, 10000, {
    immediate: false,
    backoff: true,
    onError: () => {
      if (lifecycle.active()) pollStatus.textContent = t('manager2.ui.common.staleData');
    },
  });
  return stopPolling;
}
