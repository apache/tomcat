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

import { BASE, get } from './api.js';
import { t, loadMessages } from './i18n.js';
import { register, setNotFound, render, setNavUpdater } from './router.js';
import { el, clear, icon, svgPath, toast, formatDuration, focusPlace, focusAgain } from './ui.js';
import { dashboard } from './pages/dashboard.js';
import { apps, appDetail } from './pages/apps.js';
import { hosts } from './pages/hosts.js';
import { monitoring } from './pages/monitoring.js';
import { cluster } from './pages/cluster.js';
import { diagnostics } from './pages/diagnostics.js';
import { logs } from './pages/logs.js';
import { accessLog } from './pages/accesslog.js';
import { users } from './pages/users.js';
import { configuration } from './pages/configuration.js';

const NAV_ITEMS = [
  { route: '/', icon: 'dashboard', labelKey: 'manager2.ui.nav.dashboard' },
  { route: '/apps', icon: 'apps', labelKey: 'manager2.ui.nav.apps' },
  { route: '/hosts', icon: 'hosts', labelKey: 'manager2.ui.nav.hosts' },
  { route: '/configuration', icon: 'config', labelKey: 'manager2.ui.nav.configuration' },
  { route: '/users', icon: 'users', labelKey: 'manager2.ui.nav.users' },
  { route: '/monitoring', icon: 'monitoring', labelKey: 'manager2.ui.nav.monitoring' },
  { route: '/cluster', icon: 'cluster', labelKey: 'manager2.ui.nav.cluster' },
  { route: '/diagnostics', icon: 'diagnostics', labelKey: 'manager2.ui.nav.diagnostics' },
  { route: '/logs', icon: 'logs', labelKey: 'manager2.ui.nav.logs' },
  { route: '/access-log', icon: 'access-log', labelKey: 'manager2.ui.nav.accessLog' },
];

let currentCleanup = null;
let serverInfo = null;

// ============================ Theme ====================================

function applyTheme(theme) {
  document.documentElement.setAttribute('data-theme', theme);
  updateThemeIcon();
}

function currentTheme() {
  return document.documentElement.getAttribute('data-theme') || 'auto';
}

function updateThemeIcon() {
  const btn = document.getElementById('theme-toggle');
  const theme = currentTheme();
  const dark = theme === 'dark'
      || (theme === 'auto' && window.matchMedia('(prefers-color-scheme: dark)').matches);
  btn.replaceChildren();
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('width', '18');
  svg.setAttribute('height', '18');
  // The button has its name; the picture in it is for the eye, and was one more picture without a name on every
  // page for a screen reader.
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', dark ? svgPath('sun') : svgPath('moon'));
  svg.append(path);
  btn.append(svg);
}

function initTheme() {
  const stored = localStorage.getItem('manager2.theme');
  applyTheme(stored || 'auto');
  document.getElementById('theme-toggle').addEventListener('click', () => {
    const dark = document.documentElement.getAttribute('data-theme') === 'dark'
        || (document.documentElement.getAttribute('data-theme') !== 'light'
            && window.matchMedia('(prefers-color-scheme: dark)').matches);
    const next = dark ? 'light' : 'dark';
    localStorage.setItem('manager2.theme', next);
    applyTheme(next);
  });
  window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', updateThemeIcon);
}

// ============================ Navigation ===============================

function isActive(route, path) {
  if (route === '/') return path === '/';
  return path === route || path.startsWith(route + '/');
}

function buildNav() {
  const nav = document.querySelector('.sidenav');
  for (const item of NAV_ITEMS) {
    const label = t(item.labelKey);
    const btn = nav.querySelector('[data-nav="' + item.route + '"]');
    btn.replaceChildren();
    // The per-tab class selects the accent hue of the active state (CSS);
    // the aria-label keeps the accessible name when the visible label is
    // hidden on narrow screens (bottom nav).
    btn.classList.add('nav-tab-' + item.icon);
    btn.setAttribute('aria-label', label);
    btn.append(icon(item.icon, 18));
    const labelNode = document.createElement('span');
    labelNode.className = 'nav-label';
    labelNode.textContent = label;
    btn.append(labelNode);
    btn.addEventListener('click', () => {
      // The entry of the page that is shown adds nothing to the history of the browser: it added an entry for
      // every click, and Back then led to the same page as many times.
      if (window.location.pathname !== BASE + item.route) {
        window.history.pushState({}, '', BASE + item.route);
      }
      render();
    });
  }
}

function updateNav(path) {
  document.querySelectorAll('.nav-item').forEach((btn) => {
    const route = btn.dataset.nav;
    const active = isActive(route, path);
    btn.classList.toggle('active', active);
    // Said to a screen reader as well: the colour alone says it to the eye only.
    if (active) {
      btn.setAttribute('aria-current', 'page');
    } else {
      btn.removeAttribute('aria-current');
    }
  });
}

// ============================ Routing ==================================

// A page handler works across several requests, and the user can navigate
// again before it is done: a second click on the same item, two quick clicks
// on different ones. Each navigation therefore has a number, and a handler
// that finishes after a later navigation has started is the handler of a page
// that is no longer shown. What it returns is not kept as the cleanup of the
// current page (that would lose the cleanup of the page that is shown, or its
// own, and with it a poller that then never stops); it is run at once.
let navigation = 0;

