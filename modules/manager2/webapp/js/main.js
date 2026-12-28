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

import { appUrl } from './config.js';
import { get, isAuthError, resetAuthenticationState } from './api.js';
import { loadMessages, t } from './i18n.js';
import { register, setNotFound, render, setNavUpdater, navigate } from './router.js';
import { el, icon, formatDuration, toast, oneAtATime, clearToasts } from './ui.js';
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

function activeRoute(route, path) {
  return route === '/' ? path === '/' : path === route || path.startsWith(route + '/');
}

function buildNav() {
  const nav = document.querySelector('.sidenav');
  for (const item of NAV_ITEMS) {
    const button = nav.querySelector('[data-nav="' + item.route + '"]');
    if (!button) continue;
    const label = t(item.labelKey);
    button.classList.add('nav-tab-' + item.icon);
    button.setAttribute('aria-label', label);
    button.setAttribute('title', label);
    button.replaceChildren(icon(item.icon, 18), el('span', { class: 'nav-label' }, label));
    button.addEventListener('click', () => navigate(item.route));
  }
}

function updateNav(path) {
  let found = null;
  document.querySelectorAll('.nav-item').forEach((button) => {
    const active = activeRoute(button.dataset.nav, path);
    button.classList.toggle('active', active);
    if (active) {
      button.setAttribute('aria-current', 'page');
      found = button;
    } else {
      button.removeAttribute('aria-current');
    }
  });
  if (found) {
    // On phones the bottom bar scrolls horizontally; keep the active
    // destination visible, especially for deep links to Logs/Access log.
    const nav = found.closest('.sidenav');
    if (nav && nav.scrollWidth > nav.clientWidth) {
      found.scrollIntoView({ block: 'nearest', inline: 'center' });
    }
  }
}

function currentTheme() {
  return document.documentElement.getAttribute('data-theme') || 'auto';
}

function updateThemeIcon() {
  const button = document.getElementById('theme-toggle');
  if (!button) return;
  const dark = currentTheme() === 'dark'
      || (currentTheme() === 'auto' && window.matchMedia('(prefers-color-scheme: dark)').matches);
  button.replaceChildren(icon(dark ? 'sun' : 'moon', 18));
}

function notifyThemeChange() {
  updateThemeIcon();
  document.dispatchEvent(new CustomEvent('manager2:themechange'));
}

function applyTheme(theme) {
  document.documentElement.setAttribute('data-theme', theme);
  notifyThemeChange();
}

function initTheme() {
  let stored = null;
  try {
    stored = localStorage.getItem('manager2.theme');
  } catch (error) {
    // The selected theme still works for this document when storage is blocked.
  }
  applyTheme(stored === 'light' || stored === 'dark' ? stored : 'auto');
  const button = document.getElementById('theme-toggle');
  button.addEventListener('click', () => {
    const dark = currentTheme() === 'dark'
        || (currentTheme() !== 'light' && window.matchMedia('(prefers-color-scheme: dark)').matches);
    const next = dark ? 'light' : 'dark';
    try {
      localStorage.setItem('manager2.theme', next);
    } catch (error) {
      // Ignore storage failures; the visual toggle still works.
    }
    applyTheme(next);
  });
  const media = window.matchMedia('(prefers-color-scheme: dark)');
  if (media.addEventListener) media.addEventListener('change', notifyThemeChange);
  else if (media.addListener) media.addListener(notifyThemeChange);
}

function initLogout() {
  const button = document.getElementById('logout');
  const label = button.textContent;
  button.setAttribute('aria-label', t('manager2.ui.shell.logout'));
  button.replaceChildren(icon('logout', 18), el('span', { class: 'logout-label' }, label));
  button.addEventListener('click', oneAtATime(async () => {
    try {
      await fetch(appUrl('/logout'), { method: 'POST', credentials: 'same-origin' });
    } catch (error) {
      // The redirect below still ends the browser's session where possible.
    }
    window.location.href = appUrl('/');
  }));
}

let uptimeTimer = 0;
let uptimeUpdate = null;

function startUptimeTimer() {
  if (uptimeTimer || !uptimeUpdate) return;
  uptimeTimer = setInterval(() => {
    if (!document.hidden && uptimeUpdate) uptimeUpdate();
  }, 1000);
}

function stopUptimeTimer() {
  if (!uptimeTimer) return;
  clearInterval(uptimeTimer);
  uptimeTimer = 0;
}

function showServerInfo(info) {
  const version = document.getElementById('server-version');
  const status = document.getElementById('server-status');
  if (info.server && info.server.info) {
    version.textContent = info.server.info.replace(/^Apache Tomcat /, '');
    version.title = info.server.info;
  }
  if (!info.runtime || !info.host) return;
  const answered = Date.now();
  const uptime = el('span', {});
  uptimeUpdate = () => {
    const text = t('manager2.ui.shell.uptime', formatDuration(info.runtime.uptimeMs + Date.now() - answered));
    if (uptime.textContent !== text) uptime.textContent = text;
  };
  uptimeUpdate();
  stopUptimeTimer();
  startUptimeTimer();
  status.replaceChildren(el('span', {}, info.host.name || '-'),
      el('span', { class: 'text-faint', 'aria-hidden': 'true' }, '·'), uptime);
}

async function boot() {
  // The locale bundle and server identity are independent; request them in
  // parallel so a slow connection does not serialize two round trips before
  // the shell appears.
  const messagesLoaded = loadMessages();
  resetAuthenticationState();
  let info = null;
  let infoError = null;
  const infoLoaded = get('/api/info').then((value) => {
    info = value;
  }).catch((error) => {
    infoError = error;
  });

  await messagesLoaded;
  initTheme();
  buildNav();
  setNavUpdater(updateNav);
  initLogout();

  register('/', dashboard);
  register('/apps', apps);
  register('/apps/{host}/{path}', appDetail);
  register('/hosts', hosts);
  register('/configuration', configuration);
  register('/monitoring', monitoring);
  register('/cluster', cluster);
  register('/diagnostics', diagnostics);
  register('/logs', logs);
  register('/access-log', accessLog);
  register('/users', users);

  setNotFound((container, path) => {
    container.replaceChildren(el('div', { class: 'card empty' },
        el('h1', {}, t('manager2.ui.error.404.heading')),
        el('p', { class: 'muted' }, t('manager2.ui.common.notFoundPath', path))));
  });

  window.addEventListener('pageshow', (event) => {
    if (event.persisted) window.location.reload();
  });
  window.addEventListener('pagehide', () => {
    clearToasts();
    stopUptimeTimer();
  });
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) stopUptimeTimer();
    else {
      if (uptimeUpdate) uptimeUpdate();
      startUptimeTimer();
    }
  });

  await infoLoaded;
  if (infoError) {
    if (isAuthError(infoError)) return;
    toast(infoError.message || String(infoError), 'error');
  }
  if (info) showServerInfo(info);
  document.getElementById('app').hidden = false;
  await render();
}

boot();
