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

import { t } from './i18n.js';

let nextId = 0;
const id = (prefix) => prefix + '-' + (++nextId);

/**
 * Small, safe DOM builder. Text is always inserted as a text node; there is
 * deliberately no HTML-string escape hatch.
 */
export function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  let pendingValue;
  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === null || value === undefined || value === false) continue;
    if (key.startsWith('on') && typeof value === 'function') {
      const type = key.substring(2).toLowerCase();
      node.addEventListener(type, type === 'click' ? oneAtATime(value) : value);
    } else if (key === 'class') {
      node.className = value;
    } else if (key === 'dataset') {
      Object.assign(node.dataset, value);
    } else if (key === 'style') {
      if (typeof value === 'string') node.style.cssText = value;
      else {
        for (const [property, styleValue] of Object.entries(value)) {
          if (property.startsWith('--')) node.style.setProperty(property, styleValue);
          else node.style[property] = styleValue;
        }
      }
    } else if (key === 'text') {
      node.textContent = value;
    } else if (key === 'value') {
      if (tag.toLowerCase() === 'select') pendingValue = value;
      else node.value = value;
    } else if (key === 'checked' || key === 'disabled' || key === 'selected') {
      node[key] = Boolean(value);
    } else if (value === true) {
      node.setAttribute(key, '');
    } else {
      node.setAttribute(key, String(value));
    }
  }
  appendChildren(node, children);
  if (pendingValue !== undefined) node.value = pendingValue;
  return node;
}

function appendChildren(node, children) {
  for (const child of children.flat(Infinity)) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child && child.nodeType ? child : document.createTextNode(String(child)));
  }
}

export function clear(node) {
  node.replaceChildren();
  return node;
}

/**
 * A reusable labelled client-side table filter. The callback receives the
 * raw input value; pages decide how to apply it (usually with applyRowFilter).
 */
export function filterInput(labelText, value, focusKey, onInput) {
  const input = el('input', {
    type: 'text', autocomplete: 'off',
    placeholder: t('manager2.ui.common.filterPlaceholder'),
  });
  input.value = value || '';
  if (focusKey) input.dataset.focusKey = focusKey;
  input.addEventListener('input', () => onInput(input.value));
  return el('div', { class: 'field list-filter' }, labelFor(input, labelText), input);
}

/**
 * Hide rendered table rows that do not match the filter text. `index` maps
 * each row's data-row key to a lower-cased search string.
 */
export function applyRowFilter(container, query, index) {
  const needle = String(query || '').trim().toLowerCase();
  const rows = Array.from(container.querySelectorAll('tbody tr[data-row]'));
  let visible = 0;
  for (const row of rows) {
    const text = index && index.get(row.dataset.row);
    const match = !needle || (text !== undefined && text.includes(needle));
    row.hidden = !match;
    if (match) visible++;
  }
  let empty = container.querySelector('.filter-empty');
  if (needle && rows.length > 0 && visible === 0) {
    if (!empty) {
      empty = el('div', { class: 'empty filter-empty' }, t('manager2.ui.common.noMatches'));
      container.append(empty);
    }
    empty.hidden = false;
  } else if (empty) {
    empty.hidden = true;
  }
}

function searchText(...values) {
  return values.flat(Infinity).map((value) => value === null || value === undefined ? '' : String(value))
      .join('\n').toLowerCase();
}

export { searchText };

/** Prevent a second asynchronous click while the first is still running. */
export function oneAtATime(action) {
  let running = false;
  return function guarded(...args) {
    if (running) return undefined;
    const result = action.apply(this, args);
    if (result && typeof result.then === 'function') {
      running = true;
      Promise.resolve(result).catch(() => {}).finally(() => { running = false; });
    }
    return result;
  };
}

export function labelFor(control, ...content) {
  if (!control.id) control.id = id('field');
  return el('label', { for: control.id }, ...content);
}

export function labelled(text, control) {
  return [labelFor(control, text), control];
}

export function hintFor(control, hint) {
  if (!hint.id) hint.id = id('hint');
  control.setAttribute('aria-describedby', hint.id);
  return hint;
}

export function wrongText(field) {
  field.setAttribute('aria-invalid', 'true');
  field.addEventListener('input', () => field.removeAttribute('aria-invalid'), { once: true });
  field.focus();
}

// ============================ Focus ======================================

const CONTROLS = 'a[href], button, input:not([type="hidden"]), select, textarea, [tabindex="0"]';

function visibleControls(root) {
  return Array.from(root.querySelectorAll(CONTROLS)).filter((control) => control.getClientRects().length > 0);
}

function placeKey(node) {
  const purpose = node.dataset.focusKey || node.dataset.key || node.dataset.id || node.dataset.name
      || node.getAttribute('aria-label') || node.getAttribute('name')
      || (/^(INPUT|SELECT|TEXTAREA)$/.test(node.tagName) ? node.type : node.textContent.trim());
  return (node.getAttribute('role') || '') + '|' + purpose;
}

