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

// A minimal history-based router. Routes are registered in priority order;
// the first matcher wins. Matchers may return a boolean (handled) or an
// async result.

import { t } from './i18n.js';
import { hasUnsent } from './page.js';
import { confirm } from './ui.js';

const routes = [];
let notFoundHandler = null;

// Base path of the web application, derived from the location of this
// script so the webapp can be deployed under any context path.
const BASE = new URL('.', import.meta.url).pathname.replace(/js\/$/, '').replace(/\/$/, '');

function currentPath() {
  const path = window.location.pathname;
  let p = path.startsWith(BASE) ? path.substring(BASE.length) : path;
  if (!p.startsWith('/')) p = '/' + p;
  if (p === '/index.html') {
    p = '/';
  }
  return p.replace(/\/+$/, '') || '/';
}

/**
 * Register a route.
 *
 * @param {string} pattern path pattern with {param} placeholders
 * @param {function} handler (params, path) => void
 */
export function register(pattern, handler) {
  const names = [];
  const regex = new RegExp('^' + pattern.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      .replace(/\\{([a-zA-Z0-9_]+)\\}/g, (_, n) => {
        names.push(n);
        return '([^/]+)';
      }) + '$');
  routes.push({ regex, names, handler });
}

export function setNotFound(handler) {
  notFoundHandler = handler;
}

// Counts the calls of render(): a handler can still be at work when the next
// navigation is rendered, and the navigation bar shows the page of the last
// one, not of the one that finishes last.
let rendering = 0;

export async function render() {
  const mine = ++rendering;
  const path = currentPath();
  for (const route of routes) {
    const m = path.match(route.regex);
    if (m) {
      const params = {};
      route.names.forEach((n, i) => {
        params[n] = decodeURIComponent(m[i + 1]);
      });
      await route.handler(params, path);
      if (mine === rendering) {
        updateNav(path);
      }
      return;
    }
  }
  if (notFoundHandler) {
    await notFoundHandler(path);
  }
  if (mine === rendering) {
    updateNav(path);
  }
}

// The place of the page that is shown among the entries that this document has in the history of the browser. The
// entries know their places: only that says how far a use of Back or Forward went, and so how to undo it.
const placeInHistory = () => (window.history.state && window.history.state.place) || 0;
let place = placeInHistory();
window.history.replaceState({ place }, '');

// Whether the user is being asked (see mayLeave)
let asking = false;

/** Whether the page can be left. The user is asked when something on it would be lost. */
export async function mayLeave() {
  if (!hasUnsent()) return true;
  asking = true;
  const leave = await confirm({
    title: t('manager2.ui.leave.title'),
    message: t('manager2.ui.leave.message'),
    cancelLabel: t('manager2.ui.leave.stay'),
    confirmLabel: t('manager2.ui.leave.leave'),
    danger: true,
  });
  asking = false;
  return leave;
}

export async function navigate(path) {
  if (!(await mayLeave())) return;
  // Going to where the browser is adds nothing to its history: a second click on the entry of the page that is
  // shown added an entry, and Back then led to the same page.
  if (window.location.pathname + window.location.search !== BASE + path) {
    window.history.pushState({ place: ++place }, '', BASE + path);
  }
  render();
}

export function currentRoute() {
  return currentPath();
}

let navUpdater = null;
export function setNavUpdater(fn) {
  navUpdater = fn;
}

function updateNav(path) {
  if (navUpdater) {
    navUpdater(path);
  }
}

window.addEventListener('popstate', async () => {
  // The browser is at another entry already. Back once more closes the question, which is the answer to stay.
  if (asking || placeInHistory() === place) return;
  if (await mayLeave()) {
    place = placeInHistory();
    render();
  } else {
    window.history.go(place - placeInHistory());
  }
});
