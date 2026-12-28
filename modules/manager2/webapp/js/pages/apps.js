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

import { BASE, api, get, uploadWithProgress, isAuthError } from '../api.js';
import {
  el, clear, table, stateBadge, toast, modal, confirm, drawer, actionMenu,
  labelFor, hintFor, tabList, busy, focusPlace, focusAgain, closeMenus,
  filterInput, applyRowFilter, searchText,
} from '../ui.js';
import { appSegment, appOf, appLabel, formatTimestamp, formatSeconds, formatMs } from '../format.js';
import { t } from '../i18n.js';
import { navigate } from '../router.js';

// How often the list of applications is asked for again.
const LIST_REFRESH_MS = 10000;
const MAX_IDLE_MINUTES = 2147483647;

function applicationRoute(app) {
  return '/apps/' + encodeURIComponent(app.host) + '/' + appSegment(app.path || '', app.version || '');
}

function applicationKey(app) {
  return (app.host || '') + ' ' + appLabel(app.path || '', app.version || '');
}

function applicationQuery(contextPath, version) {
  return '?path=' + encodeURIComponent(contextPath) + '&version=' + encodeURIComponent(version || '');
}

function request(lifecycle, method, path, body) {
  return api(method, path, body, { signal: lifecycle.signal });
}

function read(lifecycle, path) {
  return get(path, { signal: lifecycle.signal });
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

function refreshAfter(lifecycle, refresh) {
  if (!lifecycle.active()) return Promise.resolve();
  return Promise.resolve(refresh()).catch((error) => reportError(error, lifecycle));
}

function field(labelText, control, { hint = null, wide = false } = {}) {
  const nodes = [labelFor(control, labelText), control];
  if (hint) {
    const hintNode = el('span', { class: 'hint' }, hint);
    hintFor(control, hintNode);
    nodes.push(hintNode);
  }
  return el('div', { class: 'field' + (wide ? ' span-2' : '') }, nodes);
}

function checkField(labelText, control, { hint = null, wide = false } = {}) {
  const label = labelFor(control, labelText);
  label.classList.add('check');
  // Keep the input inside its label as well as associating them with "for".
  label.prepend(control);
  const nodes = [label];
  if (hint) {
    const hintNode = el('span', { class: 'hint' }, hint);
    hintFor(control, hintNode);
    nodes.push(hintNode);
  }
  return el('div', { class: 'field' + (wide ? ' span-2' : '') }, nodes);
}

function keyActivates(event, action) {
  if (event.key !== 'Enter' && event.key !== ' ') return;
  event.preventDefault();
  action();
}

function runWithBusy(action, control = document.activeElement) {
  if (control && control.tagName === 'BUTTON' && control.isConnected && !control.disabled) {
    // A confirmation must capture its opener while the control is enabled.
    // Restore that control before busy() disables it, then let busy() put the
    // focus back before the caller redraws the surrounding region.
    if (document.activeElement !== control) control.focus({ preventScroll: true });
    return busy(control, action);
  }
  return action();
}

function busyButton(label, className, disabled, action, title = null) {
  return el('button', {
    type: 'button', class: className, disabled, title,
    onclick: () => action(),
  }, label);
}

function busyActionMenu(actions) {
  let running = false;
  const wrapped = actions.map((action) => ({
    ...action,
    onclick: () => {
      if (running) return undefined;
      running = true;
      // Do not disable the opener before confirm() has captured it. The
      // mutation itself is wrapped by runWithBusy() after confirmation.
      return Promise.resolve().then(action.onclick).finally(() => {
        running = false;
      });
    },
  }));
  return actionMenu(wrapped);
}

// ============================ Application actions ============================

function currentApplication(app, getCurrentApps) {
  if (!getCurrentApps) return app;
  return getCurrentApps().get(applicationKey(app)) || null;
}

async function applicationLifecycle(app, action, lifecycle, refresh, getCurrentApps = null) {
  app = currentApplication(app, getCurrentApps);
  // The server is the final authority, but the page must not offer operations
  // which would interrupt the application hosting the manager itself.
  if (!app || app.self) return;
  const control = document.activeElement;
  const ok = action === 'start'
      ? true
      : await confirm({
        title: action === 'stop' ? t('manager2.ui.apps.stopConfirmTitle') : t('manager2.ui.apps.reloadConfirmTitle'),
        message: t('manager2.ui.apps.stopOrReloadConfirm', appLabel(app.path, app.version)),
        confirmLabel: action === 'stop' ? t('manager2.ui.common.stop') : t('manager2.ui.common.reload'),
        danger: false,
      });
  if (!ok || !lifecycle.active()) return;
  app = currentApplication(app, getCurrentApps);
  if (!app || app.self) return;

  try {
    const result = await runWithBusy(() => request(lifecycle, 'POST',
        '/api/apps/' + appSegment(app.path, app.version) + '/' + action +
        applicationQuery(app.path, app.version)), control);
    if (!lifecycle.active()) return;
    toast(messageOf(result), 'ok');
  } catch (error) {
    if (ignoredError(error, lifecycle)) return;
    reportError(error, lifecycle);
  }
  // A failed operation may have been attempted against an out-of-date row.
  await refreshAfter(lifecycle, refresh);
}

async function undeployApplication(app, lifecycle, refresh, getCurrentApps = null) {
  app = currentApplication(app, getCurrentApps);
  if (!app || app.self) return;
  const control = document.activeElement;
  const label = appLabel(app.path, app.version);
  const ok = await confirm({
    title: t('manager2.ui.apps.undeployConfirmTitle'),
    message: t('manager2.ui.apps.undeployConfirm', label),
    confirmLabel: t('manager2.ui.apps.undeploy'),
    danger: true,
    requireText: label,
  });
  if (!ok || !lifecycle.active()) return;
  app = currentApplication(app, getCurrentApps);
  if (!app || app.self) return;

  try {
    const result = await runWithBusy(() => request(lifecycle, 'DELETE',
        '/api/apps/' + appSegment(app.path, app.version) + applicationQuery(app.path, app.version)), control);
    if (!lifecycle.active()) return;
    toast(messageOf(result), 'ok');
  } catch (error) {
    if (ignoredError(error, lifecycle)) return;
    reportError(error, lifecycle);
  }
  await refreshAfter(lifecycle, refresh);
}

// ============================ Deploy modal =============================

function deployModal(lifecycle, onDeployed) {
  let tab = 'upload';

  const warInput = el('input', { type: 'file', accept: '.war', required: true, id: 'deploy-war' });
  warInput.addEventListener('change', () => warInput.removeAttribute('aria-invalid'));
  const uploadPath = el('input', { type: 'text', placeholder: '/myapp', id: 'deploy-path' });
  const uploadVersion = el('input', { type: 'text', id: 'deploy-version' });
  const uploadReplace = el('input', { type: 'checkbox', id: 'deploy-replace' });
  const uploadPane = el('div', {},
      field(t('manager2.ui.apps.warFile'), warInput),
      el('div', { class: 'form-grid' },
          field(t('manager2.ui.apps.contextPathOptional'), uploadPath,
              { hint: t('manager2.ui.apps.contextPathHint') }),
          field(t('manager2.ui.apps.versionOptional'), uploadVersion)),
      checkField(t('manager2.ui.apps.replaceExisting'), uploadReplace, { wide: true }));

  const serverPath = el('input', { type: 'text', placeholder: '/myapp', id: 'srv-path' });
  const serverVersion = el('input', { type: 'text', id: 'srv-version' });
  const serverConfig = el('input', { type: 'text', placeholder: 'http://.../context.xml', id: 'srv-config' });
  const serverWar = el('input', { type: 'text', placeholder: 'file:///.../myapp.war', id: 'srv-war' });
  const serverReplace = el('input', { type: 'checkbox', id: 'srv-replace' });
  const serverPane = el('div', { hidden: true },
      el('div', { class: 'form-grid' },
          field(t('manager2.ui.apps.contextPath'), serverPath),
          field(t('manager2.ui.apps.versionOptional'), serverVersion),
          field(t('manager2.ui.apps.xmlConfigOptional'), serverConfig, { wide: true }),
          field(t('manager2.ui.apps.warLocationOptional'), serverWar, { wide: true })),
      checkField(t('manager2.ui.apps.replaceExisting'), serverReplace, { wide: true }));

  const uploadTab = el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.apps.tabUpload'));
  const serverTab = el('button', { type: 'button', class: 'tab' }, t('manager2.ui.apps.tabServer'));
  const tabs = el('div', { class: 'tabs' }, uploadTab, serverTab);
  const markTab = tabList(tabs, [uploadPane, serverPane]);

  function selectTab(name) {
    tab = name;
    const upload = name === 'upload';
    uploadTab.classList.toggle('active', upload);
    serverTab.classList.toggle('active', !upload);
    uploadPane.hidden = !upload;
    serverPane.hidden = upload;
    markTab(upload ? 0 : 1);
  }

  uploadTab.addEventListener('click', () => selectTab('upload'));
  serverTab.addEventListener('click', () => selectTab('server'));
  uploadTab.addEventListener('keydown', (event) => keyActivates(event, () => selectTab('upload')));
  serverTab.addEventListener('keydown', (event) => keyActivates(event, () => selectTab('server')));
  selectTab('upload');

  const progressValue = el('div');
  const progress = el('div', {
    class: 'progress', hidden: true, role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100',
    'aria-valuenow': '0', 'aria-label': t('manager2.ui.apps.tabUpload'),
  }, progressValue);

  function showProgress(value) {
    if (!lifecycle.active() || !progress.isConnected) return;
    const percentage = Math.max(0, Math.min(100, Math.round(value)));
    progressValue.style.width = percentage + '%';
    progress.setAttribute('aria-valuenow', String(percentage));
    progress.setAttribute('aria-valuetext', percentage + '%');
  }

  let deploying = false;
  let uploadCanceled = false;
  let deployController = null;
  let unregister = () => {};

  function operationSignal() {
    const controller = new AbortController();
    deployController = controller;
    const onLifecycleAbort = () => controller.abort();
    if (lifecycle.signal) {
      if (lifecycle.signal.aborted) controller.abort();
      else lifecycle.signal.addEventListener('abort', onLifecycleAbort, { once: true });
    }
    return {
      signal: controller.signal,
      release: () => {
        if (lifecycle.signal) lifecycle.signal.removeEventListener('abort', onLifecycleAbort);
        if (deployController === controller) deployController = null;
      },
    };
  }

  const close = modal({
    title: t('manager2.ui.apps.deployTitle'),
    wide: true,
    onClose: () => unregister(),
    content: el('div', {}, tabs, uploadPane, serverPane, progress),
    actions: [
      {
        label: t('manager2.ui.common.cancel'),
        keepEnabled: true,
        onClick: (closeModal) => {
          uploadCanceled = true;
          if (deployController) deployController.abort();
          closeModal();
        },
      },
      {
        label: t('manager2.ui.apps.deploy'),
        class: 'btn-primary',
        onClick: async (closeModal) => {
          if (deploying) return;
          deploying = true;
          uploadCanceled = false;
          const operation = operationSignal();
          try {
            let result;
            if (tab === 'upload') {
              const file = warInput.files && warInput.files[0];
              if (!file) {
                warInput.setAttribute('aria-invalid', 'true');
                warInput.focus();
                toast(t('manager2.ui.apps.selectWarFirst'), 'warn');
                return;
              }
              warInput.removeAttribute('aria-invalid');
              const form = new FormData();
              form.append('war', file);
              const pathValue = uploadPath.value.trim();
              if (pathValue) form.append('path', pathValue);
              const version = uploadVersion.value.trim();
              if (version) form.append('version', version);
              if (uploadReplace.checked) form.append('replace', 'true');
              progress.hidden = false;
              showProgress(0);
              result = await uploadWithProgress('/api/apps/upload', form, showProgress, {
                signal: operation.signal,
              });
            } else {
              const body = {};
              const pathValue = serverPath.value.trim();
              if (pathValue) body.path = pathValue;
              const version = serverVersion.value.trim();
              if (version) body.version = version;
              const config = serverConfig.value.trim();
              if (config) body.config = config;
              const war = serverWar.value.trim();
              if (war) body.war = war;
              if (serverReplace.checked) body.replace = true;
              result = await api('POST', '/api/apps/deploy', body, { signal: operation.signal });
            }
            if (!lifecycle.active() || uploadCanceled) return;
            toast(messageOf(result), 'ok');
            closeModal();
            if (onDeployed) await onDeployed();
          } catch (error) {
            if (!uploadCanceled) reportError(error, lifecycle);
          } finally {
            operation.release();
            deploying = false;
            progress.hidden = true;
          }
        },
      },
    ],
  });
  unregister = lifecycle.onCleanup(() => close());
}

// ============================ Apps list ================================

export async function apps(container, params, path, lifecycle) {
  let filterText = '';
  let searchIndex = new Map();
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.nav.apps')),
          el('p', {}, t('manager2.ui.apps.subtitle')),
          el('span', { class: 'head-spacer' }),
          el('button', {
            type: 'button', class: 'btn btn-primary',
            onclick: () => deployModal(lifecycle, load),
          }, t('manager2.ui.apps.deployButton'))));
  const wrap = el('div', { class: 'card' },
      el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
  const listFilter = filterInput(t('manager2.ui.common.filter'), filterText, 'apps-filter', (value) => {
    filterText = value;
    applyRowFilter(wrap, filterText, searchIndex);
  });
  view.append(listFilter, wrap);
  container.append(view);

  // The last rendered list is kept as a snapshot. Polling does not redraw an
  // unchanged table, so an open menu or the keyboard's place is not lost.
  let shown = null;
  let loading = null;
  let again = false;
  let pollErrorShown = false;
  let currentApps = new Map();

  function appActions(app) {
    return busyActionMenu([
      app.available
          ? {
            label: t('manager2.ui.common.stop'), disabled: app.self,
            onclick: () => applicationLifecycle(app, 'stop', lifecycle, load, () => currentApps),
          }
          : {
            label: t('manager2.ui.common.start'), class: 'btn-primary', disabled: app.self,
            onclick: () => applicationLifecycle(app, 'start', lifecycle, load, () => currentApps),
          },
      {
        label: t('manager2.ui.common.reload'), disabled: !app.available || app.self,
        onclick: () => applicationLifecycle(app, 'reload', lifecycle, load, () => currentApps),
      },
      {
        label: t('manager2.ui.apps.tabSessions'),
        onclick: () => navigate(applicationRoute(app) + '?tab=sessions'),
      },
      {
        label: t('manager2.ui.apps.undeploy'), class: 'btn-danger', disabled: app.self,
        title: app.self ? t('manager2.ui.apps.cannotUndeploySelf') : t('manager2.ui.apps.undeploy'),
        onclick: () => undeployApplication(app, lifecycle, load, () => currentApps),
      },
    ]);
  }

  async function fetchAndRender() {
    let data;
    try {
      data = await read(lifecycle, '/api/apps');
    } catch (error) {
      if (ignoredError(error, lifecycle)) return;
      // Keep a previously rendered list visible during a later polling error.
      if (shown === null) showError(wrap, error);
      else if (!pollErrorShown) {
        pollErrorShown = true;
        toast(t('manager2.ui.common.staleData'), 'warn');
      }
      return;
    }
    if (!lifecycle.active()) return;
    pollErrorShown = false;
    const rows = data && Array.isArray(data.apps) ? data.apps : [];
    currentApps = new Map(rows.map((app) => [applicationKey(app), app]));
    const snapshot = JSON.stringify(rows);
    if (snapshot === shown) return;
    shown = snapshot;

    const place = focusPlace(wrap);
    closeMenus();
    clear(wrap);
    searchIndex = new Map(rows.map((app) => [String(applicationKey(app)),
      searchText(app.path, app.displayName, app.version, app.state, app.docBase, app.host)]));
    wrap.append(table({
      columns: [
        {
          key: 'path', label: t('manager2.ui.col.path'),
          render: (app) => el('a', {
            href: BASE + applicationRoute(app),
            onclick: (event) => {
              event.preventDefault();
              navigate(applicationRoute(app));
            },
          }, app.path === '' ? '/' : app.path),
        },
        { key: 'displayName', label: t('manager2.ui.apps.displayName'), muted: true },
        { key: 'version', label: t('manager2.ui.col.version'), muted: true, render: (app) => app.version || '-' },
        {
          key: 'state', label: t('manager2.ui.col.state'),
          render: (app) => stateBadge(app.available ? 'RUNNABLE' : 'STOPPED'),
        },
        { key: 'sessions', label: t('manager2.ui.col.sessions'), numeric: true },
        {
          key: 'docBase', label: t('manager2.ui.apps.docBase'), muted: true,
          render: (app) => el('code', {}, app.docBase || '-'),
        },
        { key: 'actions', label: t('manager2.ui.col.actions'), render: appActions },
      ],
      rows,
      rowKey: applicationKey,
      onRowClick: (app) => navigate(applicationRoute(app)),
      empty: t('manager2.ui.apps.noApps'),
      stackable: true,
    }));
    applyRowFilter(wrap, filterText, searchIndex);
    focusAgain(wrap, place);
  }

  function load() {
    if (!lifecycle.active()) return Promise.resolve();
    if (loading) {
      // Do not drop a refresh requested while another one is in flight.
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

  await load();
  if (!lifecycle.active()) return null;
  // PageLifecycle.poll pauses while hidden and refreshes immediately when the
  // tab becomes visible again.
  const stopPolling = lifecycle.poll(load, LIST_REFRESH_MS, { immediate: false });
  // Keep the old handler's optional cleanup useful to direct callers too.
  return stopPolling;
}

// ============================ App detail ===============================

export async function appDetail(container, params, path, lifecycle) {
  const host = params.host;
  // The version is part of the route: applications with the same context path
  // but different versions must not be confused by any request on this page.
  const { path: contextPath, version } = appOf(params.path || 'ROOT');
  const segment = appSegment(contextPath, version);
  const query = applicationQuery(contextPath, version);
  const metricsQuery = query + '&host=' + encodeURIComponent(host);
  const applicationPath = '/api/apps/' + segment;

  const stateElement = el('span', { id: 'app-state' });
  const view = el('div', {},
      el('div', { class: 'breadcrumb' },
          el('a', {
            href: BASE + '/apps',
            onclick: (event) => {
              event.preventDefault();
              navigate('/apps');
            },
          }, t('manager2.ui.nav.apps')),
          ' / ',
          document.createTextNode(appLabel(contextPath, version))),
      el('div', { class: 'page-head' },
          el('h1', { id: 'app-title' }, appLabel(contextPath, version)),
          stateElement));

  const tabButtons = [
    el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.apps.tabOverview')),
    el('button', { type: 'button', class: 'tab' }, t('manager2.ui.apps.tabSessions')),
    el('button', { type: 'button', class: 'tab' }, t('manager2.ui.apps.tabMetrics')),
  ];
  const tabs = el('div', { class: 'tabs' }, tabButtons);
  const paneNodes = [
    el('div', { class: 'pane' }, el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') })),
    el('div', { class: 'pane', hidden: true }),
    el('div', { class: 'pane', hidden: true }),
  ];
  const panes = el('div', {}, paneNodes);
  view.append(tabs, panes);
  container.append(view);

  const markTab = tabList(tabs, paneNodes);
  const loaded = [false, false, false];
  let overviewRequest = 0;
  let sessionsRequest = 0;
  let metricsRequest = 0;
  let sessionsHolder = null;
  let sessionFilter = '';
  let sessionSearchIndex = new Map();
  const selectedSessions = new Set();
  let sessionSortKey = 'lastAccessedTime';
  let sessionSortAsc = false;

  function showTab(index) {
    tabButtons.forEach((button, at) => button.classList.toggle('active', at === index));
    paneNodes.forEach((pane, at) => { pane.hidden = at !== index; });
    markTab(index);
  }

  function loadingNode() {
    return el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') });
  }

  function detailItem(label, value) {
    return [
      el('dt', {}, label),
      el('dd', {}, value && value.nodeType ? value : value === null || value === undefined ? '-' : String(value)),
    ];
  }

  function kpi(label, value) {
    return el('div', { class: 'card kpi' },
        el('span', { class: 'kpi-label' }, label),
        el('span', { class: 'kpi-value' }, value));
  }

  function refreshAfterChange() {
    const refreshes = [loadOverview()];
    if (loaded[1]) refreshes.push(loadSessionTable());
    if (loaded[2]) refreshes.push(loadMetrics());
    return Promise.all(refreshes).catch((error) => reportError(error, lifecycle));
  }

  async function changeApplication(app, action) {
    await applicationLifecycle(app, action, lifecycle, refreshAfterChange);
  }

  async function removeApplication(app) {
    await undeployApplication(app, lifecycle, refreshAfterChange);
  }

  // ---------------- Overview ----------------

  function renderOverview(app, place) {
    const pane = paneNodes[0];
    clear(pane);
    clear(stateElement);
    stateElement.append(stateBadge(app.available ? 'RUNNABLE' : 'STOPPED'));

    const actions = el('div', { class: 'row-actions app-actions' },
        app.available
            ? busyButton(t('manager2.ui.common.stop'), 'btn', app.self,
                () => changeApplication(app, 'stop'))
            : busyButton(t('manager2.ui.common.start'), 'btn btn-primary', app.self,
                () => changeApplication(app, 'start')),
        busyButton(t('manager2.ui.common.reload'), 'btn', !app.available || app.self,
            () => changeApplication(app, 'reload')),
        busyButton(t('manager2.ui.apps.undeploy'), 'btn btn-danger', app.self, () => removeApplication(app),
            app.self ? t('manager2.ui.apps.cannotUndeploySelf') : t('manager2.ui.apps.undeploy')));

    const details = el('dl', { class: 'kv' },
        detailItem(t('manager2.ui.col.host'), host),
        detailItem(t('manager2.ui.col.path'), contextPath === '' ? '/' : contextPath),
        detailItem(t('manager2.ui.apps.displayName'), app.displayName || '-'),
        detailItem(t('manager2.ui.col.version'), app.version || '-'),
        detailItem(t('manager2.ui.apps.docBase'), el('code', {}, app.docBase || '-')),
        detailItem(t('manager2.ui.apps.sessionTimeout'),
            app.sessionTimeout != null ? t('manager2.ui.apps.minutes', app.sessionTimeout) : '-'),
        detailItem(t('manager2.ui.dashboard.kpi.activeSessions'), app.sessions == null ? '-' : String(app.sessions)));

    pane.append(el('div', { class: 'card' },
        el('h3', {}, t('manager2.ui.apps.details')),
        actions,
        details));
    focusAgain(pane, place);
  }

  async function loadOverview() {
    const pane = paneNodes[0];
    const requestNumber = ++overviewRequest;
    if (!lifecycle.active()) return;
    // Capture the action's focus before the loading spinner replaces it. The
    // same place is used when the refreshed overview is drawn.
    const place = focusPlace(pane);
    clear(pane);
    pane.append(loadingNode());
    let data;
    try {
      data = await read(lifecycle, '/api/apps' + query);
    } catch (error) {
      if (requestNumber !== overviewRequest || ignoredError(error, lifecycle)) return;
      loaded[0] = false;
      showError(pane, error);
      focusAgain(pane, place);
      return;
    }
    if (!lifecycle.active() || requestNumber !== overviewRequest) return;
    const appsForHost = data && Array.isArray(data.apps) ? data.apps : [];
    const app = appsForHost.find((candidate) => candidate.host === host && candidate.path === contextPath
        && (candidate.version || '') === version);
    if (!app) {
      clear(pane);
      clear(stateElement);
      pane.append(el('div', { class: 'empty' }, t('manager2.ui.apps.notFound')));
      focusAgain(pane, place);
      return;
    }
    loaded[0] = true;
    renderOverview(app, place);
  }

  // ---------------- Sessions ----------------

  function selectedSessionIds() {
    return Array.from(selectedSessions);
  }

  async function expireIdle(idleInput, button) {
    const raw = idleInput.value.trim();
    const idle = Number(raw);
    if (!raw || !Number.isInteger(idle) || idle < 0 || idle > MAX_IDLE_MINUTES) {
      idleInput.setAttribute('aria-invalid', 'true');
      idleInput.focus();
      toast(t('manager2.ui.apps.idleTimeoutNeeded'), 'warn');
      return;
    }
    idleInput.removeAttribute('aria-invalid');
    let changed = false;
    try {
      const result = await runWithBusy(
          () => request(lifecycle, 'POST', applicationPath + '/expire' + query, { idle }), button);
      if (!lifecycle.active()) return;
      toast(messageOf(result), 'ok');
      idleInput.value = '';
      selectedSessions.clear();
      changed = true;
    } catch (error) {
      reportError(error, lifecycle);
    }
    if (changed && lifecycle.active()) await Promise.all([loadSessionTable(), loadOverview()]);
  }

  async function invalidateSelected(button) {
    const selected = selectedSessionIds();
    if (selected.length === 0) {
      toast(t('manager2.ui.apps.selectSessions'), 'warn');
      return;
    }
    const ok = await confirm({
      title: t('manager2.ui.apps.invalidateSessionsTitle'),
      message: t('manager2.ui.apps.invalidateSessionsConfirm', selected.length),
      confirmLabel: t('manager2.ui.apps.invalidate'),
      danger: true,
    });
    if (!ok || !lifecycle.active()) return;
    let changed = false;
    try {
      const result = await runWithBusy(() => request(lifecycle, 'POST',
          applicationPath + '/sessions/invalidate' + query, { ids: selected }), button);
      if (!lifecycle.active()) return;
      toast(messageOf(result), 'ok');
      selectedSessions.clear();
      changed = true;
    } catch (error) {
      reportError(error, lifecycle);
    }
    if (changed && lifecycle.active()) await Promise.all([loadSessionTable(), loadOverview()]);
  }

  function makeSessionControls() {
    const idleInput = el('input', {
      type: 'number', min: '0', max: String(MAX_IDLE_MINUTES), step: '1', id: 'expire-idle',
      placeholder: t('manager2.ui.apps.idleMinutesPlaceholder'), class: 'expire-idle-input',
    });
    const expireButton = el('button', {
      type: 'button', class: 'btn btn-sm',
      onclick: () => expireIdle(idleInput, expireButton),
    }, t('manager2.ui.apps.expireIdle'));
    const invalidateButton = el('button', {
      type: 'button', class: 'btn btn-sm btn-danger',
      onclick: () => invalidateSelected(invalidateButton),
    }, t('manager2.ui.apps.invalidateSelected'));
    sessionsHolder = el('div', { class: 'sessions-table', id: 'sessions-table' });
    const controls = el('div', { class: 'row-actions session-controls' },
        el('div', { class: 'field' }, labelFor(idleInput, t('manager2.ui.apps.idleMinutesPlaceholder')), idleInput),
        expireButton,
        el('span', { class: 'head-spacer' }),
        invalidateButton);
    const filter = filterInput(t('manager2.ui.common.filter'), sessionFilter, 'session-filter', (value) => {
      sessionFilter = value;
      applyRowFilter(sessionsHolder, sessionFilter, sessionSearchIndex);
    });
    clear(paneNodes[1]);
    paneNodes[1].append(filter, controls, sessionsHolder);
  }

  async function loadSessions() {
    if (!sessionsHolder) makeSessionControls();
    await loadSessionTable();
  }

  async function loadSessionTable() {
    if (!sessionsHolder || !lifecycle.active()) return;
    const requestNumber = ++sessionsRequest;
    const requestedKey = sessionSortKey;
    const requestedAsc = sessionSortAsc;
    const url = applicationPath + '/sessions' + query +
        '&sort=' + encodeURIComponent(requestedKey) + '&order=' + (requestedAsc ? 'ASC' : 'DESC');
    let data;
    try {
      data = await read(lifecycle, url);
    } catch (error) {
      if (requestNumber !== sessionsRequest || ignoredError(error, lifecycle)) return;
      loaded[1] = false;
      showError(sessionsHolder, error);
      return;
    }
    if (!lifecycle.active() || requestNumber !== sessionsRequest) return;
    sessionSortKey = data && data.sort ? data.sort : requestedKey;
    sessionSortAsc = data && data.order ? data.order === 'ASC' : requestedAsc;
    const sessions = data && Array.isArray(data.sessions) ? data.sessions : [];
    const currentSessionIds = new Set(sessions.map((session) => session.id));
    for (const id of selectedSessions) {
      if (!currentSessionIds.has(id)) selectedSessions.delete(id);
    }

    const place = focusPlace(sessionsHolder);
    clear(sessionsHolder);
    sessionSearchIndex = new Map(sessions.map((session) => [String(session.id),
      searchText(session.id, session.user, session.active
          ? t('manager2.ui.apps.sessionActive') : t('manager2.ui.apps.sessionProxy'))]));
    sessionsHolder.append(table({
      columns: [
        {
          key: 'check', label: '',
          render: (session) => el('input', {
            type: 'checkbox', class: 'session-check', dataset: { id: session.id },
            checked: selectedSessions.has(session.id),
            'aria-label': t('manager2.ui.apps.selectSession', session.id),
            onchange: (event) => {
              if (event.currentTarget.checked) selectedSessions.add(session.id);
              else selectedSessions.delete(session.id);
            },
          }),
        },
        {
          key: 'id', label: t('manager2.ui.apps.colId'), sortable: true, rowAction: 'dialog',
          render: (session) => el('code', {}, session.id),
        },
        { key: 'user', label: t('manager2.ui.col.user'), sortable: true, render: (session) => session.user || '-' },
        {
          key: 'creationTime', label: t('manager2.ui.apps.colCreated'), sortable: true,
          render: (session) => formatTimestamp(session.creationTime),
        },
        {
          key: 'lastAccessedTime', label: t('manager2.ui.apps.colLastAccessed'), sortable: true,
          render: (session) => formatTimestamp(session.lastAccessedTime),
        },
        {
          key: 'maxInactiveInterval', label: t('manager2.ui.apps.colTimeout'), sortable: true, numeric: true,
          render: (session) => session.maxInactiveInterval == null ? '-' : String(session.maxInactiveInterval),
        },
        {
          key: 'active', label: t('manager2.ui.col.state'),
          render: (session) => el('span', { class: 'badge ' + (session.active ? 'ok' : 'stop') },
              session.active ? t('manager2.ui.apps.sessionActive') : t('manager2.ui.apps.sessionProxy')),
        },
      ],
      rows: sessions,
      sortKey: sessionSortKey,
      sortAsc: sessionSortAsc,
      onSort: (key) => {
        sessionSortAsc = sessionSortKey === key ? !sessionSortAsc : true;
        sessionSortKey = key;
        return loadSessionTable();
      },
      onRowClick: (session) => sessionDrawer(session),
      rowKey: (session) => session.id,
      empty: t('manager2.ui.apps.noSessions'),
      stackable: true,
    }));
    applyRowFilter(sessionsHolder, sessionFilter, sessionSearchIndex);
    loaded[1] = true;
    focusAgain(sessionsHolder, place);
  }

  function sessionDrawer(session) {
    let open = true;
    let close = null;
    let unregister = () => {};
    const attributesHolder = el('div', { id: 'attr-holder' }, loadingNode());

    async function invalidateSession() {
      const ok = await confirm({
        title: t('manager2.ui.apps.invalidateSessionTitle'),
        message: t('manager2.ui.apps.invalidateSessionConfirm', session.id),
        confirmLabel: t('manager2.ui.apps.invalidate'),
        danger: true,
      });
      if (!ok || !lifecycle.active() || !open) return;
      let changed = false;
      try {
        const result = await runWithBusy(() => request(lifecycle, 'POST',
            applicationPath + '/sessions/invalidate' + query, { ids: [session.id] }), invalidateButton);
        if (!lifecycle.active()) return;
        toast(messageOf(result), 'ok');
        selectedSessions.delete(session.id);
        changed = true;
      } catch (error) {
        reportError(error, lifecycle);
      }
      if (!changed || !lifecycle.active()) return;
      if (open && close) close();
      await Promise.all([loadSessionTable(), loadOverview()]);
    }

    const invalidateButton = el('button', {
      type: 'button', class: 'btn btn-sm btn-danger', onclick: invalidateSession,
    }, t('manager2.ui.apps.invalidateSession'));

    const body = el('div', {},
        el('dl', { class: 'kv session-details' },
            el('dt', {}, t('manager2.ui.apps.colId')), el('dd', {}, el('code', {}, session.id)),
            el('dt', {}, t('manager2.ui.col.user')), el('dd', {}, session.user || '-'),
            el('dt', {}, t('manager2.ui.apps.colLocale')), el('dd', {}, session.locale || '-'),
            el('dt', {}, t('manager2.ui.apps.colCreated')), el('dd', {}, formatTimestamp(session.creationTime)),
            el('dt', {}, t('manager2.ui.apps.colLastAccessed')), el('dd', {}, formatTimestamp(session.lastAccessedTime)),
            el('dt', {}, t('manager2.ui.apps.timeoutLabel')),
            el('dd', {}, session.maxInactiveInterval == null ? '-' : t('manager2.ui.apps.seconds', session.maxInactiveInterval))),
        el('div', { class: 'row-actions app-actions' }, invalidateButton),
        el('h3', {}, t('manager2.ui.apps.attributes')),
        attributesHolder);

    close = drawer({
      title: t('manager2.ui.apps.sessionTitle', session.id),
      content: body,
      onClose: () => {
        open = false;
        unregister();
      },
    });
    unregister = lifecycle.onCleanup(() => {
      open = false;
      close();
    });

    async function removeAttribute(attribute, button) {
      const ok = await confirm({
        title: t('manager2.ui.apps.removeAttributeTitle'),
        message: t('manager2.ui.apps.removeAttributeConfirm', attribute.name),
        confirmLabel: t('manager2.ui.common.remove'),
        danger: true,
      });
      if (!ok || !lifecycle.active() || !open) return;
      let changed = false;
      try {
        // Free text belongs in the JSON body, never in a URL segment: an
        // attribute can be named ".." or "a/b".
        await runWithBusy(() => request(lifecycle, 'POST',
            applicationPath + '/sessions/attributes/remove' + query,
            { id: session.id, name: attribute.name }), button);
        if (!lifecycle.active()) return;
        toast(t('manager2.ui.apps.attributeRemoved'), 'ok');
        changed = true;
      } catch (error) {
        reportError(error, lifecycle);
      }
      if (!changed || !lifecycle.active()) return;
      if (open && close) close();
      await Promise.all([loadSessionTable(), loadOverview()]);
    }

    async function loadAttributes() {
      try {
        const detail = await read(lifecycle, applicationPath + '/sessions/' + encodeURIComponent(session.id) + query);
        if (!lifecycle.active() || !open) return;
        clear(attributesHolder);
        const attributes = detail && Array.isArray(detail.attributes) ? detail.attributes : [];
        attributesHolder.append(table({
          columns: [
            { key: 'name', label: t('manager2.ui.col.name'), render: (attribute) => el('code', {}, attribute.name) },
            {
              key: 'class', label: t('manager2.ui.apps.colClass'), muted: true,
              render: (attribute) => el('code', {}, attribute.class || '-'),
            },
            {
              key: 'value', label: t('manager2.ui.apps.colValue'),
              render: (attribute) => el('code', {}, attribute.value === null || attribute.value === undefined || attribute.value === ''
                  ? '-' : attribute.value),
            },
            {
              key: 'actions', label: t('manager2.ui.col.actions'),
              render: (attribute) => {
                const button = el('button', {
                  type: 'button', class: 'btn btn-sm btn-danger',
                  onclick: () => removeAttribute(attribute, button),
                }, t('manager2.ui.common.remove'));
                return button;
              },
            },
          ],
          rows: attributes,
          rowKey: (attribute) => attribute.name,
          empty: t('manager2.ui.apps.noAttributes'),
        }));
      } catch (error) {
        if (!lifecycle.active() || !open || ignoredError(error, lifecycle)) return;
        showError(attributesHolder, error);
      }
    }

    loadAttributes();
  }

  // ---------------- Metrics ----------------

  async function loadMetrics() {
    const pane = paneNodes[2];
    const requestNumber = ++metricsRequest;
    if (!lifecycle.active()) return;
    clear(pane);
    pane.append(loadingNode());
    let data;
    try {
      data = await read(lifecycle, '/api/status/apps/' + segment + metricsQuery);
    } catch (error) {
      if (requestNumber !== metricsRequest || ignoredError(error, lifecycle)) return;
      loaded[2] = false;
      showError(pane, error);
      return;
    }
    if (!lifecycle.active() || requestNumber !== metricsRequest) return;

    const manager = data && data.manager ? data.manager : {};
    pane.replaceChildren(el('div', { class: 'grid kpis' },
        kpi(t('manager2.ui.dashboard.kpi.activeSessions'), manager.activeSessions == null ? '-' : String(manager.activeSessions)),
        kpi(t('manager2.ui.apps.expiredSessions'), manager.expiredSessions == null ? '-' : String(manager.expiredSessions)),
        // The session manager reports these two lifetimes in seconds.
        kpi(t('manager2.ui.apps.avgSessionLifetime'), manager.sessionAverageAliveTime == null
            ? '-' : formatSeconds(manager.sessionAverageAliveTime)),
        kpi(t('manager2.ui.apps.maxSessionLife'), manager.sessionMaxAliveTime == null
            ? '-' : formatSeconds(manager.sessionMaxAliveTime))));

    if (data && data.jsp) {
      pane.append(el('div', { class: 'card' },
          el('h3', {}, t('manager2.ui.apps.jsps')),
          el('dl', { class: 'kv' },
              el('dt', {}, t('manager2.ui.apps.jspFiles')),
              el('dd', {}, data.jsp.jspCount == null ? '-' : String(data.jsp.jspCount)),
              el('dt', {}, t('manager2.ui.apps.reloads')),
              el('dd', {}, data.jsp.jspReloadCount == null ? '-' : String(data.jsp.jspReloadCount)))));
    }

    pane.append(el('div', { class: 'card' },
        el('h3', {}, t('manager2.ui.apps.servlets')),
        table({
          columns: [
            { key: 'name', label: t('manager2.ui.col.name'), render: (wrapper) => el('code', {}, wrapper.name) },
            {
              key: 'mappings', label: t('manager2.ui.apps.mappings'), muted: true,
              render: (wrapper) => (wrapper.mappings || []).join(', ') || '-',
            },
            { key: 'requestCount', label: t('manager2.ui.col.requests'), numeric: true },
            { key: 'errorCount', label: t('manager2.ui.col.errors'), numeric: true },
            {
              key: 'processingTime', label: t('manager2.ui.monitoring.col.processingTime'), numeric: true,
              render: (wrapper) => formatMs(wrapper.processingTime),
            },
            {
              key: 'maxTime', label: t('manager2.ui.apps.colMaxTime'), numeric: true,
              render: (wrapper) => formatMs(wrapper.maxTime),
            },
          ],
          rows: data && Array.isArray(data.wrappers) ? data.wrappers : [],
          empty: t('manager2.ui.common.noData'),
          stackable: true,
        })));
    loaded[2] = true;
  }

  function syncTabUrl(index) {
    try {
      const url = new URL(window.location.href);
      if (index === 0) url.searchParams.delete('tab');
      else url.searchParams.set('tab', index === 1 ? 'sessions' : 'metrics');
      window.history.replaceState(window.history.state, '', url.pathname + url.search);
    } catch (error) {
      // URL state is a convenience; the tab still works without it.
    }
  }

  function selectTab(index) {
    showTab(index);
    syncTabUrl(index);
    // Revisit and reselecting a tab is also an explicit refresh request.
    loaded[index] = true;
    if (index === 0) loadOverview();
    else if (index === 1) loadSessions();
    else loadMetrics();
  }

  tabButtons.forEach((button, index) => {
    lifecycle.listen(button, 'click', () => selectTab(index));
    lifecycle.listen(button, 'keydown', (event) => keyActivates(event, () => selectTab(index)));
  });

  // A sessions row action can deep-link directly to this tab.
  const requestedTab = new URLSearchParams(window.location.search).get('tab');
  const initialTab = requestedTab === 'sessions' ? 1 : requestedTab === 'metrics' ? 2 : 0;
  showTab(initialTab);
  syncTabUrl(initialTab);
  loaded[initialTab] = true;
  if (initialTab === 0) {
    loaded[0] = true;
    await loadOverview();
  } else {
    // The header badge belongs to the page, not only to the Overview pane.
    // Load it in the background when a deep link selects another tab.
    loaded[0] = true;
    loadOverview();
    if (initialTab === 1) await loadSessions();
    else await loadMetrics();
  }
  return null;
}
