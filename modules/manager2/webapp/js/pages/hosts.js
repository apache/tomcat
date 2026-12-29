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

import { BASE, api } from '../api.js';
import { appStateBadge, confirm, drawn, el, fieldError, hintFor, itemActions, labelled, modal, pageHead,
    table, toast, said } from '../ui.js';
import { freshList } from '../list.js';
import { navigate } from '../router.js';
import { unsavedNotice } from '../save.js';
import { t } from '../i18n.js';
import { appName, logLink, pageLink, sessionsLost } from './apps.js';

// How many of the applications that are not running are named, before only their number is said
const NAMES_FIRST = 3;

const WORKING = {
  start: 'manager2.ui.apps.working.start',
  stop: 'manager2.ui.apps.working.stop',
  remove: 'manager2.ui.hosts.working.remove',
};

// ============================ The columns ==============================

/** The name of a host and its other names. */
function hostCell(host, id) {
  return el('div', { id },
      el('div', { class: 'app-name' }, host.name),
      host.aliases.length > 0
          ? el('div', { class: 'app-place' }, t('manager2.ui.hosts.also', host.aliases.join(', '))) : null,
      host.default ? el('div', { class: 'app-place' }, t('manager2.ui.hosts.default')) : null);
}

function stateCell(host, working) {
  if (working) return el('span', { class: 'badge info' }, t(WORKING[working]));
  if (host.state !== 'failed') return appStateBadge(host.state);
  return el('div', { class: 'app-failed' }, appStateBadge(host.state), logLink({}));
}

/** The names of the first applications, and how many more there are. */
function namesOf(applications) {
  const names = applications.slice(0, NAMES_FIRST).map(appName).join(', ');
  const more = applications.length - NAMES_FIRST;
  return more > 0 ? t('manager2.ui.hosts.appsMore', names, more) : names;
}

/**
 * How many of its applications are running. A host runs whether they do or not: the ones that did not start are named,
 * with the way to the reason, and the ones that somebody stopped. When the host itself is stopped, that is the reason.
 */
function applicationsCell(host) {
  const { total, running, failed, stopped, log } = host.applications;
  if (total === 0) return t('manager2.ui.hosts.appsNone');
  const count = t('manager2.ui.hosts.appsRunning', running, total);
  if (host.state !== 'running' || failed.length + stopped.length === 0) return count;
  return el('div', {},
      el('div', {}, count),
      failed.length > 0
          ? el('div', { class: 'app-place' }, t('manager2.ui.hosts.appsFailed', namesOf(failed)), el('br'),
              logLink({ log })) : null,
      stopped.length > 0
          ? el('div', { class: 'app-place' }, t('manager2.ui.hosts.appsStopped', namesOf(stopped))) : null);
}

// ============================ The page =================================

