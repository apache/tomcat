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

import { appUrl, BASE } from './config.js';
import { t } from './i18n.js';
import { PageLifecycle } from './page.js';
import { closeLayers, el, focusAgain, focusPlace, handlePopState, waitForHistoryIdle } from './ui.js';
import { isAuthError } from './api.js';

const routes = [];
let notFoundHandler = null;
let navUpdater = null;
let rendering = 0;
let shownPath = null;
let active = null;
let leaveGuard = null;
let lastUrl = window.location.pathname + window.location.search;

function currentPath() {
  const pathname = window.location.pathname;
  const belowBase = BASE && (pathname === BASE || pathname.startsWith(BASE + '/'));
  let path = belowBase ? pathname.substring(BASE.length) : pathname;
  if (!path.startsWith('/')) path = '/' + path;
  if (path === '/index.html') path = '/';
  return path.replace(/\/+$/, '') || '/';
}

function compile(pattern) {
  const names = [];
  const source = pattern.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      .replace(/\\\{([a-zA-Z0-9_]+)\\\}/g, (match, name) => {
        names.push(name);
        return '([^/]+)';
      });
  return { regex: new RegExp('^' + source + '$'), names };
}

export function register(pattern, handler) {
  const compiled = compile(pattern);
  routes.push({ ...compiled, handler });
}

export function setNotFound(handler) {
  notFoundHandler = handler;
}

export function setNavUpdater(callback) {
  navUpdater = callback;
}

/**
 * Register a guard which may prevent leaving the current page (for example a
 * logging configuration editor with unsaved text). The guard returns a
 * boolean or a Promise of one. Returns a cleanup function.
 */
export function setLeaveGuard(guard) {
  leaveGuard = guard;
  return () => {
    if (leaveGuard === guard) leaveGuard = null;
  };
}

function updateNav(path) {
  if (navUpdater) navUpdater(path);
}

function titleFor(container, path) {
  const heading = container.querySelector('h1');
  const nav = Array.from(document.querySelectorAll('.nav-item')).find((button) => button.dataset.nav === path);
  const fallback = nav ? nav.getAttribute('aria-label') : null;
  const name = heading && heading.textContent.trim() ? heading.textContent.trim() : fallback;
  document.title = name ? t('manager2.ui.shell.title', name, t('manager2.ui.brand.name')) : t('manager2.ui.brand.name');
}

function routeFor(path) {
  for (const route of routes) {
    const match = path.match(route.regex);
    if (!match) continue;
    const params = {};
    route.names.forEach((name, index) => {
      try {
        params[name] = decodeURIComponent(match[index + 1]);
      } catch (error) {
        params[name] = match[index + 1];
      }
    });
    return { route, params };
  }
  return null;
}

function newView() {
  const previous = document.getElementById('view');
  if (!previous) return null;
  const container = previous.cloneNode(false);
  previous.replaceWith(container);
  return container;
}

function showError(container, error) {
  container.replaceChildren(el('div', { class: 'card empty error-state' },
      el('h1', {}, t('manager2.ui.common.errorTitle')),
      el('p', { class: 'muted' }, error && error.message ? error.message : String(error))));
}

/**
 * Render the current location. Every render gets a fresh view element and a
 * fresh lifecycle. An async handler belonging to an older render is disposed
 * immediately when it finally settles, so it cannot leave a poller behind.
 */
