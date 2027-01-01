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

import { api } from './api.js';
import { el, formatTimestamp, modal, notice, said, table, toast } from './ui.js';
import { kindOf, titleOf } from './names.js';
import { t } from './i18n.js';

/** The value of a setting, as the Configuration page has it. Empty when it is not set. */
function told(value) {
  if (typeof value === 'boolean') return t(value ? 'manager2.ui.config.on' : 'manager2.ui.config.off');
  return Array.isArray(value) ? value.join(', ') : value === null || value === undefined ? '' : String(value);
}

/** What was done: the name of the setting, and below it the value before and now. */
function whatOf(change) {
  if (change.action !== 'changed') return t('manager2.ui.changes.' + change.action);
  const from = told(change.from);
  const to = told(change.to);
  let what;
  // Of a text that could be a password the server does not keep the value.
  if (!('to' in change)) what = t('manager2.ui.changes.hidden');
  else if (from === '') what = said('manager2.ui.changes.set', to);
  else if (to === '') what = said('manager2.ui.changes.unset', from);
  else what = said('manager2.ui.changes.fromTo', from, to);
  return [el('div', { class: 'app-name' }, change.setting), el('div', { class: 'change-values' }, what)];
}

/**
 * The changes that are not saved yet: what was changed, where, and by whom.
 *
 * @param {Array} changes the answer of the server
 */
function listOf(changes) {
  if (changes.length === 0) return el('p', {}, t('manager2.ui.changes.unknown'));
  return el('div', { class: 'changes' }, table({
    columns: [
      { key: 'name', label: t('manager2.ui.changes.col.component'), render: (change) => el('div', {},
          el('div', { class: 'app-name' }, titleOf(change)),
          el('div', { class: 'app-place' }, change.parent && change.parent.type !== 'server'
              ? t('manager2.ui.changes.kindIn', kindOf(change) || change.type, titleOf(change.parent)) : kindOf(change))) },
      { key: 'what', label: t('manager2.ui.changes.col.change'), render: (change) => el('div', {}, whatOf(change)) },
      { key: 'user', label: t('manager2.ui.changes.col.by'), render: (change) => el('div', {},
          el('div', {}, change.user), el('div', { class: 'app-place change-time' }, formatTimestamp(change.time))) },
    ],
    rows: changes,
    stackable: true,
  }));
}

async function showChanges() {
  try {
    const { changes } = await api('GET', '/api/config/changes');
    modal({ title: t('manager2.ui.changes.title'), wide: true, content: listOf(changes) });
  } catch (err) {
    toast(err.message, 'error');
  }
}

/**
 * Write the configuration that is in use to server.xml, once whoever asked for it has seen what is replaced.
 *
 * @param {function} saved called when the file is written
 */
async function saveToServerXml(saved) {
  let data;
  try {
    data = await api('GET', '/api/config/store/preview');
  } catch (err) {
    toast(err.message, 'error');
    return;
  }
  const xml = data.xml;
  const files = data.files || [];
  const body = el('div', { class: 'dialog-text' }, el('p', {}, t('manager2.ui.config.storeWarning')),
      data.changes.length > 0 ? listOf(data.changes) : null);
  if (files.length > 0) {
    body.append(el('p', {}, t('manager2.ui.config.storeFiles')),
        el('ul', { class: 'config-file-list' },
            files.map((f) => el('li', {}, el('code', {}, f)))));
  }
  if (data.fileEdited) {
    body.append(notice('warn', t('manager2.ui.config.fileReplaced')));
  }
  if (data.restartsManager) {
    body.append(notice('warn', t('manager2.ui.config.storeManagerWarning')));
  }
  body.append(el('details', {}, el('summary', {}, t('manager2.ui.config.storeShow')),
      el('pre', { class: 'config-xml' }, xml)));
  modal({
    title: t('manager2.ui.config.save'),
    wide: true,
    content: body,
    actions: [
      { label: t('manager2.ui.common.cancel') },
      {
        label: t('manager2.ui.common.save'),
        class: 'btn-primary',
        onClick: async (close) => {
          try {
            const res = await api('POST', '/api/config/store', {});
            toast(res.message, 'ok');
            close();
            await saved();
          } catch (err) {
            toast(err.message, 'error');
          }
        },
      },
    ],
  });
}

/**
 * The notice that something is not in server.xml yet, with what was changed and the button that saves it.
 *
 * @param {function} saved called when the file is written
 */
export function unsavedNotice(saved) {
  const bar = notice('warn', t('manager2.ui.config.unsaved'));
  bar.classList.add('with-actions');
  bar.append(el('div', { class: 'log-btns' },
      el('button', { type: 'button', class: 'btn btn-sm', onclick: showChanges }, t('manager2.ui.changes.show')),
      el('button', { type: 'button', class: 'btn btn-sm', onclick: () => saveToServerXml(saved) },
          t('manager2.ui.config.save'))));
  return bar;
}
