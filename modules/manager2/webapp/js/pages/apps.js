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

import { BASE, api, getCsrfToken, setCsrfToken, isPage, signedOut } from '../api.js';
import { navigate } from '../router.js';
import { freshList } from '../list.js';
import { el, clear, table, appStateBadge, toast, modal, confirm, drawer, itemActions, notice, focusPlace,
    focusAgain, pageHead, tabList, labelled, findField, formatTimestamp, formatSeconds, formatMs, appSegment, appOf,
    appLabel, said, marked } from '../ui.js';
import { t } from '../i18n.js';

// How many sessions are shown at first, and how many more every time more are asked for.
const SESSIONS_STEP = 100;
// For how many minutes nobody used the sessions that can be ended together.
const UNUSED_FOR = [5, 15, 30, 60, 1440];

const WORKING = {
  start: 'manager2.ui.apps.working.start',
  stop: 'manager2.ui.apps.working.stop',
  reload: 'manager2.ui.apps.working.reload',
  undeploy: 'manager2.ui.apps.working.undeploy',
};

const DONE = {
  start: 'manager2.ui.apps.done.start',
  stop: 'manager2.ui.apps.done.stop',
  reload: 'manager2.ui.apps.done.reload',
  undeploy: 'manager2.ui.apps.done.undeploy',
};

export function appUrl(app) {
  return '/apps/' + app.host + '/' + appSegment(app.path, app.version);
}

/** What an application is called: the name it gives itself, or its path when it has none. */
export function appName(app) {
  return app.displayName || appLabel(app.path, app.version);
}

/** Where an application is, for reading: its path, and its version when it has one. */
export function appPlace(app) {
  const path = app.path === '' ? '/' : app.path;
  return app.version ? t('manager2.ui.apps.pathAndVersion', path, app.version) : path;
}

/** A link to a page of the manager. */
export function pageLink(route, attrs, text) {
  return el('a', {
    ...attrs,
    href: BASE + route,
    onclick: (event) => {
      // A click that asks for a new tab or window is the business of the browser.
      if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault();
      navigate(route);
    },
  }, text);
}

/**
 * The entry that opens an application itself. Of several versions that run side by side, Tomcat gives the newest to
 * whoever comes without a session: the others cannot be opened from here, and say so.
 *
 * @param {object} app the application
 * @param {Array<object>} all the applications of the host, the versions of one in their order
 */
function openEntry(app, all) {
  const newest = all.filter((other) => other.path === app.path && other.state === 'running').pop();
  const older = app.state === 'running' && newest && newest.version !== app.version;
  return {
    label: t('manager2.ui.apps.open'),
    disabled: app.self || app.state !== 'running' || older,
    note: older ? t('manager2.ui.apps.openOlder', newest.version)
        : t(app.state === 'running' ? 'manager2.ui.apps.openNote' : 'manager2.ui.apps.openNotRunning'),
    // With the address of the server: a path that begins with two slashes would be the address of another one.
    href: window.location.origin + app.path.split('/').map(encodeURIComponent).join('/') + '/',
  };
}

/** The way from an application that did not start to the errors in the log. */
export function logLink(app) {
  return pageLink('/logs?' + (app.log ? 'file=' + encodeURIComponent(app.log) + '&' : '') + 'level=SEVERE', {},
      t('manager2.ui.apps.seeLog'));
}

// ============================ Actions ==================================

/**
 * The state of an application: what is being done to it, or else what the server says, with the way to the log when
 * it did not start.
 */
function appState(app, working) {
  if (working) return el('span', { class: 'badge info' }, t(WORKING[working]));
  if (app.state !== 'failed') return appStateBadge(app.state);
  return el('div', { class: 'app-failed' }, appStateBadge(app.state), logLink(app));
}

/**
 * The buttons of an application.
 *
 * @param {object} app the application
 * @param {object} opts { all: the applications of the host, working: what is being done to it right now, small,
 *          describedBy (see itemActions),
 *          act(action): called when a button is used }
 */
function appActions(app, { all, working, small, describedBy, act }) {
  const running = app.state === 'running';
  return itemActions({
    shown: [
      running
          ? { label: t('manager2.ui.common.stop'), disabled: app.self, onclick: () => act('stop') }
          : { label: t('manager2.ui.common.start'), disabled: app.state === 'starting', onclick: () => act('start') },
      { label: t('manager2.ui.common.reload'), disabled: !running || app.self, onclick: () => act('reload') },
    ],
    more: [openEntry(app, all), {
      label: t('manager2.ui.apps.undeploy'), class: 'btn-danger', disabled: app.self, onclick: () => act('undeploy'),
    }],
    busy: Boolean(working), small, describedBy,
  });
}

/**
 * What a dialog about an application says: where the application is, when its title has only the name, and then one
 * thing after the other.
 */
function aboutApp(app, ...sentences) {
  return el('div', { class: 'dialog-text' },
      app.displayName ? el('p', { class: 'app-place' }, appPlace(app)) : null,
      sentences.map((sentence) => el('p', {}, sentence)));
}

