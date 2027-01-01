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

import { api } from '../api.js';
import { el, clear, busy, labelled, pageHead, tabList, marked } from '../ui.js';
import { t } from '../i18n.js';
import { tls } from './tls.js';

export async function diagnostics(container) {
  const view = el('div', {},
      pageHead(t('manager2.ui.nav.diagnostics'), t('manager2.ui.diagnostics.subtitle')));
  container.append(view);

  const tabs = el('div', { class: 'tabs' },
      el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.diagnostics.tab.ssl')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.tab.leaks')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.tab.jndi')));
  const panes = el('div', {},
      el('div', { class: 'pane' }),
      el('div', { class: 'pane', style: 'display:none' }),
      el('div', { class: 'pane', style: 'display:none' }));
  view.append(tabs, panes);

  const tabButtons = tabs.querySelectorAll('.tab');
  const paneNodes = panes.querySelectorAll('.pane');
  const loaders = [() => tls(paneNodes[0]), loadLeaks, loadResources];
  let loaded = [false, false, false];
  const markTab = tabList(tabs, Array.from(paneNodes));
  markTab(0);

  function switchTab(index) {
    tabButtons.forEach((tab, i) => tab.classList.toggle('active', i === index));
    paneNodes.forEach((p, i) => { p.style.display = i === index ? '' : 'none'; });
    markTab(index);
    if (!loaded[index]) {
      // The list of the resources is read each time its tab is opened: it needs no button for that.
      loaded[index] = loaders[index] !== loadResources;
      loaders[index]();
    }
  }
  tabButtons.forEach((tab, i) => tab.addEventListener('click', () => switchTab(i)));

  // ---------------- Memory leaks ----------------
  function loadLeaks() {
    const pane = paneNodes[1];
    const holder = el('div', { style: 'margin-top:14px;' });
    pane.append(el('div', { class: 'card' },
        el('p', { style: 'color:var(--text-soft);margin-top:0;' },
            t('manager2.ui.diagnostics.leaksDescription')),
        el('div', { class: 'row-actions' },
            el('button', {
              type: 'button', class: 'btn',
              onclick: (e) => busy(e.currentTarget, async () => {
                clear(holder);
                holder.append(document.createTextNode(t('manager2.ui.diagnostics.leaksChecking')));
                try {
                  const data = await api('POST', '/api/leaks');
                  clear(holder);
                  if (!data.leaks || data.leaks.length === 0) {
                    holder.append(el('div', { class: 'empty' }, t('manager2.ui.diagnostics.leaksNone')));
                  } else {
                    holder.append(el('pre', { class: 'block' }, data.leaks.join('\n')));
                  }
                } catch (err) {
                  clear(holder);
                  holder.append(el('div', { class: 'empty' }, marked(err.message)));
                }
              }),
            }, t('manager2.ui.diagnostics.leaksCheck'))),
        holder));
  }

  // ---------------- JNDI resources ----------------
  // The class that is shown, or empty for all of them. It stays chosen when the list is read again.
  let resourceClass = '';

  async function loadResources() {
    const pane = paneNodes[2];
    let data;
    try {
      data = await api('GET', '/api/resources');
    } catch (err) {
      clear(pane);
      pane.append(el('div', { class: 'card' }, el('div', { class: 'empty' }, marked(err.message))));
      return;
    }
    const resources = (data.resources || '').split('\n').filter((l) => l.trim()).map((line) => {
      // A line is "name:class". The name can have colons of its own, the name of a class cannot.
      const idx = line.lastIndexOf(':');
      return idx >= 0 ? { name: line.substring(0, idx).trim(), cls: line.substring(idx + 1).trim() }
          : { name: line, cls: '' };
    });
    const classes = Array.from(new Set(resources.map((r) => r.cls).filter(Boolean))).sort();
    if (!classes.includes(resourceClass)) resourceClass = '';

    const holder = el('div');
    const draw = () => {
      const shown = resources.filter((r) => !resourceClass || r.cls === resourceClass);
      clear(holder);
      if (shown.length === 0) {
        holder.append(el('div', { class: 'empty' }, t('manager2.ui.diagnostics.noResources')));
        return;
      }
      holder.append(el('div', { class: 'table-wrap' },
          el('table', { class: 'data' },
              el('thead', {}, el('tr', {}, el('th', {}, t('manager2.ui.col.name')), el('th', {}, t('manager2.ui.diagnostics.colClass')))),
              el('tbody', {}, shown.map((r) => el('tr', {},
                  el('td', {}, el('code', {}, r.name)),
                  el('td', { class: 'muted' }, el('code', {}, r.cls || '-'))))))));
    };
    // With one class there is nothing to choose.
    const choice = classes.length < 2 ? null : el('div', { class: 'field res-type' },
        labelled(t('manager2.ui.diagnostics.colClass'), el('select', {
          onchange: (e) => { resourceClass = e.currentTarget.value; draw(); },
        },
        el('option', { value: '' }, t('manager2.ui.diagnostics.allClasses')),
        classes.map((c) => el('option', { value: c, selected: c === resourceClass || null }, c)))));
    draw();
    clear(pane);
    pane.append(el('div', { class: 'card' }, choice, holder));
  }

  loaded[0] = true;
  await loaders[0]();
}
