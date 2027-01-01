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

import { t } from './i18n.js';
import { pageEnd } from './page.js';
import { el, clear, findField, focusAgain, focusPlace, formatTime, notice, said, marked } from './ui.js';

const EVERY_MS = 10000;

/**
 * A list that is asked for again every ten seconds, and drawn again only when it has changed: what was stopped or
 * added somewhere else shows up without a reload of the page, and a list that has not changed is left alone, with
 * whatever is open on it. A long list has a field to find something in it.
 *
 * @param {object} list { ask(): asks the server and returns a promise of its answer,
 *          draw(answer, among): returns the nodes that show it, with the rows that among() returns (see findField) }
 * @returns {object} what a page puts where it wants it: outOfDate (empty, or that the list cannot be refreshed and
 *          from when it is) and card (the list, below the field); find (the field, see findField); load(), which asks
 *          right now, anew(), which asks for another list and takes away the one that is shown, redraw(), and start(),
 *          which returns a promise that ends with the first answer
 */
export function freshList({ ask, draw }) {
  const outOfDate = el('div', { role: 'status' });
  const find = findField(redraw);
  const body = el('div', { class: 'card' });
  const card = el('div', {}, find.node, body);
  // The answer that is shown, as text
  let shown = null;
  let shownAt = 0;
  let timer = 0;
  // The number of the question that was asked last, and of the one whose answer is shown. Answers can overtake each
  // other: one that was asked for before a change is not shown after the one that has the change.
  let asked = 0;
  let answered = 0;

  function redraw() {
    if (shown === null) return;
    // The keyboard stays on the row and the button it was on
    const place = focusPlace(body);
    clear(body);
    body.append(draw(JSON.parse(shown), find.among));
    focusAgain(body, place);
  }

  async function load() {
    const number = ++asked;
    let answer;
    try {
      answer = JSON.stringify(await ask());
    } catch (err) {
      if (number < answered) return;
      clear(outOfDate);
      if (shown === null) {
        clear(body);
        body.append(el('div', { class: 'empty' }, marked(err.message)));
      } else {
        outOfDate.append(notice('warn', said('manager2.ui.common.listOutOfDate', formatTime(shownAt))));
      }
      return;
    }
    if (number < answered) return;
    answered = number;
    clear(outOfDate);
    shownAt = Date.now();
    if (answer !== shown) {
      shown = answer;
      redraw();
    }
  }

  function anew() {
    answered = asked + 1;
    shown = null;
    clear(outOfDate);
    clear(body);
    find.empty();
    find.node.hidden = true;
    return load();
  }

  async function tick() {
    // Paused while the tab is hidden, and while a dialog or a menu is open: the button it belongs to would be gone.
    const open = document.getElementById('app').inert || card.querySelector('[aria-expanded="true"]');
    if (!document.hidden && !open) await load();
    timer = setTimeout(tick, EVERY_MS);
  }

  async function start() {
    pageEnd().addEventListener('abort', () => clearTimeout(timer));
    await load();
    timer = setTimeout(tick, EVERY_MS);
  }

  return { outOfDate, card, find, load, anew, redraw, start };
}
