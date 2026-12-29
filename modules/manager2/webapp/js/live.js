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
import { el, drawn, formatTime, iconButton, notice, said } from './ui.js';

// Without anything new for this long, or for three of the times a page asks if that is longer, its figures are old.
const SILENCE_MS = 10000;

/**
 * Keeps the figures of a page up to date, until the user leaves it. The server is asked again when its last answer has
 * been shown (on a fixed beat, a slow answer was overtaken by the next one), and not while the tab is hidden or the
 * page is paused.
 *
 * @param {object} page
 *          load(): asks the server, and returns a promise of its answer;
 *          show(answer): puts the answer on the page, and returns the time that its figures are from. A time that is
 *          no later than the one before means that there was nothing new;
 *          every(): how many milliseconds after an answer the server is asked again;
 *          about(): the line below the title of the page, while it is not paused;
 *          changed(): called when the page can have another state, which is so after every answer and when the page is
 *          paused, goes on, or has heard nothing new for a while. Only for a page that shows more than the nodes below
 * @returns {object} what a page puts where it wants it: subtitle, button (pauses the page and lets it go on) and
 *          warning (empty, or that the server does not respond and how old the figures are); how it is: paused, silent
 *          (nothing new came for a while, though it should have) and time (that the figures are from, 0 without any);
 *          and start(), which returns a promise that ends with the first answer
 */
export function live({ load, show, every, about, changed = () => {} }) {
  // When the page last had a reason to believe its figures: something new, or the moment it began to ask
  let heardAt = Date.now();
  let watchedAt = heardAt;
  let timer = 0;
  let asking = false;

  const updates = {
    subtitle: el('p', { role: 'status' }), button: el('div', { class: 'live-button' }), warning: el('div', { role: 'status' }),
    paused: false, silent: false, time: 0, start,
  };

  const drawButton = drawn(updates.button, (paused) => updates.button.append(paused
      ? iconButton('play', t('manager2.ui.live.continue'), () => pause(false))
      : iconButton('pause', t('manager2.ui.live.pause'), () => pause(true))));

  const drawWarning = drawn(updates.warning, (oldFrom) => {
    if (oldFrom === null) return;
    updates.warning.append(notice('warn', el('strong', {}, t('manager2.ui.live.noAnswer')),
        oldFrom > 0 ? el('div', {}, said('manager2.ui.live.oldFigures', formatTime(oldFrom))) : null));
  });

  function drawState() {
    const line = updates.paused ? t('manager2.ui.live.paused', formatTime(updates.time)) : about();
    // The same text again would be read out again
    if (updates.subtitle.textContent !== line) updates.subtitle.textContent = line;
    drawButton(updates.paused);
    drawWarning(updates.silent ? updates.time : null);
    changed();
  }

  async function ask() {
    clearTimeout(timer);
    if (updates.paused || document.hidden || asking) return;
    asking = true;
    let answer = null;
    try {
      answer = await load();
    } catch (err) {
      // Asked again; when that goes on, the page says so (see watch)
    }
    asking = false;
    timer = setTimeout(ask, every());
    if (answer === null || updates.paused) return;
    const time = show(answer);
    if (time > updates.time) heardAt = Date.now();
    updates.time = Math.max(time, updates.time);
    watch();
    drawState();
  }

  // Whether the figures are still true. An answer can fail, not come at all, or come without anything new: nothing new
  // for a while is what counts. The pages went on showing their figures, with a green dot that said "live".
  function watch() {
    const now = Date.now();
    // The computer was asleep: the server gets the time to answer
    if (now - watchedAt > SILENCE_MS / 2) heardAt = now;
    watchedAt = now;
    const silent = !updates.paused && !document.hidden && now - heardAt > Math.max(SILENCE_MS, 3 * every());
    if (silent === updates.silent) return;
    updates.silent = silent;
    drawState();
  }

  function pause(value) {
    updates.paused = value;
    updates.silent = false;
    heardAt = Date.now();
    drawState();
    if (!value) ask();
  }

  // Nothing is asked while the tab is hidden: the figures are brought up to date when it is seen again
  function onVisible() {
    if (document.hidden) return;
    heardAt = Date.now();
    ask();
  }

  function start() {
    drawState();
    const watcher = setInterval(watch, 1000);
    document.addEventListener('visibilitychange', onVisible, { signal: pageEnd() });
    pageEnd().addEventListener('abort', () => {
      clearTimeout(timer);
      clearInterval(watcher);
    });
    return ask();
  }

  return updates;
}
