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

import { api, get } from '../api.js';
import { confirm, copyButton, drawn, el, eyeFor, fieldError, hintFor, itemActions, labelFor, labelled, modal, notice,
    pageHead, tabList, table, toast, said, marked } from '../ui.js';
import { freshList } from '../list.js';
import { t } from '../i18n.js';
import { appName } from './apps.js';

// How many names a cell has, before only the number of the others is said
const NAMES_FIRST = 5;

// What the roles of the applications of Tomcat are for. The names do not say it.
const KNOWN_ROLES = {
  'manager-gui': 'manager2.ui.users.role.managerGui',
  'manager-status': 'manager2.ui.users.role.managerStatus',
  'manager-script': 'manager2.ui.users.role.managerScript',
  'manager-jmx': 'manager2.ui.users.role.managerJmx',
  'admin-gui': 'manager2.ui.users.role.adminGui',
  'admin-script': 'manager2.ui.users.role.adminScript',
};

// ============================ The cells ================================

function namesOf(names) {
  const more = names.length - NAMES_FIRST;
  const first = names.slice(0, NAMES_FIRST).join(', ');
  return more > 0 ? t('manager2.ui.users.more', first, more) : first;
}

function chips(names) {
  return names.length > 0
      ? el('div', { class: 'chips' }, names.map((name) => el('span', { class: 'badge plain' }, name)))
      : el('span', { class: 'muted' }, t('manager2.ui.users.none'));
}

/** A name with a line below it for each thing there is to say about it. */
function nameCell(id, name, ...lines) {
  return el('div', { id }, el('div', { class: 'app-name' }, name),
      lines.filter(Boolean).map((line) => el('div', { class: 'app-place' }, line)));
}

function roleText(role) {
  return role.description || (KNOWN_ROLES[role.rolename] ? t(KNOWN_ROLES[role.rolename]) : null);
}

/** The applications by name, each once: one that runs on several hosts or in several versions is still the same. */
function applicationsOf(role) {
  return Array.from(new Set(role.applications.map(appName)));
}

/** A text with parts in it that are to be copied exactly. */
function withCode(text, codes) {
  return text.split(/\{(\d)\}/).map((part, at) => (at % 2 === 0 ? part : el('code', {}, codes[Number(part)])));
}

/** The lines for the web.xml of an application that is only for people who have the role. */
function webXmlFor(role) {
  const name = role.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  return `<security-constraint>
  <web-resource-collection>
    <web-resource-name>Protected pages</web-resource-name>
    <!-- ${t('manager2.ui.users.use.part')} -->
    <url-pattern>/*</url-pattern>
  </web-resource-collection>
  <auth-constraint>
    <role-name>${name}</role-name>
  </auth-constraint>
</security-constraint>
<security-role>
  <role-name>${name}</role-name>
</security-role>
<!-- ${t('manager2.ui.users.use.login')} -->
<login-config>
  <auth-method>BASIC</auth-method>
</login-config>
`;
}

// ============================ The dialogs ==============================

const textField = (props) => el('input', { type: 'text', autocomplete: 'off', ...props });

const field = (label, control, ...more) => el('div', { class: 'field' }, labelled(label, control), more);

/**
 * Names to choose from, each with a checkbox. The ones that are chosen already come first: in a long list they would
 * have to be looked for.
 *
 * @param {string} label what they are
 * @param {Array} options { name, about } of each
 * @param {string[]} chosen the names that are chosen now
 * @returns {object} node; names(), the chosen ones; changed(), whether they are others than at the start; and
 *          wrong(reason), which shows why the choice is refused until it changes
 */