/** What happens to the sessions of what is stopped, for el (see said). */
export function sessionsLost(count) {
  if (count === 0) return t('manager2.ui.apps.sessionsLostNone');
  return count === 1 ? t('manager2.ui.apps.sessionsLostOne') : said('manager2.ui.apps.sessionsLostMany', count);
}

/**
 * Ask before something is done to an application, by what it costs: nothing for a start, a click when its users are
 * interrupted, and its name typed when it cannot be undone.
 */
function agreed(app, action) {
  if (action === 'start') return Promise.resolve(true);
  if (action === 'undeploy') {
    const name = appLabel(app.path, app.version);
    return confirm({
      title: said('manager2.ui.apps.undeployConfirmTitle', appName(app)),
      message: aboutApp(app, t('manager2.ui.apps.undeployConfirm')),
      confirmLabel: t('manager2.ui.apps.undeploy'),
      danger: true,
      requireText: name,
    });
  }
  const stop = action === 'stop';
  return confirm({
    title: said(stop ? 'manager2.ui.apps.stopConfirmTitle' : 'manager2.ui.apps.reloadConfirmTitle', appName(app)),
    message: aboutApp(app, t(stop ? 'manager2.ui.apps.stopConfirm' : 'manager2.ui.apps.reloadConfirm'),
        sessionsLost(app.sessions)),
    confirmLabel: t(stop ? 'manager2.ui.common.stop' : 'manager2.ui.common.reload'),
  });
}

/**
 * Do something to an application, once whoever asked for it has agreed.
 *
 * @param {object} app the application
 * @param {string} action 'start', 'stop', 'reload' or 'undeploy'
 * @param {object} page { working(action): shows what is being done, and null that it is over,
 *          finished(succeeded): shows the application as it is now }
 */
async function act(app, action, page) {
  if (!(await agreed(app, action))) return;
  const query = '?path=' + encodeURIComponent(app.path) + '&version=' + encodeURIComponent(app.version || '');
  const url = '/api/apps/' + appSegment(app.path, app.version);
  let succeeded = false;
  page.working(action);
  try {
    if (action === 'undeploy') {
      await api('DELETE', url + query);
    } else {
      await api('POST', url + '/' + action + query);
    }
    succeeded = true;
    toast(said(DONE[action], appName(app)), 'ok');
  } catch (err) {
    toast(err.message, 'error');
  }
  page.working(null);
  // After a failure as well: it may have failed because the page was out of date.
  await page.finished(succeeded);
}

// ============================ Apps list ================================

export async function apps(container) {
  const list = freshList({ ask: async () => (await api('GET', '/api/apps')).apps, draw });
  container.append(el('div', {},
      pageHead(t('manager2.ui.nav.apps'), t('manager2.ui.apps.subtitle'),
          el('button', { type: 'button', class: 'btn btn-primary', onclick: () => deployModal(list.load) },
              t('manager2.ui.apps.deployButton'))),
      list.outOfDate, list.card));

  // What is being done to which application right now
  const working = new Map();

  const keyOf = (app) => app.host + ' ' + appLabel(app.path, app.version);

  function actionsCell(app, row, all) {
    const nameId = 'app-' + row;
    const cell = appActions(app, {
      all,
      working: working.get(keyOf(app)), small: true,
      describedBy: nameId + (app.self ? ' ' + nameId + '-note' : ''),
      act: (action) => act(app, action, {
        working: (what) => {
          if (what) working.set(keyOf(app), what);
          else working.delete(keyOf(app));
          list.redraw();
        },
        finished: list.load,
      }),
    });
    return app.self
        ? el('div', {}, cell, el('div', { class: 'hint', id: nameId + '-note' }, t('manager2.ui.apps.selfNote')))
        : cell;
  }

  function draw(all, among) {
    const rows = among(all, t('manager2.ui.apps.find'),
        (a) => [appName(a), appPlace(a), appStateBadge(a.state).textContent].join(' '));
    return table({
      columns: [
        {
          key: 'application', label: t('manager2.ui.apps.application'), part: 'title',
          render: (a) => el('div', { id: 'app-' + all.indexOf(a) },
              pageLink(appUrl(a), { class: 'app-name' }, appName(a)),
              a.displayName ? el('div', { class: 'app-place' }, appPlace(a)) : null),
        },
        {
          key: 'state', label: t('manager2.ui.col.state'),
          render: (a) => appState(a, working.get(keyOf(a))),
        },
        {
          key: 'sessions', label: t('manager2.ui.col.sessions'), numeric: true,
          // The short way to the list of the sessions
          render: (a) => (a.sessions > 0
              ? pageLink(appUrl(a) + '?tab=sessions',
                  { 'aria-label': t('manager2.ui.apps.sessionsOf', a.sessions, appName(a)) }, String(a.sessions))
              : a.sessions),
        },
        {
          key: 'actions', label: t('manager2.ui.col.actions'), part: 'actions',
          render: (a) => actionsCell(a, all.indexOf(a), all),
        }],
      rows,
      rowKey: keyOf,
      onRowClick: (a) => navigate(appUrl(a)),
      empty: t(all.length > 0 ? 'manager2.ui.common.nothingFound' : 'manager2.ui.apps.noApps'),
      stackable: true,
    });
  }

  await list.start();
}

// ============================ Deploy modal =============================

