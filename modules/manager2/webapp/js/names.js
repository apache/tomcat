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

// What the components of the server are called on the pages.

import { has, t } from './i18n.js';

// What a component of a type is called.
export function typeLabel(type) {
  const key = 'manager2.ui.type.' + type;
  return has(key) ? t(key) : type;
}

// The parts that there is one of, and that have no name: the server sends their class as the name.
const ONLY_ONE = new Set(['server', 'namingResources', 'manager', 'sessionIdGenerator', 'resources', 'loader',
  'cookieProcessor', 'cluster', 'channel', 'membership', 'sender', 'transport', 'receiver', 'deployer',
  'clusterManager']);
// Of these there is no other class that could be meant.
const ONE_CLASS = new Set(['server', 'namingResources']);

// What a part is called in a sentence.
export function titleOf(node) {
  return ONLY_ONE.has(node.type) ? typeLabel(node.type) : node.name || t('manager2.ui.config.unnamed');
}

// What kind of part it is, for a line of text next to what titleOf says.
export function kindOf(node) {
  if (ONE_CLASS.has(node.type)) return '';
  return ONLY_ONE.has(node.type) ? node.name : typeLabel(node.type);
}

// The name that a part has next to its label, which says what kind of part it is. Empty when the label says it all.
export function nameOf(node) {
  return ONE_CLASS.has(node.type) ? '' : node.name || t('manager2.ui.config.unnamed');
}

// The colour of a label: the one that the page about these parts has in the menu. The other parts are grey.
const FAMILIES = {
  server: ['server', 'service', 'engine'],
  connectors: ['connector', 'executor', 'sslHostConfig', 'certificate', 'preSharedKey', 'upgradeProtocol'],
  hosts: ['host', 'alias'],
  apps: ['context', 'wrapper'],
  users: ['realm'],
  resources: ['namingResources', 'resource', 'resourceLink', 'resourceEnvRef', 'environment', 'ejb', 'localEjb',
    'serviceRef'],
  cluster: ['cluster', 'clusterManager', 'clusterValve', 'clusterListener', 'channel', 'membership', 'member',
    'sender', 'transport', 'receiver', 'interceptor', 'deployer'],
};

export function familyOf(type) {
  return Object.keys(FAMILIES).find((family) => FAMILIES[family].includes(type)) || 'other';
}