function choices(label, options, chosen) {
  const inOrder = options.filter(({ name }) => chosen.includes(name))
      .concat(options.filter(({ name }) => !chosen.includes(name)));
  const boxes = inOrder.map(({ name }) => el('input', {
    type: 'checkbox', value: name, checked: chosen.includes(name),
  }));
  const node = el('fieldset', { class: 'choices' }, el('legend', {}, label),
      el('div', { class: 'choices-list' }, inOrder.map(({ name, about }, at) => el('label', { class: 'check' },
          boxes[at],
          el('span', {}, el('span', { class: 'choice-name' }, name),
              about ? el('span', { class: 'app-place' }, ' ' + about) : null)))));
  const names = () => boxes.filter((box) => box.checked).map((box) => box.value);
  let error = null;
  const right = () => {
    if (error) error.remove();
    error = null;
  };
  node.addEventListener('change', right);
  return {
    node,
    names,
    changed: () => names().length !== chosen.length || names().some((name) => !chosen.includes(name)),
    wrong(reason) {
      right();
      error = el('span', { class: 'field-error', role: 'alert' }, marked(reason));
      node.append(error);
      if (boxes.length > 0) boxes[0].focus();
    },
  };
}

// ============================ The page =================================

export async function users(container) {
  // What the server answered last, null while there is no answer for the database that is chosen
  let data = null;
  let database = null;
  let shown = 0;

  const KINDS = [
    { tab: t('manager2.ui.nav.users'), add: t('manager2.ui.users.add'), draw: usersTable, open: userDialog },
    { tab: t('manager2.ui.users.groups'), add: t('manager2.ui.users.addGroup'), draw: groupsTable, open: groupDialog },
    { tab: t('manager2.ui.users.roles'), add: t('manager2.ui.users.addRole'), draw: rolesTable, open: roleDialog },
  ];

  const list = freshList({
    ask: () => get('/api/users' + (database === null ? '' : '?name=' + encodeURIComponent(database))),
    draw(answer, among) {
      data = answer;
      drawDatabases(answer.databases.length > 1 ? answer.databases.map((d) => d.name) : null);
      drawState([problem(), answer.databases.find((d) => d.name === answer.name), answer.signInOutdated]);
      showControls();
      return answer.available ? KINDS[shown].draw(among)
          : el('div', { class: 'empty' }, t('manager2.ui.common.noData'));
    },
  });

  const add = el('button', { type: 'button', class: 'btn btn-primary', onclick: () => KINDS[shown].open(null) });
  const tabs = el('div', { class: 'tabs' }, KINDS.map((kind, at) => el('button', {
    type: 'button', class: 'tab', onclick: () => show(at),
  }, kind.tab)));
  const markTab = tabList(tabs, KINDS.map(() => list.card));

  const databases = el('div', {});
  const drawDatabases = drawn(databases, (names) => {
    if (!names) return;
    const select = el('select', { class: 'db-choice', onchange: () => {
      database = select.value;
      // The accounts of the other database are not to be seen under the name of this one, not even while its answer
      // is on the way or when there is none.
      data = null;
      showControls();
      list.anew();
    } }, names.map((name) => el('option', { value: name, selected: name === data.name }, name)));
    databases.append(field(t('manager2.ui.users.database'), select));
  });

  const state = el('div', { role: 'status' });
  const drawState = drawn(state, ([reason, { name, file }, outdated]) => {
    if (outdated) {
      state.append(notice('warn', withCode(t('manager2.ui.users.signInOutdated'), [name, 'server.xml']),
          reason === null ? ' ' + t('manager2.ui.users.signInOutdatedChange') : null));
    }
    if (reason === 'unavailable') {
      state.append(notice('error', t('manager2.ui.users.unavailable')));
    } else if (reason === 'readonly') {
      state.append(notice('info', withCode(t('manager2.ui.users.readonly'), ['readonly="false"', name, 'server.xml'])));
    } else if (reason === 'notLoaded') {
      state.append(notice('error', withCode(t('manager2.ui.users.notLoaded'), [file])));
    } else if (reason === 'notWritable') {
      state.append(notice('warn', withCode(t('manager2.ui.users.notWritable'), [file])));
    }
  });

  container.append(el('div', { class: 'users-page' },
      pageHead(t('manager2.ui.nav.users'), t('manager2.ui.users.subtitle'), add),
      databases, list.outOfDate, state, tabs, list.card));

  /** Why nothing can be changed, null when it can. */
  function problem() {
    return !data.available ? 'unavailable' : data.readonly ? 'readonly' : !data.loaded ? 'notLoaded'
        : !data.writable ? 'notWritable' : null;
  }

  function showControls() {
    tabs.hidden = data === null || !data.available;
    add.hidden = data === null || problem() !== null;
    add.textContent = KINDS[shown].add;
  }

  function show(at) {
    shown = at;
    Array.from(tabs.children).forEach((tab, i) => tab.classList.toggle('active', i === at));
    markTab(at);
    showControls();
    list.find.empty();
    list.redraw();
  }

  // ---------------- The tables ----------------

  /**
   * The table of a kind. Its actions are left out when nothing can be changed: the reason is said above it.
   *
   * @param {Array} all what there is, and rows, what is left of it by the search
   */
  function tableOf(all, rows, nameOf, columns, actions, empty) {
    const idOf = (row) => 'account-' + all.indexOf(row);
    const change = {
      key: 'actions', label: t('manager2.ui.col.actions'), part: 'actions', render: (row) => {
        const { edit, remove, note } = actions(row);
        const id = idOf(row);
        const buttons = itemActions({
          shown: [
            { label: t('manager2.ui.users.edit'), onclick: edit },
            { label: t('manager2.ui.common.remove'), class: 'btn-danger', disabled: Boolean(note), onclick: remove },
          ],
          small: true, describedBy: id + (note ? ' ' + id + '-note' : ''),
        });
        return note ? el('div', {}, buttons, el('div', { class: 'hint', id: id + '-note' }, note)) : buttons;
      },
    };
    const [first, ...others] = columns;
    return table({
      columns: [
        { ...first, part: 'title', place: 'name', render: (row) => first.render(row, idOf(row)) },
        ...others.map((column) => ({ ...column, render: (row) => column.render(row, idOf(row)) })),
        ...(problem() === null ? [change] : []),
      ],
      // The keyboard goes from a user to the next one, and not to a group of the same name
      rows, rowKey: (row) => shown + ' ' + nameOf(row), stackable: true,
      empty: all.length > 0 ? t('manager2.ui.common.nothingFound') : empty,
    });
  }

  function usersTable(among) {
    const rows = among(data.users, t('manager2.ui.users.findUser'),
        (u) => [u.username, u.fullName, ...u.effectiveRoles, ...u.groups].join(' '));
    return tableOf(data.users, rows, (u) => u.username, [
      { key: 'username', label: t('manager2.ui.col.user'), render: (u, id) => nameCell(id, u.username, u.fullName,
          u.hasPassword ? null : t('manager2.ui.users.noPassword')) },
      { key: 'roles', label: t('manager2.ui.users.roles'), place: 'roles', render: userRoles },
      { key: 'groups', label: t('manager2.ui.users.groups'), render: (u) => chips(u.groups) },
    ], (u) => ({
      edit: () => userDialog(u),
      remove: () => remove('/api/users/', u.username, t('manager2.ui.users.removeUser')),
      note: u.self ? t('manager2.ui.users.selfNote') : null,
    }), t('manager2.ui.users.noUsers'));
  }

  /** The roles of a user, and the ones that a group gives. */
  function userRoles(user) {
    const given = data.groups.filter((g) => user.groups.includes(g.groupname) && g.roles.length > 0);
    return el('div', {},
        user.roles.length > 0 || given.length === 0 ? chips(user.roles) : null,
        given.map((g) => el('div', { class: 'app-place' },
            said('manager2.ui.users.fromGroup', g.groupname, g.roles.join(', ')))));
  }

  function groupsTable(among) {
    const rows = among(data.groups, t('manager2.ui.users.findGroup'),
        (g) => [g.groupname, g.description, ...g.roles, ...g.members].join(' '));
    return tableOf(data.groups, rows, (g) => g.groupname, [
      { key: 'groupname', label: t('manager2.ui.users.group'),
        render: (g, id) => nameCell(id, g.groupname, g.description) },
      { key: 'roles', label: t('manager2.ui.users.roles'), place: 'roles', render: (g) => chips(g.roles) },
      { key: 'members', label: t('manager2.ui.col.members'), place: 'names',
        render: (g) => (g.members.length > 0 ? namesOf(g.members) : chips([])) },
    ], (g) => ({
      edit: () => groupDialog(g),
      remove: () => remove('/api/groups/', g.groupname, t('manager2.ui.users.removeGroup')),
    }), t('manager2.ui.users.noGroups'));
  }

  function rolesTable(among) {
    const own = data.users.filter((u) => u.self).flatMap((u) => u.effectiveRoles);
    const holders = (role, among) => among.filter((one) => one.roles.includes(role));
    const rows = among(data.roles, t('manager2.ui.users.findRole'), (r) => r.rolename + ' ' + (roleText(r) || ''));
    return el('div', {}, tableOf(data.roles, rows, (r) => r.rolename, [
      { key: 'rolename', label: t('manager2.ui.users.role'),
        render: (r, id) => nameCell(id, r.rolename, roleText(r)) },
      { key: 'givenTo', label: t('manager2.ui.users.givenTo'), place: 'names', render: (r) => {
        const toUsers = holders(r.rolename, data.users).map((u) => u.username);
        const toGroups = holders(r.rolename, data.groups).map((g) => g.groupname);
        if (toUsers.length + toGroups.length === 0) {
          return el('span', { class: 'muted' }, t('manager2.ui.users.givenToNobody'));
        }
        return el('div', {},
            toUsers.length > 0 ? el('div', {}, said('manager2.ui.users.givenToUsers', namesOf(toUsers))) : null,
            toGroups.length > 0 ? el('div', {}, said('manager2.ui.users.givenToGroups', namesOf(toGroups))) : null);
      } },
      { key: 'applications', label: t('manager2.ui.users.applications'), place: 'names',
        render: (r, id) => el('div', {}, r.applications.length > 0 ? namesOf(applicationsOf(r)) : chips([]),
            el('div', { class: 'role-use' }, el('button', {
              type: 'button', class: 'btn btn-sm', 'aria-describedby': id, onclick: () => showUse(r.rolename),
            }, t('manager2.ui.users.use')))) },
    ], (r) => ({
      edit: () => roleDialog(r),
      remove: () => remove('/api/roles/', r.rolename, t('manager2.ui.users.removeRole')),
      note: own.includes(r.rolename) ? t('manager2.ui.users.selfRoleNote') : null,
    }), t('manager2.ui.users.noRoles')), el('p', { class: 'hint' }, t('manager2.ui.users.applicationsNote')));
  }

  /** What to do for an application to use a role. It is a matter of the application, so it cannot be done here. */
  function showUse(role) {
    const lines = webXmlFor(role);
    modal({
      title: said('manager2.ui.users.use.title', role),
      wide: true,
      content: el('ol', { class: 'steps' },
          el('li', {},
              el('div', { class: 'step-head' },
                  el('p', {}, withCode(t('manager2.ui.users.use.lines'), ['WEB-INF/web.xml', '</web-app>'])),
                  copyButton(() => lines)),
              el('pre', { class: 'block whole' }, lines)),
          el('li', {}, t('manager2.ui.users.use.deploy')),
          el('li', {}, t('manager2.ui.users.use.give'))),
    });
  }

  // ---------------- Remove ----------------

  async function remove(url, name, text) {
    const from = data.name;
    if (!(await confirm({
      title: said('manager2.ui.users.removeTitle', name), message: text, confirmLabel: t('manager2.ui.common.remove'),
      danger: true, requireText: name,
    }))) return;
    let failure = null;
    let answer = null;
    try {
      answer = await api('DELETE', url + encodeURIComponent(name) + '?name=' + encodeURIComponent(from));
    } catch (err) {
      failure = err.message;
    }
    // After a failure as well: it may have failed because the page was out of date.
    await list.load();
    toast(failure || said(answer.sessionsEnded ? 'manager2.ui.users.removedEnded' : 'manager2.ui.users.removed', name),
        failure ? 'error' : 'ok');
  }

  // ---------------- Add and edit ----------------

  /** What to say after a new password: who had to sign in again, and who did not. */
  function passwordText(name, ended) {
    if (!ended) return 'manager2.ui.users.passwordChanged';
    const own = data.users.some((user) => user.self && user.username === name);
    return own ? 'manager2.ui.users.passwordChangedOwn' : 'manager2.ui.users.passwordChangedEnded';
  }

  /**
   * A dialog for something new or something that is there.
   *
   * @param {string|null} name the name of what is edited, null for something new
   * @param {string} url where that kind of thing is
   * @param {Node[][]} content the fields, in columns that are next to each other where there is room
   * @param {Function} read returns what to send, only what is different for something that is there
   * @param {object} fields for the name of a field, what shows the reason when the server does not take it
   */
  function dialog({ title, name, url, content, read, fields }) {
    // Every change names the database it is for: the one that was shown when the dialog was opened.
    const of = data.name;
    modal({
      title: name === null ? title : said('manager2.ui.users.editTitle', name),
      wide: content.length > 1,
      content: el('div', { class: 'account-dialog' }, content.map((column) => el('div', {}, column))),
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t(name === null ? 'manager2.ui.common.add' : 'manager2.ui.common.save'),
          class: 'btn-primary',
          onClick: async (close) => {
            const { created, ...body } = read();
            if (name !== null && Object.keys(body).length === 0) {
              close();
              return;
            }
            let answer;
            try {
              answer = await api('POST', name === null ? url : url + '/' + encodeURIComponent(name),
                  { ...body, name: of });
            } catch (err) {
              const wrong = fields[err.data && err.data.field];
              if (wrong) {
                wrong(err.message, err.code);
              } else {
                toast(err.message, 'error');
                await list.load();
              }
              return;
            }
            close();
            toast(name === null ? said('manager2.ui.users.added', created)
                : body.password ? said(passwordText(name, answer.sessionsEnded), name)
                    : said('manager2.ui.users.changed', name), 'ok');
            await list.load();
          },
        },
      ],
    });
  }

  /** The roles to choose from, those of the database and those that the applications ask for, and one by its name. */
  function roleChoice(chosen) {
    const known = data.roles.concat(data.otherRoles);
    const boxes = choices(t('manager2.ui.users.roles'), known.map((r) => ({
      name: r.rolename,
      about: roleText(r) || (r.applications.length > 0
          ? t('manager2.ui.users.usedBy', namesOf(applicationsOf(r))) : null),
    })), chosen);
    const other = textField();
    return {
      nodes: [known.length > 0 ? boxes.node : null, field(t('manager2.ui.users.anotherRole'), other)],
      names: () => Array.from(new Set(boxes.names().concat(other.value.trim() || []))),
      changed: () => boxes.changed() || other.value.trim() !== '',
      // A name that cannot be one was typed: the others are there
      wrong: (reason, code) => (code === 'INVALID_NAME' || known.length === 0 ? fieldError(other, reason)
          : boxes.wrong(reason)),
    };
  }

  const wrongIn = (control) => (reason) => fieldError(control, reason);

  function userDialog(user) {
    const username = textField();
    const fullName = textField({ value: user && user.fullName || '' });
    const password = el('input', { type: 'password', autocomplete: 'new-password' });
    const hints = [user ? t('manager2.ui.users.passwordKeep') : null,
      data.readablePasswords ? t('manager2.ui.users.passwordReadable') : null].filter(Boolean).join(' ');
    const roles = roleChoice(user ? user.roles : []);
    const groups = choices(t('manager2.ui.users.groups'),
        data.groups.map((g) => ({ name: g.groupname, about: g.roles.join(', ') })), user ? user.groups : []);

    dialog({
      title: t('manager2.ui.users.add'), name: user ? user.username : null, url: '/api/users',
      content: [
        [
          user ? null : field(t('manager2.ui.col.username'), username),
          field(t('manager2.ui.users.fullName'), fullName),
          el('div', { class: 'field' },
              labelFor(password, t(user ? 'manager2.ui.users.newPassword' : 'manager2.ui.col.password')),
              el('div', { class: 'with-eye' }, password, eyeFor(password)),
              hints ? hintFor(password, el('span', { class: 'hint' }, hints)) : null),
        ],
        [roles.nodes, data.groups.length > 0 ? groups.node : null],
      ],
      read() {
        const name = fullName.value.trim();
        if (!user) {
          return { created: username.value.trim(), username: username.value.trim(), fullName: name,
            password: password.value, roles: roles.names(), groups: groups.names() };
        }
        // Only what is different: somebody else may have changed the rest in the meantime.
        return {
          ...(name !== (user.fullName || '') ? { fullName: name } : {}),
          ...(password.value !== '' ? { password: password.value } : {}),
          ...(roles.changed() ? { roles: roles.names() } : {}),
          ...(groups.changed() ? { groups: groups.names() } : {}),
        };
      },
      fields: { username: wrongIn(username), fullName: wrongIn(fullName), password: wrongIn(password),
        roles: roles.wrong, groups: groups.wrong },
    });
  }

  function groupDialog(group) {
    const groupname = textField();
    const description = textField({ value: group && group.description || '' });
    const roles = roleChoice(group ? group.roles : []);
    const members = choices(t('manager2.ui.col.members'),
        data.users.map((u) => ({ name: u.username, about: u.fullName })), group ? group.members : []);

    dialog({
      title: t('manager2.ui.users.addGroup'), name: group ? group.groupname : null, url: '/api/groups',
      content: [
        [
          group ? null : field(t('manager2.ui.users.groupName'), groupname),
          field(t('manager2.ui.users.description'), description),
          data.users.length > 0 ? members.node : null,
        ],
        roles.nodes,
      ],
      read() {
        const text = description.value.trim();
        if (!group) {
          return { created: groupname.value.trim(), groupname: groupname.value.trim(), description: text,
            roles: roles.names(), members: members.names() };
        }
        return {
          ...(text !== (group.description || '') ? { description: text } : {}),
          ...(roles.changed() ? { roles: roles.names() } : {}),
          ...(members.changed() ? { members: members.names() } : {}),
        };
      },
      fields: { groupname: wrongIn(groupname), description: wrongIn(description), roles: roles.wrong,
        members: members.wrong },
    });
  }

  function roleDialog(role) {
    const rolename = textField();
    const description = textField({ value: role && role.description || '' });

    dialog({
      title: t('manager2.ui.users.addRole'), name: role ? role.rolename : null, url: '/api/roles',
      content: [[
        role ? null : field(t('manager2.ui.users.roleName'), rolename),
        field(t('manager2.ui.users.description'), description),
        el('p', { class: 'hint' }, t('manager2.ui.users.applicationsNote')),
      ]],
      read() {
        const text = description.value.trim();
        if (!role) return { created: rolename.value.trim(), rolename: rolename.value.trim(), description: text };
        return text !== (role.description || '') ? { description: text } : {};
      },
      fields: { rolename: wrongIn(rolename), description: wrongIn(description) },
    });
  }

  show(0);
  await list.start();
}
