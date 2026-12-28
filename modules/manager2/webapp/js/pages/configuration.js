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
import { el, clear, toast, modal, confirm, actionMenu, labelFor, hintFor, focusPlace,
    focusAgain, stateBadge, closeMenus } from '../ui.js';
import { t, has } from '../i18n.js';
import { shortClassName } from '../format.js';
import { setLeaveGuard } from '../router.js';

// The structural relationships are deliberately kept here, rather than
// inferred from class names. The server remains the final authority; these
// lists only decide which forms the page offers.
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

const NAMING_ENTRY_TYPES = new Set([
  'resource', 'resourceLink', 'resourceEnvRef', 'environment', 'ejb', 'localEjb', 'serviceRef',
]);
const EDITABLE_TYPES = new Set([
  'boolean', 'int', 'long', 'short', 'byte', 'float', 'double', 'java.lang.String', '[Ljava.lang.String;',
]);
const NUMERIC_TYPES = new Set(['int', 'long', 'short', 'byte', 'float', 'double']);
const RISKY_ATTRIBUTES = new Set(['name', 'path', 'defaultHost']);
const REPLACE_TYPES = new Set([
  'manager', 'resources', 'loader', 'cookieProcessor', 'sessionIdGenerator', 'channel', 'membership',
  'sender', 'receiver', 'deployer', 'clusterManager', 'transport',
]);

const BASIC_DATA_SOURCE_FACTORY = 'org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory';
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
    'defaultMaxTotal:i', 'defaultMaxIdle:i', 'defaultMaxWaitMillis:l', ...POOL_FACTORY_OPTIONS,
  ],
  'org.apache.tomcat.dbcp.dbcp2.datasources.SharedPoolDataSourceFactory': [
    'maxTotal:i', ...POOL_FACTORY_OPTIONS,
  ],
};

const CLASS_CHILD_TYPES = new Set([
  'valve', 'listener', 'cluster', 'clusterValve', 'channel', 'membership', 'sender', 'receiver',
  'interceptor', 'deployer', 'clusterManager', 'transport', 'clusterListener', 'realm', 'manager',
  'sessionIdGenerator', 'resources', 'loader', 'cookieProcessor', 'upgradeProtocol',
]);
const REQUIRED_CLASS_TYPES = new Set([
  'valve', 'listener', 'clusterValve', 'interceptor', 'clusterListener', 'realm', 'manager',
  'sessionIdGenerator', 'resources', 'loader', 'cookieProcessor',
]);
const CLASS_DEFAULTS = {
  valve: 'org.apache.catalina.valves.AccessLogValve',
  listener: 'org.apache.catalina.mbeans.GlobalResourcesLifecycleListener',
  cluster: 'org.apache.catalina.ha.tcp.SimpleTcpCluster',
  clusterValve: 'org.apache.catalina.ha.tcp.ReplicationValve',
  channel: 'org.apache.catalina.tribes.group.GroupChannel',
  membership: 'org.apache.catalina.tribes.membership.McastService',
  sender: 'org.apache.catalina.tribes.transport.ReplicationTransmitter',
  receiver: 'org.apache.catalina.tribes.transport.nio.NioReceiver',
  interceptor: 'org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor',
  deployer: 'org.apache.catalina.ha.deploy.FarmWarDeployer',
  clusterManager: 'org.apache.catalina.ha.session.DeltaManager',
  transport: 'org.apache.catalina.tribes.transport.nio.PooledParallelSender',
  clusterListener: 'org.apache.catalina.ha.session.ClusterSessionListener',
  realm: 'org.apache.catalina.realm.UserDatabaseRealm',
  manager: 'org.apache.catalina.session.StandardManager',
  sessionIdGenerator: 'org.apache.catalina.util.StandardSessionIdGenerator',
  resources: 'org.apache.catalina.webresources.StandardRoot',
  loader: 'org.apache.catalina.loader.WebappLoader',
  cookieProcessor: 'org.apache.tomcat.util.http.Rfc6265CookieProcessor',
  upgradeProtocol: 'org.apache.coyote.http2.Http2Protocol',
};

function typeLabel(type) {
  const key = 'manager2.ui.type.' + type;
  return has(key) ? t(key) : type;
}

// Placeholders in messages are rendered as code, never as HTML. This is used
// for the one piece of confirmation text which contains a filename.
function codeNodes(key, codes) {
  const message = t(key);
  const nodes = [];
  const regex = /\{(\d+)\}/g;
  let last = 0;
  let match;
  while ((match = regex.exec(message))) {
    if (match.index > last) nodes.push(document.createTextNode(message.substring(last, match.index)));
    nodes.push(el('code', {}, codes[Number(match[1])]));
    last = regex.lastIndex;
  }
  if (last < message.length) nodes.push(document.createTextNode(message.substring(last)));
  return nodes;
}

function nodePath(id) {
  return id.split('/').map(encodeURIComponent).join('/');
}

function nodeLabel(node) {
  return node.name || node.type;
}

function formatValue(value) {
  if (value === null || value === undefined) return '';
  if (Array.isArray(value)) return value.join(', ');
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function paramSet(property) {
  return property.value !== null && property.value !== undefined && String(property.value) !== '';
}

function listValue(value) {
  return String(value || '').split(',').map((item) => item.trim()).filter(Boolean);
}

// Define a data property even for names such as __proto__. Form field names
// are user input, but they must never alter the prototype of a request object.
function setOwn(target, name, value) {
  Object.defineProperty(target, name, { value, writable: true, enumerable: true, configurable: true });
}

function untouched(value, stored) {
  return (stored === null || stored === undefined)
      && (value === '' || (Array.isArray(value) && value.length === 0));
}

function sameValue(a, b) {
  if (a === b) return true;
  if (a === null || a === undefined || b === null || b === undefined) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    const aa = Array.isArray(a) ? a : [a];
    const bb = Array.isArray(b) ? b : [b];
    return aa.length === bb.length && aa.every((value, index) => String(value) === String(bb[index]));
  }
  return String(a) === String(b);
}

function isRunning(detail) {
  return detail.state === 'STARTED' || detail.state === 'AVAILABLE' || detail.state === 'RUNNABLE';
}

function effectiveFactory(jndiType, factory) {
  if (factory) return factory;
  return jndiType === 'javax.sql.DataSource' ? BASIC_DATA_SOURCE_FACTORY : null;
}

function factoryOptions(jndiType, factory) {
  const effective = effectiveFactory(jndiType, factory);
  if (!effective || !Object.prototype.hasOwnProperty.call(FACTORY_OPTIONS, effective)) return null;
  return FACTORY_OPTIONS[effective];
}

// Form specifications are data, not HTML. The dialog below turns them into
// controls and keeps their references, so re-rendering a factory-dependent
// form cannot accidentally read a control from another dialog.
function textSpec(key, labelKey, placeholder, extra = {}) {
  return { key, labelKey, placeholder, ...extra };
}

function rawSpec(key, label, placeholder = '', extra = {}) {
  return { key, label, placeholder, ...extra };
}

function boolSpec(key, labelKey, checked = false, extra = {}) {
  return { key, labelKey, kind: 'boolean', checked, include: 'auto', ...extra };
}

