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

import { get } from '../api.js';
import { el, clear, table, stateBadge, formatDuration, formatMs } from '../ui.js';
import { t, numberFormatter } from '../i18n.js';

const POLL_MS = 10000;

function shortClassName(name) {
  if (!name) return '-';
  const dot = name.lastIndexOf('.');
  return dot >= 0 ? name.substring(dot + 1) : name;
}

function fact(label, value, attrs = {}) {
  const node = el('div', { class: 'sys-fact' },
      el('span', { class: 'sys-fact-label' }, label));
  const valueNode = el('span', { class: 'sys-fact-value' });
  if (attrs && attrs.lastSend !== null && attrs.lastSend !== undefined) {
    valueNode.dataset.lastSend = String(attrs.lastSend);
  }
  if (value !== null && value !== undefined && value.nodeType) valueNode.append(value);
  else valueNode.textContent = value === null || value === undefined ? '-' : String(value);
  node.append(valueNode);
  return node;
}

function clusterStateBadge(state) {
  if (state === null || state === undefined || state === '') {
    return el('span', { class: 'badge stop' }, '-');
  }
  return stateBadge(state);
}

function memberStatus(member) {
  if (member.local) return el('span', { class: 'badge info' }, t('manager2.ui.cluster.statusThisNode'));
  if (member.failing) return el('span', { class: 'badge danger' }, t('manager2.ui.cluster.statusFailing'));
  if (member.suspect) return el('span', { class: 'badge warn' }, t('manager2.ui.cluster.statusSuspect'));
  if (member.ready) return el('span', { class: 'badge ok' }, t('manager2.ui.cluster.statusReady'));
  return el('span', { class: 'badge stop' }, t('manager2.ui.cluster.statusNotReady'));
}

function portOrDash(value) {
  if (value === null || value === undefined || value === '') return '-';
  const number = Number(value);
  return Number.isFinite(number) && number >= 0 ? String(value) : '-';
}

function numberText(value) {
  if (value === null || value === undefined || value === '') return null;
  const number = Number(value);
  return Number.isFinite(number) ? numberFormatter().format(number) : null;
}

// What is not counted is not a zero. Keep the raw value until after the
// counting decision so a disabled source can never format its placeholder as
// a real number (or accidentally turn a missing value into "NaN").
function counted(isCounted, value, format = numberText) {
  if (!isCounted || value === null || value === undefined) return null;
  return format(value);
}

function highlightedNumber(value) {
  const text = numberText(value);
  if (text === null) return null;
  return Number(value) > 0 ? el('span', { class: 'badge warn' }, text) : text;
}

// Use the server's clock for the age: the timestamp and `now` in this payload
// come from the same JVM, unlike a mixture of browser and server clocks.
function lastSendText(lastSendTime, now) {
  const sent = Number(lastSendTime);
  if (!Number.isFinite(sent) || sent <= 0) return '-';
  const serverNow = now === null || now === undefined ? Date.now() : Number(now);
  const age = Math.max(0, (Number.isFinite(serverNow) ? serverNow : Date.now()) - sent);
  if (age < 1000) return t('manager2.ui.cluster.lastSendNow');
  return t('manager2.ui.cluster.lastSendAgo', formatDuration(age));
}