export async function hosts(container) {
  // The hosts as the server gave them last
  let current = [];
  // What is being done to which host right now
  const working = new Map();

  const list = freshList({
    ask: () => api('GET', '/api/hosts'),
    draw(answer, among) {
      current = answer.hosts;
      drawUnsaved(answer.unsaved);
      return hostsTable(among(current, t('manager2.ui.hosts.find'),
          (h) => [h.name, ...h.aliases, h.appBase].join(' ')));
    },
  });
  const unsaved = el('div', { role: 'status' });
  const drawUnsaved = drawn(unsaved, (needed) => {
    if (!needed) return;
    unsaved.append(unsavedNotice(list.load));
  });

  container.append(el('div', { class: 'hosts-page' },
      pageHead(t('manager2.ui.nav.hosts'), t('manager2.ui.hosts.subtitle'),
          el('button', { type: 'button', class: 'btn btn-primary', onclick: addHost }, t('manager2.ui.hosts.add'))),
      list.outOfDate, unsaved, list.card));

  function hostsTable(rows) {
    const idOf = (host) => 'host-' + current.indexOf(host);
    return table({
      columns: [
        { key: 'name', label: t('manager2.ui.hosts.host'), part: 'title', place: 'name',
          render: (h) => hostCell(h, idOf(h)) },
        { key: 'state', label: t('manager2.ui.col.state'), render: (h) => stateCell(h, working.get(h.name)) },
        { key: 'applications', label: t('manager2.ui.hosts.applications'), place: 'apps', render: applicationsCell },
        { key: 'appBase', label: t('manager2.ui.hosts.appBase'), muted: true, place: 'folder',
          render: (h) => h.appBase || '-' },
        { key: 'actions', label: t('manager2.ui.col.actions'), part: 'actions',
          render: (h) => actionsCell(h, idOf(h)) },
      ],
      rows,
      rowKey: (h) => h.name,
      empty: t('manager2.ui.common.nothingFound'),
      stackable: true,
    });
  }

  function actionsCell(host, id) {
    const actions = itemActions({
      shown: [
        host.state === 'running'
            ? { label: t('manager2.ui.common.stop'), disabled: host.self, onclick: () => act(host, 'stop') }
            : { label: t('manager2.ui.common.start'), disabled: host.state === 'starting',
              onclick: () => act(host, 'start') },
        { label: t('manager2.ui.hosts.settings'),
          onclick: () => navigate('/configuration?host=' + encodeURIComponent(host.name)) },
        { label: t('manager2.ui.common.remove'), class: 'btn-danger', disabled: host.self,
          onclick: () => act(host, 'remove') },
      ],
      busy: working.has(host.name), small: true, describedBy: id + (host.self ? ' ' + id + '-note' : ''),
    });
    return host.self
        ? el('div', {}, actions, el('div', { class: 'hint', id: id + '-note' }, t('manager2.ui.hosts.selfNote')))
        : actions;
  }

  // ---------------- Stop, start, remove ----------------

  /** Ask first, by what it costs: nothing for a start, a click for a stop, and the name typed for a removal. */
  function agreed(host, action) {
    if (action === 'start') return Promise.resolve(true);
    const stop = action === 'stop';
    const running = host.state === 'running';
    return confirm({
      title: said(stop ? 'manager2.ui.hosts.stopConfirmTitle' : 'manager2.ui.hosts.removeConfirmTitle', host.name),
      message: el('div', { class: 'dialog-text' },
          el('p', {}, t(stop ? 'manager2.ui.hosts.stopConfirm' : 'manager2.ui.hosts.removeConfirm')),
          running && host.default ? el('p', {}, t('manager2.ui.hosts.defaultStops')) : null,
          running ? el('p', {}, sessionsLost(host.applications.sessions)) : null),
      confirmLabel: t(stop ? 'manager2.ui.common.stop' : 'manager2.ui.common.remove'),
      danger: !stop,
      requireText: stop ? null : host.name,
    });
  }

  async function act(host, action) {
    if (!(await agreed(host, action))) return;
    const url = '/api/hosts/' + encodeURIComponent(host.name);
    let failure = null;
    working.set(host.name, action);
    list.redraw();
    try {
      await (action === 'remove' ? api('DELETE', url) : api('POST', url + '/' + action));
    } catch (err) {
      failure = err.message;
    }
    working.delete(host.name);
    list.redraw();
    // After a failure as well: it may have failed because the page was out of date.
    await list.load();
    if (failure !== null) {
      toast(failure, 'error');
    } else if (action === 'start' && current.some((h) => h.name === host.name && h.applications.failed.length > 0)) {
      toast(said('manager2.ui.hosts.done.startSomeApps', host.name), 'warn');
    } else {
      toast(action === 'start' ? said('manager2.ui.hosts.done.start', host.name)
          : action === 'stop' ? said('manager2.ui.hosts.done.stop', host.name)
              : said('manager2.ui.hosts.done.remove', host.name), 'ok');
    }
  }

  // ---------------- Add ----------------

  function addHost() {
    const name = el('input', { type: 'text', id: 'h-name', placeholder: t('manager2.ui.hosts.namePlaceholder') });
    const aliases = el('input', {
      type: 'text', id: 'h-aliases', placeholder: t('manager2.ui.hosts.aliasesPlaceholder'),
    });
    const appBase = el('input', { type: 'text', id: 'h-appbase' });
    const check = (id, checked) => el('input', { type: 'checkbox', id, checked });
    const options = {
      deployOnStartup: check('h-deployonstartup', true),
      autoDeploy: check('h-autodeploy', true),
      unpackWARs: check('h-unpackwars', true),
      deployXML: check('h-deployxml', true),
      copyXML: check('h-copyxml', false),
      manager: check('h-manager', false),
    };
    // The file that would be copied is not looked at without the option before it, and the server copies nothing.
    options.deployXML.addEventListener('change', () => {
      options.copyXML.disabled = !options.deployXML.checked;
      if (options.copyXML.disabled) options.copyXML.checked = false;
    });
    const field = (label, input, ...more) => el('div', { class: 'field' }, labelled(label, input), more);
    // A checkbox is named by the text next to it.
    const option = (input, text) => el('label', { class: 'check' }, input, text);

    modal({
      title: t('manager2.ui.hosts.add'),
      content: el('div', {},
          field(t('manager2.ui.col.name'), name),
          field(t('manager2.ui.hosts.aliasesLabel'), aliases),
          field(t('manager2.ui.hosts.appBase'), appBase,
              hintFor(appBase, el('span', { class: 'hint' }, t('manager2.ui.hosts.appBaseHint')))),
          option(options.deployOnStartup, t('manager2.ui.hosts.optDeployOnStartup')),
          option(options.autoDeploy, t('manager2.ui.hosts.optAutoDeploy')),
          option(options.unpackWARs, t('manager2.ui.hosts.optUnpackWars')),
          option(options.deployXML, t('manager2.ui.hosts.optDeployXml')),
          option(options.copyXML, t('manager2.ui.hosts.optCopyXml')),
          option(options.manager, t('manager2.ui.hosts.optManager'))),
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.common.add'),
          class: 'btn-primary',
          onClick: async (close) => {
            const wanted = name.value.trim();
            if (!wanted) {
              fieldError(name, t('manager2.ui.hosts.nameMissing'));
              return;
            }
            const body = {
              name: wanted,
              aliases: aliases.value.split(',').map((alias) => alias.trim()).filter(Boolean),
              appBase: appBase.value.trim() || null,
            };
            for (const [key, input] of Object.entries(options)) body[key] = input.checked;
            try {
              await api('POST', '/api/hosts', body);
            } catch (err) {
              // The server says which field it does not take
              const wrong = { name, aliases, appBase }[err.data && err.data.field];
              if (wrong) {
                fieldError(wrong, err.message);
                return;
              }
              toast(err.message, 'error');
              // The host is there, without its manager: there is nothing left to do here.
              if (err.code === 'MANAGER_NOT_DEPLOYED') {
                close();
                await list.load();
              }
              return;
            }
            toast(body.manager ? said('manager2.ui.hosts.done.addWithManager', wanted, BASE || '/')
                : said('manager2.ui.hosts.done.add', wanted), 'ok');
            close();
            await list.load();
          },
        },
      ],
    });
  }

  await list.start();
}
