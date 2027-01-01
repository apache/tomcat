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

import { BASE, account, get } from './api.js';
import { t, loadMessages } from './i18n.js';
import { leavePage, pageEnd } from './page.js';
import { register, setNotFound, render, setNavUpdater, mayLeave, navigate } from './router.js';
import { el, clear, icon, svgPath, toast, formatDuration, focusPlace, focusAgain, menu, marked } from './ui.js';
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

// The menu: the pages in groups, by what somebody comes for. The primary ones are in the bar at the bottom of a phone
// (is the server well, the applications, what went wrong); the others are behind its "More" button. An account that can
// only look at the status has the pages that show it, and no others.
const NAV_GROUPS = [
  {
    id: 'overview', labelKey: 'manager2.ui.nav.group.overview', items: [
      { route: '/', icon: 'dashboard', labelKey: 'manager2.ui.nav.dashboard', primary: true, status: true },
      {
        route: '/monitoring', icon: 'monitoring', labelKey: 'manager2.ui.nav.monitoring', primary: true, status: true,
      },
    ],
  },
  {
    id: 'deployment', labelKey: 'manager2.ui.nav.group.deployment', items: [
      { route: '/apps', icon: 'apps', labelKey: 'manager2.ui.nav.apps', primary: true },
      { route: '/hosts', icon: 'hosts', labelKey: 'manager2.ui.nav.hosts' },
    ],
  },
  {
    id: 'troubleshooting', labelKey: 'manager2.ui.nav.group.troubleshooting', items: [
      { route: '/logs', icon: 'logs', labelKey: 'manager2.ui.nav.logs', primary: true },
      { route: '/access-log', icon: 'access-log', labelKey: 'manager2.ui.nav.accessLog' },
      { route: '/diagnostics', icon: 'diagnostics', labelKey: 'manager2.ui.nav.diagnostics' },
    ],
  },
  {
    id: 'server', labelKey: 'manager2.ui.nav.group.server', items: [
      { route: '/configuration', icon: 'config', labelKey: 'manager2.ui.nav.configuration' },
      { route: '/users', icon: 'users', labelKey: 'manager2.ui.nav.users' },
      { route: '/cluster', icon: 'cluster', labelKey: 'manager2.ui.nav.cluster', status: true },
    ],
  },
];
const NAV_ITEMS = NAV_GROUPS.flatMap((group) => group.items);

let serverInfo = null;

// ============================ What the user chose ======================

// Kept in the browser. One that blocks its storage forgets the choice, and shows the page all the same.

function chosen(name) {
  try {
    return window.localStorage.getItem('manager2.' + name);
  } catch (e) {
    return null;
  }
}

function choose(name, value) {
  try {
    if (value === null) {
      window.localStorage.removeItem('manager2.' + name);
    } else {
      window.localStorage.setItem('manager2.' + name, value);
    }
  } catch (e) {
    // Not kept.
  }
}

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
  applyTheme(currentTheme());
  const system = window.matchMedia('(prefers-color-scheme: dark)');
  document.getElementById('theme-toggle').addEventListener('click', () => {
    const theme = currentTheme();
    const next = theme === 'dark' || (theme === 'auto' && system.matches) ? 'light' : 'dark';
    // Back to what the system has is back to following it: only the choice that differs is kept.
    if ((next === 'dark') === system.matches) {
      choose('theme', null);
      applyTheme('auto');
    } else {
      choose('theme', next);
      applyTheme(next);
    }
  });
  system.addEventListener('change', updateThemeIcon);
}

// ============================ Navigation ===============================

function isActive(route, path) {
  if (route === '/') return path === '/';
  return path === route || path.startsWith(route + '/');
}

function navLabel(text) {
  return el('span', { class: 'nav-label' }, text);
}