/** Capture a stable-enough location before a deliberate partial redraw. */
export function focusPlace(root) {
  const active = document.activeElement;
  if (!root || !active || active === document.body || !root.contains(active)) return null;
  const key = placeKey(active);
  const alike = Array.from(root.querySelectorAll(active.tagName)).filter((node) => placeKey(node) === key);
  const place = {
    tag: active.tagName,
    key,
    index: alike.indexOf(active),
    order: visibleControls(root).indexOf(active),
  };
  const row = active.closest('[data-row]');
  if (row && root.contains(row)) {
    place.row = row.dataset.row;
    place.rowIndex = Array.from(root.querySelectorAll('[data-row]')).indexOf(row);
    place.at = visibleControls(row).indexOf(active);
  }
  return place;
}

/** Restore focus after a redraw without stealing it from another control. */
export function focusAgain(root, place) {
  if (!place || !root) return false;
  const active = document.activeElement;
  if (active && active !== document.body && !root.contains(active)) return false;
  const usable = (control) => control && !control.disabled;
  const from = (controls, at) => {
    const start = Math.max(0, Math.min(at, controls.length - 1));
    return controls.slice(start).find(usable) || controls.slice(0, start).reverse().find(usable) || null;
  };
  let target = null;
  if (place.row !== undefined) {
    const rows = Array.from(root.querySelectorAll('[data-row]'));
    const row = rows.find((candidate) => candidate.dataset.row === place.row)
        || rows[Math.min(place.rowIndex, rows.length - 1)];
    if (row) target = from(visibleControls(row), place.at);
  }
  if (!target) {
    const alike = Array.from(root.querySelectorAll(place.tag)).filter((node) => placeKey(node) === place.key);
    target = alike.length > 0 ? from(alike, place.index) : null;
  }
  if (!target && place.order >= 0) target = from(visibleControls(root), place.order);
  if (!target) {
    const view = document.getElementById('view');
    if (view && (!active || active === document.body)) view.focus({ preventScroll: true });
    return false;
  }
  target.focus();
  return true;
}

export async function busy(button, action) {
  const hadFocus = document.activeElement === button;
  button.disabled = true;
  try {
    return await action();
  } finally {
    button.disabled = false;
    if (hadFocus && button.isConnected && (!document.activeElement || document.activeElement === document.body)) {
      button.focus({ preventScroll: true });
    }
  }
}

// ============================ Badges and notifications ====================

export function stateBadge(state) {
  const running = state === 'RUNNABLE' || state === 'STARTED' || state === 'AVAILABLE';
  const failed = state === 'FAILED' || state === 'ERROR';
  const stopped = !state || state === 'STOPPED' || state === 'STOP' || state === 'DESTROYED';
  const kind = failed ? 'danger' : running ? 'ok' : stopped ? 'stop' : 'warn';
  const label = running ? t('manager2.ui.state.running')
      : stopped ? t('manager2.ui.state.stopped') : state;
  return el('span', { class: 'badge ' + kind }, label);
}

const toastEntries = new Set();
const MAX_TOASTS = 4;

export function toast(message, type = 'info', timeout = 5000) {
  let region = document.getElementById('toast-region');
  if (!region) {
    region = el('div', { id: 'toast-region', class: 'toast-region', role: 'status', 'aria-live': 'polite' });
    document.body.append(region);
  }
  while (region.children.length >= MAX_TOASTS) {
    const first = region.firstElementChild;
    const entry = Array.from(toastEntries).find((candidate) => candidate.node === first);
    if (entry) {
      clearTimeout(entry.timer);
      toastEntries.delete(entry);
    }
    first.remove();
  }
  const node = el('div', { class: 'toast ' + type }, el('div', { class: 'toast-msg' }, message));
  const entry = { node, timer: 0 };
  region.append(node);
  entry.timer = setTimeout(() => {
    node.remove();
    toastEntries.delete(entry);
  }, timeout);
  toastEntries.add(entry);
  return node;
}

export function clearToasts() {
  for (const entry of toastEntries) {
    clearTimeout(entry.timer);
    entry.node.remove();
  }
  toastEntries.clear();
  const region = document.getElementById('toast-region');
  if (region) region.replaceChildren();
}

// ============================ Layers =====================================

const layers = [];
let nextLayerId = 0;
let pendingHistoryBacks = 0;
const historyIdleWaiters = [];

/**
 * Called by the router on popstate before it renders a route. Back/Forward
 * while a modal or drawer is open closes that layer instead of replacing the
 * page. Closing a layer from the UI pops the history entry it pushed; that
 * popstate is consumed here so the route underneath is not re-rendered.
 */