export async function render() {
  const mine = ++rendering;
  const path = currentPath();
  lastUrl = window.location.pathname + window.location.search;
  const state = history.state && typeof history.state === 'object' ? history.state : null;
  const restoreScroll = state && Number.isFinite(Number(state.scroll)) ? Number(state.scroll) : 0;
  const previous = document.getElementById('view');
  const place = path === shownPath && previous ? focusPlace(previous) : null;

  // A render caused by route navigation must not let a layer's queued
  // history.back() undo the newly pushed route.
  closeLayers(true);
  if (active) {
    active.lifecycle.dispose();
    active.controller.abort();
    active = null;
  }

  const container = newView();
  if (!container) return;
  const controller = new AbortController();
  const lifecycle = new PageLifecycle(controller.signal);
  const session = { lifecycle, controller, container, path };
  active = session;
  shownPath = path;
  // Loading is announced without consuming visual space. Pages own any
  // visible loading indicators; a router-level spinner used to remain at the
  // top of pages which append their content instead of clearing the view.
  container.replaceChildren();
  container.setAttribute('aria-busy', 'true');
  // Update navigation feedback and document title immediately rather than
  // waiting for the page's first network request to finish.
  updateNav(path);
  titleFor(container, path);
  container.focus({ preventScroll: true });

  let scrollFrame = 0;
  const saveScroll = () => {
    if (scrollFrame) return;
    scrollFrame = requestAnimationFrame(() => {
      scrollFrame = 0;
      if (active !== session || mine !== rendering) return;
      try {
        const currentState = history.state && typeof history.state === 'object' ? history.state : {};
        history.replaceState({ ...currentState, scroll: container.scrollTop }, '');
      } catch (error) {
        // Scroll restoration is best-effort when history state is unavailable.
      }
    });
  };
  container.addEventListener('scroll', saveScroll, { passive: true });
  lifecycle.onCleanup(() => {
    if (scrollFrame) cancelAnimationFrame(scrollFrame);
    container.removeEventListener('scroll', saveScroll);
  });

  const match = routeFor(path);
  try {
    if (match) {
      const result = await match.route.handler(container, match.params, path, lifecycle);
      if (typeof result === 'function') lifecycle.onCleanup(result);
    } else if (notFoundHandler) {
      const result = await notFoundHandler(container, path, lifecycle);
      if (typeof result === 'function') lifecycle.onCleanup(result);
    } else {
      showError(container, new Error(t('manager2.ui.common.notFoundPath', path)));
    }
  } catch (error) {
    if (mine !== rendering) {
      lifecycle.dispose();
      controller.abort();
      return;
    }
    if (!lifecycle.active() || isAuthError(error) || error.name === 'AbortError') {
      lifecycle.dispose();
      controller.abort();
      if (active === session) active = null;
      return;
    }
    showError(container, error);
  }

  if (mine !== rendering || active !== session || !lifecycle.active()) {
    lifecycle.dispose();
    return;
  }
  container.removeAttribute('aria-busy');
  updateNav(path);
  titleFor(container, path);
  const activeElement = document.activeElement;
  const focusIsOutside = activeElement && activeElement !== document.body && activeElement.isConnected
      && !container.contains(activeElement);
  if (!focusIsOutside && !focusAgain(container, place)) container.focus({ preventScroll: true });
  if (restoreScroll > 0) {
    // The content has scroll-behavior: smooth for ordinary focus scrolling;
    // history restoration should land in place without an animation.
    const previousBehavior = container.style.scrollBehavior;
    container.style.scrollBehavior = 'auto';
    container.scrollTop = restoreScroll;
    container.style.scrollBehavior = previousBehavior;
  }
}

export async function navigate(path) {
  const target = appUrl(path);
  const locationHref = () => window.location.pathname + window.location.search;
  // If the URL and the displayed route have somehow diverged, re-render the
  // URL's route instead of treating the click as a no-op.
  if (locationHref() === target && shownPath === currentPath()) return;
  if (leaveGuard) {
    const allowed = await leaveGuard();
    if (!allowed) return;
  }
  // Wait for any layer-closing history.back() traversal before pushing the
  // new route, so the queued traversal cannot overwrite the new URL.
  const historyIdle = waitForHistoryIdle();
  if (historyIdle) await historyIdle;
  if (locationHref() === target) {
    if (shownPath !== currentPath()) await render();
    return;
  }
  window.history.pushState({ scroll: 0 }, '', target);
  await render();
}

export function currentRoute() {
  return currentPath();
}

window.addEventListener('popstate', async () => {
  if (handlePopState()) return;
  if (leaveGuard) {
    const allowed = await leaveGuard();
    if (!allowed) {
      try {
        window.history.pushState({}, '', lastUrl);
      } catch (error) {
        // If the URL cannot be restored, still avoid replacing the page.
      }
      return;
    }
  }
  await render();
});
