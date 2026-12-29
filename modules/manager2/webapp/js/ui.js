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
 * A text of the message file whose values stand out from the words around them: the name of what was changed, in
 * "shop was started.". For what the page says in a sentence; an attribute or a choice of a list takes plain text (t).
 *
 * @param {string} key the key of the text
 * @param {...*} args the values, each a text, a number or an element
 * @returns {Array} the parts of the text, for el
 */
export function said(key, ...args) {
  return t(key).split(/(\{\d+\})/).map((part) => {
    const at = /^\{(\d+)\}$/.exec(part);
    const value = at ? args[Number(at[1])] : undefined;
    if (value === undefined) return part;
    return value instanceof Node ? value : el('strong', { class: 'value' }, String(value));
  });
}

/**
 * The same for a message of the server, which has its values in square brackets: "The host [localhost] exists.".
 *
 * @param {*} message the message; what is no text is returned as it is
 * @returns {*} the parts of the text
 */
export function marked(message) {
  if (typeof message !== 'string') return message;
  return message.split(/(\[[^[\]]+\])/).map((part) => (/^\[[^[\]]+\]$/.test(part)
      ? el('strong', { class: 'value' }, part.slice(1, -1)) : part));
}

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

/**
 * A field for a whole number, with the two buttons that make it smaller and larger. A click goes to the next step, and
 * a mouse button that is held down goes on. The arrow keys do the same, so that the buttons are no stops of the Tab
 * key: a page with twenty numbers would have forty more. What is typed is left as it is, a wrong number as well: the
 * server says what is wrong with it.
 *
 * @param {HTMLInputElement} control the text field
 * @param {object} opts { name: what the number is, for a screen reader; step; min; max; first: the number that an
 *          empty field starts with; canBeEmpty: whether the field is emptied below the smallest number }
 * @returns {HTMLElement} the field with its buttons
 */
export function numberField(control, { name, step = 1, min = -1, max = 2147483647, first = null, canBeEmpty = false }) {
  control.inputMode = 'numeric';
  control.setAttribute('role', 'spinbutton');
  const read = () => (/^-?\d+$/.test(control.value.trim()) ? Number(control.value) : null);
  const button = (kind, label) => el('button', { type: 'button', class: 'icon-btn', tabindex: '-1',
    'aria-label': t(label, name) }, icon(kind, 14));
  const less = button('minus', 'manager2.ui.common.decrease');
  const more = button('plus', 'manager2.ui.common.increase');

  function show() {
    const number = read();
    if (number === null) control.removeAttribute('aria-valuenow'); else control.setAttribute('aria-valuenow', number);
    less.disabled = control.readOnly || (number === null ? true : number <= min && !canBeEmpty);
    more.disabled = control.readOnly || (number !== null && number >= max);
  }

  function move(up) {
    const number = read();
    // What is no number is for whoever typed it
    if (number === null && (control.value.trim() !== '' || !up)) return;
    let next;
    if (number === null) next = first === null ? Math.max(min, step) : first;
    // To the next full step: from 2500 to 3000, and from the -1 that stands for "none" to 0
    else next = up ? (Math.floor(number / step) + 1) * step : (Math.ceil(number / step) - 1) * step;
    const empty = canBeEmpty && next < min;
    control.value = empty ? '' : String(Math.min(max, Math.max(min, next)));
    control.dispatchEvent(new Event('input', { bubbles: true }));
  }

  let timer = 0;
  const stop = () => { clearTimeout(timer); clearInterval(timer); };
  for (const [node, up] of [[less, false], [more, true]]) {
    let held = false;
    node.addEventListener('pointerdown', (event) => {
      // A finger may be on its way down the page: it counts when it is lifted, with the click.
      held = event.pointerType === 'mouse' && event.button === 0;
      if (!held) return;
      move(up);
      timer = setTimeout(() => { timer = setInterval(() => { if (node.disabled) stop(); else move(up); }, 70); }, 400);
    });
    // The keyboard stays where it is.
    node.addEventListener('mousedown', (event) => event.preventDefault());
    for (const end of ['pointerup', 'pointerleave', 'pointercancel']) node.addEventListener(end, stop);
    node.addEventListener('click', () => { if (!held) move(up); held = false; });
  }
  control.addEventListener('keydown', (event) => {
    if ((event.key !== 'ArrowUp' && event.key !== 'ArrowDown') || event.altKey || event.ctrlKey || event.metaKey
        || control.readOnly) return;
    event.preventDefault();
    move(event.key === 'ArrowUp');
  });
  control.addEventListener('input', show);
  show();
  return el('div', { class: 'with-steps' }, control, less, more);
}