export function handlePopState() {
  if (pendingHistoryBacks > 0) {
    pendingHistoryBacks--;
    if (pendingHistoryBacks === 0) {
      const waiters = historyIdleWaiters.splice(0);
      for (const resolve of waiters) resolve();
    }
    return true;
  }
  const top = layers[layers.length - 1];
  if (top && top.modal && top.historyPushed) {
    top.close(true);
    return true;
  }
  return false;
}

/**
 * Resolve once every layer-closing history.back() traversal has completed.
 * A route navigation that starts while such a traversal is still pending must
 * wait for it; otherwise the queued traversal can move the URL back after the
 * new route was pushed, leaving the displayed page and location out of sync.
 */
export function waitForHistoryIdle() {
  if (pendingHistoryBacks === 0) return null;
  return new Promise((resolve) => historyIdleWaiters.push(resolve));
}

function pushLayerHistory(layer) {
  try {
    const id = 'layer-' + (++nextLayerId);
    window.history.pushState({ ...(window.history.state || {}), manager2Layer: id }, '');
    layer.historyPushed = true;
  } catch (error) {
    // A browser that refuses pushState still gets a functional layer; only
    // the Back-button integration is lost.
    layer.historyPushed = false;
  }
}

function reach() {
  const app = document.getElementById('app');
  if (app) app.inert = layers.some((layer) => layer.modal);
  layers.forEach((layer, index) => {
    const covered = layers.slice(index + 1).some((above) => above.modal);
    for (const node of layer.nodes) node.inert = covered;
  });
}

function openLayer(layer) {
  layer.opener = document.activeElement;
  layers.push(layer);
  reach();
}

function closeLayer(layer) {
  const index = layers.indexOf(layer);
  if (index < 0) return;
  const wasTop = index === layers.length - 1;
  layers.splice(index, 1);
  reach();
  if (!wasTop) return;
  const opener = layer.opener;
  if (opener && opener.isConnected && opener !== document.body && !opener.disabled) {
    opener.focus({ preventScroll: true });
    if (document.activeElement === opener) return;
  }
  const below = layers.length > 0 ? layers[layers.length - 1].nodes.at(-1) : document.getElementById('view');
  const first = below && below.querySelector ? below.querySelector('button, input, select, textarea, a[href]') : below;
  if (first) first.focus({ preventScroll: true });
}

export function closeLayers(fromHistory = false) {
  while (layers.length > 0) {
    const layer = layers[layers.length - 1];
    layer.close(fromHistory === true);
  }
}

/** Close transient action menus without dismissing modal forms or drawers. */
export function closeMenus() {
  for (let index = layers.length - 1; index >= 0; index--) {
    if (!layers[index].modal) layers[index].close();
  }
}

if (typeof document !== 'undefined') {
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || event.isComposing || layers.length === 0) return;
    event.preventDefault();
    event.stopPropagation();
    const layer = layers[layers.length - 1];
    (layer.requestClose || layer.close)();
  }, true);
}

