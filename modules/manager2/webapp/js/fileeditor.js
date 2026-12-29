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

// The text of a file of the server, for what a page has no settings for: closed at first, and never a way to write over
// what somebody else has changed.

import { el, clear, notice, hintFor, busy } from './ui.js';
import { t } from './i18n.js';
import { askBeforeLeaving } from './page.js';

/**
 * @param {object} opts {
 *          title, help: what the text is, and what it is for,
 *          saveLabel: the text of the button that saves,
 *          save(text, modified, done): sends the text, with the time of the file that it was made from; calls done as
 *          soon as the server has it. What it throws is shown next to the text, at the line that the server names,
 *          onOpen(): called when somebody opens it }
 * @returns {{node: HTMLElement, show: function}} the card, and show(file), which is called with what the server has:
 *          { path, text, modified }
 */
export function fileEditor({ title, help, saveLabel, save, onOpen = () => {} }) {
  const path = el('code', {});
  const text = el('textarea', { rows: '20', spellcheck: 'false', wrap: 'off', 'aria-label': title });
  const saveButton = el('button', { type: 'button', class: 'btn btn-primary' }, saveLabel);
  const undoButton = el('button', { type: 'button', class: 'btn' }, t('manager2.ui.file.undo'));
  const changed = el('div', { role: 'status' });
  const refused = el('div', { role: 'alert' });
  // What the file had when its text was shown, and when that was: the server writes nothing when it has changed since.
  let known = '';
  let modified = null;
  let latest = null;

  const showButtons = () => { saveButton.disabled = undoButton.disabled = text.value === known; };
  askBeforeLeaving(() => text.value !== known);
  text.addEventListener('input', showButtons);
  undoButton.addEventListener('click', () => { take(); text.focus(); });
  saveButton.addEventListener('click', () => busy(saveButton, async () => {
    clear(refused);
    const sent = text.value;
    try {
      await save(sent, modified, () => { known = sent; });
    } catch (err) {
      refused.append(notice('error', err.message));
      if (err.data && err.data.line) goTo(err.data.line);
    }
  }).finally(showButtons));

  /** Mark a line, with a few of the lines above it. */
  function goTo(line) {
    const lines = text.value.split('\n');
    const start = lines.slice(0, line - 1).reduce((length, one) => length + one.length + 1, 0);
    text.focus();
    text.setSelectionRange(start, start + (lines[line - 1] || '').length);
    text.scrollTop = (line - 5) * parseFloat(getComputedStyle(text).lineHeight);
    text.scrollLeft = 0;
  }

  /** Show the text that the file has now. */
  function take() {
    // The browser has line feeds in the text, whatever the file has.
    known = latest.text.replace(/\r\n?/g, '\n');
    text.value = known;
    modified = latest.modified;
    clear(changed);
    clear(refused);
    showButtons();
  }

  const node = el('details', { class: 'card file-editor' },
      el('summary', {}, el('h2', {}, title)),
      hintFor(text, el('p', { class: 'muted' }, help)), path, changed, text, refused,
      el('div', { class: 'card-foot' }, undoButton, saveButton));
  node.addEventListener('toggle', () => { if (node.open) onOpen(); });
  showButtons();

  return {
    node,
    show(file) {
      latest = file;
      path.textContent = file.path;
      if (modified === null || text.value === known) {
        take();
      } else if (modified !== file.modified && !changed.hasChildNodes()) {
        // A text that somebody is working on is not replaced. It goes with the time of the file it came from, so that
        // the server does not write over a file that has changed since.
        changed.append(notice('warn', t('manager2.ui.file.changed')));
      }
    },
  };
}
