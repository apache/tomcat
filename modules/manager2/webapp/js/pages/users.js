/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { api, get, isAuthError } from '../api.js';
import { el, clear, toast, table, modal, confirm, actionMenu, labelFor, focusPlace,
    focusAgain, closeMenus, filterInput, applyRowFilter, searchText } from '../ui.js';
import { parseList } from '../format.js';
import { t } from '../i18n.js';

// Build a localized message with inline code spans. Values are always added as
// text nodes; neither a database value nor an error is ever parsed as HTML.
function codeNodes(key, codes) {
  const message = t(key);
  const nodes = [];
  const regex = /\{(\d+)\}/g;
  let last = 0;
  let match;
  while ((match = regex.exec(message))) {
    if (match.index > last) {
      nodes.push(document.createTextNode(message.substring(last, match.index)));
    }
    const value = codes[Number(match[1])];
    nodes.push(el('code', {}, value === undefined || value === null ? '' : value));
    last = regex.lastIndex;
  }
  if (last < message.length) {
    nodes.push(document.createTextNode(message.substring(last)));
  }
  return nodes;
}

function errorText(error) {
  return error && error.message ? error.message : String(error);
}

function responseText(response, key) {
  return response && response.message ? response.message : t(key);
}

export async function users(container, params, path, lifecycle) {
  // All state belongs to this render. In particular, a response belonging to
  // an earlier database selection must not be allowed to replace this state.
  const state = {
    data: null,
    database: null,
    loadPromise: null,
    loadRevision: 0,
    reloadQueued: false,
    mutating: false,
    confirming: false,
    formOpen: false,
    nextId: 0,
    filter: '',
  };
  const tableNodes = {};
  const tableIndexes = {};

  const pageHead = el('div', { class: 'page-head' },
      el('h1', {}, t('manager2.ui.nav.users')));
  const view = el('div', { class: 'users-page' }, pageHead);
  clear(container);
  container.append(view);

  function active() {
    if (!lifecycle) return true;
    if (typeof lifecycle.active === 'function') return Boolean(lifecycle.active());
    return !lifecycle.signal || !lifecycle.signal.aborted;
  }

  function requestOptions() {
    return lifecycle && lifecycle.signal ? { signal: lifecycle.signal } : {};
  }

  function ignoredError(error) {
    return !active() || Boolean(error && error.name === 'AbortError') || isAuthError(error);
  }

  function localId(prefix) {
    state.nextId += 1;
    return prefix + '-' + state.nextId;
  }

  const canEdit = () => Boolean(state.data && !state.data.readonly && state.data.writable);

  // Every change names the database whose rows are displayed. DELETE uses the
  // query parameter required by the API; POST uses the JSON field instead.
  function change(method, pathName, body) {
    const name = state.data && state.data.name ? state.data.name : state.database;
    if (!name) throw new Error(t('manager2.ui.users.dbSelect'));
    if (method === 'DELETE') {
      return api(method, pathName + '?name=' + encodeURIComponent(name), undefined, requestOptions());
    }
    return api(method, pathName, Object.assign({}, body || {}, { name }), requestOptions());
  }

  // Serialize list requests and coalesce requests made while one is running.
  // The revision and database checks make an older response harmless, even if
  // the administrator changed the selected database while it was in flight.
  function load() {
    state.loadRevision += 1;
    if (!active()) return Promise.resolve();
    if (state.loadPromise) {
      state.reloadQueued = true;
      return state.loadPromise;
    }

    // Defer the first step so loadPromise is assigned before the loop can
    // finish (including when a page is disposed immediately).
    const promise = Promise.resolve().then(async () => {
      try {
        while (active()) {
          state.reloadQueued = false;
          const revision = state.loadRevision;
          const database = state.database;
          const query = database ? '?name=' + encodeURIComponent(database) : '';
          let result;
          try {
            result = await get('/api/users' + query, requestOptions());
          } catch (error) {
            if (!active()) return;
            // A failed request for an obsolete selection is not a failure of
            // the selection now shown. Fetch the newest requested list.
            if (revision !== state.loadRevision || database !== state.database) {
              state.reloadQueued = true;
              continue;
            }
            throw error;
          }

          if (!active()) return;
          if (revision !== state.loadRevision || database !== state.database) {
            state.reloadQueued = true;
            continue;
          }

          state.data = result;
          render();
          if (!state.reloadQueued && revision === state.loadRevision) break;
        }
      } finally {
        state.loadPromise = null;
      }
    });
    state.loadPromise = promise;
    return promise;
  }

  // Reloads are best-effort event work: report a failure without creating an
  // unhandled rejection. If a selection could not be loaded, put the selector
  // back on the database whose rows are still visible.
  async function reload() {
    if (!active()) return;
    try {
      await load();
    } catch (error) {
      if (ignoredError(error)) return;
      toast(errorText(error), 'error');
      if (!state.data) {
        showError(error);
      } else if (state.database && state.database !== state.data.name) {
        state.database = state.data.name;
        render();
      }
    }
  }

  function showError(error) {
    if (!active()) return;
    clear(view);
    view.append(pageHead, el('div', { class: 'card empty', role: 'alert' }, el('p', {}, errorText(error))));
  }

  function applyFilter() {
    for (const key of Object.keys(tableNodes)) {
      applyRowFilter(tableNodes[key], state.filter, tableIndexes[key]);
    }
  }

  function render() {
    if (!active() || !state.data) return;
    // Keep the keyboard on the same row and action whenever a deliberate
    // redraw replaces the table DOM.
    const place = focusPlace(view);
    closeMenus();
    clear(view);
    view.append(pageHead, header());
    view.append(filterInput(t('manager2.ui.common.filter'), state.filter, 'users-filter', (value) => {
      state.filter = value;
      applyFilter();
    }));
    if (state.data.readonly) {
      view.append(el('div', { class: 'banner warn', role: 'status' },
          el('p', {}, codeNodes('manager2.ui.users.readonlyBanner',
              ['readonly="false"', 'Resource', 'server.xml']))));
    }
    view.append(usersCard());
    view.append(groupsCard());
    view.append(rolesCard());
    applyFilter();
    focusAgain(view, place);
  }

  function header() {
    const data = state.data;
    const databases = Array.isArray(data.databases) ? data.databases : [];
    const db = databases.find((item) => item.name === data.name) || {};
    const badges = el('div', { class: 'row-actions' },
        el('span', { class: 'badge plain' }, db.type || 'UserDatabase'));
    if (data.readonly) {
      badges.append(el('span', { class: 'badge warn' }, t('manager2.ui.users.badgeReadonly')));
    } else if (data.writable === false) {
      badges.append(el('span', { class: 'badge danger' }, t('manager2.ui.users.badgeNotWritable')));
    } else {
      badges.append(el('span', { class: 'badge ok' }, t('manager2.ui.users.badgeWritable')));
    }
    const title = el('div', { class: 'card-title-row' },
        el('h2', {}, t('manager2.ui.nav.users')), badges);
    const description = el('p', { class: 'muted' },
        codeNodes('manager2.ui.users.jndiResource', [data.name]),
        db.id ? t('manager2.ui.users.jndiId', db.id) : '');

    if (databases.length > 1) {
      const select = el('select', {
        class: 'log-field',
        'aria-label': t('manager2.ui.users.dbSelect'),
        onchange: () => {
          if (!active() || select.value === state.database) return;
          state.database = select.value;
          reload();
        },
      }, databases.map((item) => el('option', {
        value: item.name,
        selected: item.name === data.name,
      }, item.name)));
      return el('div', { class: 'card' }, title,
          el('div', { class: 'field' }, labelFor(select, t('manager2.ui.users.dbSelect')), select),
          description);
    }
    return el('div', { class: 'card' }, title, description);
  }

  function rolesBadges(roles, inherited) {
    const direct = Array.isArray(roles) ? roles : [];
    const node = el('div', { class: 'chips' });
    for (const role of direct) {
      node.append(el('span', { class: 'badge plain' }, role));
    }
    const extra = (Array.isArray(inherited) ? inherited : []).filter((role) => !direct.includes(role));
    if (extra.length > 0) {
      node.append(el('span', {
        class: 'inherited',
        title: t('manager2.ui.users.inheritedTitle'),
      }, '+ ' + extra.join(', ')));
    }
    return node;
  }

  function nameBadges(names) {
    const values = Array.isArray(names) ? names : [];
    const node = el('div', { class: 'chips' });
    for (const name of values) {
      node.append(el('span', { class: 'badge plain' }, name));
    }
    if (values.length === 0) {
      node.append(el('span', { class: 'muted' }, '-'));
    }
    return node;
  }

  function dataTable(options, label) {
    const wrap = table(options);
    const element = wrap && wrap.tagName === 'TABLE' ? wrap
        : wrap && typeof wrap.querySelector === 'function' ? wrap.querySelector('table') : null;
    if (element) {
      element.setAttribute('aria-label', label);
      for (const heading of element.querySelectorAll('th')) {
        heading.setAttribute('scope', 'col');
      }
    }
    return wrap;
  }

  function addButton(label, action) {
    return el('button', {
      type: 'button',
      class: 'btn btn-primary btn-sm',
      disabled: canEdit() ? null : true,
      onclick: action,
    }, label);
  }

  function usersCard() {
    const data = state.data;
    const tbl = dataTable({
      columns: [
        {
          key: 'username',
          label: t('manager2.ui.col.user'),
          render: (user) => el('span', { class: 'user-cell' },
              el('span', {}, user.username),
              user.fullName ? el('span', { class: 'muted' }, '  ' + user.fullName) : null),
        },
        {
          key: 'roles',
          label: t('manager2.ui.col.roles'),
          render: (user) => rolesBadges(user.roles, user.effectiveRoles),
        },
        {
          key: 'groups',
          label: t('manager2.ui.col.groups'),
          render: (user) => nameBadges(user.groups),
        },
        {
          key: 'actions',
          label: t('manager2.ui.col.actions'),
          render: (user) => actionMenu([
              {
                label: t('manager2.ui.col.roles'),
                title: t('manager2.ui.users.rolesFor', user.username),
                disabled: !canEdit(),
                onclick: () => rolesModal('user', user),
              },
              {
                label: t('manager2.ui.col.password'),
                title: t('manager2.ui.users.passwordFor', user.username),
                disabled: !canEdit(),
                onclick: () => passwordModal(user),
              },
              {
                label: t('manager2.ui.common.remove'),
                class: 'btn-danger',
                title: t('manager2.ui.users.removeUserTitle'),
                disabled: !canEdit(),
                onclick: () => removeUser(user),
              },
          ]),
        },
      ],
      rows: data.users || [],
      rowKey: (user) => 'user ' + user.username,
      empty: t('manager2.ui.users.noUsers'),
      stackable: true,
    }, t('manager2.ui.nav.users'));

    tableNodes.users = tbl;
    tableIndexes.users = new Map((data.users || []).map((user) => ['user ' + user.username,
      searchText(user.username, user.fullName, user.roles, user.effectiveRoles, user.groups)]));
    return el('div', { class: 'card' },
        el('div', { class: 'card-title-row' },
            el('h3', {}, t('manager2.ui.nav.users')), addButton(t('manager2.ui.users.addUser'), addUserModal)),
        tbl);
  }

  function groupsCard() {
    const data = state.data;
    const tbl = dataTable({
      columns: [
        {
          key: 'groupname',
          label: t('manager2.ui.users.groupColumn'),
          render: (group) => el('span', {}, group.groupname),
        },
        {
          key: 'roles',
          label: t('manager2.ui.col.roles'),
          render: (group) => rolesBadges(group.roles, null),
        },
        {
          key: 'members',
          label: t('manager2.ui.col.members'),
          render: (group) => nameBadges(group.members),
        },
        {
          key: 'actions',
          label: t('manager2.ui.col.actions'),
          render: (group) => actionMenu([
              {
                label: t('manager2.ui.col.members'),
                title: t('manager2.ui.users.membersOf', group.groupname),
                disabled: !canEdit(),
                onclick: () => membersModal(group),
              },
              {
                label: t('manager2.ui.col.roles'),
                title: t('manager2.ui.users.rolesFor', group.groupname),
                disabled: !canEdit(),
                onclick: () => rolesModal('group', group),
              },
              {
                label: t('manager2.ui.common.remove'),
                class: 'btn-danger',
                title: t('manager2.ui.users.removeGroupTitle'),
                disabled: !canEdit(),
                onclick: () => removeGroup(group),
              },
          ]),
        },
      ],
      rows: data.groups || [],
      rowKey: (group) => 'group ' + group.groupname,
      empty: t('manager2.ui.users.noGroups'),
      stackable: true,
    }, t('manager2.ui.users.groupsHeading'));

    tableNodes.groups = tbl;
    tableIndexes.groups = new Map((data.groups || []).map((group) => ['group ' + group.groupname,
      searchText(group.groupname, group.roles, group.members)]));
    return el('div', { class: 'card' },
        el('div', { class: 'card-title-row' },
            el('h3', {}, t('manager2.ui.users.groupsHeading')),
            addButton(t('manager2.ui.users.addGroup'), addGroupModal)),
        tbl);
  }

  function rolesCard() {
    const data = state.data;
    // Index role membership once instead of scanning every user and group for
    // every role row.
    const usersByRole = new Map();
    for (const user of data.users || []) {
      const roles = user.effectiveRoles || user.roles || [];
      for (const role of roles) {
        if (!usersByRole.has(role)) usersByRole.set(role, []);
        usersByRole.get(role).push(user.username);
      }
    }
    const groupsByRole = new Map();
    for (const group of data.groups || []) {
      for (const role of group.roles || []) {
        if (!groupsByRole.has(role)) groupsByRole.set(role, []);
        groupsByRole.get(role).push(group.groupname);
      }
    }
    const tbl = dataTable({
      columns: [
        {
          key: 'rolename',
          label: t('manager2.ui.users.roleColumn'),
          render: (role) => el('span', { class: 'badge plain' }, role.rolename),
        },
        {
          key: 'description',
          label: t('manager2.ui.col.description'),
          render: (role) => role.description
              ? el('span', {}, role.description)
              : el('span', { class: 'muted' }, '-'),
        },
        {
          key: 'users',
          label: t('manager2.ui.nav.users'),
          render: (role) => nameBadges(usersByRole.get(role.rolename) || []),
        },
        {
          key: 'groups',
          label: t('manager2.ui.users.groupsHeading'),
          render: (role) => nameBadges(groupsByRole.get(role.rolename) || []),
        },
        {
          key: 'actions',
          label: t('manager2.ui.col.actions'),
          render: (role) => el('div', { class: 'row-actions' },
              el('button', {
                type: 'button',
                class: 'btn btn-sm btn-danger',
                disabled: canEdit() ? null : true,
                title: t('manager2.ui.users.removeRoleTitle'),
                'aria-label': t('manager2.ui.users.removeRoleTitle') + ' ' + role.rolename,
                onclick: (event) => {
                  event.stopPropagation();
                  return removeRole(role);
                },
              }, t('manager2.ui.common.remove'))),
        },
      ],
      rows: data.roles || [],
      rowKey: (role) => 'role ' + role.rolename,
      empty: t('manager2.ui.users.noRoles'),
      stackable: true,
    }, t('manager2.ui.users.rolesHeading'));

    tableNodes.roles = tbl;
    tableIndexes.roles = new Map((data.roles || []).map((role) => ['role ' + role.rolename,
      searchText(role.rolename, role.description, usersByRole.get(role.rolename), groupsByRole.get(role.rolename))]));
    return el('div', { class: 'card' },
        el('div', { class: 'card-title-row' },
            el('h3', {}, t('manager2.ui.users.rolesHeading')),
            addButton(t('manager2.ui.users.addRole'), addRoleModal)),
        el('p', { class: 'muted' }, t('manager2.ui.users.rolesHint')),
        tbl);
  }

  // ------------------------------- Forms ---------------------------------

  function field(label, control, ...extra) {
    return el('div', { class: 'field' }, labelFor(control, label), control, ...extra);
  }

  function listInput(label, values, suggestions, placeholder) {
    const listId = localId('users-list');
    const list = el('datalist', { id: listId },
        (Array.isArray(suggestions) ? suggestions : []).map((value) => el('option', { value })));
    const input = el('input', {
      type: 'text',
      list: listId,
      placeholder: placeholder || '',
      autocomplete: 'off',
    });
    input.value = (Array.isArray(values) ? values : []).join(', ');
    return {
      node: el('div', { class: 'field' }, labelFor(input, label), input, list),
      input,
    };
  }

  function localHint(control, text) {
    if (!control.id) control.id = localId('users-field');
    const hint = el('span', { class: 'hint', id: control.id + '-hint' }, text);
    control.setAttribute('aria-describedby', hint.id);
    return hint;
  }

  function roleNames() {
    return state.data && Array.isArray(state.data.roles)
        ? state.data.roles.map((role) => role.rolename)
        : [];
  }

  function userNames() {
    return state.data && Array.isArray(state.data.users)
        ? state.data.users.map((user) => user.username)
        : [];
  }

  // A form owns its submit state as well as the page owning its mutation
  // state. The hidden submit button makes Enter work without adding a second
  // visible save button to the modal.
  function formModal({ title, fields, submitLabel, onSubmit }) {
    if (!active() || !canEdit() || state.formOpen || state.confirming || state.mutating) return null;
    state.formOpen = true;
    let closeModal = null;
    let submitting = false;

    const form = el('form', {
      class: 'modal-form',
      onsubmit: (event) => {
        event.preventDefault();
        save(closeModal);
      },
    }, fields, el('button', { type: 'submit', hidden: true }, submitLabel));

    const save = async (close) => {
      if (submitting || !active()) return false;
      if (typeof form.reportValidity === 'function' && !form.reportValidity()) return false;
      submitting = true;
      try {
        const saved = await onSubmit(close);
        if (saved && active() && typeof close === 'function') close();
        return Boolean(saved);
      } catch (error) {
        if (!ignoredError(error)) toast(errorText(error), 'error');
        return false;
      } finally {
        submitting = false;
      }
    };

    try {
      closeModal = modal({
        title,
        content: form,
        actions: [
          { label: t('manager2.ui.common.cancel') },
          { label: submitLabel, class: 'btn-primary', onClick: save },
        ],
        onClose: () => {
          state.formOpen = false;
        },
      });
    } catch (error) {
      state.formOpen = false;
      throw error;
    }
    const first = form.querySelector('input, select, textarea');
    if (first) first.focus();
    return closeModal;
  }

  // Run one mutation at a time. Both the form and row action guards also
  // prevent a second click while the request is pending; this page-level guard
  // covers two different dialogs or row actions as well.
  async function mutate(method, pathName, body, successKey, close) {
    if (!active() || !canEdit() || state.mutating) return false;
    state.mutating = true;
    let response;
    let failure = null;
    try {
      response = await change(method, pathName, body);
    } catch (error) {
      failure = error;
    }
    state.mutating = false;

    if (!active()) return false;
    if (failure) {
      if (!ignoredError(failure)) {
        toast(errorText(failure), 'error');
        // The failed change may have been based on stale rows. Always ask for
        // the current lists after a real API failure.
        reload();
      }
      return false;
    }

    if (typeof close === 'function') close();
    toast(responseText(response, successKey));
    reload();
    return true;
  }

  function addUserModal() {
    const username = el('input', { type: 'text', autocomplete: 'off', required: true });
    const password = el('input', { type: 'password', autocomplete: 'new-password', required: true });
    const fullName = el('input', { type: 'text', autocomplete: 'off' });
    const roles = listInput(t('manager2.ui.users.rolesField'), [], roleNames());

    formModal({
      title: t('manager2.ui.users.addUser'),
      fields: [
        field(t('manager2.ui.col.username'), username),
        field(t('manager2.ui.col.password'), password),
        field(t('manager2.ui.users.fullNameField'), fullName),
        roles.node,
      ],
      submitLabel: t('manager2.ui.users.addUser'),
      onSubmit: (close) => {
        const body = {
          username: username.value.trim(),
          password: password.value,
        };
        if (fullName.value.trim()) body.fullName = fullName.value.trim();
        const selectedRoles = parseList(roles.input.value);
        if (selectedRoles.length) body.roles = selectedRoles;
        return mutate('POST', '/api/users', body, 'manager2.ui.users.userAdded', close);
      },
    });
  }

  function rolesModal(kind, item) {
    const name = kind === 'user' ? item.username : item.groupname;
    const endpoint = kind === 'user' ? '/api/users/' : '/api/groups/';
    const fieldPath = endpoint + encodeURIComponent(name);
    const roles = listInput(t('manager2.ui.users.rolesField'), item.roles, roleNames());

    formModal({
      title: t('manager2.ui.users.rolesFor', name),
      fields: [roles.node],
      submitLabel: t('manager2.ui.common.save'),
      onSubmit: (close) => mutate('POST', fieldPath + '/roles',
          { roles: parseList(roles.input.value) }, 'manager2.ui.users.rolesSaved', close),
    });
  }

  function passwordModal(user) {
    const password = el('input', { type: 'password', autocomplete: 'new-password', required: true });
    const hint = localHint(password, t('manager2.ui.users.passwordHint'));

    formModal({
      title: t('manager2.ui.users.passwordFor', user.username),
      fields: [field(t('manager2.ui.users.newPassword'), password, hint)],
      submitLabel: t('manager2.ui.common.save'),
      onSubmit: (close) => mutate('POST',
          '/api/users/' + encodeURIComponent(user.username) + '/password',
          { password: password.value }, 'manager2.ui.users.passwordSaved', close),
    });
  }

  function addGroupModal() {
    const groupname = el('input', { type: 'text', autocomplete: 'off', required: true });
    const description = el('input', { type: 'text', autocomplete: 'off' });
    const roles = listInput(t('manager2.ui.users.rolesField'), [], roleNames());

    formModal({
      title: t('manager2.ui.users.addGroup'),
      fields: [
        field(t('manager2.ui.users.groupNameField'), groupname),
        field(t('manager2.ui.users.descriptionField'), description),
        roles.node,
      ],
      submitLabel: t('manager2.ui.users.addGroup'),
      onSubmit: (close) => {
        const body = { groupname: groupname.value.trim() };
        if (description.value.trim()) body.description = description.value.trim();
        const selectedRoles = parseList(roles.input.value);
        if (selectedRoles.length) body.roles = selectedRoles;
        return mutate('POST', '/api/groups', body, 'manager2.ui.users.groupAdded', close);
      },
    });
  }

  function membersModal(group) {
    const members = listInput(t('manager2.ui.users.membersField'), group.members, userNames());

    formModal({
      title: t('manager2.ui.users.membersOf', group.groupname),
      fields: [members.node],
      submitLabel: t('manager2.ui.common.save'),
      onSubmit: (close) => mutate('POST',
          '/api/groups/' + encodeURIComponent(group.groupname) + '/members',
          { members: parseList(members.input.value) }, 'manager2.ui.users.membersSaved', close),
    });
  }

  function addRoleModal() {
    const rolename = el('input', { type: 'text', autocomplete: 'off', required: true });
    const description = el('input', { type: 'text', autocomplete: 'off' });

    formModal({
      title: t('manager2.ui.users.addRole'),
      fields: [
        field(t('manager2.ui.users.roleNameField'), rolename),
        field(t('manager2.ui.users.descriptionField'), description),
      ],
      submitLabel: t('manager2.ui.users.addRole'),
      onSubmit: (close) => {
        const body = { rolename: rolename.value.trim() };
        if (description.value.trim()) body.description = description.value.trim();
        return mutate('POST', '/api/roles', body, 'manager2.ui.users.roleAdded', close);
      },
    });
  }

  // ------------------------------ Removals --------------------------------

  async function remove({ title, message, confirmLabel, requireText, pathName, successKey }) {
    if (!active() || !canEdit() || state.formOpen || state.confirming || state.mutating) return false;
    state.confirming = true;
    let ok = false;
    try {
      ok = await confirm({
        title,
        message,
        confirmLabel,
        danger: true,
        requireText,
      });
    } catch (error) {
      if (!ignoredError(error)) toast(errorText(error), 'error');
      return false;
    } finally {
      state.confirming = false;
    }
    if (!ok || !active()) return false;
    return mutate('DELETE', pathName, undefined, successKey);
  }

  function removeUser(user) {
    return remove({
      title: t('manager2.ui.users.removeUserTitle'),
      message: t('manager2.ui.users.removeUserConfirm', user.username),
      confirmLabel: t('manager2.ui.users.removeUserTitle'),
      requireText: user.username,
      pathName: '/api/users/' + encodeURIComponent(user.username),
      successKey: 'manager2.ui.users.userRemoved',
    });
  }

  function removeGroup(group) {
    return remove({
      title: t('manager2.ui.users.removeGroupTitle'),
      message: t('manager2.ui.users.removeGroupConfirm', group.groupname),
      confirmLabel: t('manager2.ui.users.removeGroupTitle'),
      requireText: group.groupname,
      pathName: '/api/groups/' + encodeURIComponent(group.groupname),
      successKey: 'manager2.ui.users.groupRemoved',
    });
  }

  function removeRole(role) {
    return remove({
      title: t('manager2.ui.users.removeRoleTitle'),
      message: t('manager2.ui.users.removeRoleConfirm', role.rolename),
      confirmLabel: t('manager2.ui.users.removeRoleTitle'),
      requireText: role.rolename,
      pathName: '/api/roles/' + encodeURIComponent(role.rolename),
      successKey: 'manager2.ui.users.roleRemoved',
    });
  }

  lifecycle.listen(document, 'visibilitychange', () => {
    if (!document.hidden) reload();
  });

  try {
    await load();
  } catch (error) {
    if (!active()) return;
    // Let the router handle authentication and abort errors. Other initial
    // failures still get the page's missing-database presentation.
    if (isAuthError(error) || (error && error.name === 'AbortError')) throw error;
    if (error && error.code === 'USER_DATABASE_MISSING') {
      showError(error);
      return;
    }
    throw error;
  }
}