function rawBoolSpec(key, label, checked = false, extra = {}) {
  return { key, label, kind: 'boolean', checked, include: 'auto', ...extra };
}

function classSpec(type) {
  const defaultClass = Object.prototype.hasOwnProperty.call(CLASS_DEFAULTS, type) ? CLASS_DEFAULTS[type] : '';
  return textSpec('className', 'manager2.ui.config.className', defaultClass, {
    required: REQUIRED_CLASS_TYPES.has(type), span: true,
  });
}

function certificateSpecs(prefix = '') {
  const key = (name) => prefix + name;
  return [
    {
      key: key('type'), labelKey: 'manager2.ui.config.certType', kind: 'select',
      options: [{ value: '', labelKey: 'manager2.ui.config.defaultChoice' }, 'RSA', 'DSA', 'EC', 'MLDSA'],
    },
    textSpec(key('certificateKeystoreFile'), 'manager2.ui.config.keystoreFile', 'conf/keystore.p12', { span: true }),
    textSpec(key('certificateKeystorePassword'), 'manager2.ui.config.keystorePassword', 'changeit', { password: true }),
    textSpec(key('certificateKeyAlias'), 'manager2.ui.config.keyAlias', 'tomcat'),
    textSpec(key('certificateKeystoreType'), 'manager2.ui.config.keystoreType', 'PKCS12'),
    rawSpec(key('certificateKeystorePasswordFile'), 'certificateKeystorePasswordFile'),
    rawSpec(key('certificateKeystoreProvider'), 'certificateKeystoreProvider'),
    rawSpec(key('certificateKeyPassword'), 'certificateKeyPassword', '', { password: true }),
    rawSpec(key('certificateKeyPasswordFile'), 'certificateKeyPasswordFile'),
    rawSpec(key('certificateFile'), 'certificateFile'),
    rawSpec(key('certificateChainFile'), 'certificateChainFile'),
    rawSpec(key('certificateKeyFile'), 'certificateKeyFile'),
  ];
}

function resourceOptionSpecs(context) {
  const options = factoryOptions(context && context.jndiType, context && context.factory);
  if (!options) return [];
  return options.map((spec) => {
    const at = spec.lastIndexOf(':');
    const name = at < 0 ? spec : spec.substring(0, at);
    const kind = at < 0 ? 'text' : spec.substring(at + 1);
    if (kind === 'b') {
      // Factory options are explicit form values. In particular, an
      // unchecked box must send false rather than leave a true factory
      // default in place.
      return { key: 'params.' + name, label: name, kind: 'boolean', checked: false, include: 'always' };
    }
    return {
      key: 'params.' + name, label: name, numeric: kind === 'i' || kind === 'l',
      placeholderKey: kind === 'i' || kind === 'l' ? 'manager2.ui.config.numberPlaceholder' : null,
    };
  });
}

function childSpecs(type, context) {
  switch (type) {
    case 'service':
      return [textSpec('name', 'manager2.ui.config.name', 'Catalina2', { required: true })];
    case 'resource':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'jdbc/MyDB', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLabel', 'javax.sql.DataSource', { required: true }),
        textSpec('factory', 'manager2.ui.config.factory', BASIC_DATA_SOURCE_FACTORY, { span: true }),
        textSpec('auth', 'manager2.ui.config.auth', 'Container'),
        rawBoolSpec('singleton', 'singleton', true),
        rawSpec('closeMethod', 'closeMethod'),
        rawSpec('lookupName', 'lookupName'),
        textSpec('description', 'manager2.ui.col.description', ''),
        ...resourceOptionSpecs(context),
      ];
    case 'resourceLink':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'jdbc/MyDB', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLabel', 'javax.sql.DataSource', { required: true }),
        textSpec('global', 'manager2.ui.config.globalJndiName', 'jdbc/MyGlobalDB', { required: true }),
        textSpec('factory', 'manager2.ui.config.factory', '', { span: true }),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'resourceEnvRef':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'jdbc/MyDB', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLabel', 'javax.sql.DataSource', { required: true }),
        rawBoolSpec('override', 'override', true),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'environment':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'mail/Session', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLabel', 'java.lang.String', { required: true }),
        textSpec('value', 'manager2.ui.config.valueLabel', ''),
        rawBoolSpec('override', 'override', true),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'ejb':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'ejb/MyBean', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeHomeInterface', 'org.example.MyBeanHome', { required: true }),
        textSpec('home', 'manager2.ui.config.typeHomeInterface', 'org.example.MyBeanHome'),
        textSpec('link', 'manager2.ui.config.link', ''),
        rawSpec('remote', 'remote'),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'localEjb':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'ejb/MyBean', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLocalHome', 'org.example.MyBeanLocalHome', { required: true }),
        textSpec('local', 'manager2.ui.config.typeLocalInterface', ''),
        textSpec('home', 'manager2.ui.config.typeHomeInterface', 'org.example.MyBeanHome'),
        textSpec('link', 'manager2.ui.config.link', ''),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'serviceRef':
      return [
        textSpec('name', 'manager2.ui.config.jndiName', 'service/MyService', { required: true }),
        textSpec('jndiType', 'manager2.ui.config.typeLabel', 'org.example.MyService', { required: true }),
        textSpec('interface', 'manager2.ui.config.typeServiceInterface', 'org.example.MyService'),
        textSpec('displayname', 'manager2.ui.apps.displayName', ''),
        rawSpec('wsdlfile', 'wsdlfile'),
        textSpec('description', 'manager2.ui.col.description', ''),
      ];
    case 'host':
      return [
        textSpec('name', 'manager2.ui.config.name', 'example.com', { required: true }),
        textSpec('aliases', 'manager2.ui.hosts.aliasesLabel', 'www.example.com', { list: true }),
        textSpec('appBase', 'manager2.ui.hosts.appBase', 'webapps/example.com', { span: true }),
        boolSpec('autoDeploy', 'manager2.ui.hosts.autoDeploy', true),
        boolSpec('deployOnStartup', 'manager2.ui.hosts.deployOnStartup', true),
        boolSpec('deployXML', 'manager2.ui.hosts.deployXml', true),
        boolSpec('unpackWARs', 'manager2.ui.hosts.unpackWars', true),
        boolSpec('copyXML', 'manager2.ui.hosts.copyXml', false),
      ];
    case 'context':
      return [
        textSpec('path', 'manager2.ui.config.path', '/myapp', { required: true }),
        textSpec('displayName', 'manager2.ui.apps.displayName', ''),
        textSpec('docBase', 'manager2.ui.apps.docBase', t('manager2.ui.config.docBasePlaceholder'), { span: true }),
      ];
    case 'wrapper':
      return [
        textSpec('name', 'manager2.ui.config.name', 'myservlet'),
        textSpec('servletClass', 'manager2.ui.config.servletClass', 'org.example.MyServlet', { required: true, span: true }),
        rawSpec('loadOnStartup', 'loadOnStartup', '0', { numeric: true }),
        textSpec('urlPatterns', 'manager2.ui.config.urlPatterns', '/hello, /hi', { list: true, span: true }),
      ];
    case 'connector':
      return [
        textSpec('protocol', 'manager2.ui.config.protocol', 'HTTP/1.1'),
        textSpec('port', 'manager2.ui.config.port', '8081', { numeric: true, required: true }),
      ];
    case 'executor':
      return [
        textSpec('name', 'manager2.ui.config.name', 'tomcatThreadPool', { required: true }),
        textSpec('maxThreads', 'manager2.ui.config.maxThreads', '150', { numeric: true }),
        textSpec('minSpareThreads', 'manager2.ui.config.minSpareThreads', '4', { numeric: true }),
      ];
    case 'alias':
      return [textSpec('alias', 'manager2.ui.config.alias', 'www.example.com', { required: true })];
    case 'sslHostConfig':
      return [
        textSpec('hostName', 'manager2.ui.config.hostName', '_default_'),
        ...certificateSpecs('certificate.'),
      ];
    case 'certificate':
      return certificateSpecs();
    case 'preSharedKey':
      return [
        textSpec('identity', 'manager2.ui.config.pskIdentity', 'client-identity', { required: true }),
        textSpec('key', 'manager2.ui.config.pskKey', t('manager2.ui.config.pskKeyPlaceholder'), { required: true, span: true }),
        {
          key: 'digest', labelKey: 'manager2.ui.config.pskDigest', kind: 'select',
          options: [{ value: '', labelKey: 'manager2.ui.config.defaultChoice' }, 'SHA256', 'SHA384'],
        },
      ];
    default:
      return CLASS_CHILD_TYPES.has(type) ? [classSpec(type)] : [];
  }
}

