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

// ============================ DOM helpers ============================

import { t, locale, numberFormatter } from './i18n.js';

/**
 * Create an element.
 *
 * @param {string} tag
 * @param {object} [attrs] attributes/event handlers (on* keys are events)
 * @param {...(Node|string)} children
 */
export function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs)) {
    if (value === null || value === undefined || value === false) {
      continue;
    }
    if (key.startsWith('on')) {
      // A handler is a function. Text is never made one: as an attribute it would be script written into the page.
      if (typeof value === 'function') {
        const type = key.substring(2).toLowerCase();
        // A click on something that is still at work for the click before is not a second order: the two clicks
        // of a double click on a button sent its request twice.
        node.addEventListener(type, type === 'click' ? oneAtATime(value) : value);
      }
    } else if (key === 'class') {
      node.className = value;
    } else if (key === 'style') {
      // Set through the CSS object, not setAttribute: the web app's
      // Content-Security-Policy (style-src 'self', no 'unsafe-inline')
      // blocks style attributes applied that way.
      node.style.cssText = value;
    } else if (key === 'dataset') {
      Object.assign(node.dataset, value);
    } else if (key === 'text') {
      node.textContent = value;
    } else if (value === true) {
      node.setAttribute(key, '');
    } else {
      node.setAttribute(key, String(value));
    }
  }
  for (const child of children.flat(Infinity)) {
    if (child === null || child === undefined || child === false) {
      continue;
    }
    node.append(child.nodeType ? child : document.createTextNode(String(child)));
  }
  return node;
}

export function clear(node) {
  while (node.firstChild) {
    node.removeChild(node.firstChild);
  }
  return node;
}

/**
 * Make a function that is not started again while it is still at work. What the function returns says whether it
 * is: a promise is work under way until it is settled, anything else is work that is done.
 *
 * @param {function} action the function
 * @returns {function} a function that calls it, and does nothing while the call before has not finished
 */
export function oneAtATime(action) {
  let running = false;
  return function guarded(...args) {
    if (running) {
      return undefined;
    }
    const result = action.apply(this, args);
    if (result && typeof result.then === 'function') {
      running = true;
      // Watched to its end, not caught: what goes wrong in the action is still reported as an error that nothing
      // handled, which a second handler for the failure would have kept from being said.
      Promise.resolve(result).finally(() => { running = false; });
    }
    return result;
  };
}

// ============================ Labels ===================================

let fieldIds = 0;

/**
 * The label of a form control, tied to it. A label that only stands next to its control names nothing: a screen
 * reader said "edit text" for every field of a dialog, and a click on the label went nowhere. The control gets an
 * id when it has none.
 *
 * @param {HTMLElement} control the input, select or textarea
 * @param {...(Node|string)} content what the label says
 * @returns {HTMLLabelElement} the label
 */
export function labelFor(control, ...content) {
  if (!control.id) {
    control.id = 'field-' + (++fieldIds);
  }
  return el('label', { for: control.id }, ...content);
}

/**
 * A label and its control, for a field: both, in that order (see labelFor).
 */
export function labelled(text, control) {
  return [labelFor(control, text), control];
}

/**
 * Tie the hint of a form control to it, so that a screen reader reads the hint with the control.
 *
 * @param {HTMLElement} control the input, select or textarea
 * @param {HTMLElement} hint the element with the hint
 * @returns {HTMLElement} the hint
 */
export function hintFor(control, hint) {
  if (!hint.id) {
    hint.id = 'hint-' + (++fieldIds);
  }
  control.setAttribute('aria-describedby', hint.id);
  return hint;
}

// ============================ Formatting ===============================

const fBytes1 = () => numberFormatter({ minimumFractionDigits: 1, maximumFractionDigits: 1 });
const fBytes2 = () => numberFormatter({ minimumFractionDigits: 2, maximumFractionDigits: 2 });
const fInt = () => numberFormatter({ maximumFractionDigits: 0 });

export function formatBytes(n) {
  if (n === null || n === undefined || isNaN(n)) return '-';
  const abs = Math.abs(n);
  if (abs < 1024) return fInt().format(n) + ' B';
  if (abs < 1024 * 1024) return fBytes1().format(n / 1024) + ' KiB';
  if (abs < 1024 * 1024 * 1024) return fBytes1().format(n / 1024 / 1024) + ' MiB';
  return fBytes2().format(n / 1024 / 1024 / 1024) + ' GiB';
}

