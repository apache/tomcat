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

import { t } from '../i18n.js';

// Which settings of a component the Configuration page shows first, how it groups the others, and which settings have a
// fixed list of values. A component that is not named here has all its settings in one list, in the order the server
// sends them.

// By the class of the component (without its package), or else by its type.
const LAYOUTS = {
  connector: {
    common: ['port', 'address', 'maxThreads', 'connectionTimeout', 'maxPostSize', 'redirectPort', 'URIEncoding'],
    groups: {
      'manager2.ui.config.group.connections': ['acceptCount', 'maxConnections', 'minSpareThreads', 'keepAliveTimeout',
        'maxKeepAliveRequests', 'threadPriority', 'processorCache', 'connectionLinger', 'tcpNoDelay'],
      'manager2.ui.config.group.limits': ['maxParameterCount', 'maxHeaderCount', 'maxSwallowSize', 'maxSavePostSize',
        'maxLocaleCount'],
      'manager2.ui.config.group.proxy': ['proxyName', 'proxyPort', 'scheme', 'secure'],
    },
  },
  host: {
    common: ['appBase', 'autoDeploy', 'deployOnStartup', 'unpackWARs', 'undeployOldVersions'],
    groups: {
      'manager2.ui.config.group.deployment': ['deployIgnore', 'deployXML', 'copyXML', 'xmlBase', 'legacyAppBase',
        'createDirs', 'workDir'],
    },
  },
  context: {
    common: ['docBase', 'sessionTimeout', 'reloadable', 'crossContext', 'useHttpOnly'],
    groups: {
      'manager2.ui.config.group.cookies': ['cookies', 'sessionCookieName', 'sessionCookiePath', 'sessionCookieDomain'],
      'manager2.ui.config.group.files': ['unpackWAR', 'workDir', 'antiResourceLocking', 'altDDName', 'defaultWebXml',
        'defaultContextXml', 'override'],
      'manager2.ui.config.group.redirects': ['mapperContextRootRedirectEnabled', 'mapperDirectoryRedirectEnabled',
        'useRelativeRedirects'],
      'manager2.ui.config.group.cleanup': ['unloadDelay', 'clearReferencesStopThreads',
        'clearReferencesStopTimerThreads', 'clearReferencesThreadLocals', 'clearReferencesRmiTargets',
        'renewThreadsWhenStoppingContext'],
      'manager2.ui.config.group.xml': ['xmlValidation', 'xmlNamespaceAware', 'tldValidation', 'logEffectiveWebXml',
        'ignoreAnnotations', 'parallelAnnotationScanning'],
    },
  },
  manager: { common: ['maxActiveSessions', 'pathname', 'persistAuthentication'], groups: {} },
  AccessLogValve: {
    common: ['enabled', 'pattern', 'fileDateFormat', 'maxDays', 'directory', 'prefix', 'suffix'],
    groups: {},
  },
  resource: {
    common: ['name', 'type', 'factory', 'description', 'url', 'username', 'password', 'driverClassName', 'maxTotal',
      'maxIdle', 'maxWaitMillis', 'pathname', 'readonly', 'dataSourceName'],
    groups: {},
  },
  sslHostConfig: {
    common: ['protocols', 'ciphers', 'cipherSuites', 'honorCipherOrder', 'certificateVerification', 'truststoreFile',
      'truststorePassword'],
    groups: {},
  },
  certificate: {
    common: ['certificateFile', 'certificateKeyFile', 'certificateChainFile', 'certificateKeyPassword',
      'certificateKeystoreFile', 'certificateKeystorePassword', 'certificateKeyAlias'],
    groups: {},
  },
  upgradeProtocol: {
    common: ['maxConcurrentStreams', 'readTimeout', 'writeTimeout', 'keepAliveTimeout'],
    groups: {},
  },
};

// With this many settings or fewer there is nothing to put away.
const FEW = 8;

LAYOUTS.JsonAccessLogValve = LAYOUTS.AccessLogValve;
LAYOUTS.ExtendedAccessLogValve = LAYOUTS.AccessLogValve;

