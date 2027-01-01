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
import { aboutClass, classChoices } from './configclasses.js';
import { familyOf, nameOf, titleOf, typeLabel } from '../names.js';
import { NOT_COMMON, arrange, choicesOf, numberOf, rankOf, simpleName } from './configsettings.js';
import { unsavedNotice } from '../save.js';
import { fileEditor } from '../fileeditor.js';
import { askBeforeLeaving } from '../page.js';
import { el, clear, toast, modal, confirm, stateBadge, actionMenu, iconButton, labelFor, focusPlace,
    focusAgain, busy, pageHead, said, numberField, choiceField, hintFor, eyeFor, fieldError, OTHER, marked, notice } from '../ui.js';
import { t, has } from '../i18n.js';

// A long name of a class goes on in the next line with one of its words, and not in the middle of one.
function breakable(name) {
  return name.split(/(?<=[a-z])(?=[A-Z])/).flatMap((word, i) => (i === 0 ? [word] : [el('wbr'), word]));
}

// The choices for a parameter that says yes or no, or is left out
function yesOrNo() {
  return [{ value: '', label: t('manager2.ui.config.notSet') }, { value: 'true', label: t('manager2.ui.config.on') },
    { value: 'false', label: t('manager2.ui.config.off') }];
}

// What the last choice of a list is called that takes any other value as well
function otherText(name) {
  return t(/class$|factory/i.test(name) ? 'manager2.ui.config.otherClass' : 'manager2.ui.config.otherValue');
}

const RISKY_ATTRIBUTES = new Set(['name', 'path', 'defaultHost']);

// Which structural child types can be added to a node of a given type.
// Independently of these, a lifecycle listener can be added to any node
// whose component implements Lifecycle (the node detail reports this as
// `acceptsListener`); see addChildModal.
const CHILD_TYPES = {
  server: ['service'],
  service: ['connector', 'executor'],
  engine: ['host', 'realm', 'valve', 'cluster'],
  host: ['context', 'alias', 'realm', 'valve', 'cluster'],
  context: ['wrapper', 'realm', 'manager', 'resources', 'loader', 'cookieProcessor', 'valve', 'cluster'],
  wrapper: [],
  connector: ['sslHostConfig', 'upgradeProtocol'],
  sslHostConfig: ['certificate', 'preSharedKey'],
  certificate: [],
  preSharedKey: [],
  upgradeProtocol: [],
  realm: [],
  manager: ['sessionIdGenerator'],
  cluster: ['channel', 'deployer', 'clusterValve', 'clusterManager', 'clusterListener'],
  channel: ['membership', 'sender', 'receiver', 'interceptor'],
  membership: [],
  sender: ['transport'],
  receiver: [],
  interceptor: [],
  deployer: [],
  clusterManager: ['sessionIdGenerator'],
  transport: [],
  clusterValve: [],
  clusterListener: [],
  resources: [],
  loader: [],
  cookieProcessor: [],
  sessionIdGenerator: [],
  namingResources: ['resource', 'resourceLink', 'resourceEnvRef', 'environment', 'ejb', 'localEjb', 'serviceRef'],
  resource: [],
  resourceLink: [],
  resourceEnvRef: [],
  environment: [],
  ejb: [],
  localEjb: [],
  serviceRef: [],
  executor: [],
  valve: [],
  alias: [],
  listener: [],
};

// The string parameters (RefAddr keys) consumed by the first party JNDI
// ObjectFactory implementations shipped with Tomcat. Mirrors the tables
// of the server (the entry detail gets them from there); used to
// pre-render the fields of the add dialog. Compact form: name, with a
// trailing ':b' (boolean) or ':i' (int) or ':l' (long) suffix.
const POOL_FACTORY_OPTIONS = [
  'instanceKey', 'description', 'loginTimeout:i', 'blockWhenExhausted:b',
  'evictionPolicyClassName', 'lifo:b', 'maxIdlePerKey:i', 'maxTotalPerKey:i',
  'maxWaitMillis:l', 'minEvictableIdleTimeMillis:l', 'minIdlePerKey:i',
  'numTestsPerEvictionRun:i', 'softMinEvictableIdleTimeMillis:l', 'testOnCreate:b',
  'testOnBorrow:b', 'testOnReturn:b', 'testWhileIdle:b',
  'timeBetweenEvictionRunsMillis:l', 'validationQuery', 'validationQueryTimeout:i',
  'rollbackAfterValidation:b', 'maxConnLifetimeMillis:l', 'defaultAutoCommit:b',
  'defaultTransactionIsolation:i', 'defaultReadOnly:b',
];
const FACTORY_OPTIONS = {
  'org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory': [
    'defaultAutoCommit:b', 'defaultReadOnly:b', 'defaultTransactionIsolation',
    'defaultCatalog', 'defaultSchema', 'cacheState:b', 'driverClassName', 'lifo:b',
    'maxTotal:i', 'maxIdle:i', 'minIdle:i', 'initialSize:i', 'maxWaitMillis:l',
    'testOnCreate:b', 'testOnBorrow:b', 'testOnReturn:b',
    'timeBetweenEvictionRunsMillis:l', 'numTestsPerEvictionRun:i',
    'minEvictableIdleTimeMillis:l', 'softMinEvictableIdleTimeMillis:l',
    'evictionPolicyClassName', 'testWhileIdle:b', 'password', 'url', 'username',
    'validationQuery', 'validationQueryTimeout:l', 'connectionInitSqls',
    'accessToUnderlyingConnectionAllowed:b', 'removeAbandonedOnBorrow:b',
    'removeAbandonedOnMaintenance:b', 'removeAbandonedTimeout:l', 'logAbandoned:b',
    'abandonedUsageTracking', 'poolPreparedStatements:b',
    'clearStatementPoolOnReturn:b', 'maxOpenPreparedStatements:i',
    'connectionProperties', 'maxConnLifetimeMillis:l', 'logExpiredConnections:b',
    'rollbackOnReturn:b', 'enableAutoCommitOnReturn:b', 'defaultQueryTimeout:l',
    'fastFailValidation:b', 'disconnectionSqlCodes', 'disconnectionIgnoreSqlCodes',
    'jmxName', 'registerConnectionMBean:b', 'connectionFactoryClassName',
  ],
  'org.apache.catalina.users.MemoryUserDatabaseFactory': [
    'pathname', 'readonly:b', 'watchSource:b',
  ],
  'org.apache.catalina.users.DataSourceUserDatabaseFactory': [
    'dataSourceName', 'readonly:b', 'userTable', 'groupTable', 'roleTable',
    'userRoleTable', 'userGroupTable', 'groupRoleTable', 'roleNameCol',
    'roleAndGroupDescriptionCol', 'groupNameCol', 'userCredCol',
    'userFullNameCol', 'userNameCol',
  ],
  'org.apache.tomcat.dbcp.dbcp2.datasources.PerUserPoolDataSourceFactory': [
    'defaultMaxTotal:i', 'defaultMaxIdle:i', 'defaultMaxWaitMillis:l',
    ...POOL_FACTORY_OPTIONS,
  ],
  'org.apache.tomcat.dbcp.dbcp2.datasources.SharedPoolDataSourceFactory': [
    'maxTotal:i', ...POOL_FACTORY_OPTIONS,
  ],
};
const BASIC_DATA_SOURCE_FACTORY = 'org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory';

// The JNDI entry types: all of them extend ResourceBase, which carries a
// generic map of string parameters (factory options and friends) that the
// JNDI factories consume at lookup time. Those parameters are shown in the
// entry detail and can be added, edited and removed there.
const NAMING_ENTRY_TYPES = new Set(['resource', 'resourceLink', 'resourceEnvRef', 'environment', 'ejb', 'localEjb', 'serviceRef']);

// The factory a resource resolves to: the explicit factory, or the
// default the ResourceFactory dispatches the resource type to.
function effectiveFactory(jndiType, factory) {
  if (factory) return factory;
  if (jndiType === 'javax.sql.DataSource') return BASIC_DATA_SOURCE_FACTORY;
  return null;
}

// The option list of the effective factory of a resource, or null when
// the factory is not one of the first party factories with a closed set
// of options (their parameters stay free form).
function factoryOptions(jndiType, factory) {
  const f = effectiveFactory(jndiType, factory);
  return f ? (FACTORY_OPTIONS[f] || null) : null;
}