function buildNav() {
  const nav = document.getElementById('menu');
  const isUsable = (item) => account.manage || item.status;
  for (const group of NAV_GROUPS) {
    const items = group.items.filter(isUsable);
    if (items.length === 0) continue;
    const titleId = 'nav-group-' + group.id;
    nav.append(el('div', { class: 'nav-group', role: 'group', 'aria-labelledby': titleId },
        el('span', { class: 'nav-group-title', id: titleId }, t(group.labelKey)),
        items.map((item) => el('a', {
          class: 'nav-item nav-' + item.icon + (item.primary ? ' nav-primary' : ''),
          href: BASE + item.route,
          dataset: { nav: item.route },
          'aria-label': t(item.labelKey),
          onclick: (event) => {
            // A click that asks for a new tab or window is the business of the browser.
            if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
            event.preventDefault();
            navigate(item.route);
          },
        }, icon(item.icon, 18), navLabel(t(item.labelKey))))));
  }

  const more = el('button', {
    type: 'button', class: 'nav-item nav-more', 'aria-haspopup': 'menu', 'aria-expanded': 'false',
    onclick: () => {
      menu({
        trigger: more,
        items: NAV_ITEMS.filter((item) => !item.primary && isUsable(item))
            .map((item) => ({ label: t(item.labelKey), onClick: () => navigate(item.route) })),
      });
    },
  }, icon('more', 18), navLabel(t('manager2.ui.nav.more')));
  nav.append(more, buildMenuPin());
  openUnderPointer(nav);
}

// The menu is a rail of icons that opens over the page. This button keeps it open next to the page.
function buildMenuPin() {
  const shell = document.getElementById('app');
  let pinned = chosen('menu') === 'pinned';
  const label = navLabel('');
  const button = el('button', {
    type: 'button', class: 'nav-item nav-toggle',
    onclick: () => {
      pinned = !pinned;
      choose('menu', pinned ? 'pinned' : null);
      show();
    },
  }, icon('collapse', 18), label);
  function show() {
    shell.classList.toggle('menu-pinned', pinned);
    label.textContent = pinned ? t('manager2.ui.nav.collapse') : t('manager2.ui.nav.keepOpen');
  }
  show();
  return button;
}

// Not for a finger: it has no way to leave again, and gets there with the button that keeps the menu open.
function openUnderPointer(nav) {
  const show = (open) => nav.classList.toggle('nav-open', open);
  nav.addEventListener('pointerenter', (event) => { if (event.pointerType !== 'touch') show(true); });
  nav.addEventListener('pointerleave', () => show(nav.querySelector(':focus-visible') !== null));
  nav.addEventListener('focusin', (event) => { if (event.target.matches(':focus-visible')) show(true); });
  nav.addEventListener('focusout', (event) => { if (!nav.contains(event.relatedTarget)) show(false); });
  // It can lie over what somebody wants to read
  document.addEventListener('keydown', (event) => { if (event.key === 'Escape') show(false); });
}

function updateNav(path) {
  let current = null;
  document.querySelectorAll('.nav-item[data-nav]').forEach((link) => {
    const active = isActive(link.dataset.nav, path);
    link.classList.toggle('active', active);
    // Said to a screen reader as well: the colour alone says it to the eye only.
    if (active) {
      link.setAttribute('aria-current', 'page');
      current = link;
    } else {
      link.removeAttribute('aria-current');
    }
  });
  // On a phone, a page that is not in the bar is behind the "More" button.
  document.querySelector('.nav-more')
      .classList.toggle('active', current !== null && !current.classList.contains('nav-primary'));
}

// ============================ Routing ==================================

// Start a navigation: the page that is shown is over, and the next one gets an empty view.
// Every navigation gets a view element of its own: a copy of the current one,
// without its content. A handler of an earlier navigation that is still at
// work keeps the element it was given, which is no longer part of the page,
// so whatever it still adds or replaces is not shown.
function nextView() {
  leavePage();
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
    const end = pageEnd();
    container.append(el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
    try {
      clear(container);
      await handler(container, params, path);
      if (end.aborted) return;
    } catch (err) {
      if (end.aborted) return;
      clear(container);
      container.append(el('div', { class: 'card' },
          el('h3', {}, t('manager2.ui.common.errorTitle')),
          el('p', { style: 'color:var(--text-soft);' }, marked(err.message))));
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
    if (!(await mayLeave())) return;
    leavePage();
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
  account.manage = serverInfo.manage;
  buildNav();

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