/**
 * @param {function} deployed called when an application was deployed, whether or not it started
 */
function deployModal(deployed) {
  let tab = 'upload';

  const uploadPane = el('div', {},
      // Every label is tied to its field (for), and the hint of a field to the field: a screen reader reads both
      // when the field gets the focus.
      el('div', { class: 'field' },
          el('label', { for: 'deploy-war' }, t('manager2.ui.apps.warFile')),
          el('input', { type: 'file', accept: '.war', id: 'deploy-war' })),
      el('div', { class: 'form-grid' },
          el('div', { class: 'field' },
              el('label', { for: 'deploy-path' }, t('manager2.ui.apps.contextPathOptional')),
              el('input', { type: 'text', id: 'deploy-path', placeholder: '/myapp', 'aria-describedby': 'deploy-path-hint' }),
              el('span', { class: 'hint', id: 'deploy-path-hint' }, t('manager2.ui.apps.contextPathHint'))),
          el('div', { class: 'field' },
              el('label', { for: 'deploy-version' }, t('manager2.ui.apps.versionOptional')),
              el('input', { type: 'text', id: 'deploy-version' })),
          replaceField('deploy-replace')));

  const serverPane = el('div', { style: 'display:none' },
      el('div', { class: 'form-grid' },
          el('div', { class: 'field' },
              el('label', { for: 'srv-path' }, t('manager2.ui.apps.contextPath')),
              el('input', { type: 'text', id: 'srv-path', placeholder: '/myapp' })),
          el('div', { class: 'field' },
              el('label', { for: 'srv-version' }, t('manager2.ui.apps.versionOptional')),
              el('input', { type: 'text', id: 'srv-version' })),
          el('div', { class: 'field span-2' },
              el('label', { for: 'srv-config' }, t('manager2.ui.apps.xmlConfigOptional')),
              el('input', { type: 'text', id: 'srv-config', placeholder: 'http://.../context.xml' })),
          el('div', { class: 'field span-2' },
              el('label', { for: 'srv-war' }, t('manager2.ui.apps.warLocationOptional')),
              el('input', { type: 'text', id: 'srv-war', placeholder: 'file:///.../myapp.war' })),
          replaceField('srv-replace')));

  const tabs = el('div', { class: 'tabs' },
      el('button', { type: 'button', class: 'tab active', onclick: () => switchTab('upload') }, t('manager2.ui.apps.tabUpload')),
      el('button', { type: 'button', class: 'tab', onclick: () => switchTab('server') }, t('manager2.ui.apps.tabServer')));

  const markTab = tabList(tabs, [uploadPane, serverPane]);
  markTab(0);

  function switchTab(name) {
    tab = name;
    tabs.querySelectorAll('.tab').forEach((tab, i) => {
      tab.classList.toggle('active', (i === 0) === (name === 'upload'));
    });
    uploadPane.style.display = name === 'upload' ? '' : 'none';
    serverPane.style.display = name === 'server' ? '' : 'none';
    markTab(name === 'upload' ? 0 : 1);
  }

  // The bar of the upload says how far it is to a screen reader as well.
  const progress = el('div', {
    class: 'progress', style: 'display:none', role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100',
    'aria-valuenow': '0', 'aria-label': t('manager2.ui.apps.tabUpload'),
  }, el('div'));
  let busy = false;
  // Closing the dialog, whichever way, ends an upload that is still under way: it went on, and the application that
  // the user had thought better of was deployed.
  const upload = new AbortController();

  modal({
    title: t('manager2.ui.apps.deployTitle'),
    wide: true,
    onClose: () => upload.abort(),
    content: el('div', {},
        tabs,
        uploadPane,
        serverPane,
        progress),
    actions: [
      { label: t('manager2.ui.common.cancel') },
      {
        label: t('manager2.ui.apps.deploy'),
        class: 'btn-primary',
        onClick: async (c) => {
          if (busy) return;
          busy = true;
          try {
            let message;
            if (tab === 'upload') {
              const fileInput = document.getElementById('deploy-war');
              const file = fileInput.files[0];
              if (!file) {
                toast(t('manager2.ui.apps.selectWarFirst'), 'warn');
                return;
              }
              const fd = new FormData();
              fd.append('war', file);
              const pathValue = document.getElementById('deploy-path').value.trim();
              if (pathValue) fd.append('path', pathValue);
              const version = document.getElementById('deploy-version').value.trim();
              if (version) fd.append('version', version);
              if (document.getElementById('deploy-replace').checked) fd.append('replace', 'true');
              progress.style.display = '';
              progress.firstChild.style.width = '0%';
              progress.setAttribute('aria-valuenow', '0');
              message = await uploadWithProgress('/api/apps/upload', fd, (p) => {
                progress.firstChild.style.width = p + '%';
                progress.setAttribute('aria-valuenow', String(p));
              }, upload.signal);
            } else {
              const body = {};
              const pathValue = document.getElementById('srv-path').value.trim();
              if (pathValue) body.path = pathValue;
              const version = document.getElementById('srv-version').value.trim();
              if (version) body.version = version;
              const config = document.getElementById('srv-config').value.trim();
              if (config) body.config = config;
              const war = document.getElementById('srv-war').value.trim();
              if (war) body.war = war;
              if (document.getElementById('srv-replace').checked) body.replace = true;
              const res = await api('POST', '/api/apps/deploy', body);
              message = res.message;
            }
            toast(message, 'ok');
            c();
            await deployed();
          } catch (err) {
            if (err.name === 'AbortError') {
              toast(t('manager2.ui.apps.uploadStopped'), 'info');
              return;
            }
            toast(err.message, 'error');
            // It is deployed and did not start: there is nothing left to do here, and the list has the way to the log.
            if (err.code === 'NOT_STARTED') {
              c();
              await deployed();
            }
          } finally {
            busy = false;
            progress.style.display = 'none';
          }
        },
      },
    ],
  });
}