// The end of the example for the name of a class of one's own
const CLASS_EXAMPLES = {
  valve: 'Valve', listener: 'Listener', realm: 'Realm', manager: 'Manager', sessionIdGenerator: 'SessionIdGenerator',
  resources: 'WebResourceRoot', loader: 'Loader', cookieProcessor: 'CookieProcessor', upgradeProtocol: 'UpgradeProtocol',
  cluster: 'Cluster', clusterValve: 'ClusterValve', clusterManager: 'ClusterManager', clusterListener: 'ClusterListener',
  deployer: 'ClusterDeployer', channel: 'Channel', membership: 'MembershipService', sender: 'ChannelSender',
  receiver: 'ChannelReceiver', transport: 'MultiPointSender', interceptor: 'ChannelInterceptor',
};

// Component types that a context (or a manager) holds exactly one of.
// Adding one of these replaces the current instance.
const REPLACE_TYPES = new Set(['manager', 'resources', 'loader', 'cookieProcessor', 'sessionIdGenerator',
  'channel', 'membership', 'sender', 'receiver', 'deployer', 'clusterManager', 'transport']);

// Build a request path for a node id. Each segment is percent encoded so
// that the container's single path decode yields exactly the (already
// encoded) id segments the server expects.
function nodePath(id) {
  return id.split('/').map(encodeURIComponent).join('/');
}

/** What kind of part it is, in front of its name. */
const kindLabel = (node) => el('span', { class: 'config-kind kind-' + familyOf(node.type) }, typeLabel(node.type));