function trapFocus(box) {
  box.addEventListener('keydown', (event) => {
    if (event.key !== 'Tab') return;
    const controls = visibleControls(box);
    if (controls.length === 0) {
      event.preventDefault();
      box.focus();
      return;
    }
    const first = controls[0];
    const last = controls[controls.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  });
}

function layerLeave(close) {
  return () => close();
}

export function modal({ title, content, actions = [], wide = false, onClose = null }) {
  const root = document.getElementById('modal-root') || document.body;
  const layer = { nodes: [], modal: true, historyPushed: false };
  let closed = false;
  let pendingActions = 0;
  let backdrop;
  const close = (fromHistory = false) => {
    if (closed) return;
    closed = true;
    backdrop.remove();
    closeLayer(layer);
    if (layer.historyPushed && fromHistory !== true) {
      pendingHistoryBacks++;
      window.history.back();
    }
    if (onClose) onClose();
  };
  const requestClose = () => {
    if (pendingActions === 0) close();
  };
  layer.close = close;
  layer.requestClose = requestClose;
  const titleId = id('layer-title');
  const body = typeof content === 'function' ? content() : content;
  const actionButtons = actions.map((action) => el('button', {
    type: 'button',
    class: 'btn ' + (action.class || ''),
    onclick: (event) => {
      if (!action.onClick) {
        close();
        return;
      }
      const button = event.currentTarget;
      const result = action.onClick(close);
      if (result && typeof result.finally === 'function') {
        const buttons = Array.from(actionRow.querySelectorAll('button'));
        const disabled = buttons.map((candidate) => candidate.disabled);
        pendingActions++;
        buttons.forEach((candidate, index) => {
          if (!actions[index] || !actions[index].keepEnabled) candidate.disabled = true;
        });
        Promise.resolve(result).catch((error) => {
          if (error && !error.auth && error.name !== 'AbortError') {
            toast(error.message || String(error), 'error');
          }
        }).finally(() => {
          pendingActions--;
          buttons.forEach((candidate, index) => { candidate.disabled = disabled[index]; });
          if (!closed && button.isConnected && document.activeElement === document.body) button.focus();
        });
      }
    },
  }, action.label));
  const actionRow = el('div', { class: 'modal-actions' }, actionButtons);
  const box = el('div', {
    class: 'modal' + (wide ? ' wide' : ''), role: 'dialog', 'aria-modal': 'true',
    'aria-labelledby': titleId, tabindex: '-1',
  }, el('h2', { id: titleId }, title), body, actionRow);
  trapFocus(box);
  backdrop = el('div', { class: 'modal-backdrop', onclick: (event) => {
    if (event.target === backdrop) requestClose();
  } }, box);
  layer.nodes.push(backdrop);
  openLayer(layer);
  pushLayerHistory(layer);
  root.append(backdrop);
  const first = box.querySelector('button, input, select, textarea, a[href]') || box;
  first.focus();
  return close;
}

export function confirm(opts) {
  return new Promise((resolve) => {
    let done = false;
    let close;
    const finish = (value) => {
      if (done) return;
      done = true;
      if (close) close();
      resolve(value);
    };
    let input = null;
    const content = el('div', {},
        typeof opts.message === 'string' ? el('p', { class: 'muted confirm-message' }, opts.message) : opts.message);
    if (opts.requireText) {
      const field = el('input', { type: 'text', autocomplete: 'off' });
      input = el('div', { class: 'field confirm-field' }, confirmationLabel(opts.requireText, field), field);
      content.append(input);
    }
    close = modal({
      title: opts.title,
      content,
      actions: [
        { label: t('manager2.ui.common.cancel'), onClick: () => finish(false) },
        { label: opts.confirmLabel || t('manager2.ui.common.confirm'), class: opts.danger ? 'btn-danger' : 'btn-primary',
          onClick: () => {
            if (input && input.querySelector('input').value !== opts.requireText) {
              wrongText(input.querySelector('input'));
              return;
            }
            finish(true);
          } },
      ],
      onClose: () => finish(false),
    });
  });
}

function confirmationLabel(value, control) {
  const label = labelFor(control);
  t('manager2.ui.confirm.typeToConfirm', '\u0000').split('\u0000').forEach((part, index) => {
    if (index > 0) label.append(el('code', {}, value));
    label.append(document.createTextNode(part));
  });
  return label;
}

export function drawer({ title, content, onClose = null }) {
  const layer = { nodes: [], modal: true, historyPushed: false };
  let closed = false;
  let backdrop;
  let panel;
  const close = (fromHistory = false) => {
    if (closed) return;
    closed = true;
    backdrop.remove();
    panel.remove();
    closeLayer(layer);
    if (layer.historyPushed && fromHistory !== true) {
      pendingHistoryBacks++;
      window.history.back();
    }
    if (onClose) onClose();
  };
  layer.close = close;
  const titleId = id('layer-title');
  panel = el('aside', { class: 'drawer', role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': titleId },
      el('div', { class: 'drawer-head' },
          el('h3', { id: titleId }, title),
          el('button', {
            type: 'button', class: 'icon-btn', 'aria-label': t('manager2.ui.common.close'),
            onclick: () => close(),
          }, icon('close', 18))),
      el('div', { class: 'drawer-body' }, typeof content === 'function' ? content() : content));
  trapFocus(panel);
  backdrop = el('div', { class: 'drawer-backdrop', onclick: () => close() });
  layer.nodes.push(backdrop, panel);
  openLayer(layer);
  pushLayerHistory(layer);
  document.body.append(backdrop, panel);
  const first = panel.querySelector('button, input, select, textarea, a[href]') || panel;
  first.focus();
  return close;
}

export function menu({ trigger, items }) {
  const node = el('div', { class: 'menu', role: 'menu' }, items.map((item) => el('button', {
    type: 'button', role: 'menuitem', class: 'menu-item' + (item.variant ? ' ' + item.variant : ''),
    disabled: item.disabled || null, title: item.title || null,
    onclick: () => {
      close();
      if (item.onClick) item.onClick();
    },
  }, item.label)));
  const backdrop = el('div', { class: 'menu-backdrop' });
  const layer = { nodes: [backdrop, node], modal: false, close: () => close() };
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    backdrop.remove();
    node.remove();
    window.removeEventListener('resize', close);
    closeLayer(layer);
    trigger.setAttribute('aria-expanded', 'false');
    if (trigger.isConnected) trigger.focus({ preventScroll: true });
  };
  openLayer(layer);
  window.addEventListener('resize', close);
  document.body.append(backdrop, node);
  trigger.setAttribute('aria-expanded', 'true');
  node.addEventListener('keydown', (event) => {
    if (event.key === 'Tab') {
      close();
      return;
    }
    const choices = Array.from(node.querySelectorAll('.menu-item:not(:disabled)'));
    const at = choices.indexOf(document.activeElement);
    let target;
    if (event.key === 'ArrowDown') target = choices[(at + 1) % choices.length];
    else if (event.key === 'ArrowUp') target = choices[(at - 1 + choices.length) % choices.length];
    else if (event.key === 'Home') target = choices[0];
    else if (event.key === 'End') target = choices[choices.length - 1];
    else return;
    event.preventDefault();
    if (target) target.focus();
  });
  const rect = trigger.getBoundingClientRect();
  const left = Math.max(8, Math.min(rect.right - node.offsetWidth, window.innerWidth - node.offsetWidth - 8));
  let top = rect.bottom + 4;
  if (top + node.offsetHeight > window.innerHeight - 8) top = Math.max(8, rect.top - 4 - node.offsetHeight);
  node.style.cssText = 'left:' + left + 'px;top:' + top + 'px;';
  backdrop.addEventListener('click', close);
  const first = node.querySelector('.menu-item:not(:disabled)');
  if (first) first.focus();
  return close;
}

export function actionMenu(actions) {
  if (!actions || actions.length === 0) return el('span', { class: 'muted' }, '-');
  const wrap = el('div', { class: 'row-actions has-kebab' });
  const run = actions.map((action) => action.onclick ? oneAtATime(action.onclick) : null);
  actions.forEach((action, index) => {
    wrap.append(el('button', {
      type: 'button', class: 'btn btn-sm' + (action.class ? ' ' + action.class : ''),
      disabled: action.disabled || null, title: action.title || null,
      onclick: (event) => {
        event.stopPropagation();
        if (run[index]) run[index]();
      },
    }, action.label));
  });
  const kebab = el('button', {
    type: 'button', class: 'row-actions-kebab', 'aria-label': t('manager2.ui.common.moreActions'),
    'aria-haspopup': 'menu', 'aria-expanded': 'false',
    onclick: (event) => {
      event.stopPropagation();
      menu({ trigger: kebab, items: actions.map((action, index) => ({
        label: action.label,
        variant: action.class === 'btn-danger' ? 'danger' : action.class === 'btn-primary' ? 'primary' : '',
        disabled: action.disabled,
        title: action.title,
        onClick: run[index],
      })) });
    },
  }, icon('more', 16));
  wrap.append(kebab);
  return wrap;
}

// ============================ Tabs =======================================

export function tabList(list, panels) {
  const tabs = Array.from(list.querySelectorAll('.tab'));
  const shared = panels.length > 1 && panels.every((panel) => panel === panels[0]);
  list.setAttribute('role', 'tablist');
  tabs.forEach((tab, index) => {
    tab.setAttribute('role', 'tab');
    if (!tab.id) tab.id = id('tab');
    const panel = panels[index];
    if (panel) {
      if (!panel.id) panel.id = id('tabpanel');
      tab.setAttribute('aria-controls', panel.id);
      panel.setAttribute('role', 'tabpanel');
      if (!shared) panel.setAttribute('aria-labelledby', tab.id);
    }
  });
  list.addEventListener('keydown', (event) => {
    const at = tabs.indexOf(event.target.closest('.tab'));
    if (at < 0 || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    let target;
    if (event.key === 'ArrowRight') target = tabs[(at + 1) % tabs.length];
    else if (event.key === 'ArrowLeft') target = tabs[(at - 1 + tabs.length) % tabs.length];
    else if (event.key === 'Home') target = tabs[0];
    else if (event.key === 'End') target = tabs[tabs.length - 1];
    else return;
    event.preventDefault();
    target.focus();
  });
  return (shown) => {
    tabs.forEach((tab, index) => {
      tab.setAttribute('aria-selected', String(index === shown));
      tab.setAttribute('tabindex', index === shown ? '0' : '-1');
    });
    if (shared && panels[0] && tabs[shown]) panels[0].setAttribute('aria-labelledby', tabs[shown].id);
  };
}

// ============================ Tables =====================================

function pressed(event, action) {
  if (event.key !== 'Enter' && event.key !== ' ') return;
  if (event.altKey || event.ctrlKey || event.metaKey) return;
  event.preventDefault();
  action();
}

function marking(element) {
  const selection = window.getSelection();
  return Boolean(selection) && !selection.isCollapsed && selection.toString().trim() !== ''
      && element.contains(selection.anchorNode);
}

function cellValue(node, value) {
  if (value === null || value === undefined) node.append(document.createTextNode('-'));
  else if (value && value.nodeType) node.append(value);
  else if (Array.isArray(value)) appendChildren(node, value);
  else node.append(document.createTextNode(String(value)));
}

export function table(opts) {
  const { columns, rows = [], sortKey = null, sortAsc = true, onSort, onRowClick, rowKey = null,
    empty = t('manager2.ui.common.noData'), stackable = false, columnWidths = null } = opts;
  const rowList = Array.isArray(rows) ? rows : [];
  const colgroup = Array.isArray(columnWidths) && columnWidths.length === columns.length
      ? el('colgroup', {}, columnWidths.map((width) => el('col', {
        style: width ? { width } : null,
      })))
      : null;
  const sort = onSort ? oneAtATime(onSort) : null;
  const sortableColumns = columns.filter((column) => column.sortable && onSort);
  const currentSortKey = sortableColumns.some((column) => column.key === sortKey)
      ? sortKey : (sortableColumns[0] ? sortableColumns[0].key : '');
  let activeSortKey = currentSortKey;

  const head = el('tr', { role: 'row' }, columns.map((column) => {
    const sortable = Boolean(column.sortable && onSort);
    const sorted = Boolean(column.sortable && sortKey === column.key);
    const arrow = sorted ? el('span', { 'aria-hidden': 'true' }, sortAsc ? ' ▲' : ' ▼') : null;
    return el('th', {
      role: 'columnheader',
      scope: 'col',
      class: (column.sortable ? 'sortable' : '') + (column.numeric ? ' num' : ''),
      'aria-sort': sorted ? (sortAsc ? 'ascending' : 'descending') : null,
    }, sortable ? el('button', {
      type: 'button', class: 'sort-button', dataset: { key: column.key },
      onclick: () => {
        activeSortKey = column.key;
        sort(column.key);
      },
    }, column.label, arrow) : [column.label, arrow]);
  }));
  const body = el('tbody', { role: 'rowgroup' }, rowList.length === 0
      ? el('tr', { role: 'row' }, el('td', { role: 'cell', colspan: columns.length, class: 'empty' }, empty))
      : rowList.map((row) => el('tr', {
        role: 'row',
        'data-row': rowKey ? String(rowKey(row)) : null,
        class: onRowClick ? 'clickable-row' : null,
        onclick: onRowClick ? (event) => {
          if (event.target.closest('a, button, input, select, label') || marking(event.currentTarget)) return;
          onRowClick(row);
        } : null,
      }, columns.map((column) => {
        let value = column.render ? column.render(row) : row[column.key];
        if (column.rowAction && onRowClick) {
          const missing = value === null || value === undefined;
          const button = !missing && value.nodeType === 1 ? value : el('span', {}, missing ? '-' : value);
          button.setAttribute('role', 'button');
          button.setAttribute('tabindex', '0');
          if (rowKey) button.dataset.focusKey = String(rowKey(row)) + ':' + column.key;
          if (column.rowAction !== true) button.setAttribute('aria-haspopup', column.rowAction);
          button.addEventListener('keydown', (event) => pressed(event, () => onRowClick(row)));
          value = button;
        }
        if (rowKey && column.key === 'actions' && value && value.nodeType === 1
            && typeof value.querySelector === 'function') {
          const kebab = value.querySelector('.row-actions-kebab');
          if (kebab) {
            const rowLabel = rowKey(row);
            if (rowLabel !== null && rowLabel !== undefined) {
              kebab.setAttribute('aria-label',
                  t('manager2.ui.common.moreActions') + ' ' + String(rowLabel));
            }
          }
        }
        const classes = [];
        if (column.numeric) classes.push('num');
        else if (column.muted) classes.push('muted');
        if (column.wide) classes.push('wide');
        const cell = el('td', {
          role: 'cell',
          class: classes.length ? classes.join(' ') : null,
          // An empty label is intentional for checkboxes and other functional
          // cells. Keep the attribute so stacked mode never hides the control.
          'data-label': stackable ? (column.label || '') : null,
        });
        cellValue(cell, value);
        return cell;
      }))));

  let mobileControls = null;
  if (stackable && onSort && sortableColumns.length > 0) {
    const select = el('select', { dataset: { focusKey: 'mobile-sort' } }, sortableColumns.map((column) =>
        el('option', { value: column.key }, column.label)));
    select.value = activeSortKey;
    select.addEventListener('change', () => {
      activeSortKey = select.value;
      sort(activeSortKey);
    });
    mobileControls = el('div', { class: 'table-mobile-controls' },
        el('div', { class: 'field' }, labelFor(select, t('manager2.ui.common.sortBy')), select),
        el('button', {
          type: 'button', class: 'btn btn-sm sort-direction', dataset: { focusKey: 'sort-direction' },
          onclick: () => sort(activeSortKey),
        }, sortAsc ? t('manager2.ui.common.ascending') : t('manager2.ui.common.descending')));
  }

  return el('div', { class: 'table-wrap' + (stackable ? ' stackable' : '') },
      mobileControls,
      el('table', { class: 'data', role: 'table' },
          colgroup,
          el('thead', { role: 'rowgroup' }, head), body));
}

// ============================ Icons ======================================

const SVG_NS = 'http://www.w3.org/2000/svg';

// Navigation tab icons are deliberately multi-colour. The general idea of
// each original icon is kept: a dashboard of charts, an application grid,
// stacked server units, a settings gear, a user group, an activity pulse,
// connected cluster nodes, a diagnostics bug, log lines and an access-log
// document with an arrow. Colours come from the shared chart palette so they
// remain legible in both light and dark themes.
const ICONS = {
  dashboard: [
    { type: 'rect', x: 2.5, y: 10.8, width: 3.4, height: 8.7, rx: 1.5, class: 'ic-fill' },
    { type: 'rect', x: 7.2, y: 6.2, width: 3.4, height: 13.3, rx: 1.5, class: 'ic-fill' },
    { type: 'rect', x: 11.9, y: 13.6, width: 3.4, height: 5.9, rx: 1.5, class: 'ic-fill' },
    { type: 'circle', cx: 18.3, cy: 7.4, r: 4.1, class: 'ic-stroke', 'stroke-width': 2.2 },
    { type: 'circle', cx: 18.3, cy: 7.4, r: 1.35, class: 'ic-fill' },
  ],
  apps: [
    { type: 'rect', x: 2.5, y: 2.5, width: 8.2, height: 8.2, rx: 2.2, class: 'ic-fill' },
    { type: 'rect', x: 13.3, y: 2.5, width: 8.2, height: 8.2, rx: 2.2, class: 'ic-fill' },
    { type: 'rect', x: 2.5, y: 13.3, width: 8.2, height: 8.2, rx: 2.2, class: 'ic-fill' },
    { type: 'circle', cx: 17.4, cy: 17.4, r: 4.1, class: 'ic-fill' },
  ],
  hosts: [
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.8,
      d: 'M5 3.5h14a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2Z' },
    { type: 'circle', cx: 6.4, cy: 7, r: 1, class: 'ic-fill' },
    { type: 'circle', cx: 9.6, cy: 7, r: 1, class: 'ic-fill' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.8, d: 'M13 7h5' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.8,
      d: 'M5 13.5h14a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2Z' },
    { type: 'circle', cx: 6.4, cy: 17, r: 1, class: 'ic-fill' },
    { type: 'circle', cx: 9.6, cy: 17, r: 1, class: 'ic-fill' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.8, d: 'M13 17h5' },
  ],
  config: [
    { type: 'circle', cx: 12, cy: 12, r: 7, class: 'ic-stroke', 'stroke-width': 2.2 },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 2.2,
      d: 'M12 4V1.6M17.66 6.34L19.35 4.65M20 12h2.4M17.66 17.66l1.69 1.69M12 20v2.4M6.34 17.66L4.65 19.35M4 12H1.6M6.34 6.34L4.65 4.65' },
    { type: 'circle', cx: 12, cy: 12, r: 4.2, class: 'ic-stroke', 'stroke-width': 1.6 },
    { type: 'circle', cx: 12, cy: 12, r: 1.9, class: 'ic-fill' },
  ],
  users: [
    { type: 'circle', cx: 16.5, cy: 7.2, r: 2.6, class: 'ic-fill-soft' },
    { type: 'path', class: 'ic-fill-soft',
      d: 'M12.5 20.5v-1.1c0-2.1 1.7-3.8 4-3.8s4 1.7 4 3.8v1.1Z' },
    { type: 'circle', cx: 8, cy: 8, r: 3.1, class: 'ic-fill' },
    { type: 'path', class: 'ic-fill',
      d: 'M2.5 20.5v-1.5c0-2.6 2.4-4.7 5.5-4.7s5.5 2.1 5.5 4.7v1.5Z' },
  ],
  monitoring: [
    { type: 'path', class: 'ic-stroke', 'stroke-width': 2, d: 'M2.5 12.5h3.3' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 2,
      d: 'M5.8 12.5l2.4-6.4 3.8 12.8 2.4-6.4' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 2, d: 'M14.4 12.5h7.1' },
    { type: 'circle', cx: 8.2, cy: 6.1, r: 1.2, class: 'ic-fill' },
  ],
  cluster: [
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.7,
      d: 'M6.7 6.8L17.3 6.8L12 17.2Z' },
    { type: 'circle', cx: 6.7, cy: 6.8, r: 3.1, class: 'ic-fill' },
    { type: 'circle', cx: 17.3, cy: 6.8, r: 3.1, class: 'ic-fill' },
    { type: 'circle', cx: 12, cy: 17.2, r: 3.2, class: 'ic-fill' },
    { type: 'circle', cx: 12, cy: 10.2, r: 1.6, class: 'ic-fill' },
  ],
  diagnostics: [
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.6,
      d: 'M8.4 10.5L5 8.5M7.8 13.5H4.2M8.4 16.4L5 18.4M15.6 10.5L19 8.5M16.2 13.5H19.8M15.6 16.4L19 18.4' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.7,
      d: 'M10.6 4.8L8.7 2.2M13.4 4.8L15.3 2.2' },
    { type: 'ellipse', cx: 12, cy: 12.7, rx: 4.4, ry: 5.5, class: 'ic-fill-soft' },
    { type: 'circle', cx: 12, cy: 6.3, r: 2.3, class: 'ic-fill' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.6, d: 'M12 8.6v7.4' },
  ],
  logs: [
    { type: 'rect', x: 4, y: 4, width: 16, height: 2.6, rx: 1.3, class: 'ic-fill' },
    { type: 'rect', x: 4, y: 8.1, width: 12.5, height: 2.6, rx: 1.3, class: 'ic-fill' },
    { type: 'rect', x: 4, y: 12.2, width: 14.5, height: 2.6, rx: 1.3, class: 'ic-fill' },
    { type: 'rect', x: 4, y: 16.3, width: 10, height: 2.6, rx: 1.3, class: 'ic-fill' },
  ],
  'access-log': [
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.7,
      d: 'M6 2.8h6.8l4.5 4.5v11.7a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4.8a2 2 0 0 1 2-2Z' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.5, d: 'M12.8 2.8v4.5h4.5' },
    { type: 'rect', x: 6, y: 7.8, width: 7.5, height: 1.7, rx: 0.85, class: 'ic-fill' },
    { type: 'rect', x: 6, y: 10.9, width: 8.8, height: 1.7, rx: 0.85, class: 'ic-fill' },
    { type: 'rect', x: 6, y: 14, width: 5.5, height: 1.7, rx: 0.85, class: 'ic-fill' },
    { type: 'path', class: 'ic-stroke', 'stroke-width': 1.8,
      d: 'M11.5 17.8h9.1M17.6 14.8l3 3-3 3' },
  ],
  sun: 'M12 7a5 5 0 1 0 0 10 5 5 0 0 0 0-10Zm0-5h.01L13 4h-2l1-2Zm0 20h.01L13 20h-2l1 2ZM2 12l2 1v-2L2 12Zm20 0v.01L22 12l-2 1v-2l2 1ZM4.9 4.9 6.3 6.3 4.9 4.9Zm14.2 14.2-1.4-1.4 1.4 1.4ZM4.9 19.1l1.4-1.4-1.4 1.4ZM19.1 4.9l-1.4 1.4 1.4-1.4Z',
  moon: 'M12 3a9 9 0 1 0 9 9c0-.5 0-1-.1-1.4A5.4 5.4 0 0 1 12 3Z',
  logout: 'M16 13v-2H7V8l-5 4 5 4v-3h9Zm3-10H11a2 2 0 0 0-2 2v3h2V5h8v14h-8v-3H9v3a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2Z',
  upload: 'M12 3 4 9h5v6h6V9h5l-8-6Zm-8 16h16v2H4v-2Z',
  play: 'M8 5v14l11-7L8 5Z',
  stop: 'M6 6h12v12H6V6Z',
  reload: 'M17.65 6.35A8 8 0 1 0 19.7 14h-2.1a6 6 0 1 1-1.4-6.2L13 11h7V4l-2.35 2.35Z',
  trash: 'M6 7h12l-1 14H7L6 7Zm3-4h6l1 2h4v2H4V5h4l1-2Z',
  plus: 'M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6V5Z',
  close: 'M6.4 5 5 6.4l5.6 5.6L5 17.6 6.4 19l5.6-5.6 5.6 5.6 1.4-1.4-5.6-5.6L19 6.4 17.6 5l-5.6 5.6L6.4 5Z',
  more: 'M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Z',
  download: 'M12 3v10m-4-4 4 4 4-4M5 17v3h14v-3',
  refresh: 'M17.65 6.35A8 8 0 1 0 19.7 14h-2.1a6 6 0 1 1-1.4-6.2L13 11h7V4l-2.35 2.35Z',
};

export function icon(name, size = 18) {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('width', String(size));
  svg.setAttribute('height', String(size));
  svg.setAttribute('aria-hidden', 'true');
  const spec = ICONS[name] || '';
  if (Array.isArray(spec)) {
    for (const shape of spec) {
      const tag = shape.type || 'path';
      const node = document.createElementNS(SVG_NS, tag);
      for (const [key, value] of Object.entries(shape)) {
        if (key === 'type' || value === null || value === undefined) continue;
        if (key === 'class') node.setAttribute('class', value);
        else node.setAttribute(key, String(value));
      }
      svg.append(node);
    }
  } else {
    const path = document.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', spec);
    svg.append(path);
  }
  return svg;
}

export function svgPath(name) {
  const spec = ICONS[name] || '';
  if (Array.isArray(spec)) {
    const first = spec.find((shape) => !shape.type || shape.type === 'path');
    return first ? first.d || '' : '';
  }
  return spec;
}

export {
  appLabel, appOf, appSegment, formatBytes, formatDuration, formatMicros, formatMs,
  formatRate, formatSeconds, formatTime, formatTimestamp, orDash, parseList, shortClassName,
} from './format.js';