export function formatRate(n) {
  if (n === null || n === undefined || isNaN(n)) return '-';
  return numberFormatter({ minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(n) + '/s';
}

/**
 * The name an application has in an address of this web application: the name of its WAR file or folder in the
 * application directory of its host. A slash of a context path cannot go into the path of an address as %2F, since
 * the server refuses such an address before any page or API is asked, and this name has none: "" (the root
 * application) is "ROOT", "/docs" is "docs" and "/shop/admin" is "shop#admin". Several versions of an application
 * share their context path, and the name tells them apart: version 2 of "/shop" is "shop##2".
 */
export function appSegment(contextPath, version) {
  const name = contextPath === '' ? 'ROOT' : contextPath.replace(/^\//, '').replace(/\//g, '#');
  return encodeURIComponent(version ? name + '##' + version : name);
}

/**
 * The application that such a name stands for: its context path, and its version ('' when it has none). The name
 * is taken as the router hands it over, with the percent-encoding of the address already taken back.
 */
export function appOf(segment) {
  const at = segment.indexOf('##');
  const name = at >= 0 ? segment.substring(0, at) : segment;
  return {
    path: name === 'ROOT' ? '' : '/' + name.replace(/#/g, '/'),
    version: at >= 0 ? segment.substring(at + 2) : '',
  };
}

/**
 * What an application is called where a text names it: its context path ("/" for the root application), followed
 * by "##" and the version for one of several versions, as Tomcat and the configuration tree write it.
 */
export function appLabel(contextPath, version) {
  return (contextPath === '' ? '/' : contextPath) + (version ? '##' + version : '');
}

export function formatMs(n) {
  if (n === null || n === undefined || isNaN(n)) return '-';
  if (n < 1000) return fInt().format(n) + ' ms';
  return fBytes2().format(n / 1000) + ' s';
}

/**
 * A figure, or a dash when there is none: what the server could not count is not a zero.
 */
export function orDash(value) {
  return value === null || value === undefined ? '-' : String(value);
}

/**
 * A time in microseconds, which is the unit of the time taken that the access log valve writes for %D.
 */
export function formatMicros(n) {
  if (n === null || n === undefined || isNaN(n)) return '-';
  if (n < 1000) return fInt().format(n) + ' \u00b5s';
  const ms = n / 1000;
  if (ms < 10) return numberFormatter({ maximumFractionDigits: 1 }).format(ms) + ' ms';
  return formatMs(ms);
}

export function formatSeconds(n) {
  if (n === null || n === undefined || isNaN(n)) return '-';
  if (n < 60) return fInt().format(n) + ' s';
  if (n < 3600) return fInt().format(Math.floor(n / 60)) + ' min ' + fInt().format(Math.round(n % 60)) + ' s';
  return fInt().format(Math.floor(n / 3600)) + ' h ' + fInt().format(Math.floor((n % 3600) / 60)) + ' min';
}

export function formatDuration(ms) {
  if (ms === null || ms === undefined || isNaN(ms)) return '-';
  const s = Math.floor(ms / 1000);
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (d > 0) return fInt().format(d) + ' d ' + fInt().format(h) + ' h';
  if (h > 0) return fInt().format(h) + ' h ' + fInt().format(m) + ' min';
  if (m > 0) return fInt().format(m) + ' min';
  return fInt().format(Math.max(0, s)) + ' s';
}

export function formatTimestamp(ts) {
  if (!ts) return '-';
  return new Date(ts).toLocaleString(locale);
}

export function formatTime(ts) {
  if (!ts) return '-';
  return new Date(ts).toLocaleTimeString(locale);
}

// ============================ The place of the keyboard ================

const CONTROLS = 'a[href], button, input:not([type="hidden"]), select, textarea, [tabindex="0"]';

function controlsOf(node) {
  return Array.from(node.querySelectorAll(CONTROLS)).filter((control) => control.getClientRects().length > 0);
}

/**
 * Where the keyboard is inside a part of the page, said in a way that is still true after the part has been drawn
 * again. Drawing a part again makes new controls, and the one that had the focus is gone with the old ones: the
 * keyboard was nowhere then, and the next Tab started at the top of the page. The place is said three ways, from
 * the most to the least exact: the row of a table (by what the row is about) and which control of the row; the
 * kind of control, what it is for, and which of those it is; and which control of the part it is, counted from
 * its start.
 *
 * @param {HTMLElement} root the part of the page
 * @returns {object|null} the place, or null when the focus is not inside the part
 */
export function focusPlace(root) {
  const active = document.activeElement;
  if (!root || !active || active === document.body || !root.contains(active)) return null;
  const key = placeKey(active);
  const alike = Array.from(root.querySelectorAll(active.tagName)).filter((node) => placeKey(node) === key);
  const place = { tag: active.tagName, key, index: alike.indexOf(active), order: controlsOf(root).indexOf(active) };
  const row = active.closest('[data-row]');
  if (row && root.contains(row)) {
    place.row = row.dataset.row;
    place.rowIndex = Array.from(root.querySelectorAll('[data-row]')).indexOf(row);
    place.at = controlsOf(row).indexOf(active);
  }
  return place;
}

/**
 * Put the keyboard back on the place it had (see focusPlace) after the part of the page was drawn again. A row
 * that is gone (it was removed) gives its place to the row that is where it was; a control that is gone or can no
 * longer be used gives it to the next one. The keyboard is left alone when it has gone somewhere else in the
 * meantime.
 *
 * @param {HTMLElement} root the part of the page
 * @param {object|null} place what focusPlace returned before the part was drawn again
 * @returns {boolean} whether there was a control to put it on
 */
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
    if (row) target = from(controlsOf(row), place.at);
  }
  if (!target) {
    const alike = Array.from(root.querySelectorAll(place.tag)).filter((node) => placeKey(node) === place.key);
    target = alike.length > 0 ? from(alike, place.index) : null;
  }
  if (!target && place.order >= 0) {
    target = from(controlsOf(root), place.order);
  }
  if (!target) {
    // Nothing in the part can take the focus any more (the last row that could be acted on is gone): the page as
    // a whole, which is where the keyboard is after going to a page.
    const view = document.getElementById('view');
    if (view && (!active || active === document.body)) view.focus({ preventScroll: true });
    return false;
  }
  target.focus();
  return true;
}

/**
 * Do something that takes time for a button. The button cannot be used meanwhile, as before; a button that cannot
 * be used loses the focus, and it gets it back afterwards when it had it and is still there. Without that the
 * keyboard was nowhere after every such button.
 *
 * @param {HTMLButtonElement} button the button
 * @param {function} action what the button does; may return a promise
 * @returns {Promise<*>} what the action returned
 */
export async function busy(button, action) {
  const had = document.activeElement === button;
  button.disabled = true;
  try {
    return await action();
  } finally {
    button.disabled = false;
    if (had && button.isConnected && (!document.activeElement || document.activeElement === document.body)) {
      button.focus({ preventScroll: true });
    }
  }
}

function placeKey(node) {
  const purpose = node.dataset.key || node.dataset.id || node.dataset.name || node.getAttribute('aria-label')
      || node.getAttribute('name')
      || (/^(INPUT|SELECT|TEXTAREA)$/.test(node.tagName) ? node.type : node.textContent.trim());
  return (node.getAttribute('role') || '') + '|' + purpose;
}

// ============================ State badges =============================

export function stateBadge(state) {
  // The context state reported by the API is "STARTED" (or "STOPPED");
  // "RUNNABLE" is accepted for compatibility with callers that normalize
  // the available flag themselves.
  const running = state === 'RUNNABLE' || state === 'STARTED' || state === 'AVAILABLE';
  return el('span', { class: 'badge ' + (running ? 'ok' : 'stop') }, running ? t('manager2.ui.state.running') : t('manager2.ui.state.stopped'));
}

// ============================ Toasts ===================================

let toastTimer = 0;

export function toast(message, type = 'info', timeout = 5000) {
  const region = document.getElementById('toast-region');
  const node = el('div', { class: 'toast ' + type },
      el('div', { class: 'toast-msg' }, message));
  region.append(node);
  setTimeout(() => {
    node.remove();
  }, timeout);
}

// ============================ Layers ===================================

// What is open over the page, the last one on top: dialogs, drawers and menus. While a dialog or a drawer is open,
// the page below it and every layer below it are out of reach of the keyboard and of a screen reader (inert), as
// they are out of reach of the mouse, which the backdrop takes care of: the Tab key used to walk out of a dialog
// into the page behind it, where a second dialog could be opened under the first.
const layers = [];

/**
 * Put a layer on top.
 *
 * @param {object} layer { nodes: the elements of the layer, close: the function that closes it, modal: whether
 *          what is below it is out of reach while it is open (a menu is not) }
 */
function openLayer(layer) {
  // What had the focus gets it back when the layer is closed.
  layer.opener = document.activeElement;
  layers.push(layer);
  reach();
}

/**
 * Take a layer away, and give the focus back to what had it before the layer was opened. Without that the
 * keyboard was nowhere after a dialog, and the next Tab started at the top of the page.
 */
function closeLayer(layer) {
  const at = layers.indexOf(layer);
  if (at < 0) return;
  const wasTop = at === layers.length - 1;
  layers.splice(at, 1);
  reach();
  if (!wasTop) return;
  const opener = layer.opener;
  if (opener && opener.isConnected && opener !== document.body && !opener.disabled) {
    opener.focus({ preventScroll: true });
    if (document.activeElement === opener) return;
  }
  // What opened the layer is gone, or cannot take the focus: the layer below, or the page.
  const below = layers.length > 0 ? layers[layers.length - 1].nodes[layers[layers.length - 1].nodes.length - 1]
      : document.getElementById('view');
  if (below) {
    const first = layers.length > 0 ? below.querySelector('button, input, select, textarea') : below;
    if (first) first.focus({ preventScroll: true });
  }
}

/** Say what can be reached: the top layer, and the page when no dialog or drawer is open. */
function reach() {
  const app = document.getElementById('app');
  if (app) {
    app.inert = layers.some((layer) => layer.modal);
  }
  layers.forEach((layer, at) => {
    const covered = layers.slice(at + 1).some((above) => above.modal);
    for (const node of layer.nodes) {
      node.inert = covered;
    }
  });
}

// Escape closes what is on top, and only that: every layer listened for the key by itself, and one Escape on a
// confirmation closed the drawer below it as well. While a text is being composed (an input method), Escape belongs
// to that.
document.addEventListener('keydown', (event) => {
  if (event.key !== 'Escape' || event.isComposing || layers.length === 0) return;
  event.stopPropagation();
  layers[layers.length - 1].close();
}, true);

let titleIds = 0;

// ============================ Modal / confirm ==========================

/**
 * What closes a dialog, a drawer or a menu when the browser leaves the page it is open on with Back or Forward: it
 * belongs to that page, and stayed open over the page that Back led to. The pages also send this event themselves,
 * to be drawn again, which is no reason to close anything: those are told apart by not coming from the browser.
 */
function leaving(close) {
  return (event) => {
    if (event.isTrusted) close();
  };
}

/**
 * Show a modal. Returns a close function.
 *
 * @param {object} opts { title, content (node or fn), actions (array of
 *          {label, class, onClick}), wide (boolean) }
 */
export function modal({ title, content, actions = [], wide = false, onClose = null }) {
  const root = document.getElementById('modal-root');
  const layer = { nodes: [], modal: true };
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    backdrop.remove();
    window.removeEventListener('popstate', onLeave);
    closeLayer(layer);
    if (onClose) onClose();
  };
  layer.close = close;
  const onLeave = leaving(close);

  const actionRow = el('div', { class: 'modal-actions' },
      actions.map((a) => el('button', {
        type: 'button',
        class: 'btn ' + (a.class || ''),
        onclick: (event) => {
          if (!a.onClick) {
            close();
            return;
          }
          // An action that takes time is under way until it has its answer, and its button does nothing in the
          // meantime: a second click sent the action a second time (the same host added twice, the second time
          // with an error next to the success of the first).
          const button = event.currentTarget;
          const result = a.onClick(close);
          if (result && typeof result.finally === 'function') {
            // A button that cannot be used loses the focus. It gets it back when the dialog is still open
            // afterwards (the action failed): the keyboard was nowhere then.
            const had = document.activeElement === button;
            button.disabled = true;
            result.finally(() => {
              button.disabled = false;
              if (had && !closed && (!document.activeElement || document.activeElement === document.body)) {
                button.focus();
              }
            });
          }
        },
      }, a.label)));

  const body = typeof content === 'function' ? content() : content;
  // The dialog is named after its title: a screen reader said "dialog" and nothing else.
  const titleId = 'layer-title-' + (++titleIds);
  const box = el('div', {
    class: 'modal' + (wide ? ' wide' : ''), role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': titleId,
  },
      el('h2', { id: titleId }, title),
      body,
      actionRow);

  const backdrop = el('div', { class: 'modal-backdrop', onclick: (e) => {
    if (e.target === backdrop) close();
  } }, box);
  layer.nodes.push(backdrop);
  openLayer(layer);
  root.append(backdrop);
  window.addEventListener('popstate', onLeave);
  const firstButton = box.querySelector('button, input, select, textarea');
  if (firstButton) firstButton.focus();
  return close;
}

/**
 * Confirmation dialog. Resolves with true/false.
 *
 * @param {object} opts { title, message (string|node), confirmLabel,
 *          danger (boolean), requireText (string - user must type it) }
 */
export function confirm(opts) {
  return new Promise((resolve) => {
    let done = false;
    const finish = (value) => {
      if (done) return;
      done = true;
      close();
      resolve(value);
    };
    const content = el('div', {},
        typeof opts.message === 'string'
            ? el('p', { style: 'margin-top:0;color:var(--text-soft);' }, opts.message)
            : opts.message);
    let input = null;
    if (opts.requireText) {
      const typed = el('input', { type: 'text', autocomplete: 'off' });
      input = el('div', { class: 'field', style: 'margin-top:16px;' },
          typeToConfirmLabel(opts.requireText, typed),
          typed);
      content.append(input);
    }
    const close = modal({
      title: opts.title,
      content,
      actions: [
        { label: t('manager2.ui.common.cancel'), onClick: () => finish(false) },
        {
          label: opts.confirmLabel || t('manager2.ui.common.confirm'),
          class: opts.danger ? 'btn-danger' : 'btn-primary',
          onClick: () => {
            if (input) {
              const field = input.querySelector('input');
              if (field.value !== opts.requireText) {
                wrongText(field);
                return;
              }
            }
            finish(true);
          },
        },
      ],
      // Dismissal via backdrop or Escape
      onClose: () => finish(false),
    });
  });
}

/**
 * What was typed into the field of a confirmation is not the text that it asks for: the field gets the focus, as
 * before, and is marked as wrong for a screen reader until its text is changed. Nothing said so before.
 *
 * @param {HTMLInputElement} field the field of the confirmation
 */
export function wrongText(field) {
  field.setAttribute('aria-invalid', 'true');
  field.addEventListener('input', () => field.removeAttribute('aria-invalid'), { once: true });
  field.focus();
}

/**
 * The label of a confirmation that requires typing a value; the typed value
 * keeps its code styling and its position is defined by the message itself.
 */
function typeToConfirmLabel(value, control) {
  const label = labelFor(control);
  t('manager2.ui.confirm.typeToConfirm', '\u0000').split('\u0000').forEach((part, index) => {
    if (index > 0) {
      label.append(el('code', {}, value));
    }
    label.append(document.createTextNode(part));
  });
  return label;
}

// ============================ Tabs =====================================

/**
 * Say of a row of tab buttons what it is, to a screen reader and to the keyboard: the row is a tab list, each
 * button a tab that says whether it is the one shown, and what it shows is its panel. The row is one stop of the
 * Tab key, on the tab that is shown; the left and right arrows, Home and End move along the tabs, and Enter or the
 * space bar shows the tab the keyboard is on (it is a button). They were plain buttons, of which a screen reader
 * could not say which one was chosen, nor that choosing one changes what is below.
 *
 * @param {HTMLElement} list the element around the tab buttons (class "tab")
 * @param {HTMLElement[]} panels the panel of each tab; the same element for every tab when one area shows what
 *          the chosen tab loads
 * @returns {function(number)} to be called with the position of the tab that is shown, at first and whenever it
 *          changes
 */
export function tabList(list, panels) {
  const tabs = Array.from(list.querySelectorAll('.tab'));
  const shared = panels.length > 1 && panels.every((panel) => panel === panels[0]);
  list.setAttribute('role', 'tablist');
  tabs.forEach((tab, at) => {
    tab.setAttribute('role', 'tab');
    if (!tab.id) tab.id = 'tab-' + (++fieldIds);
    const panel = panels[at];
    if (panel) {
      if (!panel.id) panel.id = 'tabpanel-' + (++fieldIds);
      tab.setAttribute('aria-controls', panel.id);
      panel.setAttribute('role', 'tabpanel');
      if (!shared) panel.setAttribute('aria-labelledby', tab.id);
    }
  });
  list.addEventListener('keydown', (event) => {
    const at = tabs.indexOf(event.target.closest('.tab'));
    if (at < 0 || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    let to;
    switch (event.key) {
      case 'ArrowRight': to = tabs[(at + 1) % tabs.length]; break;
      case 'ArrowLeft': to = tabs[(at - 1 + tabs.length) % tabs.length]; break;
      case 'Home': to = tabs[0]; break;
      case 'End': to = tabs[tabs.length - 1]; break;
      default: return;
    }
    event.preventDefault();
    to.focus();
  });
  return (shown) => {
    tabs.forEach((tab, at) => {
      tab.setAttribute('aria-selected', String(at === shown));
      tab.setAttribute('tabindex', at === shown ? '0' : '-1');
    });
    if (shared && panels[0] && tabs[shown]) panels[0].setAttribute('aria-labelledby', tabs[shown].id);
  };
}

// ============================ Drawer ===================================

/**
 * Show a right-hand drawer. Returns a close function.
 */
export function drawer({ title, content, onClose = null }) {
  const layer = { nodes: [], modal: true };
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    backdrop.remove();
    panel.remove();
    window.removeEventListener('popstate', onLeave);
    closeLayer(layer);
    if (onClose) onClose();
  };
  layer.close = close;
  const onLeave = leaving(close);

  const titleId = 'layer-title-' + (++titleIds);
  const panel = el('aside', { class: 'drawer', role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': titleId },
      el('div', { class: 'drawer-head' },
          el('h3', { id: titleId }, title),
          el('button', { type: 'button', class: 'icon-btn', 'aria-label': t('manager2.ui.common.close'), onclick: close },
              el('span', { text: '\u00D7', style: 'font-size:20px;line-height:1;' }))),
      el('div', { class: 'drawer-body' }, content));

  const backdrop = el('div', { class: 'drawer-backdrop', onclick: close });
  layer.nodes.push(backdrop, panel);
  openLayer(layer);
  document.body.append(backdrop, panel);
  window.addEventListener('popstate', onLeave);
  const firstButton = panel.querySelector('button, input, select, textarea');
  if (firstButton) firstButton.focus();
  return close;
}

// ============================ Menu =====================================

/**
 * Show a small dropdown menu anchored to a trigger element (e.g. the kebab
 * button of a row action list). Returns a close function.
 *
 * @param {object} opts { trigger (HTMLElement), items: [{label, variant
 *          ('danger'|'primary'), disabled, title, onClick}] }
 */
export function menu({ trigger, items }) {
  const node = el('div', { class: 'menu', role: 'menu' },
      items.map((it) => el('button', {
        type: 'button',
        role: 'menuitem',
        class: 'menu-item' + (it.variant ? ' ' + it.variant : ''),
        disabled: it.disabled || null,
        title: it.title || null,
        onclick: () => {
          close();
          if (it.onClick) it.onClick();
        },
      }, it.label)));

  const backdrop = el('div', { class: 'menu-backdrop' });
  const layer = { nodes: [backdrop, node], modal: false, close: () => close() };
  openLayer(layer);
  document.body.append(backdrop, node);
  // The button that opened the menu says that it is open, and the keys of a menu work in it: up and down along
  // what can be chosen, Home and End, and the Tab key closes it and goes on from the button.
  trigger.setAttribute('aria-expanded', 'true');
  node.addEventListener('keydown', (event) => {
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.key === 'Tab') {
      close();
      return;
    }
    const choices = Array.from(node.querySelectorAll('.menu-item:not(:disabled)'));
    const at = choices.indexOf(document.activeElement);
    let to;
    switch (event.key) {
      case 'ArrowDown': to = choices[(at + 1) % choices.length]; break;
      case 'ArrowUp': to = choices[(at - 1 + choices.length) % choices.length]; break;
      case 'Home': to = choices[0]; break;
      case 'End': to = choices[choices.length - 1]; break;
      default: return;
    }
    event.preventDefault();
    if (to) to.focus();
  });

  // Position below the trigger, right aligned; flip above when there is no
  // room and clamp to the viewport.
  const rect = trigger.getBoundingClientRect();
  const left = Math.max(8, Math.min(rect.right - node.offsetWidth,
      window.innerWidth - node.offsetWidth - 8));
  let top = rect.bottom + 4;
  if (top + node.offsetHeight > window.innerHeight - 8) {
    top = Math.max(8, rect.top - 4 - node.offsetHeight);
  }
  node.style.cssText = 'left:' + left + 'px;top:' + top + 'px;';

  let closed = false;
  function close() {
    if (closed) return;
    closed = true;
    backdrop.remove();
    node.remove();
    window.removeEventListener('popstate', onLeave);
    closeLayer(layer);
    trigger.setAttribute('aria-expanded', 'false');
    trigger.focus({ preventScroll: true });
  }
  const onLeave = leaving(close);
  window.addEventListener('popstate', onLeave);
  backdrop.addEventListener('click', close);
  const first = node.querySelector('.menu-item:not(:disabled)');
  if (first) first.focus();
  return close;
}

/**
 * Build a row action list that collapses into a kebab (overflow) menu on
 * narrow screens: the buttons always render, CSS hides all of them except
 * the kebab below 900 px, and the kebab opens the same actions in a
 * dropdown menu.
 *
 * @param {Array<{label, class, onclick, disabled, title}>} actions
 */
export function actionMenu(actions) {
  const wrap = el('div', { class: 'row-actions has-kebab' });
  // An action is at work for its button and for its entry of the menu alike, whichever of the two started it.
  const run = actions.map((a) => (a.onclick ? oneAtATime(a.onclick) : null));
  actions.forEach((a, at) => {
    wrap.append(el('button', {
      type: 'button',
      class: 'btn btn-sm' + (a.class ? ' ' + a.class : ''),
      disabled: a.disabled || null,
      title: a.title || null,
      onclick: (e) => {
        e.stopPropagation();
        if (run[at]) run[at]();
      },
    }, a.label));
  });
  const kebab = el('button', {
    type: 'button',
    class: 'row-actions-kebab',
    'aria-label': t('manager2.ui.common.moreActions'),
    'aria-haspopup': 'menu',
    'aria-expanded': 'false',
    onclick: (e) => {
      e.stopPropagation();
      menu({
        trigger: kebab,
        items: actions.map((a, at) => ({
          label: a.label,
          variant: a.class === 'btn-danger' ? 'danger'
              : (a.class === 'btn-primary' ? 'primary' : ''),
          disabled: a.disabled,
          title: a.title,
          onClick: run[at],
        })),
      });
    },
  }, icon('more', 16));
  wrap.append(kebab);
  return wrap;
}

// ============================ Table ====================================

/**
 * Build a data table.
 *
 * @param {object} opts { columns: [{key, label, sortable, render, numeric,
 *          wide (long text column that may wrap on narrow screens),
 *          rowAction (the column whose cell is the way of the keyboard to
 *          what a click on the row does; its value says what that opens,
 *          'dialog' for a drawer)}],
 *          rows: [object], sortKey, sortAsc, onSort(key), onRowClick(row),
 *          rowKey(row) (what a row is about, as a text: the keyboard is
 *          put back on its row by it when the table is drawn again),
 *          empty (string), stackable (boolean - render as stacked cards on
 *          narrow screens; each cell carries its column label) }
 */
export function table(opts) {
  const { columns, rows, sortKey = null, sortAsc = true, onSort, onRowClick, rowKey = null,
      empty = t('manager2.ui.common.noData'), stackable = false } = opts;
  // The table is put in order once at a time, whichever header asks for it and whether by a click or by a key.
  const sort = onSort ? oneAtATime(onSort) : null;

  const thead = el('tr', {}, columns.map((c) => {
    const sorts = Boolean(c.sortable && onSort);
    const sorted = Boolean(c.sortable && sortKey === c.key);
    // The arrow is for the eye. A screen reader is told the order by the header itself (aria-sort), which stays a
    // column header: as a button it was no header any more, and the order was not said at all.
    const arrow = sorted ? el('span', { 'aria-hidden': 'true' }, sortAsc ? ' \u25B2' : ' \u25BC') : null;
    return el('th', {
      class: (c.sortable ? 'sortable' : '') + (c.numeric ? ' num' : ''),
      'aria-sort': sorted ? (sortAsc ? 'ascending' : 'descending') : null,
      onclick: sorts ? () => { sort(c.key); } : null,
    }, sorts
        // What a click on the header does, for the keyboard: a button around its text, with nothing to see.
        ? el('span', {
          role: 'button', tabindex: '0', dataset: { key: c.key },
          onkeydown: (event) => pressed(event, () => sort(c.key)),
        }, c.label, arrow)
        : [c.label, arrow]);
  }));

  const tbody = el('tbody', {}, rows.length === 0
      ? el('tr', {}, el('td', { colspan: columns.length, class: 'empty' }, empty))
       : rows.map((row) => el('tr', {
         'data-row': rowKey ? String(rowKey(row)) : null,
         // A click on something in the row that acts by itself (a link, a button, a checkbox) is for that and not
         // for the row as well: a tick in a checkbox opened the row, and a link went to its page twice.
         // Nor is the click that ends marking a text of the row with the mouse.
         onclick: onRowClick
             ? (event) => {
               if (event.target.closest('a, button, input, select, label') || marking(event.currentTarget)) return;
               onRowClick(row);
             }
             : null,
         style: onRowClick ? 'cursor:pointer' : null,
       }, columns.map((c) => {
          let value = c.render ? c.render(row) : row[c.key];
          if (c.rowAction && onRowClick) {
            // What a click on the row does, for the keyboard: the content of this cell is a button, with nothing
            // to see. A row cannot be reached with the Tab key, and what a click on it opened could not be opened
            // without a mouse. The content itself is made the button where it is an element: one more element
            // around it would have a line of its own, and the row would be that much higher where the cells are
            // stacked.
            const missing = value === null || value === undefined;
            const button = !missing && value.nodeType === 1 ? value : el('span', {}, missing ? '-' : value);
            button.setAttribute('role', 'button');
            button.setAttribute('tabindex', '0');
            if (c.rowAction !== true) button.setAttribute('aria-haspopup', c.rowAction);
            button.addEventListener('keydown', (event) => pressed(event, () => onRowClick(row)));
            value = button;
          }
          const classes = [];
          if (c.numeric) classes.push('num');
          else if (c.muted) classes.push('muted');
          if (c.wide) classes.push('wide');
          const node = el('td', {
            class: classes.length > 0 ? classes.join(' ') : null,
            'data-label': stackable && c.label ? c.label : null,
          });
        if (value === null || value === undefined) {
          node.append(document.createTextNode('-'));
        } else if (value.nodeType) {
          node.append(value);
        } else {
          node.append(document.createTextNode(String(value)));
        }
        return node;
      }))));

  return el('div', { class: 'table-wrap' + (stackable ? ' stackable' : '') },
      el('table', { class: 'data' }, el('thead', {}, thead), tbody));
}

/**
 * Enter and the space bar on something that is a button without being one for the browser (role="button").
 */
function pressed(event, action) {
  if (event.key !== 'Enter' && event.key !== ' ') return;
  if (event.altKey || event.ctrlKey || event.metaKey) return;
  event.preventDefault();
  action();
}

/**
 * Whether a text inside the element is marked: a click that ends marking it is not a click on the element.
 */
function marking(element) {
  const selection = window.getSelection();
  return Boolean(selection) && !selection.isCollapsed && selection.toString().trim() !== ''
      && element.contains(selection.anchorNode);
}

// ============================ Icons ====================================

const ICONS = {
  dashboard: 'M3 3h8v8H3V3Zm10 0h8v5h-8V3Zm0 7h8v11h-8V10ZM3 13h8v8H3v-8Z',
  apps: 'M4 4h7v7H4V4Zm9 0h7v7h-7V4ZM4 13h7v7H4v-7Zm9 3.5a3.5 3.5 0 1 0 7 0 3.5 3.5 0 0 0-7 0Z',
  hosts: 'M4.5 4h15A1.5 1.5 0 0 1 21 5.5v3.5A1.5 1.5 0 0 1 19.5 10.5h-15A1.5 1.5 0 0 1 3 9v-3.5A1.5 1.5 0 0 1 4.5 4ZM5.35 7.25a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0ZM11.05 6.7h5.4A0.55 0.55 0 0 1 17 7.25v0A0.55 0.55 0 0 1 16.45 7.8h-5.4A0.55 0.55 0 0 1 10.5 7.25v0A0.55 0.55 0 0 1 11.05 6.7ZM4.5 13.5h15A1.5 1.5 0 0 1 21 15v3.5A1.5 1.5 0 0 1 19.5 20h-15A1.5 1.5 0 0 1 3 18.5v-3.5A1.5 1.5 0 0 1 4.5 13.5ZM5.35 16.75a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0ZM11.05 16.2h5.4A0.55 0.55 0 0 1 17 16.75v0A0.55 0.55 0 0 1 16.45 17.3h-5.4A0.55 0.55 0 0 1 10.5 16.75v0A0.55 0.55 0 0 1 11.05 16.2Z',
  monitoring: 'M3 13h4l3-8 4 14 3-8h4v2h-2.5l-4.5 10-4-14-2 8H3v-2Z',
  cluster: 'M2.6 5a2.4 2.4 0 1 0 4.8 0 2.4 2.4 0 1 0 -4.8 0ZM16.6 5a2.4 2.4 0 1 0 4.8 0 2.4 2.4 0 1 0 -4.8 0ZM9.6 19a2.4 2.4 0 1 0 4.8 0 2.4 2.4 0 1 0 -4.8 0ZM7.2 4h9.6v2H7.2V4ZM5.2 6.6 6.8 5.4 11.4 15.4 9.8 16.6 5.2 6.6ZM18.8 6.6 17.2 5.4 12.6 15.4 14.2 16.6 18.8 6.6Z',
  diagnostics: 'M9.3 5.9a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0ZM7.8 14.2a4.2 5.9 0 1 0 8.4 0a4.2 5.9 0 1 0 -8.4 0ZM12 9.8h0A0.28 0.28 0 0 1 12.28 10.08v8.24A0.28 0.28 0 0 1 12 18.6h0A0.28 0.28 0 0 1 11.72 18.32v-8.24A0.28 0.28 0 0 1 12 9.8ZM9.15 11.9a0.95 0.95 0 1 0 1.9 0a0.95 0.95 0 1 0 -1.9 0ZM12.95 15.9a0.95 0.95 0 1 0 1.9 0a0.95 0.95 0 1 0 -1.9 0ZM9.3 17a0.8 0.8 0 1 0 1.6 0a0.8 0.8 0 1 0 -1.6 0ZM11.07 3.56L8.37 1.26L7.63 2.14L10.33 4.44ZM13.67 4.44L16.37 2.14L15.63 1.26L12.93 3.56ZM8.78 10.34L4.98 8.44L4.42 9.56L8.22 11.46ZM15.78 11.46L19.58 9.56L19.02 8.44L15.22 10.34ZM8.1 13.58L4 13.58L4 14.83L8.1 14.83ZM15.9 14.83L20 14.83L20 13.58L15.9 13.58ZM8.2 16.95L4.4 19.05L5 20.15L8.8 18.05ZM15.2 18.05L19 20.15L19.6 19.05L15.8 16.95Z',
  sun: 'M12 7a5 5 0 1 0 0 10 5 5 0 0 0 0-10Zm0-5h.01L13 4h-2l1-2Zm0 20h.01L13 20h-2l1 2ZM2 12l2 1v-2L2 12Zm20 0v.01L22 12l-2 1v-2l2 1ZM4.9 4.9 6.3 6.3 4.9 4.9Zm14.2 14.2-1.4-1.4 1.4 1.4ZM4.9 19.1l1.4-1.4-1.4 1.4ZM19.1 4.9l-1.4 1.4 1.4-1.4Z',
  moon: 'M12 3a9 9 0 1 0 9 9c0-.5 0-1-.1-1.4A5.4 5.4 0 0 1 12 3Z',
  logout: 'M16 13v-2H7V8l-5 4 5 4v-3h9Zm3-10H11a2 2 0 0 0-2 2v3h2V5h8v14h-8v-3H9v3a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2Z',
  upload: 'M12 3 4 9h5v6h6V9h5l-8-6Zm-8 16h16v2H4v-2Z',
  play: 'M8 5v14l11-7L8 5Z',
  stop: 'M6 6h12v12H6V6Z',
  reload: 'M17.65 6.35A8 8 0 1 0 19.7 14h-2.1a6 6 0 1 1-1.4-6.2L13 11h7V4l-2.35 2.35Z',
  trash: 'M6 7h12l-1 14H7L6 7Zm3-4h6l1 2h4v2H4V5h4l1-2Z',
  plus: 'M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6V5Z',
  logs: 'M4 4h16v2.5H4V4Zm0 4.75h16v2.5H4v-2.5ZM4 13.5h10v2.5H4v-2.5Zm0 4.75h16v2.5H4v-2.5Z',
  'access-log': 'M5.9 3h8.7A1.4 1.4 0 0 1 16 4.4v15.2A1.4 1.4 0 0 1 14.6 21h-8.7A1.4 1.4 0 0 1 4.5 19.6v-15.2A1.4 1.4 0 0 1 5.9 3ZM7.65 6.2h5.2A0.65 0.65 0 0 1 13.5 6.85v0A0.65 0.65 0 0 1 12.85 7.5h-5.2A0.65 0.65 0 0 1 7 6.85v0A0.65 0.65 0 0 1 7.65 6.2ZM7.65 9.6h5.2A0.65 0.65 0 0 1 13.5 10.25v0A0.65 0.65 0 0 1 12.85 10.9h-5.2A0.65 0.65 0 0 1 7 10.25v0A0.65 0.65 0 0 1 7.65 9.6ZM7.65 16.2h5.2A0.65 0.65 0 0 1 13.5 16.85v0A0.65 0.65 0 0 1 12.85 17.5h-5.2A0.65 0.65 0 0 1 7 16.85v0A0.65 0.65 0 0 1 7.65 16.2ZM16 13.6L19.6 13.6L19.6 11.6L16 11.6ZM18.6 10L22.5 12.6L18.6 15.2L18.6 12.6Z',
  users: 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z',
  close: 'M6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12 19 6.4 17.6 5 12 10.6 6.4 5Z',
  config: 'M10.5 2h3a1 1 0 0 1 1 .9l.2 2.1 2 .7 1.5-1.6a1 1 0 0 1 1.3-.2l2.1 1.5a1 1 0 0 1 .3 1.3l-1.6 1.6.7 2 2.1.2a1 1 0 0 1 .9 1v3a1 1 0 0 1-.9 1l-2.1.2-.7 2 1.6 1.6a1 1 0 0 1 .2 1.3l-1.5 2.1a1 1 0 0 1-1.3.2l-1.6-1.6-2 .7-.2 2.1a1 1 0 0 1-1 .9h-3a1 1 0 0 1-1-.9l-.2-2.1-2-.7-1.5 1.6a1 1 0 0 1-1.3.2l-2.1-1.5a1 1 0 0 1-.3-1.3l1.6-1.6-.7-2-2.1-.2a1 1 0 0 1-.9-1v-3a1 1 0 0 1 .9-1l2.1-.2.7-2-1.6-1.6a1 1 0 0 1-.2-1.3l1.5-2.1a1 1 0 0 1 1.3-.2l1.6 1.6 2-.7.2-2.1a1 1 0 0 1 1-.9Zm1.5 6a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z',
  more: 'M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Z',
};

// Icons whose inner subpaths are holes (server LEDs and slots, the beetle
// wing seam and spots, the file text lines) and therefore need even-odd
// fill to render correctly.
const EVENODD_ICONS = new Set(['hosts', 'config', 'diagnostics', 'access-log']);

export function icon(name, size = 18) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('width', String(size));
  svg.setAttribute('height', String(size));
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name] || '');
  if (EVENODD_ICONS.has(name)) {
    path.setAttribute('fill-rule', 'evenodd');
  }
  svg.append(path);
  return svg;
}

export function svgPath(name) {
  return ICONS[name] || '';
}