export async function configuration(container) {
  let selectedId = null;
  let selectedDetail = null;
  const expanded = new Set(['server']);
  // What was changed on the page and not applied yet: the new values of the settings of a component. It is kept while
  // another component is looked at. The key is the mark that the server gives every component (`ref`) and not the id:
  // valves, connectors and others are found by their position, and that is another one after a removal before it.
  const pending = new Map();
  askBeforeLeaving(() => pending.size > 0);
  // Why the server has refused a change: the reasons by the name of the setting, with the same key.
  const refused = new Map();
  // What the server said to that, for the bar with the buttons. A message at the bottom of the page would lie over the
  // buttons, and stay there until it is closed.
  let refusal = '';
  // Whether the parts are shown that Tomcat adds by itself. They are in no file and most have nothing to change.
  let showOwn = false;

  const view = el('div', { class: 'config-page' },
      pageHead(t('manager2.ui.nav.configuration'), t('manager2.ui.config.subtitle'),
          iconButton('refresh', t('manager2.ui.common.refresh'), reloadAll)));
  const unsavedHolder = el('div', { role: 'status' });
  view.append(unsavedHolder);
  view.append(el('div', { class: 'config-split' },
      el('div', { class: 'card config-tree-card' }, el('div', { class: 'card-title-row' },
          el('h3', { id: 'config-tree-title' }, t('manager2.ui.config.components')))),
      el('div', { class: 'card config-detail-card' })));
  // The file, for what this page has no settings for. It is not loaded before somebody wants to see it.
  const editor = fileEditor({
    title: t('manager2.ui.config.file'),
    help: t('manager2.ui.config.fileHelp'),
    saveLabel: t('manager2.ui.common.save'),
    async save(text, modified, done) {
      try {
        const res = await api('POST', '/api/config/file', { text, modified });
        done();
        toast(res.message, 'ok');
        await loadTree();
      } catch (err) {
        // Somebody else has changed the file: the editor says so when it sees the new one.
        if (err.code === 'FILE_CHANGED') await loadFile();
        throw err;
      }
    },
    onOpen: loadFile,
  });
  view.append(editor.node);
  container.append(view);

  const treeCard = view.querySelector('.config-tree-card');
  const detailCard = view.querySelector('.config-detail-card');
  const treeWrap = el('div', { class: 'config-tree', 'aria-labelledby': 'config-tree-title' });
  const ownParts = el('input', { type: 'checkbox', id: 'config-own-parts' });
  ownParts.addEventListener('change', () => { showOwn = ownParts.checked; renderTree(false); });
  treeCard.append(treeWrap, el('label', { class: 'check config-own', for: 'config-own-parts' }, ownParts,
      t('manager2.ui.config.ownParts')));

  // ============================ Tree ==================================

  // A change that was not made. Valves, listeners and other parts without a name are addressed by their position,
  // and the server refuses a change for a position that is another part than this page was shown (somebody else
  // removed or added one before it). The tree of this page is out of date then: it is loaded again, and nothing
  // stays selected, since what was selected may have moved.
  async function failed(err) {
    toast(err.message, 'error');
    if (err.code === 'STALE_ID') {
      selectedId = null;
      selectedDetail = null;
      clear(detailCard);
      renderEmpty();
      await loadTree();
    }
  }

  // The tree as the server sent it last. A branch is opened and closed from it, without asking the server again:
  // asked again for every branch, the rows were gone while the answer was on its way, and the keyboard with them.
  let treeData = null;
  // The parent of every node of the tree, by id (the root has none).
  let parents = new Map();
  // The nodes that are not shown (see showOwn), by id
  let own = new Set();
  // The row that the keyboard is on. The tree is one stop of the Tab key, and the arrow keys move inside it: this
  // is the row that the stop leads to.
  let focusId = 'server';

  async function loadTree() {
    const savedScroll = treeWrap.scrollTop;
    const hadFocus = treeWrap.contains(document.activeElement);
    clear(treeWrap);
    treeWrap.removeAttribute('role');
    treeWrap.append(el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
    let data;
    try {
      data = await api('GET', '/api/config/tree');
    } catch (err) {
      treeData = null;
      clear(treeWrap);
      treeWrap.append(el('div', { class: 'empty' }, marked(err.message)));
      return;
    }
    treeData = data.tree;
    parents = new Map();
    own = new Set();
    const there = new Set();
    const index = (node, parent) => {
      parents.set(node.id, parent);
      there.add(node.ref);
      if (node.internal || node.basic) own.add(node.id);
      (node.children || []).forEach((child) => index(child, node.id));
    };
    index(treeData, null);
    for (const changes of [pending, refused]) {
      for (const ref of Array.from(changes.keys())) {
        if (!there.has(ref)) changes.delete(ref);
      }
    }
    clear(unsavedHolder);
    if (data.unsaved) unsavedHolder.append(unsavedNotice(loadTree));
    if (data.fileEdited) unsavedHolder.append(notice('info', t('manager2.ui.config.fileEdited')));
    editor.node.hidden = !data.hasFile;
    if (editor.node.open) await loadFile();
    renderTree(hadFocus);
    treeWrap.scrollTop = savedScroll;
  }

  async function loadFile() {
    try {
      editor.show(await api('GET', '/api/config/file'));
    } catch (err) {
      toast(err.message, 'error');
    }
  }

  // Draw the tree from what the server sent last. With `focus`, the keyboard is put on its row again: the rows
  // are new ones, and the one it was on is gone.
  function renderTree(focus) {
    if (!treeData) return;
    const savedScroll = treeWrap.scrollTop;
    // A row that is not shown (its branch was closed, or it was removed) cannot be the stop of the Tab key: the
    // closest row above it that is shown takes over.
    while (focusId !== null && parents.has(focusId) && !shown(focusId)) {
      focusId = parents.get(focusId);
    }
    if (focusId === null || !parents.has(focusId)) {
      focusId = treeData.id;
    }
    clear(treeWrap);
    // What the rows are is said to a screen reader as well: a tree, its rows, their level, and whether a row is
    // open and whether it is the one whose settings are shown.
    treeWrap.setAttribute('role', 'tree');
    treeWrap.append(buildTree(treeData, 0, 1, 1));
    treeWrap.scrollTop = savedScroll;
    if (focus) {
      // The tree is where it was, and so is the row: giving it the focus must not move the tree as well.
      const row = rowOf(focusId);
      if (row) row.focus({ preventScroll: true });
    }
  }

  // Whether a node has a row: every node above it is open.
  function shown(id) {
    if (own.has(id) && !showOwn) return false;
    for (let parent = parents.get(id); parent !== null && parent !== undefined; parent = parents.get(parent)) {
      if (!expanded.has(parent)) return false;
    }
    return true;
  }

  function rows() {
    return Array.from(treeWrap.querySelectorAll('[role="treeitem"]'));
  }

  function rowOf(id) {
    return rows().find((row) => row.dataset.id === id) || null;
  }

  function toggle(node, open) {
    if (open) expanded.add(node.id); else expanded.delete(node.id);
    focusId = node.id;
    renderTree(true);
  }

  function buildTree(node, depth, position, siblings, inStopped = false) {
    const stopped = Boolean(node.state) && !isRunning(node);
    const kids = (node.children || []).filter((child) => showOwn || !own.has(child.id));
    const hasKids = kids.length > 0;
    const isOpen = expanded.has(node.id);

    // The indent is capped so that deeply nested branches still fit on
    // narrow screens.
    const row = el('div', {
      class: 'config-node', dataset: { type: node.type },
      style: 'padding-left:' + (Math.min(depth, 6) * 16 + 4) + 'px',
    },
        // The arrow is for the mouse. The keyboard opens and closes a branch with the arrow keys on the row, and a
        // screen reader is told by the row whether it is open, so the arrow is neither a stop of the Tab key nor
        // read out: it was both, for every row, also for the rows that have nothing to open.
        el('button', {
          type: 'button', class: 'config-node-toggle' + (hasKids ? '' : ' leaf'),
          tabindex: '-1', 'aria-hidden': 'true', disabled: !hasKids,
          onclick: (e) => {
            e.stopPropagation();
            toggle(node, !isOpen);
          },
        }, hasKids ? (isOpen ? '▼' : '▶') : ''),
        el('span', {
          class: 'config-node-label', style: 'cursor:pointer',
          role: 'treeitem', tabindex: node.id === focusId ? '0' : '-1',
          'aria-level': String(depth + 1), 'aria-posinset': String(position), 'aria-setsize': String(siblings),
          'aria-expanded': hasKids ? String(isOpen) : null,
          'aria-selected': String(node.id === selectedId),
          dataset: { id: node.id },
          onclick: () => selectNode(node.id),
        },
            kindLabel(node),
            nameOf(node) ? el('span', { class: 'config-node-name' }, breakable(nameOf(node))) : null,
            node.self ? el('span', { class: 'badge plain' }, t('manager2.ui.config.thisApp')) : '',
            pending.has(node.ref) ? el('span', { class: 'badge warn' }, t('manager2.ui.config.notApplied')) : '',
            // The state is only said where it is not the usual one, and not again for the parts inside: next to every
            // name it took the room of the names.
            stopped && !inStopped ? stateBadge(node.state) : ''));

    const frag = document.createDocumentFragment();
    frag.append(row);
    if (hasKids && isOpen) {
      kids.forEach((child, i) => frag.append(buildTree(child, depth + 1, i + 1, kids.length, inStopped || stopped)));
    }
    return frag;
  }

  // The row that gets the focus, by the keyboard or by a click, is the stop of the Tab key from then on.
  treeWrap.addEventListener('focusin', (e) => {
    const row = e.target.closest('[role="treeitem"]');
    if (!row || row.dataset.id === focusId) return;
    const before = rowOf(focusId);
    if (before) before.setAttribute('tabindex', '-1');
    row.setAttribute('tabindex', '0');
    focusId = row.dataset.id;
  });

  // The keys of a tree: up and down along the rows, right to open a branch or to go into it, left to close it or
  // to go to the row it belongs to, Home and End, and Enter or the space bar to show the settings of the row.
  treeWrap.addEventListener('keydown', (e) => {
    const row = e.target.closest('[role="treeitem"]');
    if (!row || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
    const all = rows();
    const at = all.indexOf(row);
    const id = row.dataset.id;
    const open = row.getAttribute('aria-expanded');
    let target = null;
    switch (e.key) {
      case 'ArrowDown': target = all[at + 1]; break;
      case 'ArrowUp': target = all[at - 1]; break;
      case 'Home': target = all[0]; break;
      case 'End': target = all[all.length - 1]; break;
      case 'ArrowRight':
        if (open === 'false') toggle({ id }, true);
        else if (open === 'true') target = all[at + 1];
        break;
      case 'ArrowLeft':
        if (open === 'true') toggle({ id }, false);
        else target = rowOf(parents.get(id));
        break;
      case 'Enter':
      case ' ':
        selectNode(id);
        break;
      default:
        return;
    }
    e.preventDefault();
    if (target) target.focus();
  });

  // Say to a screen reader which row is the one whose settings are shown.
  function markSelected() {
    for (const row of rows()) {
      row.setAttribute('aria-selected', String(row.dataset.id === selectedId));
    }
  }

  // ============================ Detail ===============================

  let detailRequests = 0;

  async function selectNode(id) {
    // The settings are drawn again after every change to the part that is shown: the keyboard stays on the field
    // or the button it was on. When another part is shown from here (one of the parts below, by its button), the
    // button is gone: the keyboard goes to the row of that part in the tree, or to the row the tree stops at.
    const again = selectedDetail !== null && id === selectedDetail.id;
    const place = id === selectedId || again ? focusPlace(detailCard) : null;
    const fromHere = detailCard.contains(document.activeElement);
    selectedId = id;
    markSelected();
    // The answer for a part that is not the selected one any more is dropped. Two parts chosen quickly one after
    // the other are two requests, and when the first answer came last, the settings and the buttons of the first
    // part were shown next to the tree that marks the second.
    const mine = ++detailRequests;
    // The settings of the same part stay until the new ones are there: without them the page is shorter, and it was
    // scrolled to another place after every change.
    if (!again) {
      clear(detailCard);
      detailCard.append(el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') }));
    }
    let data;
    try {
      data = await api('GET', '/api/config/node/' + nodePath(id));
    } catch (err) {
      if (mine !== detailRequests) return;
      clear(detailCard);
      detailCard.append(el('div', { class: 'empty' }, marked(err.message)));
      selectedDetail = null;
      return;
    }
    if (mine !== detailRequests) return;
    selectedDetail = data;
    renderDetail();
    if (!focusAgain(detailCard, place) && fromHere
        && (document.activeElement === document.body || document.activeElement === null)) {
      const row = rowOf(id) || rowOf(focusId);
      if (row) row.focus();
    }
    // On narrow screens the detail card is stacked below the tree; bring it
    // into view after a selection so the result is immediately visible.
    if (!again && window.matchMedia('(max-width: 900px)').matches) {
      detailCard.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  }

  function renderDetail() {
    const d = selectedDetail;
    clear(detailCard);

    const actions = [];
    if (addable(d)) {
      actions.push({ label: t('manager2.ui.config.addChild'), onclick: () => addChildModal(d) });
    }
    if (d.type !== 'server') {
      actions.push({
        label: t('manager2.ui.common.remove'), class: 'btn-danger', disabled: d.self,
        title: d.self ? t('manager2.ui.config.cannotRemoveSelf') : t('manager2.ui.common.remove'),
        onclick: () => removeNode(d),
      });
    }
    actions.push(...lifecycleActions(d));
    const head = el('div', { class: 'card-title-row' },
        el('div', { class: 'config-detail-title' },
            nameOf(d) ? kindLabel(d) : null,
            el('h3', {}, breakable(nameOf(d) || titleOf(d))),
            d.state ? stateBadge(d.state) : ''),
        actionMenu(actions));
    detailCard.append(head);
    const what = d.className && aboutClass(d.className);
    if (what) detailCard.append(el('p', { class: 'config-about' }, what));
    if (d.signInOutdated) detailCard.append(notice('warn', t('manager2.ui.config.signInOutdated')));

    const { common, groups, facts } = arrange(d);
    const settings = common.concat(...groups.map((g) => g.settings));
    const naming = NAMING_ENTRY_TYPES.has(d.type);
    if (settings.length > 0 || naming) {
      detailCard.append(...settingsOf(d, common, groups, naming));
    } else {
      // An alias is a name of its host, not a component, and the text says so: the one for a component without
      // settings called it a component.
      detailCard.append(el('p', { class: 'muted' },
          t(d.type === 'alias' ? 'manager2.ui.config.aliasNote' : 'manager2.ui.config.noProperties')));
    }

    if (d.className || facts.length > 0) {
      detailCard.append(el('details', { class: 'setting-group' },
          el('summary', {}, t('manager2.ui.config.facts')),
          el('dl', { class: 'kv' },
              d.className ? [el('dt', {}, t('manager2.ui.config.className')), el('dd', {}, d.className)] : null,
              facts.map((p) => [el('dt', {}, p.name), el('dd', {}, formatValue(p.value))]))));
    }

    const kids = (d.children || []).filter((k) => showOwn || !(k.internal || k.basic));
    if (kids.length > 0) {
      detailCard.append(el('details', { class: 'setting-group' },
          el('summary', {}, t('manager2.ui.config.children', kids.length)),
          el('div', { class: 'config-children' }, kids.map((k) => el('button', {
            type: 'button', class: 'config-child-chip', onclick: () => selectNode(k.id),
          }, kindLabel(k), nameOf(k))))));
    }
  }

  // ============================ Settings =============================

  // From how many settings on there is a field to find one
  const FIND_FROM = 20;

  // What is searched for, and the groups that were opened, in the part that is shown. They stay as they are when its
  // settings are drawn again.
  let looked = { id: null, find: '', open: new Set() };

  // The settings of a part: the usual ones, the others in groups that are closed at first, and below them the one
  // button that applies whatever was changed.
  function settingsOf(d, common, groups, naming) {
    if (looked.id !== d.id) looked = { id: d.id, find: '', open: new Set() };
    const rows = [];
    const row = (p) => {
      const made = settingRow(d, p, () => showChanges());
      rows.push({ p, node: made });
      return made;
    };
    const first = el('div', { class: 'settings' }, common.map(row));
    const more = groups.map((g) => {
      const changed = g.settings.some((p) => isChanged(d, p) || reasonFor(d, p));
      const node = el('details', { class: 'setting-group', open: looked.open.has(g.title) || changed || null },
          el('summary', {}, t(g.title), el('span', { class: 'hint' }, String(g.settings.length))),
          el('div', { class: 'settings' }, g.settings.map(row)));
      node.addEventListener('toggle', () => {
        if (looked.find !== '') return;
        if (node.open) looked.open.add(g.title); else looked.open.delete(g.title);
      });
      return { title: g.title, node };
    });

    const parts = [];
    const none = el('p', { class: 'muted', hidden: true }, t('manager2.ui.config.noSettingFound'));
    // A dozen settings are seen at a glance.
    if (rows.length >= FIND_FROM) {
      const find = el('input', {
        type: 'text', class: 'setting-find', autocomplete: 'off', placeholder: t('manager2.ui.config.findSetting'),
        'aria-label': t('manager2.ui.config.findSetting'), value: looked.find,
      });
      const filter = () => {
        looked.find = find.value.trim();
        const wanted = looked.find.toLowerCase();
        for (const { p, node } of rows) {
          node.hidden = !(p.name + ' ' + descriptionOf(d, p)).toLowerCase().includes(wanted);
        }
        for (const { title, node } of more) {
          node.hidden = rows.every((r) => r.node.hidden || !node.contains(r.node));
          node.open = wanted !== '' || looked.open.has(title);
        }
        none.hidden = rows.some((r) => !r.node.hidden);
      };
      find.addEventListener('input', filter);
      parts.push(find);
      if (looked.find !== '') filter();
    }
    parts.push(first, none);
    if (naming) {
      const add = el('div', { class: 'config-add-param' }, el('button', { type: 'button', class: 'btn btn-sm',
        onclick: () => paramForm(add, d) }, t('manager2.ui.config.addParameter')));
      parts.push(add);
    }

    const count = el('span', { role: 'status', class: 'settings-changed' });
    // The two buttons are marked as not available and stay a stop of the Tab key: after either of them there is nothing
    // left to apply, and a button that is switched off loses the keyboard.
    const available = (button) => button.getAttribute('aria-disabled') !== 'true';
    const undo = el('button', { type: 'button', class: 'btn' }, t('manager2.ui.config.undo'));
    undo.addEventListener('click', () => {
      if (!available(undo)) return;
      pending.delete(d.ref);
      refused.delete(d.ref);
      const place = focusPlace(detailCard);
      renderDetail();
      renderTree(false);
      focusAgain(detailCard, place);
    });
    const apply = el('button', { type: 'button', class: 'btn btn-primary' }, t('manager2.ui.config.apply'));
    apply.addEventListener('click', async () => {
      if (!available(apply)) return;
      const place = focusPlace(detailCard);
      await busy(apply, () => applyChanges(d));
      if (document.activeElement === document.body || document.activeElement === null) focusAgain(detailCard, place);
    });
    let before = null;
    const showChanges = () => {
      const changes = Object.keys(pending.get(d.ref) || {}).length;
      const wrong = refusal !== '' && refused.has(d.ref);
      count.classList.toggle('field-error', wrong);
      count.replaceChildren(el('span', {}, wrong ? marked(refusal) : changes === 0 ? ''
          : changes === 1 ? t('manager2.ui.config.changedOne') : said('manager2.ui.config.changed', changes)));
      for (const button of [undo, apply]) button.setAttribute('aria-disabled', String(changes === 0));
      // The row of the tree says it as well, for when another part is looked at.
      if (before !== null && (before === 0) !== (changes === 0)) renderTree(false);
      before = changes;
    };
    showChanges();
    parts.push(...more.map((g) => g.node));
    if (rows.length > 0) parts.push(el('div', { class: 'settings-bar' }, count, undo, apply));
    return parts;
  }

  // What a setting is for. The usual ones have a text of this page, the others the one of their component.
  function descriptionOf(d, p) {
    for (const scope of [simpleName(d), d.type]) {
      const key = 'manager2.ui.setting.' + scope + '.' + p.name;
      if (has(key)) return t(key);
    }
    return p.description || '';
  }

  function reasonFor(d, p) {
    return (refused.get(d.ref) || {})[p.name];
  }

  function isChanged(d, p) {
    return p.name in (pending.get(d.ref) || {});
  }

  function valueNow(d, p) {
    return isChanged(d, p) ? pending.get(d.ref)[p.name] : p.value;
  }

  function change(d, p, value) {
    const changes = pending.get(d.ref) || {};
    // A switch without a value is off.
    const stored = p.type === 'boolean' && !p.param ? Boolean(p.value) : p.value;
    if (sameValue(value, stored) || untouched(value, stored)) delete changes[p.name];
    else changes[p.name] = value;
    if (Object.keys(changes).length > 0) pending.set(d.ref, changes); else pending.delete(d.ref);
  }

  function settingRow(d, p, changed) {
    const reason = reasonFor(d, p);
    const row = el('div', { class: 'setting' });
    // Emptying a parameter takes it away. That is said once it is about to happen.
    const gone = el('span', { class: 'hint', role: 'status' });
    const mark = () => {
      row.classList.toggle('changed', isChanged(d, p));
      gone.textContent = p.param && paramSet(p) && valueNow(d, p) === '' ? t('manager2.ui.config.willBeRemoved') : '';
    };
    const { node, controls } = settingControl(d, p, (value) => {
      change(d, p, value);
      if (refused.has(d.ref)) delete refused.get(d.ref)[p.name];
      refusal = '';
      for (const control of controls) control.removeAttribute('aria-invalid');
      row.querySelector('.field-error')?.remove();
      mark();
      changed();
    });
    controls[0].dataset.name = p.name;
    const label = labelFor(controls[0], p.name);
    const notes = [];
    const note = (cssClass, text) => {
      const made = el('span', { class: cssClass, id: controls[0].id + '-note-' + notes.length }, text);
      notes.push(made);
      return made;
    };
    if (p.type === 'boolean' && !p.param) row.append(el('div', { class: 'setting-switch' }, node, label));
    else row.append(label, node);
    if (reason) {
      // Of a list with a field for another value, the one that has the value
      controls.find((control) => !control.hidden && control.value !== OTHER).setAttribute('aria-invalid', 'true');
      row.append(note('field-error', marked(reason)));
    }
    const text = descriptionOf(d, p);
    if (text) row.append(note('hint', text));
    // The default is worth a line where the setting has another value. A port has none that could be used.
    const usual = p.default !== undefined && p.name !== 'port'
        && !sameValue(p.type === 'boolean' ? Boolean(p.value) : p.value, p.default) ? formatValue(p.default) : '';
    if (usual !== '') {
      const choice = (choicesOf(d, p, knownFor(d)) || { choices: [] }).choices.find((c) => c.value === usual);
      row.append(note('hint', t('manager2.ui.config.default',
          typeof p.default === 'boolean' ? t(p.default ? 'manager2.ui.config.on' : 'manager2.ui.config.off')
              : choice ? choice.label : usual)));
    }
    // Tomcat reads some settings only at a start: a new value is stored at once, and is not in use before that.
    if (p.usedAfter) row.append(note('hint', t('manager2.ui.config.usedAfter.' + p.usedAfter)));
    if (p.param) row.append(gone);
    for (const control of controls) {
      if (notes.length > 0) control.setAttribute('aria-describedby', notes.map((n) => n.id).join(' '));
    }
    row.classList.toggle('wide', p.type === '[Ljava.lang.String;' || formatValue(p.value).length > 40);
    mark();
    return row;
  }

  // Whether a parameter of a JNDI entry is set (has a non empty value).
  function paramSet(p) {
    return p.value !== null && p.value !== undefined && String(p.value) !== '';
  }

  // What the page knows of the server, for the choices of a setting
  function knownFor(d) {
    const type = (d.properties || []).find((p) => p.name === 'type');
    return {
      hosts: (d.children || []).filter((child) => child.type === 'host').map((child) => child.name),
      resourceType: type ? String(valueNow(d, type) || '') : '',
    };
  }

  // The control of a setting: { node: the element for the page, controls: what it is made of }. It tells every change,
  // with the value in the form in which it is sent.
  function settingControl(d, p, changed) {
    const value = valueNow(d, p);
    const only = (control) => ({ node: control, controls: [control] });
    if (p.type === 'boolean' && !p.param) {
      const box = el('input', { type: 'checkbox', class: 'config-check', checked: Boolean(value) || null });
      box.addEventListener('change', () => changed(box.checked));
      return only(box);
    }
    const shown = value === null || value === undefined ? '' : String(value);
    // A parameter that says yes or no can also be left out, and then the factory decides.
    const known = p.type === 'boolean' ? { choices: yesOrNo(), open: false } : choicesOf(d, p, knownFor(d));
    if (known && known.open) {
      const choice = choiceField({ choices: known.choices, value: shown, other: otherText(p.name), name: p.name,
        onChange: changed });
      return { node: choice.node, controls: [choice.select, choice.text] };
    }
    if (known) {
      const select = el('select', { class: 'config-input' },
          known.choices.map((c) => el('option', { value: c.value }, c.label)));
      select.value = shown;
      select.addEventListener('change', () => changed(select.value));
      return only(select);
    }
    const list = p.type === '[Ljava.lang.String;';
    const input = el('input', {
      type: 'text', autocomplete: 'off', class: 'config-input',
      placeholder: list ? t('manager2.ui.config.commaSeparated') : null,
      value: list && Array.isArray(value) ? value.join(', ') : shown,
    });
    const number = numberOf(d, p);
    input.addEventListener('input', () => {
      changed(list ? input.value.split(',').map((v) => v.trim()).filter(Boolean)
          : number ? input.value.trim() : input.value);
    });
    if (!number) return only(input);
    return { controls: [input], node: numberField(input, { ...number, name: p.name, canBeEmpty: Boolean(p.param),
      first: typeof p.default === 'number' ? p.default : null }) };
  }

  function formatValue(v) {
    if (v === null || v === undefined) return '';
    if (Array.isArray(v)) return v.join(', ');
    if (typeof v === 'object') return JSON.stringify(v);
    return String(v);
  }

  // Send whatever was changed in the part that is shown. What the server refuses stays in its field, with the reason.
  async function applyChanges(d) {
    const values = pending.get(d.ref);
    if (!values) return;
    const request = { id: d.id, ref: d.ref, values };
    // A change that can break routing or a lookup is confirmed by typing the name of the component, as the tree
    // shows it and as a removal asks for it. The server checks the same text, so it travels with the request.
    const risky = Object.keys(values).filter((name) => RISKY_ATTRIBUTES.has(name));
    if (risky.length > 0) {
      const ok = await confirm({
        title: said('manager2.ui.config.changeTitle', risky.join(', ')),
        message: t('manager2.ui.config.changeMessage'),
        confirmLabel: t('manager2.ui.config.change'),
        danger: true,
        requireText: d.name,
      });
      if (!ok) return;
      request.confirm = d.name;
    }
    let res;
    try {
      res = await api('POST', '/api/config/attributes', request);
    } catch (err) {
      if (!err.data || !err.data.errors) {
        await failed(err);
        return;
      }
      refused.set(d.ref, err.data.errors);
      refusal = err.message;
      renderDetail();
      toRefused();
      return;
    }
    refusal = res.ok ? '' : res.message;
    if (res.ok) toast(res.message, 'ok');
    for (const name of res.changed) delete values[name];
    pending.delete(d.ref);
    refused.delete(d.ref);
    if (Object.keys(values).length > 0) pending.set(d.ref, values);
    if (!res.ok) refused.set(d.ref, res.errors);
    // The id of a part that is found by its name is another one after the name was changed.
    if (res.id !== d.id) {
      if (focusId === d.id) focusId = res.id;
      if (expanded.delete(d.id)) expanded.add(res.id);
      selectedId = res.id;
      looked.id = res.id;
    }
    await loadTree();
    await selectNode(res.id);
    if (!res.ok) toRefused();
  }

  // Put the keyboard on the first setting that was refused.
  function toRefused() {
    const field = detailCard.querySelector('[aria-invalid="true"]');
    if (field) field.focus();
  }

  // Toggle the inline "add a parameter" form below the button of a JNDI entry. The form is removed again when it is toggled off or
  // when the entry detail is re-rendered.
  function paramForm(place, node) {
    const existing = place.querySelector('.config-param-form');
    if (existing) {
      existing.remove();
      return;
    }
    // The hints in the two fields are all that says what they are for: they are their names as well.
    const nameInput = el('input', {
      type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.paramNamePlaceholder'),
      'aria-label': t('manager2.ui.config.paramNamePlaceholder'),
    });
    const valueInput = el('input', {
      type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.valuePlaceholder'),
      'aria-label': t('manager2.ui.config.valuePlaceholder'),
    });
    const form = el('div', { class: 'config-param-form' },
        nameInput,
        valueInput,
        el('button', {
          type: 'button', class: 'btn btn-sm btn-primary',
          onclick: () => addParameter(node, nameInput.value.trim(), valueInput.value),
        }, t('manager2.ui.common.add')),
        el('button', { type: 'button', class: 'btn btn-sm', onclick: () => form.remove() }, t('manager2.ui.common.cancel')));
    place.append(form);
    nameInput.focus();
  }

  // Add a generic parameter to a JNDI entry. Any parameter name is
  // accepted: the JNDI factory decides which ones it consumes at lookup
  // time.
  async function addParameter(node, name, value) {
    if (!name) {
      toast(t('manager2.ui.config.paramNameRequired'), 'error');
      return;
    }
    try {
      const res = await api('POST', '/api/config/attribute', { id: node.id, name, value, ref: node.ref });
      toast(res.message, 'ok');
      await selectNode(node.id);
    } catch (err) {
      await failed(err);
    }
  }

  // A field is empty when its setting has no value. That is no change: it was sent as an empty text (an empty list for
  // a list), which gave the setting a value that it did not have.
  function untouched(value, stored) {
    return (stored === null || stored === undefined)
        && (value === '' || (Array.isArray(value) && value.length === 0));
  }

  function sameValue(a, b) {
    if (Array.isArray(a) || Array.isArray(b)) {
      const aa = Array.isArray(a) ? a : [a];
      const bb = Array.isArray(b) ? b : [b];
      if (aa.length !== bb.length) return false;
      return aa.every((x, i) => String(x) === String(bb[i]));
    }
    return String(a) === String(b);
  }

  function addableTypes(node) {
    const types = (CHILD_TYPES[node.type] || []).slice();
    // Only combined realms accept (sub) realms; the node detail reports
    // this as `acceptsSubRealm` (not derivable from the class name).
    if (node.type === 'realm' && node.acceptsSubRealm) types.push('realm');
    // The server level naming resources do not accept resource links
    // (they are not parsed from <GlobalNamingResources>).
    if (node.type === 'namingResources' && node.global) {
      const i = types.indexOf('resourceLink');
      if (i >= 0) types.splice(i, 1);
    }
    if (node.acceptsListener) types.push('listener');
    return types;
  }

  function addable(node) {
    return addableTypes(node).length > 0;
  }

  // ============================ Add child ============================

  function addChildModal(parent) {
    const types = addableTypes(parent);
    if (!types.length) return;

    const select = el('select', { class: 'config-input', id: 'c-kind' },
        types.map((ty) => el('option', { value: ty }, typeLabel(ty))));
    const fieldsWrap = el('div', {});
    const noteWrap = el('div', {});
    let fields = [];

    // Draw the fields for what is chosen. The ones that a choice in one of them brings along (the options of a factory)
    // are added to the others, which keep what was entered.
    function renderFields(changed = null) {
      const type = select.value;
      const keep = changed !== null;
      const before = new Map(keep ? fields.map((f) => [f.key, f.value()]) : []);
      // Another type of resource is made by another class.
      if (changed === 'jndiType') before.delete('factory');
      const place = keep ? focusPlace(fieldsWrap) : null;
      fields = childFields(type, parent, before);
      clear(fieldsWrap);
      clear(noteWrap);
      const shown = (f) => el('div', { class: 'field' + (f.wide ? ' span-2' : '') }, labelFor(f.control, f.label), f.node,
          f.hint || null);
      fieldsWrap.append(el('div', { class: 'form-grid' }, fields.filter((f) => !f.more).map(shown)));
      if (fields.some((f) => f.more)) {
        fieldsWrap.append(el('details', { class: 'setting-group' },
            el('summary', {}, t('manager2.ui.config.group.more')),
            el('div', { class: 'form-grid' }, fields.filter((f) => f.more).map(shown))));
      }
      focusAgain(fieldsWrap, place);
      const note = (...text) => noteWrap.append(el('p', { class: 'muted' }, text));
      // A context (or a manager) holds exactly one of the "replace"
      // component types: adding one replaces the current instance.
      const current = REPLACE_TYPES.has(type) && (parent.children || []).find((c) => c.type === type);
      if (current) note(said('manager2.ui.config.replaceNote', current.name || current.className));
      // They wait for the start of Tomcat, which is over.
      if (type === 'listener' && parent.type === 'server') note(t('manager2.ui.config.listenerNote'));
      if (type === 'upgradeProtocol') note(t('manager2.ui.config.upgradeProtocolNote'));
    }
    // The change of a field that others depend on
    fieldsWrap.addEventListener('change', (e) => {
      const field = fields.find((f) => f.leads && f.node.contains(e.target));
      // Nothing is typed yet into the field that has just been opened for another value.
      if (!field || (e.target.value === OTHER && field.value() === '')) return;
      renderFields(field.key);
    });
    select.addEventListener('change', () => renderFields());
    renderFields();

    const body = el('div', {},
        types.length > 1
            ? el('div', { class: 'field' }, labelFor(select, t('manager2.ui.config.componentType')), select) : null,
        fieldsWrap,
        noteWrap);

    modal({
      title: types.length > 1 ? said('manager2.ui.config.addChildTitle', titleOf(parent))
          : said('manager2.ui.config.addOnlyTitle', typeLabel(types[0]), titleOf(parent)),
      content: body,
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.common.add'),
          class: 'btn-primary',
          onClick: async (close) => {
            const type = select.value;
            const bodyObj = { parent: parent.id, type, parentRef: parent.ref };
            for (const field of fields) {
              const value = field.value();
              if (value === '' && field.required) {
                fieldError(field.controls ? field.controls[1] : field.control, field.required);
                return;
              }
              // What is empty is left out, and so is the choice that stands for the default.
              if (value !== '') assignField(bodyObj, field.key, value);
            }
            // Without a format an access log writes nothing.
            if (type === 'valve' && /\.(Json)?AccessLogValve$/.test(bodyObj.className)) {
              bodyObj.attributes = { pattern: 'common' };
            }
            try {
              const res = await api('POST', '/api/config/child', bodyObj);
              toast(res.message, 'ok');
              close();
              await loadTree();
              selectNode(parent.id);
            } catch (err) {
              if (err.code === 'STALE_ID') close();
              const wrong = err.code === 'INVALID_CLASS'
                  && fields.find((f) => f.key === 'className' || f.key === 'protocol');
              // The list, or the field below it for the name of any other class
              if (wrong) fieldError(wrong.controls.findLast((control) => !control.hidden), err.message);
              else await failed(err);
            }
          },
        },
      ],
    });
  }

  // The fields of the add dialog for a type of component. Each is
  // { key: its name in the request, label, node: the element for the page, control: what the label belongs to, value() }
  // and may have { hint, wide: over both columns, more: in the part that is closed at first, leads: other fields depend
  // on it, required: what is said when it is empty }. `before` has the values that were entered already, by key.
  function childFields(type, parent, before) {
    const start = (key, value = '') => (before.has(key) ? before.get(key) : value);

    const text = (key, id, label, placeholder = '', options = {}) => {
      const control = el('input', {
        id, type: 'text', class: 'config-input', autocomplete: 'off', placeholder, value: start(key),
      });
      return { key, label, control, node: control, value: () => control.value.trim(), ...options };
    };

    const number = (key, id, label, how, options = {}) => {
      const control = el('input', {
        id, type: 'text', class: 'config-input', autocomplete: 'off', placeholder: how.first, value: start(key),
      });
      return { key, label, control, value: () => control.value.trim(),
        node: numberField(control, { ...how, name: label, canBeEmpty: true }), ...options };
    };

    const list = (key, id, label, choices, options = {}) => {
      const control = el('select', { id, class: 'config-input' },
          choices.map((c) => el('option', { value: c.value }, c.label)));
      control.value = start(key, choices[0].value);
      if (control.selectedIndex < 0) control.selectedIndex = 0;
      return { key, label, control, node: control, value: () => control.value, ...options };
    };

    const orOther = (key, id, label, choices, placeholder, options = {}) => {
      const first = choices.length > 0 ? (choices[0].choices ? choices[0].choices[0] : choices[0]).value : '';
      const choice = choiceField({ choices, value: start(key, first), other: otherText(key), placeholder, name: label,
        onChange: options.onChange });
      choice.select.id = id;
      choice.text.id = id + '-other';
      return { key, label, control: choice.select, controls: [choice.select, choice.text], node: choice.node,
        value: choice.value, ...options };
    };

    // What is not chosen here is up to Tomcat.
    const orDefault = (c) => (c.value === '' ? { ...c, label: t('manager2.ui.config.defaultChoice') } : c);

    // The values that Tomcat knows for a setting. Without one the list has a first choice for the default.
    const known = (key, id, label, setting, placeholder = '', options = {}) => {
      const { choices, open } = choicesOf({ type }, { name: setting }, { resourceType: options.resourceType });
      const usable = options.required ? choices.filter((c) => c.value !== '') : choices.map(orDefault);
      return open ? orOther(key, id, label, usable, placeholder, options) : list(key, id, label, usable, options);
    };

    // A class of Tomcat, with a line that says what it does, or the name of any other one
    const className = () => {
      const hint = el('span', { class: 'hint', role: 'status' });
      const about = (chosen) => { hint.textContent = aboutClass(chosen) || ''; };
      const field = orOther('className', 'c-class', t('manager2.ui.config.class'), classChoices(type, parent.type),
          'org.example.My' + CLASS_EXAMPLES[type], { wide: true, leads: type === 'valve', onChange: about, hint,
            required: t('manager2.ui.config.classMissing') });
      hintFor(field.control, hint);
      about(field.value());
      return field;
    };

    // A filter that is not told whom to let in denies everybody, from the moment it is added.
    const allowed = (className) => {
      const kind = { RemoteCIDRValve: 'addresses', RemoteHostValve: 'hostNames' }[simpleName({ className })];
      if (!kind) return [];
      const field = text('attributes.allow', 'c-allow', t('manager2.ui.config.allow.' + kind),
          kind === 'addresses' ? '192.168.1.0/24, 127.0.0.1' : '.*\\.example\\.com',
          { wide: true, required: t('manager2.ui.config.allow.missing') });
      field.hint = hintFor(field.control, el('span', { class: 'hint' }, t('manager2.ui.config.allow.' + kind + 'Hint')));
      return [field];
    };

    const name = (placeholder) => text('name', 'c-name', t('manager2.ui.config.name'), placeholder);
    const jndiName = (placeholder) => text('name', 'c-name', t('manager2.ui.config.jndiName'), placeholder);

    // The type and the keystore of a certificate, for a new certificate and for the first one of a host name
    const certificate = (prefix) => {
      const password = text(prefix + 'certificateKeystorePassword', 'c-cert-pass',
          t('manager2.ui.config.keystorePassword'), 'changeit');
      password.control.type = 'password';
      return [
        list(prefix + 'type', 'c-cert-type', t('manager2.ui.config.certType'),
            [{ value: '', label: t('manager2.ui.config.defaultChoice') },
              ...['RSA', 'DSA', 'EC', 'MLDSA'].map((value) => ({ value, label: value }))]),
        text(prefix + 'certificateKeystoreFile', 'c-cert-file', t('manager2.ui.config.keystoreFile'),
            'conf/keystore.p12', { wide: true }),
        password,
        text(prefix + 'certificateKeyAlias', 'c-cert-alias', t('manager2.ui.config.keyAlias'), 'tomcat'),
        known(prefix + 'certificateKeystoreType', 'c-cert-storetype', t('manager2.ui.config.keystoreType'),
            'certificateKeystoreType', 'BCFKS'),
      ];
    };

    switch (type) {
      case 'service':
        return [name('Catalina2')];
      case 'resource': {
        const jndiType = start('jndiType', 'javax.sql.DataSource');
        // Tomcat makes a user database only when it is told by which class.
        const needsFactory = jndiType === 'org.apache.catalina.UserDatabase';
        const factory = known('factory', 'c-factory', t('manager2.ui.config.factory'), 'factory',
            'org.example.MyFactory', { wide: true, leads: true, resourceType: jndiType,
              required: needsFactory ? t('manager2.ui.config.classMissing') : null });
        const options = factoryOptions(jndiType, factory.value()) || [];
        const byUse = (a, b) => rankOf('resource', a.split(':')[0]) - rankOf('resource', b.split(':')[0]);
        return [
          jndiName(needsFactory ? 'UserDatabase' : 'jdbc/MyDB'),
          known('jndiType', 'c-type', t('manager2.ui.config.typeLabel'), 'type', 'org.example.MyBean',
              { leads: true, required: t('manager2.ui.config.classMissing') }),
          factory,
          ...options.slice().sort(byUse).map((spec) => {
            const [option, kind] = spec.split(':');
            const key = 'params.' + option;
            const id = 'c-param-' + option;
            const place = { more: rankOf('resource', option) === NOT_COMMON };
            if (kind === 'b') return list(key, id, option, yesOrNo().map(orDefault), place);
            const p = { name: option, type: kind === 'i' ? 'int' : kind === 'l' ? 'long' : 'java.lang.String' };
            if (kind) return number(key, id, option, numberOf({ type }, p), place);
            return choicesOf({ type }, p) ? known(key, id, option, option, '', place) : text(key, id, option, '', place);
          }),
          known('auth', 'c-auth', t('manager2.ui.config.auth'), 'auth', '', { more: true }),
        ];
      }
      case 'resourceLink':
        return [
          jndiName('jdbc/MyDB'),
          known('jndiType', 'c-type', t('manager2.ui.config.typeLabel'), 'type', 'org.example.MyBean',
              { required: t('manager2.ui.config.classMissing') }),
          text('global', 'c-global', t('manager2.ui.config.globalJndiName'), 'jdbc/MyGlobalDB'),
          known('factory', 'c-factory', t('manager2.ui.config.factory'), 'factory', 'org.example.MyFactory'),
        ];
      case 'resourceEnvRef':
        return [jndiName('jdbc/MyDB'),
          text('jndiType', 'c-type', t('manager2.ui.config.typeLabel'), 'javax.sql.DataSource')];
      case 'environment':
        return [
          jndiName('maxUploads'),
          known('jndiType', 'c-type', t('manager2.ui.config.typeLabel'), 'type', 'org.example.MyEnum',
              { required: t('manager2.ui.config.classMissing') }),
          text('value', 'c-value', t('manager2.ui.config.valueLabel'), '', { wide: true }),
        ];
      case 'ejb':
        return [
          jndiName('ejb/MyBean'),
          text('jndiType', 'c-type', t('manager2.ui.config.typeHomeInterface'), 'org.example.MyBeanHome'),
          text('link', 'c-link', t('manager2.ui.config.link')),
        ];
      case 'localEjb':
        return [
          jndiName('ejb/MyBean'),
          text('jndiType', 'c-type', t('manager2.ui.config.typeLocalHome'), 'org.example.MyBeanLocalHome'),
          text('local', 'c-local', t('manager2.ui.config.typeLocalInterface')),
          text('link', 'c-link', t('manager2.ui.config.link')),
        ];
      case 'serviceRef':
        return [
          jndiName('service/MyService'),
          text('jndiType', 'c-type', t('manager2.ui.config.typeServiceInterface'), 'org.example.MyService'),
          text('displayname', 'c-displayname', t('manager2.ui.apps.displayName')),
        ];
      case 'host':
        return [
          name('example.com'),
          text('aliases', 'c-aliases', t('manager2.ui.hosts.aliasesLabel'), 'www.example.com'),
          text('appBase', 'c-appbase', t('manager2.ui.hosts.appBase'), 'webapps/example.com', { wide: true }),
        ];
      case 'context':
        return [
          text('path', 'c-path', t('manager2.ui.config.path'), '/myapp'),
          text('displayName', 'c-display', t('manager2.ui.apps.displayName')),
          text('docBase', 'c-docbase', t('manager2.ui.apps.docBase'), t('manager2.ui.config.docBasePlaceholder'),
              { wide: true }),
        ];
      case 'wrapper':
        return [
          name('myservlet'),
          text('servletClass', 'c-servlet', t('manager2.ui.config.servletClass'), 'org.example.MyServlet', { wide: true }),
          text('urlPatterns', 'c-urlpats', t('manager2.ui.config.urlPatterns'), '/hello, /hi', { wide: true }),
        ];
      case 'connector': {
        const protocol = orOther('protocol', 'c-protocol', t('manager2.ui.config.protocol'),
            ['HTTP/1.1', 'AJP/1.3'].map((value) => ({ value, label: value })), 'org.example.MyProtocol',
            { leads: true, required: t('manager2.ui.config.classMissing') });
        const ajp = /ajp/i.test(protocol.value());
        const fields = [protocol, number('port', 'c-port', t('manager2.ui.config.port'),
            { first: ajp ? 8009 : 8081, min: 1, max: 65535 }, { required: t('manager2.ui.config.portMissing') })];
        if (ajp) {
          const secret = text('secret', 'c-secret', t('manager2.ui.config.secret'), '',
              { wide: true, required: t('manager2.ui.config.secretMissing') });
          secret.control.type = 'password';
          secret.control.autocomplete = 'new-password';
          secret.node = el('div', { class: 'with-eye' }, secret.control, eyeFor(secret.control));
          secret.hint = hintFor(secret.control, el('span', { class: 'hint' }, t('manager2.ui.config.secretHint')));
          fields.push(secret);
        }
        return fields;
      }
      case 'executor':
        return [
          name('tomcatThreadPool'),
          number('maxThreads', 'c-maxthreads', t('manager2.ui.config.maxThreads'), { first: 200, min: 1 }),
          number('minSpareThreads', 'c-minspare', t('manager2.ui.config.minSpareThreads'), { first: 25, min: 0 }),
        ];
      case 'alias':
        return [text('alias', 'c-alias', t('manager2.ui.config.alias'), 'www.example.com', { wide: true })];
      case 'sslHostConfig':
        return [text('hostName', 'c-hostname', t('manager2.ui.config.hostName'), '_default_'),
          ...certificate('certificate.')];
      case 'certificate':
        return certificate('');
      case 'preSharedKey':
        return [
          text('identity', 'c-psk-identity', t('manager2.ui.config.pskIdentity'), 'client-identity'),
          list('digest', 'c-psk-digest', t('manager2.ui.config.pskDigest'),
              [{ value: '', label: t('manager2.ui.config.defaultChoice') },
                ...['SHA256', 'SHA384'].map((value) => ({ value, label: value }))]),
          text('key', 'c-psk-key', t('manager2.ui.config.pskKey'), t('manager2.ui.config.pskKeyPlaceholder'),
              { wide: true }),
        ];
      default: {
        if (!classChoices(type, parent.type)) return [];
        const field = className();
        return type === 'valve' ? [field, ...allowed(field.value())] : [field];
      }
    }
  }

  // Assign a value to a (possibly nested) key of the request payload:
  // 'certificate.type' becomes bodyObj.certificate.type.
  function assignField(bodyObj, key, value) {
    const parts = key.split('.');
    let target = bodyObj;
    for (let i = 0; i < parts.length - 1; i++) {
      if (typeof target[parts[i]] !== 'object' || target[parts[i]] === null) {
        target[parts[i]] = {};
      }
      target = target[parts[i]];
    }
    target[parts[parts.length - 1]] = value;
  }

  // ============================ Remove ===============================

  async function removeNode(d) {
    const label = d.name || d.type;
    const ok = await confirm({
      title: said('manager2.ui.config.removeTitle', label),
      message: said('manager2.ui.config.removeMessage', label),
      confirmLabel: t('manager2.ui.common.remove'),
      danger: true,
      requireText: label,
    });
    if (!ok) return;
    try {
      const res = await api('DELETE', '/api/config/child', { id: d.id, confirm: label, ref: d.ref });
      toast(res.message, 'ok');
      selectedId = null;
      selectedDetail = null;
      clear(detailCard);
      renderEmpty();
      // The row of what was removed is gone, and so is the button that removed it: the keyboard goes to the row
      // that it belonged to, where it would otherwise be nowhere on the page.
      if (parents.get(d.id)) focusId = parents.get(d.id);
      await loadTree();
      if (document.activeElement === document.body || document.activeElement === null) {
        const row = rowOf(focusId);
        if (row) row.focus();
      }
    } catch (err) {
      await failed(err);
    }
  }

  function renderEmpty() {
    detailCard.append(el('div', { class: 'empty' },
        el('p', {}, t('manager2.ui.config.selectComponent'))));
  }

  // ============================ Lifecycle =============================

  // The states that count as "running" for a component. A context
  // reports STARTED while it is accepting requests; AVAILABLE is
  // accepted as well (some components report it instead).
  function isRunning(d) {
    return d.state === 'STARTED' || d.state === 'AVAILABLE';
  }

  // The Start / Stop / Restart actions of the detail card, for the
  // components that implement Lifecycle (the node detail reports this as
  // `lifecycle`). Not every change takes effect until the affected
  // component is restarted, so the actions make the restart explicit.
  // Start and Stop are disabled for the components that affect access
  // to this page (`affectsSelf`): stopping them would destroy the admin
  // session mid-request. Restart stays enabled for them: the client's
  // connection may be interrupted during the operation, but the
  // component is running again at the end and the client reconnects.
  // Returned as action descriptors (see ui.js actionMenu): they render
  // inline on wide screens and inside the overflow menu on narrow ones.
  function lifecycleActions(d) {
    if (!d.lifecycle) return [];
    const running = isRunning(d);
    const selfImpact = d.affectsSelf;
    const selfImpactTitle = t('manager2.ui.config.selfImpactTitle');
    return [
      {
        label: t('manager2.ui.common.start'),
        disabled: running || selfImpact,
        title: selfImpact ? selfImpactTitle : t('manager2.ui.common.start'),
        onclick: () => lifecycleOp(d, 'start'),
      },
      {
        label: t('manager2.ui.common.stop'),
        disabled: !running || selfImpact,
        title: selfImpact ? selfImpactTitle : t('manager2.ui.common.stop'),
        onclick: () => lifecycleOp(d, 'stop'),
      },
      {
        label: t('manager2.ui.common.restart'),
        title: t('manager2.ui.config.restartHelp'),
        onclick: () => lifecycleOp(d, 'restart'),
      },
    ];
  }

  async function lifecycleOp(d, op) {
    const label = d.name || d.type;
    let ok;
    if (op === 'start') {
      // Starting a stopped component is safe: no confirmation.
      ok = true;
    } else if (op === 'stop') {
      ok = await confirm({
        title: said('manager2.ui.config.stopTitle', label),
        message: said('manager2.ui.config.stopMessage', label),
        confirmLabel: t('manager2.ui.common.stop'),
        danger: false,
      });
    } else {
      ok = await confirm({
        title: said('manager2.ui.config.restartTitle', label),
        message: d.affectsSelf
            ? said('manager2.ui.config.restartMessageSelf', label)
            : said('manager2.ui.config.restartMessage', label),
        confirmLabel: t('manager2.ui.common.restart'),
        danger: false,
      });
    }
    if (!ok) return;
    let res;
    try {
      res = await api('POST', '/api/config/lifecycle', { id: d.id, op, ref: d.ref });
    } catch (err) {
      // A network-level failure (fetch rejects with a TypeError) means
      // the connection was interrupted mid-operation: what is expected
      // when the component that serves this page itself is restarted.
      // The operation may well have completed server-side; try to
      // reconnect.
      if (err && err.name === 'TypeError') {
        await reconnectAfterLifecycle();
      } else {
        await failed(err);
      }
      return;
    }
    toast(res.message, 'ok');
    await loadTree();
    if (selectedId) {
      selectNode(selectedId);
    } else {
      renderEmpty();
    }
  }

  // The connection was interrupted during a lifecycle operation (the
  // component that serves this page - a service, an engine, the host,
  // the connector or this context - was restarted and its start phase
  // has not necessarily finished yet; the server itself has no Restart,
  // since that would end Tomcat). Wait for the server
  // to come back and reconnect: a read-only API call re-establishes the
  // CSRF token; when the admin session was reset by the restart, api()
  // navigates to the login page, and a successful login returns to this
  // page.
  async function reconnectAfterLifecycle() {
    toast(t('manager2.ui.config.reconnecting'), 'info', 8000);
    for (let attempt = 0; attempt < 10; attempt++) {
      await sleep(1000);
      try {
        await api('GET', '/api/csrf');
        toast(t('manager2.ui.config.reconnected'), 'ok');
        await loadTree();
        if (selectedId) {
          selectNode(selectedId);
        } else {
          renderEmpty();
        }
        return;
      } catch (err) {
        // The server is not back yet: the next attempt asks again. (When the session did not outlive the restart,
        // api() goes to the login page and answers nothing more, so this loop ends there.)
      }
    }
    toast(t('manager2.ui.config.reconnectFailed'), 'error', 10000);
  }

  const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

  // ============================ Misc =================================

  async function reloadAll() {
    await loadTree();
    if (selectedId) {
      selectNode(selectedId);
    } else {
      renderEmpty();
    }
  }

  // The Hosts page leads to a host. Its hosts are those of the engine that this application is in: another service can
  // have a host with the same name.
  function hostNode(name) {
    const hasThisApp = (node) => Boolean(node.self) || (node.children || []).some(hasThisApp);
    const engine = ((treeData && treeData.children) || []).flatMap((service) => service.children || [])
        .find((node) => node.type === 'engine' && hasThisApp(node));
    return engine ? engine.children.find((node) => node.type === 'host' && node.name === name) : null;
  }

  await loadTree();
  const wanted = hostNode(new URLSearchParams(window.location.search).get('host'));
  if (wanted) {
    for (let id = wanted.id; id; id = parents.get(id)) expanded.add(id);
    focusId = wanted.id;
    renderTree(false);
    await selectNode(wanted.id);
  } else {
    renderEmpty();
  }
  return null;
}