// The values of a setting, by the class or the type of the component and the name of the setting, or by the name alone.
// A value is its own text, or has a text of the page (its key) that says what it is. First the settings for which Tomcat
// takes no other value. One can have another value all the same, which is then a choice as well.
const FIXED = {
  allRolesMode: ['strict', 'authOnly', 'strictAuthOnly'],
  allowCorsPreflight: ['never', 'filter', 'always'],
  archiveIndexStrategy: ['SIMPLE', 'BLOOM', 'PURGED'],
  auth: ['Application', 'Container'],
  certificateVerification: ['NONE', 'OPTIONAL_NO_CA', 'OPTIONAL', 'REQUIRED'],
  cookiesWithoutEquals: ['ignore', 'name'],
  'JNDIRealm.derefAliases': ['always', 'never', 'finding', 'searching'],
  'JNDIRealm.referrals': ['ignore', 'follow', 'throw'],
  sameSiteCookies: ['Unset', 'None', 'Lax', 'Strict'],
  scheme: ['http', 'https'],
  scope: ['Shareable', 'Unshareable'],
  ssoReauthenticationMode: ['default', 'principal', 'password', 'full'],
  transportGuaranteeRedirectStatus: ['301', '302', '303', '307', '308'],
};

const CHARACTER_SETS = ['UTF-8', 'ISO-8859-1'];
const KEYSTORE_TYPES = ['PKCS12', 'JKS'];
const SEND_OPTIONS = [['8', 'manager2.ui.config.send.async'], ['6', 'manager2.ui.config.send.confirmed'],
  ['10', 'manager2.ui.config.send.asyncConfirmed']];
// A valve is told "common" or "combined", and answers with what that stands for.
const LOG_PATTERNS = [['%h %l %u %t "%r" %s %b', 'manager2.ui.config.pattern.common'],
  ['%h %l %u %t "%r" %s %b "%{Referer}i" "%{User-Agent}i"', 'manager2.ui.config.pattern.combined']];
const RESOURCE_TYPES = [['javax.sql.DataSource', 'manager2.ui.config.type.database'],
  ['org.apache.catalina.UserDatabase', 'manager2.ui.config.type.users'],
  ['jakarta.mail.Session', 'manager2.ui.config.type.mail']];

// The settings that have usual values and can have any other
const USUAL = {
  URIEncoding: CHARACTER_SETS,
  encoding: CHARACTER_SETS,
  characterEncoding: CHARACTER_SETS,
  certificateKeystoreType: KEYSTORE_TYPES,
  truststoreType: KEYSTORE_TYPES,
  protocols: ['TLSv1.2+TLSv1.3', 'TLSv1.3'],
  sslProtocol: ['TLS', 'TLSv1.2', 'TLSv1.3'],
  keyManagerAlgorithm: ['SunX509', 'NewSunX509', 'PKIX'],
  truststoreAlgorithm: ['PKIX', 'SunX509'],
  secureRandomAlgorithm: ['SHA1PRNG', 'DRBG'],
  loaderClass: ['org.apache.catalina.loader.ParallelWebappClassLoader',
    'org.apache.catalina.loader.WebappClassLoader'],
  channelSendOptions: SEND_OPTIONS,
  mapSendOptions: SEND_OPTIONS,
  fileDateFormat: [['.yyyy-MM-dd', 'manager2.ui.config.newFile.day'],
    ['.yyyy-MM-dd.HH', 'manager2.ui.config.newFile.hour'], ['.yyyy-MM', 'manager2.ui.config.newFile.month']],
  'AccessLogValve.pattern': LOG_PATTERNS,
  'JsonAccessLogValve.pattern': LOG_PATTERNS,
  'JNDIRealm.authentication': ['none', 'simple', 'strong'],
  defaultTransactionIsolation: ['READ_UNCOMMITTED', 'READ_COMMITTED', 'REPEATABLE_READ', 'SERIALIZABLE'],
  'environment.type': ['String', 'Boolean', 'Integer', 'Long', 'Double', 'Float', 'Short', 'Byte', 'Character']
      .map((name) => 'java.lang.' + name),
  'resource.type': RESOURCE_TYPES,
  'resourceLink.type': RESOURCE_TYPES,
  'resourceLink.factory': ['org.apache.naming.factory.DataSourceLinkFactory'],
};