// Start a navigation: stop the page that is shown and hand out an empty view.
// Every navigation gets a view element of its own: a copy of the current one,
// without its content. A handler of an earlier navigation that is still at
// work keeps the element it was given, which is no longer part of the page,
// so whatever it still adds or replaces is not shown.
function nextView() {
  navigation++;
  if (currentCleanup) {
    currentCleanup();
    currentCleanup = null;
  }
  const previous = document.getElementById('view');
  const container = previous.cloneNode(false);
  previous.replaceWith(container);
  return container;
}

// The address of the page that is shown.
let shownPath = null;

// The title of the browser tab says which page is shown, in the form the login page and the error pages have
// ("Log in \u00b7 Tomcat Manager"): it was "Tomcat Manager" on every page, so that tabs and the history of the
// browser could not be told apart, and a screen reader, which reads the title first, said the same for all of them.
// The page is called what its own heading calls it.
function titlePage(container, fallback) {
  const heading = container.querySelector('h1');
  const name = heading && heading.textContent.trim() ? heading.textContent.trim() : fallback;
  document.title = name
      ? t('manager2.ui.shell.title', name, t('manager2.ui.brand.name'))
      : t('manager2.ui.brand.name');
}

function pageRoute(pattern, handler) {
  register(pattern, async (params, path) => {
    // A page is drawn again after an action on it (an application was stopped, for example). The keyboard keeps
    // the place it had: put on the page as a whole, as it is after going to another page, it was back at the start
    // after every action.
    const place = path === shownPath ? focusPlace(document.getElementById('view')) : null;
    const container = nextView();
    shownPath = path;
    const mine = navigation;
    container.append(el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
    try {
      clear(container);
      const cleanup = await handler(container, params, path);
      if (mine !== navigation) {
        if (typeof cleanup === 'function') {
          cleanup();
        }
        return;
      }
      if (typeof cleanup === 'function') {
        currentCleanup = cleanup;
      }
    } catch (err) {
      if (mine !== navigation) {
        return;
      }
      clear(container);
      container.append(el('div', { class: 'card' },
          el('h3', {}, t('manager2.ui.common.errorTitle')),
          el('p', { style: 'color:var(--text-soft);' }, err.message)));
    }
    const nav = document.querySelector('.nav-item[data-nav="' + NAV_ITEMS.map((item) => item.route)
        .filter((route) => isActive(route, path)).pop() + '"]');
    titlePage(container, nav ? nav.getAttribute('aria-label') : null);
    if (!focusAgain(container, place)) {
      container.focus({ preventScroll: true });
    }
  });
}

// ============================ Boot =====================================

async function boot() {
  await loadMessages();
  initTheme();
  buildNav();
  setNavUpdater(updateNav);

  // Rebuild the logout button as icon + label: on narrow screens the label
  // is hidden and the icon takes its place (see the CSS).
  const logoutBtn = document.getElementById('logout');
  logoutBtn.setAttribute('aria-label', t('manager2.ui.shell.logout'));
  const logoutLabel = document.createElement('span');
  logoutLabel.className = 'logout-label';
  logoutLabel.textContent = logoutBtn.textContent;
  logoutBtn.textContent = '';
  logoutBtn.append(icon('logout', 18), logoutLabel);

  // A page that the browser brings back from its memory (Back, after a logout for example) is shown as it was,
  // with what was on it, and the server is not asked. Asking for the page again lets the server decide: it shows
  // the page to who is signed in, and the login to who is not.
  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      window.location.reload();
    }
  });

  document.getElementById('logout').addEventListener('click', async () => {
    try {
      await fetch(BASE + '/logout', { method: 'POST', credentials: 'same-origin' });
    } catch (e) {
      // ignore; the redirect below ends the session on the server anyway
    }
    window.location.href = BASE + '/';
  });

  pageRoute('/', dashboard);
  pageRoute('/apps', apps);
  pageRoute('/apps/{host}/{path}', appDetail);
  pageRoute('/hosts', hosts);
  pageRoute('/configuration', configuration);
  pageRoute('/monitoring', monitoring);
  pageRoute('/cluster', cluster);
  pageRoute('/diagnostics', diagnostics);
  pageRoute('/logs', logs);
  pageRoute('/access-log', accessLog);
  pageRoute('/users', users);

  setNotFound((path) => {
    const container = nextView();
    shownPath = path;
    container.append(el('div', { class: 'card empty' },
        el('p', {}, t('manager2.ui.common.notFoundPath', path))));
    titlePage(container, t('manager2.ui.error.404.heading'));
    container.focus({ preventScroll: true });
  });

  try {
    serverInfo = await get('/api/info');
  } catch (err) {
    // api() already redirected to the login page on 401/redirect
    return;
  }

  const version = document.getElementById('server-version');
  const status = document.getElementById('server-status');
  if (serverInfo.server && serverInfo.server.info) {
    version.textContent = serverInfo.server.info.replace(/^Apache Tomcat /, '');
    version.title = serverInfo.server.info;
  }
  if (serverInfo.runtime && serverInfo.host) {
    // The server said how long it has been up when the page was loaded. The time goes on, and the bar with it: it
    // showed the figure of that moment for as long as the page stayed open.
    const answered = Date.now();
    const uptime = el('span', {});
    const showUptime = () => {
      const text = t('manager2.ui.shell.uptime',
          formatDuration(serverInfo.runtime.uptimeMs + (Date.now() - answered)));
      if (uptime.textContent !== text) {
        uptime.textContent = text;
      }
    };
    showUptime();
    window.setInterval(showUptime, 1000);
    status.append(
        el('span', {}, serverInfo.host.name),
        el('span', { style: 'color:var(--text-faint);' }, '·'),
        uptime);
  }

  document.getElementById('app').hidden = false;
  await render();
}

boot();
