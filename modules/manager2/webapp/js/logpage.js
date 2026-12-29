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

// A page with log files on one tab and their configuration on another: Logs and Access log.

import { logView } from './logviewer.js';
import { el, pageHead, tabList } from './ui.js';

/**
 * Show the page.
 *
 * @param {HTMLElement} container the page
 * @param {object} page { title, about, files: what the first tab is called, view: the log files (see logView),
 *          config: what the second tab is called, panel(node): fills the second tab }
 */
export function logPage(container, { title, about, files, view, config, panel }) {
  // The configuration has a tab of its own. Below the lines of the log it was out of sight, and it moved up into
  // view when a search left few lines, as if the search had opened it.
  const tabs = el('div', { class: 'tabs' },
      el('button', { type: 'button', class: 'tab active' }, files),
      el('button', { type: 'button', class: 'tab' }, config));
  const panes = [el('div', {}), el('div', { class: 'log-config', style: 'display:none' })];
  container.append(pageHead(title, about), tabs, ...panes);

  const buttons = Array.from(tabs.children);
  const markTab = tabList(tabs, panes);
  markTab(0);
  let configLoaded = false;

  function switchTab(index) {
    buttons.forEach((tab, i) => tab.classList.toggle('active', i === index));
    panes.forEach((pane, i) => { pane.style.display = i === index ? '' : 'none'; });
    markTab(index);
    // Read once, when it is first asked for: what was typed and not saved yet is still there after a look at the
    // log files.
    if (index === 1 && !configLoaded) {
      configLoaded = true;
      panel(panes[1]);
    }
  }
  buttons.forEach((tab, i) => tab.addEventListener('click', () => switchTab(i)));

  return logView(panes[0], view);
}