export async function configuration(container, params, path, lifecycle) {
  const signal = lifecycle && lifecycle.signal ? lifecycle.signal : null;
  let stopped = false;
  const active = () => !stopped && (!lifecycle || Boolean((typeof lifecycle.active === 'function' ? lifecycle.active() : true)
      && !(signal && signal.aborted)));
  const requestOptions = (timeoutMs) => {
    const options = signal ? { signal } : {};
    if (timeoutMs !== undefined) options.timeoutMs = timeoutMs;
    return options;
  };
  const localCleanups = [];
  const listen = (target, type, callback, options) => {
    if (lifecycle && typeof lifecycle.listen === 'function') {
      lifecycle.listen(target, type, callback, options);
      return;
    }
    target.addEventListener(type, callback, options);
    localCleanups.push(() => target.removeEventListener(type, callback, options));
  };
  const ignoredError = (error) => !active() || Boolean(error && (error.name === 'AbortError' || isAuthError(error)));
  const errorMessage = (error) => error && error.message ? error.message : String(error);

  const view = el('div', { class: 'config-page' },
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.nav.configuration')),
          el('p', {}, t('manager2.ui.config.subtitle')),
          el('span', { class: 'head-spacer' }),
          el('button', { type: 'button', class: 'btn', onclick: reloadAll }, t('manager2.ui.common.reload')),
          el('button', { type: 'button', class: 'btn btn-primary', onclick: saveToServerXml }, t('manager2.ui.config.save'))));
  const treeCard = el('div', { class: 'card config-tree-card' },
      el('div', { class: 'card-title-row' },
          el('h3', { id: 'config-tree-title' }, t('manager2.ui.config.components'))));
  const detailCard = el('div', { class: 'card config-detail-card' });
  const treeWrap = el('div', { class: 'config-tree', 'aria-labelledby': 'config-tree-title' });
  treeCard.append(treeWrap);
  const split = el('div', { class: 'config-split' }, treeCard, detailCard);
  view.append(split);
  container.replaceChildren(view);

  // The tree is a cache of the last complete response. Opening a branch only
  // changes this set; it never causes a request and never destroys the rows
  // on which the keyboard is working.
  let treeData = null;
  let treeInitialized = false;
  let parents = new Map();
  let nodes = new Map();
  const expanded = new Set();
  let focusId = null;
  let treeSequence = 0;

  let selectedId = null;
  let selectedDetail = null;
  let detailSequence = 0;
  let refreshSequence = 0;
  const pending = new Set();
  let reloadPending = false;
  let previewPending = false;
  let storeDialogOpen = false;
  let reconnectPending = false;
  let detailDirty = false;

  lifecycle.listen(detailCard, 'input', (event) => {
    if (event.target && typeof event.target.closest === 'function'
        && event.target.closest('.config-prop')) {
      detailDirty = true;
    }
  });
  const unregisterGuard = setLeaveGuard(() => {
    if (!detailDirty) return true;
    return window.confirm(t('manager2.ui.common.unsavedChanges'));
  });
  lifecycle.onCleanup(unregisterGuard);

  function begin(key) {
    if (!active() || pending.has(key)) return false;
    pending.add(key);
    return true;
  }

  function end(key) {
    pending.delete(key);
  }

  function operationKey(kind, ...parts) {
    return kind + ':' + JSON.stringify(parts);
  }

  function spinner() {
    return el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') });
  }

  function mobileNarrow() {
    return typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 1100px)').matches;
  }

  function mobileBackButton() {
    return el('button', {
      type: 'button', class: 'btn btn-sm config-mobile-back',
      onclick: () => {
        split.classList.remove('mobile-detail');
        const row = rowOf(selectedId) || rowOf(focusId);
        if (row) row.focus({ preventScroll: true });
      },
    }, t('manager2.ui.config.backToComponents'));
  }

  function renderEmpty() {
    clear(detailCard);
    detailCard.append(el('div', { class: 'empty' },
        el('p', {}, t('manager2.ui.config.selectComponent'))));
  }

  function clearSelection() {
    selectedId = null;
    selectedDetail = null;
    detailDirty = false;
    detailSequence++;
    refreshSequence++;
    split.classList.remove('mobile-detail');
    markSelected();
    renderEmpty();
  }

  async function handleError(error) {
    if (ignoredError(error)) return;
    toast(errorMessage(error), 'error');
    if (error && error.code === 'STALE_ID') {
      // A positional id may now denote another component. Do not leave the
      // old detail or old tree on screen after the server has rejected it.
      const restoreFocus = detailCard.contains(document.activeElement);
      clearSelection();
      await loadTree();
      if (restoreFocus && active() && (!document.activeElement || document.activeElement === document.body)) {
        const row = rowOf(focusId);
        if (row) row.focus({ preventScroll: true });
      }
    }
  }

  // ============================ Tree ==================================

  function indexTree(root) {
    parents = new Map();
    nodes = new Map();
    const index = (node, parent) => {
      parents.set(node.id, parent);
      nodes.set(node.id, node);
      (node.children || []).forEach((child) => index(child, node.id));
    };
    index(root, null);
    if (!treeInitialized) {
      expanded.add(root.id);
      focusId = root.id;
      treeInitialized = true;
    } else {
      for (const id of Array.from(expanded)) {
        if (!nodes.has(id)) expanded.delete(id);
      }
    }
    if (!nodes.has(focusId)) focusId = root.id;
  }

  async function loadTree() {
    const mine = ++treeSequence;
    if (!treeData) {
      clear(treeWrap);
      treeWrap.removeAttribute('role');
      treeWrap.append(spinner());
    }
    treeWrap.setAttribute('aria-busy', 'true');
    try {
      const data = await get('/api/config/tree', requestOptions());
      if (!active() || mine !== treeSequence) return false;
      if (!data || !data.tree) throw new Error(t('manager2.ui.common.noData'));
      treeData = data.tree;
      indexTree(treeData);
      renderTree();
      return true;
    } catch (error) {
      if (ignoredError(error) || mine !== treeSequence) return false;
      // Keep a usable cached tree during a refresh failure. On the first
      // load there is no cache, so show the error in the tree card instead.
      if (!treeData) {
        clear(treeWrap);
        treeWrap.removeAttribute('role');
        treeWrap.append(el('div', { class: 'empty' }, errorMessage(error)));
      } else {
        toast(errorMessage(error), 'error');
      }
      return false;
    } finally {
      if (active() && mine === treeSequence) treeWrap.removeAttribute('aria-busy');
    }
  }

  function shown(id) {
    let parent = parents.get(id);
    while (parent) {
      if (!expanded.has(parent)) return false;
      parent = parents.get(parent);
    }
    return true;
  }

  function rows() {
    return Array.from(treeWrap.querySelectorAll('[role="treeitem"]'));
  }

  function rowOf(id) {
    return rows().find((row) => row.dataset.id === id) || null;
  }

  function renderTree(restoreFocus = false) {
    if (!treeData) return;
    // Capture focus at render time, not before the asynchronous tree request.
    restoreFocus = restoreFocus || treeWrap.contains(document.activeElement);
    while (focusId && parents.has(focusId) && !shown(focusId)) focusId = parents.get(focusId);
    if (!focusId || !nodes.has(focusId)) focusId = treeData.id;
    const savedScroll = treeWrap.scrollTop;
    clear(treeWrap);
    treeWrap.setAttribute('role', 'tree');
    treeWrap.append(buildTree(treeData, 0, 1, 1));
    treeWrap.scrollTop = savedScroll;
    if (restoreFocus) {
      const row = rowOf(focusId);
      if (row) row.focus({ preventScroll: true });
    }
  }

  function buildTree(node, depth, position, setsize) {
    const kids = node.children || [];
    const hasKids = kids.length > 0;
    const open = expanded.has(node.id);
    // The treeitem owns both its visual row and its nested group. This keeps
    // the ARIA hierarchy intact instead of leaving treeitems inside generic
    // row wrappers as siblings of the tree.
    const item = el('div', {
      class: 'config-tree-item', role: 'treeitem',
      tabindex: node.id === focusId ? '0' : '-1', 'aria-level': String(depth + 1),
      'aria-posinset': String(position), 'aria-setsize': String(setsize),
      'aria-expanded': hasKids ? String(open) : null, 'aria-selected': String(node.id === selectedId),
      dataset: { id: node.id },
      onclick: (event) => {
        event.stopPropagation();
        selectNode(node.id);
      },
    });
    item.append(el('div', { class: 'config-node', style: 'padding-left:' + (Math.min(depth, 6) * 16 + 4) + 'px' },
        el('button', {
          type: 'button', class: 'config-node-toggle' + (hasKids ? '' : ' leaf'), tabindex: '-1',
          'aria-hidden': 'true', disabled: !hasKids,
          onclick: (event) => {
            event.stopPropagation();
            toggleNode(node.id, !open);
          },
        }, hasKids ? (open ? '▼' : '▶') : ''),
        el('span', { class: 'config-node-label' },
            el('span', { class: 'config-type ' + node.type }, typeLabel(node.type)),
            el('span', { class: 'config-node-name' }, node.name || t('manager2.ui.config.unnamed')),
            node.self ? el('span', { class: 'badge plain badge-spaced' }, t('manager2.ui.config.thisApp')) : '',
            node.state ? el('span', {
              class: 'badge badge-spaced ' + (isRunning(node) ? 'ok' : (node.state === 'FAILED' || node.state === 'ERROR' ? 'danger' : 'stop')),
            }, node.state) : '')));
    if (hasKids && open) {
      const group = el('div', { role: 'group' });
      kids.forEach((child, index) => group.append(buildTree(child, depth + 1, index + 1, kids.length)));
      item.append(group);
    }
    return item;
  }

  function toggleNode(id, open) {
    if (!active()) return;
    if (open) expanded.add(id); else expanded.delete(id);
    focusId = id;
    renderTree(true);
  }

  function markSelected() {
    for (const row of rows()) row.setAttribute('aria-selected', String(row.dataset.id === selectedId));
  }

  listen(treeWrap, 'focusin', (event) => {
    const row = event.target.closest('[role="treeitem"]');
    if (!row || row.dataset.id === focusId) return;
    const previous = rowOf(focusId);
    if (previous) previous.setAttribute('tabindex', '-1');
    row.setAttribute('tabindex', '0');
    focusId = row.dataset.id;
  });

  listen(treeWrap, 'keydown', (event) => {
    const row = event.target.closest('[role="treeitem"]');
    if (!row || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    const all = rows();
    const at = all.indexOf(row);
    const id = row.dataset.id;
    const open = row.getAttribute('aria-expanded');
    let target = null;
    switch (event.key) {
      case 'ArrowDown': target = all[at + 1]; break;
      case 'ArrowUp': target = all[at - 1]; break;
      case 'Home': target = all[0]; break;
      case 'End': target = all[all.length - 1]; break;
      case 'ArrowRight':
        if (open === 'false') toggleNode(id, true);
        else if (open === 'true') target = all[at + 1];
        break;
      case 'ArrowLeft':
        if (open === 'true') toggleNode(id, false);
        else target = rowOf(parents.get(id));
        break;
      case 'Enter':
      case ' ':
        selectNode(id);
        break;
      default:
        return;
    }
    event.preventDefault();
    if (target) target.focus();
  });

  // ============================ Detail =================================

  async function selectNode(id) {
    if (!active() || !id) return;
    const same = id === selectedId;
    const place = same ? focusPlace(detailCard) : null;
    const fromDetail = detailCard.contains(document.activeElement);
    const narrow = mobileNarrow();
    selectedId = id;
    selectedDetail = null;
    detailDirty = false;
    if (nodes.has(id) && shown(id)) focusId = id;
    if (narrow) split.classList.add('mobile-detail');
    markSelected();
    const mine = ++detailSequence;
    clear(detailCard);
    detailCard.append(mobileBackButton(), spinner());
    try {
      const data = await get('/api/config/node/' + nodePath(id), requestOptions());
      if (!active() || mine !== detailSequence || selectedId !== id) return;
      if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error(t('manager2.ui.common.noData'));
      selectedDetail = data;
      renderDetail();
      if (!focusAgain(detailCard, place) && (fromDetail || split.classList.contains('mobile-detail'))
          && (!document.activeElement || document.activeElement === document.body)) {
        const row = rowOf(id) || rowOf(focusId);
        if (row && !split.classList.contains('mobile-detail')) row.focus({ preventScroll: true });
      }
      if (split.classList.contains('mobile-detail') && !detailCard.contains(document.activeElement)) {
        const back = detailCard.querySelector('.config-mobile-back');
        if (back) back.focus({ preventScroll: true });
      }
    } catch (error) {
      if (!active() || mine !== detailSequence || selectedId !== id || ignoredError(error)) return;
      if (error && error.code === 'STALE_ID') {
        await handleError(error);
        return;
      }
      selectedDetail = null;
      clear(detailCard);
      detailCard.append(mobileBackButton(),
          el('div', { class: 'empty' }, errorMessage(error)));
      if (split.classList.contains('mobile-detail') && !detailCard.contains(document.activeElement)) {
        const back = detailCard.querySelector('.config-mobile-back');
        if (back) back.focus({ preventScroll: true });
      }
    }
  }

  function addableTypes(node) {
    const types = (Object.prototype.hasOwnProperty.call(CHILD_TYPES, node.type) ? CHILD_TYPES[node.type] : []).slice();
    if (node.type === 'realm' && node.acceptsSubRealm) types.push('realm');
    if (node.type === 'namingResources' && node.global) {
      const at = types.indexOf('resourceLink');
      if (at >= 0) types.splice(at, 1);
    }
    if (node.acceptsListener) types.push('listener');
    return Array.from(new Set(types));
  }

  function addable(node) {
    return addableTypes(node).length > 0;
  }

  function renderDetail() {
    const detail = selectedDetail;
    if (!detail || !active()) return;
    closeMenus();
    detailDirty = false;
    clear(detailCard);
    detailCard.append(mobileBackButton());
    const actions = [];
    if (addable(detail)) actions.push({ label: t('manager2.ui.config.addChild'), onclick: () => addChildModal(detail) });
    if (detail.type !== 'server') {
      actions.push({
        label: t('manager2.ui.common.remove'), class: 'btn-danger', disabled: detail.self,
        title: detail.self ? t('manager2.ui.config.cannotRemoveSelf') : t('manager2.ui.common.remove'),
        onclick: () => removeNode(detail),
      });
    }
    actions.push(...lifecycleActions(detail));
    detailCard.append(el('div', { class: 'card-title-row' },
        el('div', { class: 'config-detail-title' },
            el('span', { class: 'config-type ' + detail.type }, typeLabel(detail.type)),
            el('h3', {}, detail.name || t('manager2.ui.config.unnamed')),
            detail.self ? el('span', { class: 'badge plain' }, t('manager2.ui.config.thisApp')) : '',
            detail.state ? stateBadge(detail.state) : ''),
        actionMenu(actions)));
    if (detail.className) {
      detailCard.append(el('p', { class: 'config-class' },
          el('code', { title: detail.className }, detail.className)));
    }

    const properties = Array.isArray(detail.properties) ? detail.properties : [];
    const naming = NAMING_ENTRY_TYPES.has(detail.type);
    if (properties.length || naming) {
      const heading = el('div', { class: 'config-section-head' },
          el('h4', {}, t('manager2.ui.config.properties')),
          naming ? el('button', {
            type: 'button', class: 'btn btn-sm', onclick: () => paramForm(heading, detail),
          }, t('manager2.ui.config.addParameter')) : null);
      const body = properties.length
          ? el('div', { class: 'config-props' }, properties.map((property) => propRow(detail, property)))
          : el('p', { class: 'muted' }, t('manager2.ui.config.noParameters'));
      detailCard.append(heading, body);
    } else {
      detailCard.append(el('p', { class: 'muted' }, t(detail.type === 'alias'
          ? 'manager2.ui.config.aliasNote' : 'manager2.ui.config.noProperties')));
    }

    const kids = detail.children || [];
    if (kids.length) {
      detailCard.append(el('h4', {}, t('manager2.ui.config.children')),
          el('div', { class: 'config-children' }, kids.map((child) => el('button', {
            type: 'button', class: 'config-child-chip', onclick: () => selectNode(child.id),
          }, typeLabel(child.type) + ': ' + (child.name || t('manager2.ui.config.unnamed'))))));
    }
  }

  function propRow(node, property) {
    const description = property.description
        ? el('span', { class: 'config-prop-desc', title: property.description }, property.description) : null;
    const label = el('label', { class: 'config-prop-name' }, property.name,
        property.param ? el('span', { class: 'config-param-hint' }, t('manager2.ui.config.parameter')) : '',
        description);
    const editable = property.writable && EDITABLE_TYPES.has(property.type);
    if (!editable) {
      return el('div', { class: 'config-prop readonly' }, label,
          el('span', { class: 'config-prop-value muted' }, formatValue(property.value)));
    }
    const input = buildInput(property);
    input.dataset.name = property.name;
    input.setAttribute('aria-label', property.name);
    if (description) hintFor(input, description);
    const edit = el('div', { class: 'config-prop-edit' }, input,
        el('button', {
          type: 'button', class: 'btn btn-sm', onclick: () => applyProperty(node, property, input),
        }, t('manager2.ui.common.apply')));
    if (property.param) {
      if (paramSet(property)) {
        edit.append(el('button', {
          type: 'button', class: 'btn btn-sm btn-danger', title: t('manager2.ui.config.removeParameter'),
          onclick: () => removeParameter(node, property),
        }, t('manager2.ui.common.remove')));
      } else {
        edit.append(el('span', { class: 'config-param-hint' }, t('manager2.ui.config.notSet')));
      }
    }
    return el('div', { class: 'config-prop' }, label, edit);
  }

  function buildInput(property) {
    if (property.type === 'boolean') {
      const box = el('input', { type: 'checkbox', class: 'config-check' });
      box.checked = property.param
          ? (property.value === true || property.value === 'true')
          : (property.value === true || property.value === 'true');
      return box;
    }
    if (NUMERIC_TYPES.has(property.type)) {
      return el('input', {
        type: 'text', inputmode: property.type === 'float' || property.type === 'double' ? 'decimal' : 'numeric',
        value: property.value == null ? '' : String(property.value), class: 'config-input num',
      });
    }
    if (property.type === '[Ljava.lang.String;') {
      const values = Array.isArray(property.value) ? property.value
          : (property.value == null ? [] : [property.value]);
      return el('input', {
        type: 'text', value: values.join(', '), class: 'config-input',
        placeholder: t('manager2.ui.config.commaSeparated'),
      });
    }
    return el('input', {
      type: 'text', value: property.value == null ? '' : String(property.value), class: 'config-input',
    });
  }

  function readInput(input, property) {
    if (property.type === 'boolean') return input.checked;
    if (NUMERIC_TYPES.has(property.type)) return input.value.trim();
    if (property.type === '[Ljava.lang.String;') return listValue(input.value);
    return input.value;
  }

  async function updateAttribute(node, name, value) {
    const change = { id: node.id, name, value, ref: node.ref };
    if (RISKY_ATTRIBUTES.has(name)) {
      const label = nodeLabel(node);
      const ok = await confirm({
        title: t('manager2.ui.config.changeTitle', name),
        message: t('manager2.ui.config.changeMessage', name, node.name || typeLabel(node.type)),
        confirmLabel: t('manager2.ui.config.change'), danger: true, requireText: label,
      });
      if (!ok || !active()) return null;
      change.confirm = label;
    }
    return api('POST', '/api/config/attribute', change, requestOptions());
  }

  async function applyProperty(node, property, input) {
    const value = readInput(input, property);
    const noOp = property.param && property.type === 'boolean'
        ? Boolean(value) === (property.value === true || property.value === 'true')
        : sameValue(value, property.value) || untouched(value, property.value);
    if (noOp) {
      toast(t('manager2.ui.config.noChanges'), 'info');
      return;
    }
    const key = operationKey('attribute', node.id, property.name);
    if (!begin(key)) return;
    try {
      const result = await updateAttribute(node, property.name, value);
      if (!result || !active()) return;
      toast(result.message, 'ok');
      await refresh(node.id);
    } catch (error) {
      await handleError(error);
    } finally {
      end(key);
    }
  }

  function paramForm(heading, node) {
    if (!active()) return;
    const existing = heading.parentElement.querySelector('.config-param-form');
    if (existing) {
      existing.remove();
      return;
    }
    const nameInput = el('input', {
      type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.paramNamePlaceholder'),
      'aria-label': t('manager2.ui.config.paramNamePlaceholder'),
    });
    const valueInput = el('input', {
      type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.valuePlaceholder'),
      'aria-label': t('manager2.ui.config.valuePlaceholder'),
    });
    const form = el('div', { class: 'config-param-form' }, nameInput, valueInput,
        el('button', {
          type: 'button', class: 'btn btn-sm btn-primary',
          onclick: () => addParameter(node, nameInput.value.trim(), valueInput.value),
        }, t('manager2.ui.common.add')),
        el('button', { type: 'button', class: 'btn btn-sm', onclick: () => form.remove() }, t('manager2.ui.common.cancel')));
    heading.after(form);
    nameInput.focus();
  }

  async function addParameter(node, name, value) {
    if (!name) {
      toast(t('manager2.ui.config.paramNameRequired'), 'error');
      return;
    }
    const key = operationKey('attribute', node.id, name);
    if (!begin(key)) return;
    try {
      const result = await updateAttribute(node, name, value);
      if (!result || !active()) return;
      toast(result.message, 'ok');
      await refresh(node.id);
    } catch (error) {
      await handleError(error);
    } finally {
      end(key);
    }
  }

  async function removeParameter(node, property) {
    if (!paramSet(property)) {
      toast(t('manager2.ui.config.paramNotSet'), 'info');
      return;
    }
    const key = operationKey('attribute', node.id, property.name);
    if (!begin(key)) return;
    try {
      const result = await updateAttribute(node, property.name, '');
      if (!result || !active()) return;
      toast(result.message, 'ok');
      await refresh(node.id);
    } catch (error) {
      await handleError(error);
    } finally {
      end(key);
    }
  }

  // ============================ Add child ==============================

  function addChildModal(parent) {
    const types = addableTypes(parent);
    if (!types.length || !active()) return;
    const typeSelect = el('select', { class: 'config-input' },
        types.map((type) => el('option', { value: type }, typeLabel(type))));
    const fieldsWrap = el('div', { class: 'form-grid' });
    const extraWrap = el('div', {});
    const noteWrap = el('div', {});
    let controls = new Map();
    let extraRows = [];
    let extraKind = null;
    let submitting = false;

    function currentContext() {
      if (typeSelect.value !== 'resource') return {};
      const jndiType = controls.get('jndiType');
      const factory = controls.get('factory');
      return {
        // The placeholders describe the usual data-source form. Use the
        // same defaults for the initial option set, before those controls
        // have been created; an explicitly cleared factory still uses the
        // server's default dispatch in effectiveFactory().
        jndiType: jndiType ? jndiType.control.value.trim() : 'javax.sql.DataSource',
        factory: factory ? factory.control.value.trim() : BASIC_DATA_SOURCE_FACTORY,
      };
    }

    function resolvedLabel(spec) {
      return spec.labelKey ? t(spec.labelKey) : spec.label;
    }

    function resolvedPlaceholder(spec) {
      return spec.placeholderKey ? t(spec.placeholderKey) : (spec.placeholder || '');
    }

    function makeControl(spec) {
      let control;
      if (spec.kind === 'boolean') {
        control = el('input', { type: 'checkbox', class: 'config-check', checked: spec.checked === true });
      } else if (spec.kind === 'select') {
        control = el('select', { class: 'config-input' }, spec.options.map((option) => {
          if (typeof option === 'string') return el('option', { value: option }, option);
          return el('option', { value: option.value }, option.labelKey ? t(option.labelKey) : option.label);
        }));
        if (spec.value !== undefined) control.value = spec.value;
      } else {
        control = el('input', {
          type: spec.password ? 'password' : 'text', class: 'config-input',
          placeholder: resolvedPlaceholder(spec), inputmode: spec.numeric ? 'numeric' : null,
          value: spec.value, required: spec.required || null,
        });
        if (spec.list && !resolvedPlaceholder(spec)) control.placeholder = t('manager2.ui.config.commaSeparated');
      }
      control.dataset.field = spec.key;
      return control;
    }

    function fieldWrapper(spec, control) {
      const wrapper = el('div', { class: 'field' + (spec.span ? ' span-2' : '') },
          labelFor(control, resolvedLabel(spec)), control);
      if (spec.hintKey) {
        const hint = el('span', { class: 'hint' }, t(spec.hintKey));
        hintFor(control, hint);
        wrapper.append(hint);
      }
      return wrapper;
    }

    function captureControls() {
      const values = new Map();
      for (const [key, entry] of controls) {
        values.set(key, entry.control.type === 'checkbox' ? entry.control.checked : entry.control.value);
      }
      return values;
    }

    function renderNotes() {
      clear(noteWrap);
      const type = typeSelect.value;
      if (REPLACE_TYPES.has(type)) {
        const current = (parent.children || []).find((child) => child.type === type);
        if (current) {
          noteWrap.append(el('p', { class: 'muted' }, t('manager2.ui.config.replaceNote',
              typeLabel(type), current.name || shortClassName(current.className))));
        }
      }
      if (type === 'resource') noteWrap.append(el('p', { class: 'muted' }, t('manager2.ui.config.factoryOptionsNote')));
      if (type === 'upgradeProtocol') noteWrap.append(el('p', { class: 'muted' }, t('manager2.ui.config.upgradeProtocolNote')));
    }

    function makeKeyValueEditor(kind) {
      const rows = [];
      const list = el('div', {});
      const add = el('button', {
        type: 'button', class: 'btn btn-sm',
        onclick: () => addRow(),
      }, kind === 'params' ? t('manager2.ui.config.addParameter') : t('manager2.ui.common.add'));
      function addRow() {
        const name = el('input', {
          type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.paramNamePlaceholder'),
          'aria-label': t('manager2.ui.config.paramNamePlaceholder'),
        });
        const value = el('input', {
          type: 'text', class: 'config-input', placeholder: t('manager2.ui.config.valuePlaceholder'),
          'aria-label': t('manager2.ui.config.valuePlaceholder'),
        });
        const row = { name, value };
        row.node = el('div', { class: 'config-param-form' }, name, value,
            el('button', {
              type: 'button', class: 'btn btn-sm btn-danger', title: t('manager2.ui.config.removeParameter'),
              onclick: () => {
                const at = rows.indexOf(row);
                if (at >= 0) rows.splice(at, 1);
                row.node.remove();
              },
            }, t('manager2.ui.common.remove')));
        rows.push(row);
        list.append(row.node);
        name.focus();
      }
      list.append(el('div', { class: 'config-section-head' },
          el('h4', {}, kind === 'params' ? t('manager2.ui.config.properties') : 'attributes'), add));
      addRow();
      return { node: el('div', {}, list), rows };
    }

    function renderExtras() {
      clear(extraWrap);
      extraRows = [];
      extraKind = NAMING_ENTRY_TYPES.has(typeSelect.value) ? 'params'
          : (typeSelect.value === 'valve' ? 'attributes' : null);
      if (!extraKind) return;
      const editor = makeKeyValueEditor(extraKind);
      extraRows = editor.rows;
      extraWrap.append(editor.node);
    }

    function renderFields(rebuildExtras = false) {
      const previous = captureControls();
      const context = currentContext();
      controls = new Map();
      clear(fieldsWrap);
      for (const spec of childSpecs(typeSelect.value, context)) {
        const control = makeControl(spec);
        controls.set(spec.key, { control, spec });
        fieldsWrap.append(fieldWrapper(spec, control));
      }
      for (const [key, value] of previous) {
        const entry = controls.get(key);
        if (!entry) continue;
        if (entry.control.type === 'checkbox') entry.control.checked = value;
        else entry.control.value = value;
      }
      renderNotes();
      if (rebuildExtras) renderExtras();
    }

    typeSelect.addEventListener('change', () => renderFields(true));
    fieldsWrap.addEventListener('change', (event) => {
      if (typeSelect.value !== 'resource') return;
      const jndiType = controls.get('jndiType');
      const factory = controls.get('factory');
      if (event.target === (jndiType && jndiType.control) || event.target === (factory && factory.control)) {
        renderFields(false);
      }
    });
    renderFields(true);

    function assignPath(target, path, value) {
      const parts = path.split('.');
      let cursor = target;
      for (let index = 0; index < parts.length - 1; index++) {
        const part = parts[index];
        // All paths in the form specifications are fixed. Keeping this guard
        // here also makes the helper safe if a specification is extended.
        if (part === '__proto__' || part === 'prototype' || part === 'constructor') return;
        if (!cursor[part] || typeof cursor[part] !== 'object') cursor[part] = {};
        cursor = cursor[part];
      }
      const last = parts[parts.length - 1];
      if (last === '__proto__' || last === 'prototype' || last === 'constructor') return;
      cursor[last] = value;
    }

    function readRows() {
      const values = {};
      for (const row of extraRows) {
        const name = row.name.value.trim();
        if (name) setOwn(values, name, row.value.value);
      }
      return values;
    }

    function childBody() {
      const type = typeSelect.value;
      const body = { parent: parent.id, type, parentRef: parent.ref };
      for (const [key, entry] of controls) {
        const spec = entry.spec;
        const control = entry.control;
        let value;
        if (spec.kind === 'boolean') {
          if (spec.include === 'always') value = control.checked;
          else if (spec.include === 'auto') {
            // Optional boolean fields keep the old, minimal payload until the
            // user actually changes the default. Changing them in either
            // direction is still possible.
            if (control.checked === spec.checked) continue;
            value = control.checked;
          } else if (control.checked) value = true;
          else continue;
        } else if (spec.list) {
          value = listValue(control.value);
          if (!value.length) continue;
        } else {
          value = control.value.trim();
          // An empty select is the server's default certificate/digest. For
          // a standalone certificate the initial body type is "certificate",
          // which is exactly the server's way of requesting that default.
          if (value === '') continue;
        }
        assignPath(body, key, value);
      }
      if (extraKind) {
        const values = readRows();
        if (Object.keys(values).length) {
          const target = Object.prototype.hasOwnProperty.call(body, extraKind) && body[extraKind]
              ? body[extraKind] : (body[extraKind] = {});
          // Factory-option fields and the free-form editor share `params`.
          // Merge them instead of letting the latter erase the former.
          for (const [name, value] of Object.entries(values)) setOwn(target, name, value);
        }
      }
      return body;
    }

    modal({
      title: t('manager2.ui.config.addChildTitle', typeLabel(parent.type)),
      content: el('div', {},
          el('div', { class: 'field' }, labelFor(typeSelect, t('manager2.ui.config.componentType')), typeSelect),
          fieldsWrap, extraWrap, noteWrap),
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.common.add'), class: 'btn-primary',
          onClick: async (close) => {
            if (submitting) return;
            const key = operationKey('child', parent.id, typeSelect.value);
            if (!begin(key)) return;
            submitting = true;
            try {
              const result = await api('POST', '/api/config/child', childBody(), requestOptions());
              if (!active()) return;
              toast(result.message, 'ok');
              close();
              await refresh(parent.id);
            } catch (error) {
              if (error && error.code === 'STALE_ID') close();
              await handleError(error);
            } finally {
              submitting = false;
              end(key);
            }
          },
        },
      ],
    });
  }

  // ============================ Remove =================================

  async function removeNode(detail) {
    if (detail.self) return;
    const key = operationKey('remove', detail.id);
    if (!begin(key)) return;
    try {
      const label = nodeLabel(detail);
      const ok = await confirm({
        title: t('manager2.ui.config.removeTitle', typeLabel(detail.type)),
        message: t('manager2.ui.config.removeMessage', label),
        confirmLabel: t('manager2.ui.common.remove'), danger: true, requireText: label,
      });
      if (!ok || !active()) return;
      const result = await api('DELETE', '/api/config/child', { id: detail.id, confirm: label, ref: detail.ref }, requestOptions());
      if (!active()) return;
      toast(result.message, 'ok');
      const parent = parents.get(detail.id);
      if (parent) focusId = parent;
      clearSelection();
      await loadTree();
      if (active() && (!document.activeElement || document.activeElement === document.body)) {
        const row = rowOf(focusId);
        if (row) row.focus({ preventScroll: true });
      }
    } catch (error) {
      await handleError(error);
    } finally {
      end(key);
    }
  }

  // ============================ Lifecycle ==============================

  function lifecycleActions(detail) {
    if (!detail.lifecycle) return [];
    const running = isRunning(detail);
    const selfImpact = detail.affectsSelf;
    const selfImpactTitle = t('manager2.ui.config.selfImpactTitle');
    return [
      {
        label: t('manager2.ui.common.start'), disabled: running || selfImpact,
        title: selfImpact ? selfImpactTitle : t('manager2.ui.common.start'),
        onclick: () => lifecycleOp(detail, 'start'),
      },
      {
        label: t('manager2.ui.common.stop'), disabled: !running || selfImpact,
        title: selfImpact ? selfImpactTitle : t('manager2.ui.common.stop'),
        onclick: () => lifecycleOp(detail, 'stop'),
      },
      {
        label: t('manager2.ui.common.restart'), title: t('manager2.ui.config.restartHelp'),
        onclick: () => lifecycleOp(detail, 'restart'),
      },
    ];
  }

  async function lifecycleOp(detail, operation) {
    if (detail.affectsSelf && operation !== 'restart') return;
    if ((operation === 'start' && isRunning(detail)) || (operation === 'stop' && !isRunning(detail))) return;
    const key = operationKey('lifecycle', detail.id);
    if (!begin(key)) return;
    try {
      const label = nodeLabel(detail);
      let ok = true;
      if (operation === 'stop') {
        ok = await confirm({
          title: t('manager2.ui.config.stopTitle', typeLabel(detail.type)),
          message: t('manager2.ui.config.stopMessage', label),
          confirmLabel: t('manager2.ui.common.stop'), danger: false,
        });
      } else if (operation === 'restart') {
        ok = await confirm({
          title: t('manager2.ui.config.restartTitle', typeLabel(detail.type)),
          message: detail.affectsSelf
              ? t('manager2.ui.config.restartMessageSelf', label)
              : t('manager2.ui.config.restartMessage', label),
          confirmLabel: t('manager2.ui.common.restart'), danger: true, requireText: label,
        });
      }
      if (!ok || !active()) return;
      let result;
      try {
        result = await api('POST', '/api/config/lifecycle', { id: detail.id, op: operation, ref: detail.ref },
            requestOptions(120000));
      } catch (error) {
        // A failed fetch or a timeout can mean that the component serving this
        // page was restarted and the response never arrived. The operation may
        // still have completed, so reconnect instead of reporting a failure.
        if (error && (error.name === 'TypeError' || error.code === 'TIMEOUT')) {
          await reconnectAfterLifecycle();
        } else {
          await handleError(error);
        }
        return;
      }
      if (!active()) return;
      toast(result.message, 'ok');
      await refresh(detail.id);
    } catch (error) {
      await handleError(error);
    } finally {
      end(key);
    }
  }

  function pause(milliseconds) {
    return new Promise((resolve) => {
      if (!active()) {
        resolve(false);
        return;
      }
      let finished = false;
      let timer;
      let unregister = () => {};
      const finish = (value) => {
        if (finished) return;
        finished = true;
        clearTimeout(timer);
        unregister();
        if (signal) signal.removeEventListener('abort', aborted);
        resolve(value && active());
      };
      const aborted = () => finish(false);
      timer = setTimeout(() => finish(true), milliseconds);
      if (signal) signal.addEventListener('abort', aborted, { once: true });
      if (lifecycle && typeof lifecycle.onCleanup === 'function') unregister = lifecycle.onCleanup(() => finish(false));
    });
  }

  async function reconnectAfterLifecycle() {
    if (reconnectPending || !active()) return;
    reconnectPending = true;
    toast(t('manager2.ui.config.reconnecting'), 'info', 8000);
    try {
      for (let attempt = 0; attempt < 10; attempt++) {
        if (!await pause(1000) || !active()) return;
        try {
          await get('/api/csrf', requestOptions(5000));
          if (!active()) return;
          toast(t('manager2.ui.config.reconnected'), 'ok');
          await refresh(selectedId);
          return;
        } catch (error) {
          if (ignoredError(error)) return;
          // The server is not back yet. The next read also refreshes the CSRF
          // token, and the API client handles an expired admin session.
        }
      }
      if (active()) toast(t('manager2.ui.config.reconnectFailed'), 'error', 10000);
    } finally {
      reconnectPending = false;
    }
  }

  // ============================ Store preview/save =====================

  function invalidText(input) {
    input.setAttribute('aria-invalid', 'true');
    input.addEventListener('input', () => input.removeAttribute('aria-invalid'), { once: true });
    input.focus();
  }

  async function saveToServerXml() {
    if (storeDialogOpen || previewPending || !active()) return;
    previewPending = true;
    let data;
    try {
      data = await get('/api/config/store/preview', requestOptions());
      if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error(t('manager2.ui.common.noData'));
    } catch (error) {
      await handleError(error);
      return;
    } finally {
      previewPending = false;
    }
    if (!active() || storeDialogOpen) return;
    storeDialogOpen = true;
    const xml = data.xml || '';
    const files = Array.isArray(data.files) ? data.files : [];
    const input = el('input', { type: 'text', autocomplete: 'off', placeholder: 'server.xml', class: 'config-input' });
    const body = el('div', {},
        el('p', { class: 'config-store-text' }, t('manager2.ui.config.storeWarning')));
    if (files.length) {
      body.append(el('p', { class: 'config-store-files' }, t('manager2.ui.config.storeFiles')),
          el('ul', { class: 'config-file-list' }, files.map((file) => el('li', {}, el('code', {}, file)))));
    }
    body.append(el('div', { class: 'field config-store-field' },
        labelFor(input, ...codeNodes('manager2.ui.confirm.typeToConfirm', ['server.xml'])), input),
        el('pre', { class: 'config-xml' }, xml));
    if (data.restartsManager) {
      body.append(el('div', { class: 'config-store-warning' },
          el('strong', {}, t('manager2.ui.config.warning')), ' ', t('manager2.ui.config.storeManagerWarning')));
    }
    modal({
      title: t('manager2.ui.config.save'), wide: true, content: body,
      onClose: () => { storeDialogOpen = false; },
      actions: [
        { label: t('manager2.ui.common.cancel') },
        {
          label: t('manager2.ui.common.save'), class: 'btn-primary',
          onClick: async (close) => {
            if (input.value.trim() !== 'server.xml') {
              invalidText(input);
              return;
            }
            if (!begin('store-save')) return;
            try {
              const result = await api('POST', '/api/config/store', {}, requestOptions(120000));
              if (!active()) return;
              toast(result.message, 'ok');
              close();
              if (data.restartsManager) await reconnectAfterLifecycle();
              else await refresh(selectedId);
            } catch (error) {
              if (data.restartsManager && error
                  && (error.name === 'TypeError' || error.code === 'TIMEOUT')) {
                await reconnectAfterLifecycle();
              } else {
                await handleError(error);
              }
            } finally {
              end('store-save');
            }
          },
        },
      ],
    });
  }

  // ============================ Refresh ================================

  async function refresh(preferredId = null) {
    const mine = ++refreshSequence;
    const before = selectedId;
    // Invalidate detail responses from before the refresh immediately. The
    // current detail stays visible while the tree is reloaded, and is then
    // refreshed even when the tree request itself fails.
    detailSequence++;
    const loaded = await loadTree();
    if (!active() || mine !== refreshSequence) return;
    const target = selectedId === before ? (preferredId || before) : selectedId;
    if (!loaded) {
      // A tree refresh failure must not leave a just-submitted parameter or
      // property form in place. Refresh the detail independently as well.
      if (target) await selectNode(target);
      else renderEmpty();
      return;
    }
    if (target && nodes.has(target)) {
      await selectNode(target);
    } else if (target) {
      if (parents.get(target)) focusId = parents.get(target);
      clearSelection();
      if (active() && (!document.activeElement || document.activeElement === document.body)) {
        const row = rowOf(focusId);
        if (row) row.focus({ preventScroll: true });
      }
    } else {
      renderEmpty();
    }
  }

  async function reloadAll() {
    if (reloadPending || !active()) return;
    reloadPending = true;
    try {
      await refresh();
    } catch (error) {
      await handleError(error);
    } finally {
      reloadPending = false;
    }
  }

  lifecycle.listen(document, 'visibilitychange', () => {
    // Do not replace an in-progress property edit when the user returns to
    // the tab; polling/reload can wait until the draft is applied or dropped.
    if (!document.hidden && !detailDirty) reloadAll();
  });

  renderEmpty();
  await loadTree();
  if (!active()) return null;
  return () => {
    stopped = true;
    detailSequence++;
    refreshSequence++;
    treeSequence++;
    unregisterGuard();
    for (const cleanup of localCleanups.splice(0)) cleanup();
  };
}