/** The choice to deploy over an application that is there, with what it means for the application. */
function replaceField(id) {
  return el('div', { class: 'field span-2' },
      el('label', { class: 'check' },
          el('input', { type: 'checkbox', id, 'aria-describedby': id + '-hint' }),
          t('manager2.ui.apps.replaceExisting')),
      el('span', { class: 'hint', id: id + '-hint' }, t('manager2.ui.apps.replaceHint')));
}

/**
 * Send a file.
 *
 * @param {string} path the address
 * @param {FormData} formData what is sent
 * @param {function} onProgress called with how much of it is sent, in percent
 * @param {AbortSignal} signal ends the upload, but not what the server does once it has all of the file: that goes on,
 *          and its answer is still reported
 */
function uploadWithProgress(path, formData, onProgress, signal) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    let sent = false;
    xhr.upload.addEventListener('load', () => { sent = true; });
    signal.addEventListener('abort', () => { if (!sent) xhr.abort(); });
    xhr.addEventListener('abort', () => reject(new DOMException('', 'AbortError')));
    xhr.open('POST', BASE + path);
    xhr.withCredentials = true;
    xhr.setRequestHeader('X-CSRF-Token', getCsrfToken());
    xhr.upload.addEventListener('progress', (e) => {
      if (e.lengthComputable) {
        onProgress(Math.round(e.loaded / e.total * 100));
      }
    });
    xhr.addEventListener('load', () => {
      const token = xhr.getResponseHeader('X-CSRF-Token');
      if (token) setCsrfToken(token);
      let data = null;
      try {
        data = JSON.parse(xhr.responseText);
      } catch (e) {
        // not JSON
      }
      // Nobody is signed in any more. The server says so (401) when it could not keep the upload until after the
      // login, and for a small file that it could keep it answers with the login page, which was then shown as
      // the message of a successful upload. Either way the next step is the login, as for any other request.
      if (xhr.status === 401 || (xhr.status >= 200 && xhr.status < 300
          && isPage(xhr.getResponseHeader('Content-Type'), xhr.responseText))) {
        signedOut().catch(reject);
        return;
      }
      if (xhr.status >= 200 && xhr.status < 300) {
        resolve(data ? data.message : xhr.responseText);
      } else {
        const err = new Error((data && data.message) || t('manager2.ui.apps.uploadFailedStatus', xhr.status));
        err.code = data && data.error;
        err.status = xhr.status;
        reject(err);
      }
    });
    xhr.addEventListener('error', () => reject(new Error(t('manager2.ui.apps.uploadNetworkError'))));
    xhr.send(formData);
  });
}

// ============================ App detail ===============================