// The classes that make a resource, by the type of the resource
const FACTORIES = {
  'javax.sql.DataSource': ['org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory',
    'org.apache.tomcat.jdbc.pool.DataSourceFactory',
    'org.apache.tomcat.dbcp.dbcp2.datasources.SharedPoolDataSourceFactory',
    'org.apache.tomcat.dbcp.dbcp2.datasources.PerUserPoolDataSourceFactory'],
  'org.apache.catalina.UserDatabase': ['org.apache.catalina.users.MemoryUserDatabaseFactory',
    'org.apache.catalina.users.DataSourceUserDatabaseFactory'],
  // Tomcat makes these itself.
  'jakarta.mail.Session': [],
};
const FACTORY_OF_BEANS = ['org.apache.naming.factory.BeanFactory'];

// How far the buttons of a number go, where one at a time is of no use: a second, a kilobyte.
const STEPS = {
  1000: ['accessTimeout', 'connectionTimeout', 'connectTimeout', 'dropTime', 'heartbeatSleeptime', 'keepAliveTime',
    'keepAliveTimeout', 'maxIdleTime', 'nonceValidity', 'readTestTimeout', 'readTimeout', 'recoverySleepTime',
    'removeSuspectsTimeout', 'rpcTimeout', 'selectorTimeout', 'sendAllSessionsWaitTime', 'soTimeout',
    'streamReadTimeout', 'streamWriteTimeout', 'threadRenewalDelay', 'timeout', 'unloadDelay', 'writeTimeout'],
  1024: ['initialWindowSize', 'maxHttpHeaderSize', 'maxSavePostSize', 'overheadContinuationThreshold',
    'overheadDataThreshold', 'overheadWindowUpdateThreshold'],
  1048576: ['maxPostSize', 'maxQueueSize', 'maxSwallowSize'],
  100: ['cacheSize', 'frequency', 'maxConnections', 'maxParameterCount', 'sendAllSessionsSize'],
  60: ['cacheRemovalWarningTime', 'lockOutTime', 'maxIdleBackup', 'maxIdleSwap', 'minIdleSwap',
    'sessionInactiveInterval', 'stateTransferTimeout', 'threshold'],
};
const NUMBERS = new Set(['int', 'long', 'short', 'byte']);
// Numbers that their component keeps as a text
const NUMBERS_AS_TEXT = new Set(['JNDIRealm.connectionTimeout', 'JNDIRealm.readTimeout']);

// Figures that Tomcat counts itself. Their descriptors say that they can be changed.
const COUNTERS = new Set(['startupTime', 'tldScanTime', 'processingTime', 'expiredSessions', 'maxActive']);

// What the page shows in another place, and what only has a meaning inside Tomcat.
const NOT_SHOWN = new Set(['modelerType', 'managedResource', 'className', 'stateName', 'objectName', 'realmPath',
  'children', 'valveNames', 'connectorNames', 'serviceNames', 'loader', 'logger', 'manager', 'realm', 'instanceManager',
  'namingContextListener', 'parentClassLoader', 'configured', 'paused', 'encodedPath', 'baseName', 'asyncSupported',
  'originalDocBase', 'server']);

/**
 * The class of a component without its package.
 */
export function simpleName(node) {
  return (node.className || '').replace(/^.*\./, '');
}

function find(table, node, name) {
  return table[simpleName(node) + '.' + name] || table[node.type + '.' + name] || table[name] || null;
}

/** Whether two texts are the same value: a list of TLS versions can be in any order. */
function same(a, b) {
  const plain = (text) => text.toLowerCase().split('+').sort().join('+');
  return plain(a) === plain(b);
}

/**
 * The values to choose from for a setting.
 *
 * @param {object} node the component, or { type } for one that is about to be added
 * @param {object} p the setting: its name, and its value where it has one
 * @param {object} known what the page knows of the server: { hosts: the names of the hosts, resourceType: the type of
 *          a resource, whose factory it is about }
 * @returns {object|null} { choices: [{ value, label }], open: whether another value can be typed }, or null when
 *          there is nothing to choose from
 */