// The choice that stands for a value that is not in the list. No setting of Tomcat has a line feed in its value.
export const OTHER = '\nother';

/**
 * A list of the values that are known, with a last choice for any other one, which is then typed into a field below.
 *
 * @param {object} opts { choices: [{ value, label }] or [{ group, choices }]; value: what is chosen; other: the text of
 *          the last choice; placeholder: an example for the field; name: what the field is, for a screen reader;
 *          onChange: called with the value after every change }
 * @returns {object} { node: the element for the page, select, text: the field, value(): what is chosen or typed }
 */
export function choiceField({ choices, value = '', other, placeholder = '', name, onChange = () => {} }) {
  const option = (c) => el('option', { value: c.value }, c.label);
  const select = el('select', { class: 'config-input' },
      choices.map((c) => (c.choices ? el('optgroup', { label: c.group }, c.choices.map(option)) : option(c))),
      el('option', { value: OTHER }, other));
  const known = choices.flatMap((c) => c.choices || [c]).some((c) => c.value === value);
  const text = el('input', { type: 'text', class: 'config-input', autocomplete: 'off', placeholder,
    'aria-label': name, value: known ? '' : value });
  select.value = known ? value : OTHER;
  const typing = () => select.value === OTHER;
  const current = () => (typing() ? text.value.trim() : select.value);
  text.hidden = !typing();
  select.addEventListener('change', () => {
    text.hidden = !typing();
    if (typing()) text.focus();
    onChange(current());
  });
  text.addEventListener('input', () => onChange(current()));
  return { node: el('div', { class: 'with-other' }, select, text), select, text, value: current };
}

/**
 * The eye of a password field, which shows what was typed and hides it again. It goes next to the field, in an
 * element of the class with-eye.
 *
 * @param {HTMLInputElement} control the password field
 * @returns {HTMLElement} the eye
 */