export async function appDetail(container, params) {
  const host = params.host;
  // The application of this page: one of several versions of an application has the path of the others, so the
  // version belongs to the address of the page and goes into every request that the page makes.
  const { path: contextPath, version } = appOf(params.path);
  const seg = appSegment(contextPath, version);
  const query = '?path=' + encodeURIComponent(contextPath) + '&version=' + encodeURIComponent(version);

  // The way back to the list. The title below says which application this is.
  const view = el('div', {},
      pageLink('/apps', { class: 'back-link' },
          [el('span', { 'aria-hidden': 'true' }, '\u2190 '), t('manager2.ui.nav.apps')]));

  const title = el('h1', { id: 'app-title' }, appLabel(contextPath, version));
  const place = el('p', { id: 'app-place' });
  const state = el('span', { id: 'app-state' });
  const actions = el('div', { class: 'head-actions' });
  const why = el('div', {});
  view.append(
      el('div', { class: 'page-head' },
          el('div', { class: 'page-title' }, el('div', { class: 'title-state' }, title, state), place), actions),
      why);

  const tabs = el('div', { class: 'tabs' },
      el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.apps.tabOverview')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.apps.tabSessions')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.apps.tabMetrics')));
  const panes = el('div', {},
      el('div', { class: 'pane' }, el('div', { class: 'spinner' })),
      el('div', { class: 'pane', style: 'display:none' }),
      el('div', { class: 'pane', style: 'display:none' }));
  view.append(tabs, panes);
  container.append(view);

  const tabButtons = tabs.querySelectorAll('.tab');
  const paneNodes = panes.querySelectorAll('.pane');
  let loaded = [false, false, false];
  // After how many minutes without use a session of the application ends by itself, once the server has said so.
  let timeoutMinutes = null;
  let current = 0;
  const markTab = tabList(tabs, Array.from(paneNodes));
  markTab(0);

  function switchTab(index) {
    current = index;
    tabButtons.forEach((tab, i) => tab.classList.toggle('active', i === index));
    paneNodes.forEach((p, i) => { p.style.display = i === index ? '' : 'none'; });
    markTab(index);
    if (!loaded[index]) {
      loaded[index] = true;
      if (index === 0) loadOverview();
      else if (index === 1) loadSessions();
      else loadMetrics();
    }
  }
  tabButtons.forEach((tab, i) => tab.addEventListener('click', () => switchTab(i)));

  // ---------------- Head ----------------
  // The state and the buttons are above the tabs: they are about the application, whichever tab is open.
  function drawHead(app, all, working) {
    title.textContent = appName(app);
    place.textContent = app.displayName ? appPlace(app) : '';
    const had = focusPlace(actions);
    clear(state);
    clear(actions);
    clear(why);
    state.append(working ? appState(app, working) : appStateBadge(app.state));
    actions.append(appActions(app, {
      all, working, describedBy: 'app-title' + (app.self ? ' app-note' : ''),
      act: (action) => act(app, action, {
        working: (what) => drawHead(app, all, what),
        finished: async (succeeded) => {
          // Whoever has gone to another page in the meantime stays there.
          if (!view.isConnected) return;
          if (action === 'undeploy' && succeeded) {
            navigate('/apps');
            return;
          }
          loaded = [true, false, false];
          await loadOverview();
          if (current > 0) switchTab(current);
        },
      }),
    }));
    if (app.self) why.append(el('p', { class: 'hint', id: 'app-note' }, t('manager2.ui.apps.selfNote')));
    if (app.state === 'failed' && !working) {
      why.append(notice('error', t('manager2.ui.apps.didNotStart') + ' ', logLink(app)));
    }
    focusAgain(actions, had);
  }

  // ---------------- Overview ----------------
  async function loadOverview() {
    const pane = paneNodes[0];
    let data;
    try {
      data = await api('GET', '/api/apps' + query);
    } catch (err) {
      clear(pane);
      pane.append(el('div', { class: 'empty' }, marked(err.message)));
      return;
    }
    clear(pane);
    const app = data.apps.find((a) => a.host === host && a.path === contextPath && (a.version || '') === version);
    if (!app) {
      clear(state);
      clear(actions);
      clear(why);
      pane.append(el('div', { class: 'empty' }, t('manager2.ui.apps.notFound')));
      return;
    }
    drawHead(app, data.apps, null);
    timeoutMinutes = app.sessionTimeout;

    pane.append(el('div', { class: 'card' },
        el('h3', {}, t('manager2.ui.apps.details')),
        el('dl', { class: 'kv' },
            kv(t('manager2.ui.apps.displayName'), app.displayName || '-'),
            kv(t('manager2.ui.col.path'), contextPath === '' ? '/' : contextPath),
            app.version ? kv(t('manager2.ui.col.version'), app.version) : null,
            kv(t('manager2.ui.col.host'), host),
            kv(t('manager2.ui.apps.docBase'), el('code', {}, app.docBase || '-')),
            kv(t('manager2.ui.apps.sessionTimeout'), app.sessionTimeout != null ? timeoutText(app.sessionTimeout * 60) : '-'),
            kv(t('manager2.ui.dashboard.kpi.activeSessions'), String(app.sessions)))));
  }

  function kv(label, value) {
    return [
      el('dt', {}, label),
      el('dd', {}, typeof value === 'object' ? value : document.createTextNode(String(value))),
    ];
  }

  // ---------------- Sessions ----------------
  async function loadSessions() {
    const pane = paneNodes[1];
    // The tab is drawn again after sessions were ended: the keyboard stays where it was, and goes to the row that
    // takes the place of a session that is gone.
    const place = focusPlace(pane);
    clear(pane);

    const controls = el('div', { class: 'row-actions sessions-head' },
        el('span', { class: 'muted', id: 'sessions-count', role: 'status' }),
        el('span', { class: 'head-spacer' }),
        el('button', { type: 'button', class: 'btn btn-sm', onclick: () => endUnusedDialog() },
            t('manager2.ui.apps.endUnused')),
        el('button', {
          type: 'button', class: 'btn btn-sm btn-danger', id: 'end-selected',
          onclick: async () => {
            const ids = selectedSessions();
            const one = ids.length === 1;
            const ok = await confirm({
              title: one ? t('manager2.ui.apps.endSessionTitle') : said('manager2.ui.apps.endSessionsTitle', ids.length),
              message: t(one ? 'manager2.ui.apps.endSessionConfirm' : 'manager2.ui.apps.endSessionsConfirm'),
              confirmLabel: one ? t('manager2.ui.apps.endSession') : t('manager2.ui.apps.endSessions', ids.length),
              danger: true,
            });
            if (!ok) return;
            try {
              const res = await api('POST', '/api/apps/' + seg + '/sessions/invalidate' + query, { ids });
              toast(res.message, 'ok');
              loadSessions();
            } catch (err) {
              toast(err.message, 'error');
            }
          },
        }, t('manager2.ui.apps.endSelected')));
    pane.addEventListener('change', showSelection);
    showSelection();
    pane.append(controls, find.node, el('div', { id: 'sessions-table' }));

    await loadSessionTable('lastAccessedTime', false);
    focusAgain(pane, place);
  }

  function selectedSessions() {
    return Array.from(paneNodes[1].querySelectorAll('input.session-check:checked')).map((c) => c.dataset.id);
  }

  // The button for the selected sessions says how many these are, and cannot be used while there are none.
  function showSelection() {
    const button = document.getElementById('end-selected');
    if (!button) return;
    const count = selectedSessions().length;
    button.disabled = count === 0;
    button.textContent = count === 0 ? t('manager2.ui.apps.endSelected') : t('manager2.ui.apps.endSelectedCount', count);
  }

  /**
   * End the sessions that nobody used for some time. The dialog says how many these are before they are ended: a
   * number of minutes alone did not say what it would do, and zero ended every session.
   */
  function endUnusedDialog() {
    const choice = el('select', {}, UNUSED_FOR.map((minutes) => el('option', { value: String(minutes) },
        minutes === 1440 ? t('manager2.ui.apps.unusedDay')
            : minutes === 60 ? t('manager2.ui.apps.unusedHour') : t('manager2.ui.apps.unusedMinutes', minutes))));
    const effect = el('p', { role: 'status' });
    const timeout = timeoutMinutes > 0
        ? said('manager2.ui.apps.endUnusedTimeout', timeoutMinutes) : t('manager2.ui.apps.endUnusedNever');
    const content = el('div', { class: 'dialog-text' },
        timeoutMinutes === null ? null : el('p', {}, timeout),
        el('div', { class: 'field' }, labelled(t('manager2.ui.apps.unusedFor'), choice)),
        effect);
    modal({
      title: t('manager2.ui.apps.endUnusedTitle'),
      content,
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.apps.endUnusedTitle'), class: 'btn-danger',
          onClick: async (close) => {
            try {
              await api('POST', '/api/apps/' + seg + '/expire' + query, { idle: Number(choice.value) });
            } catch (err) {
              toast(err.message, 'error');
              return;
            }
            close();
            toast(t('manager2.ui.apps.unusedEnded'), 'ok');
            loadSessions();
          },
        },
      ],
    });
    const button = content.closest('.modal').querySelector('.modal-actions .btn-danger');

    // The number of the last question for the count: the answer to an older one is about another choice.
    let asked = 0;
    async function count() {
      const mine = ++asked;
      button.disabled = true;
      const url = '/api/apps/' + seg + '/sessions' + query + '&limit=1';
      try {
        const [all, unused] = await Promise.all([api('GET', url), api('GET', url + '&idle=' + choice.value)]);
        if (mine !== asked) return;
        clear(effect);
        effect.append(...(unused.total === 0 ? [t('manager2.ui.apps.unusedNone')]
            : unused.total === 1 ? said('manager2.ui.apps.unusedOne', all.total)
                : said('manager2.ui.apps.unusedMany', unused.total, all.total)));
        button.disabled = unused.total === 0;
      } catch (err) {
        if (mine === asked) effect.replaceChildren(el('span', {}, marked(err.message)));
      }
    }
    choice.addEventListener('change', count);
    choice.value = '15';
    count();
  }

  // An application can have more sessions than are shown, so it is the server that looks for the ones with the text.
  let findTimer = 0;
  let sessionOrder = null;
  const find = findField(() => {
    clearTimeout(findTimer);
    findTimer = setTimeout(() => loadSessionTable(...sessionOrder), 300);
  });
  // The number of the last question for the table: the answers to the ones before it are not shown.
  let tablesAsked = 0;

  async function loadSessionTable(sortKey, sortAsc, limit = SESSIONS_STEP) {
    const holder = document.getElementById('sessions-table');
    const mine = ++tablesAsked;
    sessionOrder = [sortKey, sortAsc];
    let url = '/api/apps/' + seg + '/sessions' + query + '&limit=' + limit;
    if (find.text() !== '') url += '&find=' + encodeURIComponent(find.text());
    if (sortKey) {
      url += '&sort=' + encodeURIComponent(sortKey) + '&order=' + (sortAsc ? 'ASC' : 'DESC');
    }
    let data;
    try {
      data = await api('GET', url);
      if (mine !== tablesAsked) return;
    } catch (err) {
      if (mine !== tablesAsked) return;
      clear(holder);
      holder.append(el('div', { class: 'empty' }, marked(err.message)));
      return;
    }
    // The table is drawn again, by a click on a header for example: the keyboard stays on the header it was on, and
    // the sessions that are ticked stay ticked.
    const place = focusPlace(holder);
    const ticked = new Set(selectedSessions());
    clear(holder);
    holder.append(table({
      columns: [
        {
          key: 'check', label: '', part: 'title',
          render: (s) => el('input', {
            type: 'checkbox', class: 'session-check', 'data-id': s.id, checked: ticked.has(s.id),
            'aria-label': t('manager2.ui.apps.selectSession', s.id),
            style: 'accent-color:var(--accent);',
          }),
        },
        {
          key: 'id', label: t('manager2.ui.apps.colId'), sortable: true,
          // The way of the keyboard to the details of the session, which a click on the row opens
          rowAction: 'dialog',
          render: (s) => el('code', {}, s.id),
        },
        {
          key: 'user', label: t('manager2.ui.col.user'), sortable: true,
          render: (s) => s.user || '-',
        },
        {
          key: 'creationTime', label: t('manager2.ui.apps.colCreated'), sortable: true,
          render: (s) => formatTimestamp(s.creationTime),
        },
        {
          key: 'lastAccessedTime', label: t('manager2.ui.apps.colLastAccessed'), sortable: true,
          render: (s) => formatTimestamp(s.lastAccessedTime),
        },
        {
          key: 'maxInactiveInterval', label: t('manager2.ui.apps.colTimeout'), sortable: true, numeric: true,
          render: (s) => timeoutText(s.maxInactiveInterval),
        },
        {
          key: 'active', label: t('manager2.ui.col.state'),
          render: (s) => el('span', { class: 'badge ' + (s.active ? 'ok' : 'stop') },
              s.active ? t('manager2.ui.apps.sessionActive') : t('manager2.ui.apps.sessionProxy')),
        },
      ],
        rows: data.sessions,
        sortKey: data.sort || sortKey,
        sortAsc: data.order === 'ASC',
        // The same column again turns the order around, another column starts ascending. The order in use is
        // the one this table was loaded with.
        onSort: (key) => loadSessionTable(key, sortKey === key ? !sortAsc : true, limit),
        onRowClick: (s) => sessionDrawer(s),
        rowKey: (s) => s.id,
        empty: t(data.all > 0 ? 'manager2.ui.common.nothingFound' : 'manager2.ui.apps.noSessions'),
        stackable: true,
      }));
    document.getElementById('sessions-count').textContent = data.all === 1
        ? t('manager2.ui.apps.sessionCountOne') : t('manager2.ui.apps.sessionCount', data.all);
    find.show(data.all, data.total, t('manager2.ui.apps.findSession'));
    showSelection();
    if (data.total > data.sessions.length) {
      holder.append(el('div', { class: 'more-rows' },
          el('span', { class: 'hint', role: 'status' }, t('manager2.ui.apps.sessionsShown', data.sessions.length, data.total)),
          el('button', {
            type: 'button', class: 'btn btn-sm', onclick: () => loadSessionTable(sortKey, sortAsc, limit + SESSIONS_STEP),
          }, t('manager2.ui.apps.showMoreSessions'))));
    }
    focusAgain(holder, place);
  }

  // The server gives the timeout of a session in seconds; one that is not above zero means that it has none.
  function timeoutText(seconds) {
    if (!(seconds > 0)) return t('manager2.ui.apps.never');
    return seconds % 60 === 0 ? t('manager2.ui.apps.minutes', seconds / 60) : formatSeconds(seconds);
  }

  function sessionDrawer(session) {
    const body = el('div', {},
        el('dl', { class: 'kv', style: 'margin-bottom:20px;' },
            el('dt', {}, t('manager2.ui.apps.colId')), el('dd', {}, el('code', {}, session.id)),
            el('dt', {}, t('manager2.ui.col.user')), el('dd', {}, session.user || '-'),
            el('dt', {}, t('manager2.ui.apps.colLocale')), el('dd', {}, session.locale || '-'),
            el('dt', {}, t('manager2.ui.apps.colCreated')), el('dd', {}, formatTimestamp(session.creationTime)),
            el('dt', {}, t('manager2.ui.apps.colLastAccessed')), el('dd', {}, formatTimestamp(session.lastAccessedTime)),
            el('dt', {}, t('manager2.ui.apps.colTimeout')), el('dd', {}, timeoutText(session.maxInactiveInterval))));

    const actions = el('div', { class: 'row-actions', style: 'margin-bottom:16px;' },
        el('button', {
          type: 'button', class: 'btn btn-sm btn-danger',
          onclick: async () => {
            const ok = await confirm({
              title: t('manager2.ui.apps.endSessionTitle'),
              message: t('manager2.ui.apps.endSessionConfirm'),
              confirmLabel: t('manager2.ui.apps.endSession'),
              danger: true,
            });
            if (!ok) return;
            try {
              const res = await api('POST', '/api/apps/' + seg + '/sessions/invalidate' + query,
                  { ids: [session.id] });
              toast(res.message, 'ok');
              close();
              loadSessions();
            } catch (err) {
              toast(err.message, 'error');
            }
          },
        }, t('manager2.ui.apps.endSession')));
    body.append(actions, el('h3', {}, t('manager2.ui.apps.attributes')), el('div', { id: 'attr-holder' }));

    const close = drawer({ title: said('manager2.ui.apps.sessionTitle', session.id), content: body });

    api('GET', '/api/apps/' + seg + '/sessions/' + encodeURIComponent(session.id) + query)
        .then((detail) => {
          const holder = body.querySelector('#attr-holder');
          clear(holder);
          if (!detail.attributes || detail.attributes.length === 0) {
            holder.append(el('div', { class: 'empty' }, t('manager2.ui.apps.noAttributes')));
            return;
          }
          holder.append(el('div', { class: 'table-wrap' },
              el('table', { class: 'data' },
                  el('thead', {}, el('tr', {},
                      el('th', {}, t('manager2.ui.col.name')),
                      el('th', {}, t('manager2.ui.apps.colClass')),
                      el('th', {}, t('manager2.ui.apps.colValue')),
                      el('th', {}))),
                  el('tbody', {}, detail.attributes.map((a) => el('tr', {},
                      el('td', {}, el('code', {}, a.name)),
                      el('td', { class: 'muted' }, el('code', {}, a.class || '-')),
                      el('td', {}, el('code', {}, a.value || '-')),
                      el('td', {},
                          el('button', {
                            type: 'button', class: 'btn btn-sm btn-danger',
                            onclick: async () => {
                              const ok = await confirm({
                                title: t('manager2.ui.apps.removeAttributeTitle'),
                                message: said('manager2.ui.apps.removeAttributeConfirm', a.name),
                                confirmLabel: t('manager2.ui.common.remove'),
                                danger: true,
                              });
                              if (!ok) return;
                              try {
                                // The session id and the attribute name are free text and are
                                // sent in the body: as part of the URL path, a name such as ".."
                                // would turn this into a different request.
                                await api('POST', '/api/apps/' + seg + '/sessions/attributes/remove' + query,
                                    { id: session.id, name: a.name });
                                toast(t('manager2.ui.apps.attributeRemoved'), 'ok');
                                close();
                                loadSessions();
                              } catch (err) {
                                toast(err.message, 'error');
                              }
                            },
                          }, t('manager2.ui.common.remove')))))))));
        })
        .catch((err) => {
          const holder = body.querySelector('#attr-holder');
          clear(holder);
          holder.append(el('div', { class: 'empty' }, marked(err.message)));
        });
  }

  // ---------------- Metrics ----------------
  async function loadMetrics() {
    const pane = paneNodes[2];
    clear(pane);
    let data;
    try {
      data = await api('GET', '/api/status/apps/' + seg + '/' + host + query);
    } catch (err) {
      pane.append(el('div', { class: 'empty' }, marked(err.message)));
      return;
    }

    const m = data.manager || {};
    pane.append(el('div', { class: 'grid kpis' },
        kpi(t('manager2.ui.dashboard.kpi.activeSessions'), m.activeSessions != null ? String(m.activeSessions) : '-'),
        kpi(t('manager2.ui.apps.expiredSessions'), m.expiredSessions != null ? String(m.expiredSessions) : '-'),
        // The session manager reports the two lifetimes in seconds.
        kpi(t('manager2.ui.apps.avgSessionLifetime'), m.sessionAverageAliveTime != null ?
            formatSeconds(m.sessionAverageAliveTime) : '-'),
        kpi(t('manager2.ui.apps.maxSessionLife'), m.sessionMaxAliveTime != null ?
            formatSeconds(m.sessionMaxAliveTime) : '-')));

    if (data.jsp) {
      pane.append(el('div', { class: 'card' },
          el('h3', {}, t('manager2.ui.apps.jsps')),
          el('dl', { class: 'kv' },
              el('dt', {}, t('manager2.ui.apps.jspFiles')), el('dd', {}, String(data.jsp.jspCount)),
              el('dt', {}, t('manager2.ui.apps.reloads')), el('dd', {}, String(data.jsp.jspReloadCount)))));
    }

    pane.append(el('div', { class: 'card' },
        el('h3', {}, t('manager2.ui.apps.servlets')),
        el('div', { class: 'table-wrap stackable' },
            el('table', { class: 'data' },
                el('thead', {}, el('tr', {},
                    el('th', {}, t('manager2.ui.col.name')),
                    el('th', {}, t('manager2.ui.apps.mappings')),
                    el('th', { class: 'num' }, t('manager2.ui.col.requests')),
                    el('th', { class: 'num' }, t('manager2.ui.col.errors')),
                    el('th', { class: 'num' }, t('manager2.ui.apps.colProcessingTime')),
                    el('th', { class: 'num' }, t('manager2.ui.apps.colMaxTime')))),
                el('tbody', {}, (data.wrappers || []).map((w) => el('tr', {},
                    el('td', { 'data-label': t('manager2.ui.col.name') }, el('code', {}, w.name)),
                    el('td', { class: 'muted', 'data-label': t('manager2.ui.apps.mappings') }, (w.mappings || []).join(', ')),
                    el('td', { class: 'num', 'data-label': t('manager2.ui.col.requests') }, String(w.requestCount)),
                    el('td', { class: 'num', 'data-label': t('manager2.ui.col.errors') }, String(w.errorCount)),
                    el('td', { class: 'num', 'data-label': t('manager2.ui.apps.colProcessingTime') }, formatMs(w.processingTime)),
                    el('td', { class: 'num', 'data-label': t('manager2.ui.apps.colMaxTime') }, formatMs(w.maxTime)))))))));
  }

  function kpi(label, value) {
    return el('div', { class: 'card kpi' },
        el('span', { class: 'kpi-label' }, label),
        el('span', { class: 'kpi-value' }, value));
  }

  loaded[0] = true;
  const overview = loadOverview();
  if (new URLSearchParams(window.location.search).get('tab') === 'sessions') switchTab(1);
  await overview;
  return null;
}