function clusterCard(cluster) {
  const card = el('div', { class: 'card' });
  card.append(el('div', { class: 'card-title-row' },
      el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }),
          cluster.name || t('manager2.ui.cluster.unnamed')),
      clusterStateBadge(cluster.state)));

  card.append(el('div', { class: 'sys-facts' },
      fact(t('manager2.ui.cluster.owner'), cluster.owner),
      fact(t('manager2.ui.cluster.class'), shortClassName(cluster.className)),
      fact(t('manager2.ui.cluster.sendMode'), cluster.sendOptions)));

  const membership = cluster.membership;
  let membershipText = '-';
  if (membership) {
    membershipText = shortClassName(membership.className);
    if (membership.mcastAddr) {
      membershipText += ' · ' + membership.mcastAddr + ':' + membership.mcastPort;
    }
  }
  card.append(el('div', { class: 'sys-facts' },
      fact(t('manager2.ui.cluster.membershipService'), membershipText),
      fact(t('manager2.ui.cluster.localMember'),
          cluster.localMember || t('manager2.ui.cluster.noLocalMember'))));

  const members = Array.isArray(cluster.members) ? cluster.members : [];
  // Multicast membership pings are meaningful only when the membership
  // service actually reports them. Static/custom membership hides the column.
  const hasPings = members.some((member) => member && member.msgs !== null && member.msgs !== undefined
      && Number.isFinite(Number(member.msgs)) && Number(member.msgs) > 0);
  const columns = [
    { key: 'name', label: t('manager2.ui.cluster.col.member'),
      render: (member) => el('code', {}, member.name || '-') },
    { key: 'host', label: t('manager2.ui.col.host') },
    { key: 'port', label: t('manager2.ui.cluster.col.tcpPort'), numeric: true,
      render: (member) => portOrDash(member.port) },
    { key: 'securePort', label: t('manager2.ui.cluster.col.securePort'), numeric: true,
      render: (member) => portOrDash(member.securePort) },
    { key: 'udpPort', label: t('manager2.ui.cluster.col.udpPort'), numeric: true,
      render: (member) => portOrDash(member.udpPort) },
    { key: 'status', label: t('manager2.ui.cluster.col.status'), render: (member) => memberStatus(member) },
    { key: 'alive', label: t('manager2.ui.cluster.col.alive'), numeric: true,
      render: (member) => formatDuration(member.aliveMs) },
  ];
  if (hasPings) {
    columns.push({ key: 'msgs', label: t('manager2.ui.cluster.col.pings'), numeric: true,
      render: (member) => numberText(member.msgs) });
  }
  card.append(table({ columns, rows: members, stackable: true, empty: t('manager2.ui.cluster.noMembers') }));

  const replication = cluster.replication;
  if (replication) {
    // The valve counts only when statistics are enabled. DeltaManager message
    // counters exist only for DeltaManager contexts; BackupManager does not
    // provide them. An omitted flag is treated as counted for compatibility
    // with older responses, while an explicit false/zero means "not counted".
    const valve = replication.valveStatistics !== false;
    const messages = replication.deltaManagers === null || replication.deltaManagers === undefined
        ? true : Number(replication.deltaManagers) !== 0;
    card.append(el('div', { class: 'card-title-row' },
        el('h3', {}, t('manager2.ui.cluster.replication'))),
        el('div', { class: 'sys-facts' },
            fact(t('manager2.ui.cluster.contexts'), numberText(replication.contexts)),
            fact(t('manager2.ui.cluster.requests'), counted(valve, replication.requests)),
            fact(t('manager2.ui.cluster.sendRequests'), counted(valve, replication.sendRequests)),
            fact(t('manager2.ui.cluster.avgSendTime'),
                counted(valve, replication.avgSendTimeMs, formatMs)),
            fact(t('manager2.ui.cluster.lastSend'),
                counted(valve, replication.lastSendTime, (value) => lastSendText(value, replication.now)),
                { lastSend: valve ? replication.lastSendTime : null }),
            fact(t('manager2.ui.cluster.messagesSent'), counted(messages, replication.messagesSent)),
            fact(t('manager2.ui.cluster.messagesReceived'), counted(messages, replication.messagesReceived))),
        el('div', { class: 'sys-facts' },
            fact(t('manager2.ui.cluster.rejectedSessions'),
                counted(messages, replication.rejectedSessions, highlightedNumber)),
            fact(t('manager2.ui.cluster.duplicates'),
                counted(messages, replication.duplicates, highlightedNumber)),
            fact(t('manager2.ui.cluster.receivedQueueSize'),
                counted(messages, replication.receivedQueueSize, highlightedNumber))));
  }

  return card;
}

// The replication payload carries the server clock in `now` so the age of the
// last send can be computed against the server clock. That value changes on
// every poll; compare the meaningful data without it so unchanged responses do
// not rebuild the whole page.
function snapshotKey(snapshot) {
  return JSON.stringify(snapshot, (key, value) => key === 'now' ? undefined : value);
}

function refreshLastSendAges(root, snapshot) {
  const clusters = snapshot && Array.isArray(snapshot.clusters) ? snapshot.clusters : [];
  let now = null;
  for (const cluster of clusters) {
    const replication = cluster && cluster.replication;
    if (replication && replication.now !== null && replication.now !== undefined) {
      const number = Number(replication.now);
      if (Number.isFinite(number)) {
        now = number;
        break;
      }
    }
  }
  if (now === null) return;
  for (const node of root.querySelectorAll('[data-last-send]')) {
    node.textContent = lastSendText(node.dataset.lastSend, now);
  }
}

export async function cluster(container, params, path, lifecycle) {
  const pollStatus = el('span', { class: 'muted poll-status', role: 'status', 'aria-live': 'polite' });
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.nav.cluster')),
          el('p', {}, t('manager2.ui.cluster.subtitle')), pollStatus));
  const body = el('div', {});
  view.append(body);
  container.append(view);

  let stopped = false;
  let stopPolling = null;
  let clusterSnapshot = null;
  const active = () => !stopped && lifecycle.active();
  const showPollError = () => {
    if (active()) pollStatus.textContent = t('manager2.ui.common.staleData');
  };
  const stop = () => {
    if (stopped) return;
    stopped = true;
    if (stopPolling) stopPolling();
  };
  lifecycle.onCleanup(stop);

  async function tick() {
    if (!active() || document.hidden) return;
    let snapshot;
    try {
      snapshot = await get('/api/status/cluster', { signal: lifecycle.signal });
    } catch (error) {
      // Keep the previous render and show that it may be stale.
      showPollError();
      throw error;
    }
    if (!active()) return;
    pollStatus.textContent = '';

    const nextSnapshot = snapshotKey(snapshot);
    if (nextSnapshot === clusterSnapshot) {
      refreshLastSendAges(body, snapshot);
      return;
    }
    let content;
    try {
      if (!snapshot || !snapshot.clustered || !Array.isArray(snapshot.clusters) || snapshot.clusters.length === 0) {
        content = [el('div', { class: 'card' },
            el('div', { class: 'empty' }, t('manager2.ui.cluster.empty')))];
      } else {
        content = snapshot.clusters.map((item) => clusterCard(item));
      }
    } catch (error) {
      // Do not replace a good view with a partial one if a response is
      // malformed.
      showPollError();
      throw error;
    }
    if (!active()) return;
    clear(body);
    body.append(...content);
    clusterSnapshot = nextSnapshot;
  }

  try {
    await tick();
  } catch (error) {
    showPollError();
  }
  if (active()) stopPolling = lifecycle.poll(tick, POLL_MS, { immediate: false, onError: showPollError, backoff: true });
  return stop;
}