export function choicesOf(node, p, known = {}) {
  let values = find(FIXED, node, p.name);
  let open = false;
  if (node.type === 'engine' && p.name === 'defaultHost' && known.hosts) {
    values = known.hosts;
  } else if (node.type === 'resource' && p.name === 'factory') {
    values = FACTORIES[known.resourceType] || FACTORY_OF_BEANS;
    open = true;
  } else if (!values) {
    values = find(USUAL, node, p.name);
    open = true;
  }
  // The pools for several users take the number of an isolation level, and not its name.
  if (!values || (p.name === 'defaultTransactionIsolation' && p.type === 'int')) return null;
  const now = p.value === null || p.value === undefined ? '' : String(p.value);
  // The value as the component has it, however it is written
  const choices = values.map((v) => (Array.isArray(v) ? { value: v[0], label: t(v[1]) }
      // A class is shown without its package.
      : { value: v, label: v.replace(/^[a-z]\w*(\.\w+)*\.(?=[A-Z]\w*$)/, '') }))
      .map((c) => (now !== '' && same(c.value, now) ? { ...c, value: now } : c));
  if (now === '' || p.param) choices.unshift({ value: '', label: t('manager2.ui.config.notSet') });
  if (!open && !choices.some((c) => c.value === now)) choices.unshift({ value: now, label: now });
  return { choices, open };
}

/**
 * How the buttons of a number work.
 *
 * @returns {object|null} { step, min, max } (see numberField), or null when the setting is no number
 */
export function numberOf(node, p) {
  if (!NUMBERS.has(p.type) && !NUMBERS_AS_TEXT.has(simpleName(node) + '.' + p.name)) return null;
  const step = Object.keys(STEPS).find((s) => STEPS[s].includes(p.name)) || (/Millis$/.test(p.name) ? 1000 : 1);
  // Below zero only where that has a meaning
  const negative = Number(p.value) < 0 || Number(p.default) < 0 || (node.type === 'server' && p.name === 'port')
      || /-1|less than 0|negative/i.test(p.description || '');
  if (p.name === 'threadPriority') return { step, min: 1, max: 10 };
  return { step: Number(step), min: negative ? -1 : 0, max: /port$/i.test(p.name) ? 65535
      : p.type === 'long' ? Number.MAX_SAFE_INTEGER : 2147483647 };
}

/** The place of a setting that is not one of those needed most (see rankOf) */
export const NOT_COMMON = 1000;

/** The place of a setting among the ones that are needed most for a type of component. */
export function rankOf(type, name) {
  const at = LAYOUTS[type].common.indexOf(name);
  return at < 0 ? NOT_COMMON : at;
}

/**
 * Sort the settings of a component.
 *
 * @param {object} node the component as the server sends it
 * @returns {object} { common: [the settings that are always seen], groups: [{ title (the key of its text), settings }],
 *          facts: [what can be read and not changed] }
 */
export function arrange(node) {
  const shown = (node.properties || []).filter((p) => !NOT_SHOWN.has(p.name));
  const settings = shown.filter((p) => p.writable && !COUNTERS.has(p.name));
  const facts = shown.filter((p) => !settings.includes(p) && p.value !== null && p.value !== undefined
      && String(p.value) !== '');
  const layout = LAYOUTS[simpleName(node)] || LAYOUTS[node.type];
  if (!layout || settings.length <= FEW) return { common: settings, groups: [], facts };

  const left = new Set(settings);
  const take = (names) => names.map((name) => settings.find((p) => p.name === name)).filter((p) => p && left.delete(p));
  const common = take(layout.common);
  // A parameter that has a value was put there by somebody.
  common.push(...take(settings.filter((p) => p.param && p.value !== null && p.value !== undefined && p.value !== '')
      .map((p) => p.name)));
  const groups = Object.entries(layout.groups).map(([title, names]) => ({ title, settings: take(names) }));
  groups.push({ title: groups.length > 0 ? 'manager2.ui.config.group.other' : 'manager2.ui.config.group.more',
    settings: Array.from(left) });
  return { common, groups: groups.filter((g) => g.settings.length > 0), facts };
}