export function eyeFor(control) {
  // A shown password is text to the browser, and is not to be handled as text: some browsers send it to a service
  // that checks its spelling, and a phone starts it with a capital letter.
  control.spellcheck = false;
  control.autocapitalize = 'off';
  control.setAttribute('autocorrect', 'off');
  const eye = el('button', { type: 'button', class: 'icon-btn',
    // The keyboard stays in the field when the eye is clicked.
    onmousedown: (event) => event.preventDefault(),
    onclick: () => show(control.type === 'password'),
  });
  function show(shown) {
    control.type = shown ? 'text' : 'password';
    const label = t(shown ? 'manager2.ui.common.hidePassword' : 'manager2.ui.common.showPassword');
    eye.setAttribute('aria-label', label);
    eye.title = label;
    eye.replaceChildren(icon(shown ? 'eye-off' : 'eye'));
  }
  show(false);
  if (control.form) {
    // The browser may keep what is sent in a text field, to offer it the next time.
    control.form.addEventListener('submit', () => show(false));
  }
  return eye;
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
    if (row) {
      // The same control of the row, wherever it is now: another one before it may have come or gone.
      const controls = controlsOf(row);
      const same = (control) => usable(control) && placeKey(control) === place.key;
      target = row.dataset.row === place.row && !same(controls[place.at]) ? controls.find(same) : null;
      target = target || from(controls, place.at);
    }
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

// ============================ The head of a page =======================

/**
 * The head of a page: its title, below it a line about the page, and at the other end what can be done with the page.
 *
 * @param {string} title the name of the page
 * @param {string|HTMLElement} about the line, or the element with it when it changes
 * @param {...HTMLElement} buttons
 * @returns {HTMLElement}
 */
export function pageHead(title, about, ...buttons) {
  return el('div', { class: 'page-head' },
      el('div', { class: 'page-title' }, el('h1', {}, title), about.nodeType ? about : el('p', {}, about)),
      buttons.length > 0 ? el('div', { class: 'head-actions' }, buttons) : null);
}

// ============================ State badges =============================

/**
 * The state of an application, as the API says it.
 *
 * @param {string} state 'running', 'starting', 'failed' (it did not start) or 'stopped'
 */
export function appStateBadge(state) {
  const [look, text] = {
    running: ['ok', t('manager2.ui.state.running')],
    starting: ['info', t('manager2.ui.state.starting')],
    failed: ['danger', t('manager2.ui.state.failed')],
  }[state] || ['stop', t('manager2.ui.state.stopped')];
  return el('span', { class: 'badge ' + look }, text);
}

export function stateBadge(state) {
  // The context state reported by the API is "STARTED" (or "STOPPED");
  // "RUNNABLE" is accepted for compatibility with callers that normalize
  // the available flag themselves.
  const running = state === 'RUNNABLE' || state === 'STARTED' || state === 'AVAILABLE';
  return el('span', { class: 'badge ' + (running ? 'ok' : 'stop') }, running ? t('manager2.ui.state.running') : t('manager2.ui.state.stopped'));
}

// ============================ Toasts ===================================

const TOAST_ICONS = { ok: 'check', info: 'info', warn: 'warning', error: 'error' };

// How long a message is shown, in milliseconds, and how much longer for each letter that has to be read. An error is
// shown longer: it says what to do about it, and it comes when nobody waits for it.
const SHOWN = { ok: 5000, info: 5000, warn: 8000, error: 10000 };
const SHOWN_PER_LETTER = 40;

/**
 * Show a message at the bottom of the page. It goes away by itself, but not while the pointer or the keyboard is on
 * it, nor while the page is not in view: a message that came in the meantime was never seen.
 *
 * @param {string|Array} message the text, or its parts (see said)
 * @param {string} type 'ok', 'info', 'warn' or 'error'
 * @param {number} timeout how long it is shown, in milliseconds
 */
export function toast(message, type = 'info', timeout = 0) {
  const region = document.getElementById('toast-region');
  const text = el('div', { class: 'toast-msg' }, marked(message));
  const id = type + ' ' + text.textContent;
  // The same message again takes the place of the one that is still shown.
  for (const shown of Array.from(region.children)) {
    if (shown.dataset.message === id) shown.remove();
  }
  let timer = 0;
  const wait = () => {
    clearTimeout(timer);
    if (document.hidden) {
      document.addEventListener('visibilitychange', wait, { once: true });
      return;
    }
    timer = setTimeout(() => node.remove(), timeout || SHOWN[type] + SHOWN_PER_LETTER * text.textContent.length);
  };
  const hold = () => clearTimeout(timer);
  const node = el('div', {
    class: 'toast ' + type, dataset: { message: id },
    onmouseenter: hold, onmouseleave: wait, onfocusin: hold, onfocusout: wait,
  },
      icon(TOAST_ICONS[type] || 'info', 18),
      text,
      el('button', {
        type: 'button', class: 'icon-btn toast-close', 'aria-label': t('manager2.ui.common.close'),
        onclick: () => {
          hold();
          node.remove();
        },
      }, icon('close', 16)));
  region.append(node);
  wait();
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

/** The X in the upper right corner of a dialog or a drawer. */
function closeButton(close) {
  return el('button', { type: 'button', class: 'icon-btn', 'aria-label': t('manager2.ui.common.close'), onclick: close },
      el('span', { text: '\u00D7', style: 'font-size:20px;line-height:1;' }));
}

/**
 * Show a modal. Returns a close function.
 *
 * @param {object} opts { title, content (node or fn), actions (array of
 *          {label, class, onClick}; without any, the modal is closed with an X), wide (boolean) }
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

  const actionRow = actions.length === 0 ? null : el('div', { class: 'modal-actions' },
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
      actionRow ? el('h2', { id: titleId }, title)
          : el('div', { class: 'modal-head' }, el('h2', { id: titleId }, title), closeButton(close)),
      body,
      actionRow);

  // Enter in a field does what the last button does, as in any form.
  box.addEventListener('keydown', (event) => {
    if (event.key !== 'Enter' || event.isComposing || !actionRow
        || !event.target.matches('input:not([type="checkbox"], [type="radio"], [type="file"])')) return;
    event.preventDefault();
    actionRow.lastElementChild.click();
  });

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
 * @param {object} opts { title, message (text, its parts (see said), or an element), confirmLabel, cancelLabel,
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
        opts.message instanceof Node ? opts.message
            : el('p', { style: 'margin-top:0;color:var(--text-soft);' }, marked(opts.message)));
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
        { label: opts.cancelLabel || t('manager2.ui.common.cancel'), onClick: () => finish(false) },
        {
          label: opts.confirmLabel || t('manager2.ui.common.confirm'),
          class: opts.danger ? 'btn-danger' : 'btn-primary',
          onClick: () => {
            if (input) {
              const field = input.querySelector('input');
              if (field.value !== opts.requireText) {
                wrongText(field, opts.requireText);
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
 * What was typed into the field of a confirmation is not the text that it asks for: the page says so below the
 * field, which gets the focus and is marked as wrong for a screen reader, until its text is changed.
 *
 * @param {HTMLInputElement} field the field of the confirmation
 * @param {string} expected the text that it asks for
 */
export function wrongText(field, expected) {
  fieldError(field, said('manager2.ui.confirm.wrongText', expected));
}

/**
 * Say what is wrong with a field: below it, where it stays until the text of the field is changed. The field gets the
 * focus and is marked as wrong for a screen reader.
 *
 * @param {HTMLInputElement} field the field
 * @param {string|Array} reason what is wrong with it
 */
export function fieldError(field, reason) {
  // Below a password field, and not between the field and its eye
  const box = field.closest('.with-eye, .with-steps') || field;
  if (field.getAttribute('aria-invalid') === 'true') {
    box.nextElementSibling.replaceChildren(el('span', {}, marked(reason)));
  } else {
    const error = el('span', { class: 'field-error', role: 'alert' }, marked(reason));
    field.setAttribute('aria-invalid', 'true');
    box.after(error);
    field.addEventListener('input', () => {
      field.removeAttribute('aria-invalid');
      error.remove();
    }, { once: true });
  }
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
export function drawer({ title, content, onClose = null, wide = false }) {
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
  const panel = el('aside', {
    class: 'drawer' + (wide ? ' wide' : ''), role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': titleId,
  },
      el('div', { class: 'drawer-head' },
          el('h3', { id: titleId }, title),
          closeButton(close)),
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
 *          ('danger'|'primary'), disabled, title, onClick,
 *          note (a second line: what the item does besides, or why it is disabled),
 *          href (the item is a link to this address, opened in a new tab)}] }
 */
export function menu({ trigger, items }) {
  const node = el('div', { class: 'menu', role: 'menu' },
      items.map((it) => {
        const link = it.href && !it.disabled;
        return el(link ? 'a' : 'button', {
          ...(link ? { href: it.href, target: '_blank', rel: 'noopener' } : { type: 'button' }),
          role: 'menuitem',
          class: 'menu-item' + (it.variant ? ' ' + it.variant : ''),
          disabled: it.disabled || null,
          title: it.title || null,
          onclick: () => {
            close();
            if (it.onClick) it.onClick();
          },
        }, it.label, it.note ? el('span', { class: 'menu-note' }, it.note) : null);
      }));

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
      case ' ':
        // Like a button: the browser follows a link with Enter only.
        if (at < 0 || choices[at].tagName !== 'A') return;
        event.preventDefault();
        choices[at].click();
        return;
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

/**
 * What can be done with an item: the actions that are used often as buttons, at every size of the window, and the
 * others in a menu behind a "More" button. An action that is not possible for the item is there and cannot be used.
 *
 * @param {object} opts { shown, more: [{label, class, onclick, disabled}] (either may be left out; what is in the
 *          menu can have a note and an href as well, see menu),
 *          busy (boolean - one of them is at work: none can be used, and the keyboard stays where it is),
 *          small (boolean - in a row of a table),
 *          describedBy (the ids of the elements that say which item it is, and why an action is not possible) }
 */
export function itemActions({ shown = [], more = [], busy = false, small = false, describedBy = null }) {
  const button = (label, extra, props) => el('button', {
    type: 'button',
    class: 'btn' + (small ? ' btn-sm' : '') + (extra ? ' ' + extra : ''),
    'aria-describedby': describedBy,
    // Not "disabled", which would take the focus away from the button that was just used.
    'aria-disabled': busy ? 'true' : null,
    ...props,
  }, label);
  const node = el('div', { class: 'item-actions' }, shown.map((action) => button(action.label, action.class, {
    disabled: action.disabled || null,
    onclick: () => (busy ? null : action.onclick()),
  })));
  if (more.length > 0) {
    const trigger = button([t('manager2.ui.common.more'), el('span', { class: 'arrow-down', 'aria-hidden': 'true' })], '', {
      'aria-haspopup': 'menu', 'aria-expanded': 'false',
      disabled: more.every((action) => action.disabled) || null,
      onclick: () => {
        if (busy) return;
        menu({
          trigger,
          items: more.map((action) => ({
            label: action.label, disabled: action.disabled, onClick: action.onclick, note: action.note, href: action.href,
            variant: action.class === 'btn-danger' ? 'danger' : '',
          })),
        });
      },
    });
    node.append(trigger);
  }
  return node;
}

/**
 * A notice in the page: something that is so until it is not any more, unlike a message (see toast).
 *
 * @param {string} type 'info', 'warn' or 'error'
 * @param {...*} content the text, and a link when there is something to go to
 */
export function notice(type, ...content) {
  return el('div', { class: 'notice ' + type }, icon(TOAST_ICONS[type], 18), el('div', {}, content.map(marked)));
}

/**
 * Draws a part of a page that changes: again only when what it shows is something else than before, and with the
 * keyboard where it was.
 *
 * @param {HTMLElement} node the part, which is emptied first
 * @param {function} draw fills it; called with the arguments of the function that is returned
 */
export function drawn(node, draw) {
  let shown = null;
  return (...args) => {
    const now = JSON.stringify(args);
    if (now === shown) return;
    shown = now;
    const place = focusPlace(node);
    clear(node);
    draw(...args);
    focusAgain(node, place);
  };
}

/** A request as the text that a list of requests shows: what was asked for stands out from how and from its query. */
export function requestText(method, path, query) {
  return [
    method ? el('span', { class: 'log-method' }, method + ' ') : null, path,
    query ? el('span', { class: 'muted' }, '?' + query) : null,
  ];
}

// ============================ Table ====================================

/**
 * Build a data table.
 *
 * @param {object} opts { columns: [{key, label, sortable, render, numeric,
 *          wide (long text column that may wrap on narrow screens),
 *          short (a value that is never broken over lines),
 *          part ('title' or 'actions': where the rows are cards, the cell is
 *          the head or the foot of the card and has no label),
 *          extra (a column for very wide screens only),
 *          place (a name for the cell, for the style sheet),
 *          rowAction (the column whose cell is the way of the keyboard to
 *          what a click on the row does; its value says what that opens,
 *          'dialog' for a drawer)}],
 *          rows: [object], sortKey, sortAsc, onSort(key), onRowClick(row),
 *          rowKey(row) (what a row is about, as a text: the keyboard is
 *          put back on its row by it when the table is drawn again),
 *          group(row) (a text for the line above the first of the rows that
 *          belong together, or null), marked(row) (whether it is the row
 *          that the table is about),
 *          empty (string), stackable (boolean - render as stacked cards on
 *          narrow screens; each cell carries its column label) }
 */
export function table(opts) {
  return growingTable(opts).node;
}

/**
 * A table that gets more rows at its end. The ones that are there are left alone: to draw all of them again for each
 * piece of a long log took longer with every piece, almost a second after a dozen of them.
 *
 * @param {object} opts see table
 * @returns {{node: HTMLElement, add: function}} the table, and add(rows)
 */
export function growingTable(opts) {
  const { columns, rows, sortKey = null, sortAsc = true, onSort, onRowClick, rowKey = null, group = null,
      marked = null, empty = t('manager2.ui.common.noData'), stackable = false } = opts;
  // The table is put in order once at a time, whichever header asks for it and whether by a click or by a key.
  const sort = onSort ? oneAtATime(onSort) : null;

  const thead = el('tr', {}, columns.map((c) => {
    const sorts = Boolean(c.sortable && onSort);
    const sorted = Boolean(c.sortable && sortKey === c.key);
    // The arrow is for the eye. A screen reader is told the order by the header itself (aria-sort), which stays a
    // column header: as a button it was no header any more, and the order was not said at all.
    const arrow = sorted ? el('span', { 'aria-hidden': 'true' }, sortAsc ? ' \u25B2' : ' \u25BC') : null;
    return el('th', {
      class: (c.sortable ? 'sortable' : '') + (c.numeric ? ' num' : '') + (c.extra ? ' extra' : '') +
          (c.place ? ' cell-' + c.place : ''),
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

  const rowOf = (row) => el('tr', {
         'data-row': rowKey ? String(rowKey(row)) : null,
         'aria-current': marked && marked(row) ? 'true' : null,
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
          if (c.short) classes.push('short');
          if (c.extra) classes.push('extra');
          if (c.place) classes.push('cell-' + c.place);
          if (c.part) classes.push('card-' + c.part);
          const node = el('td', {
            class: classes.length > 0 ? classes.join(' ') : null,
            'data-label': stackable && c.label && !c.part ? c.label : null,
          });
        if (value === null || value === undefined) {
          node.append(document.createTextNode('-'));
        } else if (value.nodeType) {
          node.append(value);
        } else {
          node.append(document.createTextNode(String(value)));
        }
        return node;
      }));

  const data = el('table', { class: 'data' }, el('thead', {}, thead));
  if (rows.length === 0) {
    data.append(el('tbody', {}, el('tr', {}, el('td', { colspan: columns.length, class: 'empty' }, empty))));
  }
  let body = null;
  let current = null;
  function add(more) {
    for (const row of more) {
      // A row that does not say what it belongs to is of the same group as the one before it.
      const name = group ? group(row) : null;
      if (body === null || (name && name !== current)) {
        current = name;
        body = el('tbody', {}, name
            ? el('tr', { class: 'group' }, el('th', { scope: 'rowgroup', colspan: columns.length }, name)) : null);
        data.append(body);
      }
      body.append(rowOf(row));
    }
  }
  add(rows);

  // Where the rows are cards there are no headers to click: the order is chosen above them.
  let order = null;
  if (stackable && sort && rows.length > 1) {
    const by = el('select', { onchange: () => sort(by.value) },
        columns.filter((c) => c.sortable).map((c) => el('option', { value: c.key }, c.label)));
    by.value = sortKey;
    order = el('div', { class: 'table-order' },
        el('div', { class: 'field' }, labelled(t('manager2.ui.common.sortBy'), by)),
        el('button', {
          type: 'button', class: 'btn', onclick: () => sort(by.value),
          'aria-label': t(sortAsc ? 'manager2.ui.common.toDescending' : 'manager2.ui.common.toAscending'),
        }, el('span', { 'aria-hidden': 'true' }, sortAsc ? '\u25B2' : '\u25BC')));
  }
  return { node: el('div', { class: 'table-wrap' + (stackable ? ' stackable' : '') }, order, data), add };
}

// From how many rows on a list has a field to find one. Fewer are seen at a glance.
const FIND_FROM = 10;

/**
 * The field above a long list that leaves only the rows with a text in them.
 *
 * @param {function} onChange called when another text was typed
 * @returns {object} node: the field, which is hidden while the list is short;
 *          text(): what was typed, and empty(), which takes it away;
 *          show(total, found, label): shows the field for a list with that many rows, of which so many have the text.
 *          The label says what can be found;
 *          among(rows, label, textOf): shows it for these rows and returns the ones to draw, which have every word
 *          that was typed in the text that textOf(row) returns
 */
export function findField(onChange) {
  const input = el('input', { type: 'text', class: 'list-find', autocomplete: 'off', oninput: onChange });
  // Said to a screen reader too: the list below the field changes without a word.
  const count = el('span', { class: 'hint', role: 'status' });
  const node = el('div', { class: 'list-finder', hidden: true }, input, count);
  const text = () => input.value.trim();
  const empty = () => { input.value = ''; };

  function show(total, found, label) {
    node.hidden = total < FIND_FROM && text() === '';
    input.placeholder = label;
    input.setAttribute('aria-label', label);
    const counted = text() === '' ? '' : t('manager2.ui.common.found', found, total);
    if (count.textContent !== counted) count.textContent = counted;
  }

  function among(rows, label, textOf) {
    const words = text().toLowerCase().split(/\s+/);
    const left = rows.filter((row) => {
      const all = textOf(row).toLowerCase();
      return words.every((word) => all.includes(word));
    });
    show(rows.length, left.length, label);
    return left;
  }

  return { node, text, empty, show, among };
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

const EYE = 'M12 5.5c4.6 0 8.4 2.6 10.2 6.5-1.8 3.9-5.6 6.5-10.2 6.5S3.6 15.9 1.8 12C3.6 8.1 7.4 5.5 12 5.5Z'
    + 'M12 7.5c-3.5 0-6.4 1.7-8 4.5 1.6 2.8 4.5 4.5 8 4.5s6.4-1.7 8-4.5c-1.6-2.8-4.5-4.5-8-4.5Z'
    + 'M12 9.25a2.75 2.75 0 1 1 0 5.5 2.75 2.75 0 0 1 0-5.5Z';

const ICONS = {
  // The pages of the menu: shapes, which are filled, filled faintly or drawn as lines in the colour of the page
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
  sun: 'M12 7a5 5 0 1 0 0 10 5 5 0 0 0 0-10ZM11 1h2v3.5h-2V1ZM11 19.5h2V23h-2v-3.5ZM1 11h3.5v2H1v-2ZM19.5 11H23v2h-3.5v-2ZM3.5 4.9 4.9 3.5 7.4 6 6 7.4 3.5 4.9ZM16.6 18 18 16.6 20.5 19.1 19.1 20.5 16.6 18ZM19.1 3.5 20.5 4.9 18 7.4 16.6 6 19.1 3.5ZM6 16.6 7.4 18 4.9 20.5 3.5 19.1 6 16.6Z',
  moon: 'M12 3a9 9 0 1 0 9 9c0-.5 0-1-.1-1.4A5.4 5.4 0 0 1 12 3Z',
  logout: 'M16 13v-2H7V8l-5 4 5 4v-3h9Zm3-10H11a2 2 0 0 0-2 2v3h2V5h8v14h-8v-3H9v3a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2Z',
  upload: 'M12 3 4 9h5v6h6V9h5l-8-6Zm-8 16h16v2H4v-2Z',
  play: 'M8 5v14l11-7L8 5Z',
  pause: 'M6 5h4v14H6V5Zm8 0h4v14h-4V5Z',
  stop: 'M6 6h12v12H6V6Z',
  reload: 'M17.65 6.35A8 8 0 1 0 19.7 14h-2.1a6 6 0 1 1-1.4-6.2L13 11h7V4l-2.35 2.35Z',
  trash: 'M6 7h12l-1 14H7L6 7Zm3-4h6l1 2h4v2H4V5h4l1-2Z',
  plus: 'M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6V5Z',
  minus: 'M5 11h14v2H5v-2Z',
  close: 'M6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12 19 6.4 17.6 5 12 10.6 6.4 5Z',
  collapse: 'M18.4 7.4 17 6l-6 6 6 6 1.4-1.4L13.8 12l4.6-4.6ZM6 6h2v12H6V6Z',
  check: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20ZM10.2 16.6 5.9 12.3 7.3 10.9 10.2 13.8 16.7 7.3 18.1 8.7 10.2 16.6Z',
  info: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20ZM11 10.5h2V17h-2v-6.5ZM11 7h2v2h-2V7Z',
  warning: 'M12 2.5 1 21.5h22L12 2.5ZM11 9.5h2V15h-2V9.5ZM11 16.5h2v2h-2v-2Z',
  error: 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20ZM11 6.5h2V13h-2V6.5ZM11 15h2v2h-2v-2Z',
  refresh: 'M12 4a8 8 0 1 0 7.75 10h-2.1A6 6 0 1 1 12 6c1.6 0 3 .6 4.1 1.7L13 10.8h7.2V3.6l-2.7 2.7A8 8 0 0 0 12 4Z',
  download: 'M11 3h2v9.2l3.3-3.3 1.4 1.4L12 16l-5.7-5.7 1.4-1.4 3.3 3.3V3ZM4 18.5h16v2H4v-2Z',
  expand: 'M21.5 2.5h-7.7l2.7 2.6-4.4 4.4 2.4 2.4 4.4-4.4 2.6 2.7Z'
    + 'M2.5 21.5h7.7l-2.7-2.6 4.4-4.4-2.4-2.4-4.4 4.4-2.6-2.7Z',
  eye: EYE,
  'eye-off': EYE + 'M3.5 4.9 4.9 3.5l15.6 15.6-1.4 1.4L3.5 4.9Z',
  more: 'M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Zm0 6a2 2 0 1 0 0-4 2 2 0 0 0 0 4Z',
};

// Icons whose inner subpaths are holes (the signs of the messages) and therefore need even-odd fill
const EVENODD_ICONS = new Set(['check', 'info', 'warning', 'error']);

// Icons that are drawn as an outline
const OUTLINE_ICONS = new Set(['expand']);

export function icon(name, size = 18) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('width', String(size));
  svg.setAttribute('height', String(size));
  svg.setAttribute('aria-hidden', 'true');
  if (Array.isArray(ICONS[name])) {
    for (const { type, ...attributes } of ICONS[name]) {
      const shape = document.createElementNS('http://www.w3.org/2000/svg', type);
      for (const [key, value] of Object.entries(attributes)) shape.setAttribute(key, value);
      svg.append(shape);
    }
    return svg;
  }
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name] || '');
  if (EVENODD_ICONS.has(name)) {
    path.setAttribute('fill-rule', 'evenodd');
  }
  if (OUTLINE_ICONS.has(name)) {
    path.setAttribute('fill', 'none');
    path.setAttribute('stroke', 'currentColor');
    path.setAttribute('stroke-width', '1.7');
    path.setAttribute('stroke-linejoin', 'round');
  }
  svg.append(path);
  return svg;
}

/**
 * A button that shows an icon in place of its text. For an action that everybody knows by its icon only. The text is
 * its tooltip, and what a screen reader says.
 *
 * @param {string} name the icon
 * @param {string} label what the button does
 * @param {function} onclick what to do
 */
export function iconButton(name, label, onclick) {
  return el('button', { type: 'button', class: 'btn btn-icon', 'aria-label': label, title: label, onclick }, icon(name));
}

/**
 * Copy a text to the clipboard. Browsers offer the clipboard to pages that came over HTTPS or from the computer itself.
 * For any other page there is only the old way, which copies what is marked in a field.
 *
 * @param {string} text what to copy
 * @param {HTMLElement} near where the field can be for the moment: in the layer that has the keyboard
 * @returns {Promise<boolean>} whether it was copied
 */
async function copyText(text, near) {
  if (window.isSecureContext && navigator.clipboard) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch (e) {
      // Not allowed: the old way may still be.
    }
  }
  const field = el('textarea', { class: 'unseen', readonly: true, 'aria-hidden': 'true', tabindex: '-1' });
  field.value = text;
  const focused = document.activeElement;
  near.after(field);
  field.select();
  let copied = false;
  try {
    copied = document.execCommand('copy');
  } catch (e) {
    // Then it was not.
  }
  field.remove();
  if (focused) focused.focus();
  return copied;
}

/**
 * A button that copies a text to the clipboard, and says whether that worked.
 *
 * @param {function} textOf returns the text
 */
export function copyButton(textOf) {
  const button = el('button', { type: 'button', class: 'btn', onclick: async () => {
    const copied = await copyText(textOf(), button);
    toast(t(copied ? 'manager2.ui.common.copied' : 'manager2.ui.common.copyFailed'), copied ? 'ok' : 'error');
  } }, t('manager2.ui.common.copy'));
  return button;
}

export function svgPath(name) {
  return ICONS[name] || '';
}
