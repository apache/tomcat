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
import { el, clear, table, formatBytes, formatMs, orDash } from '../ui.js';
import { t, numberFormatter } from '../i18n.js';

const POLL_MS = 5000;

const STAGE_LABELS = {
  P: 'manager2.ui.monitoring.stage.parsing',
  S: 'manager2.ui.monitoring.stage.service',
  F: 'manager2.ui.monitoring.stage.finishing',
  R: 'manager2.ui.monitoring.stage.ready',
  K: 'manager2.ui.monitoring.stage.keepAlive',
  '?': 'manager2.ui.monitoring.stage.unknown',
};

// Ready, keep-alive and unknown sockets are idle for the purpose of this
// table. Only sockets doing actual work are shown.
const ACTIVE_STAGES = new Set(['P', 'S', 'F']);
const STAGE_BADGES = { P: 'info', S: 'ok', F: 'warn' };

function pctText(fraction) {
  const number = Number(fraction);
  if (fraction === null || fraction === undefined || !Number.isFinite(number)) return '-';
  return numberFormatter({ minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(number * 100) + ' %';
}

function updateUsageBar(bar, fraction) {
  const number = Number(fraction);
  const available = fraction !== null && fraction !== undefined && Number.isFinite(number);
  const percent = available ? Math.min(100, Math.max(0, number * 100)) : null;
  if (percent === null) bar.removeAttribute('aria-valuenow');
  else bar.setAttribute('aria-valuenow', String(percent));
  const fill = bar.firstChild;
  if (fill) fill.style.width = percent === null ? '0%' : percent + '%';
  bar.classList.toggle('danger', available && number >= 0.9);
  bar.classList.toggle('warn', available && number >= 0.75 && number < 0.9);
}

function usageBar(fraction, label) {
  const bar = el('div', {
    class: 'progress',
    role: 'progressbar',
    'aria-label': label,
    'aria-valuemin': '0',
    'aria-valuemax': '100',
  }, el('div'));
  updateUsageBar(bar, fraction);
  return bar;
}

function metric(label, value, fraction) {
  return el('div', { class: 'sys-metric' },
      el('div', { class: 'sys-metric-head' },
          el('span', { class: 'sys-label' }, label),
          el('span', { class: 'sys-value' }, value)),
      usageBar(fraction, label));
}

function fact(label, value) {
  return el('div', { class: 'sys-fact' },
      el('span', { class: 'sys-fact-label' }, label),
      el('span', { class: 'sys-fact-value' }, value === null || value === undefined ? '-' : String(value)));
}

function decimal(value, digits) {
  const number = Number(value);
  if (value === null || value === undefined || !Number.isFinite(number)) return '-';
  return numberFormatter({ minimumFractionDigits: digits, maximumFractionDigits: digits }).format(number);
}

const cpuViews = new WeakMap();
const memoryViews = new WeakMap();

function setMetric(node, value, fraction) {
  const valueNode = node.querySelector('.sys-value');
  if (valueNode) valueNode.textContent = value;
  const bar = node.querySelector('.progress');
  if (bar) updateUsageBar(bar, fraction);
}

function setFact(node, value) {
  const valueNode = node.querySelector('.sys-fact-value');
  if (valueNode) valueNode.textContent = value === null || value === undefined ? '-' : String(value);
}

function renderCpu(body, cpu) {
  if (!cpu) {
    cpuViews.delete(body);
    clear(body);
    body.append(el('div', { class: 'empty' }, t('manager2.ui.monitoring.notAvailable')));
    return;
  }
  let view = cpuViews.get(body);
  if (!view) {
    const systemMetric = metric(t('manager2.ui.monitoring.systemCpu'), '-', null);
    const processMetric = metric(t('manager2.ui.monitoring.processCpu'), '-', null);
    const facts = [
      fact(t('manager2.ui.monitoring.cores'), '-'),
      fact(t('manager2.ui.monitoring.loadAverage'), '-'),
      fact(t('manager2.ui.monitoring.threads'), '-'),
      fact(t('manager2.ui.monitoring.daemonThreads'), '-'),
      fact(t('manager2.ui.monitoring.peakThreads'), '-'),
    ];
    const factsNode = el('div', { class: 'sys-facts' }, facts);
    clear(body);
    body.append(systemMetric, processMetric, factsNode);
    view = { systemMetric, processMetric, facts };
    cpuViews.set(body, view);
  }
  setMetric(view.systemMetric, pctText(cpu.systemLoad), cpu.systemLoad);
  setMetric(view.processMetric, pctText(cpu.processLoad), cpu.processLoad);
  setFact(view.facts[0], orDash(cpu.availableProcessors));
  setFact(view.facts[1], decimal(cpu.loadAverage, 2));
  setFact(view.facts[2], t('manager2.ui.monitoring.threadsLive', orDash(cpu.threads)));
  setFact(view.facts[3], orDash(cpu.daemonThreads));
  setFact(view.facts[4], orDash(cpu.peakThreads));
}

function renderMemory(body, mem) {
  if (!mem) {
    memoryViews.delete(body);
    clear(body);
    body.append(el('div', { class: 'empty' }, t('manager2.ui.monitoring.notAvailable')));
    return;
  }
  let view = memoryViews.get(body);
  if (!view) {
    const physicalMetric = metric(t('manager2.ui.monitoring.physicalMemory'), '-', null);
    const swapMetric = metric(t('manager2.ui.monitoring.swap'), '-', null);
    const heapMetric = metric(t('manager2.ui.monitoring.jvmHeap'), '-', null);
    const facts = [
      fact(t('manager2.ui.monitoring.heapCommitted'), '-'),
      fact(t('manager2.ui.monitoring.nonHeapUsed'), '-'),
      fact(t('manager2.ui.monitoring.memAvailable'), '-'),
      fact(t('manager2.ui.monitoring.memFree'), '-'),
    ];
    const poolsHolder = el('div');
    clear(body);
    body.append(physicalMetric, swapMetric, heapMetric,
        el('div', { class: 'sys-facts' }, facts), poolsHolder);
    view = { physicalMetric, swapMetric, heapMetric, facts, poolsHolder, poolsSignature: null };
    memoryViews.set(body, view);
  }
  const heap = mem.heap || {};
  const nonHeap = mem.nonHeap || {};
  const physical = mem.physical || {};
  const swap = mem.swap || {};
  const total = Number(physical.total);
  const hasPhysical = Number.isFinite(total) && total > 0;
  const available = physical.available === null || physical.available === undefined
      ? null : Number(physical.available);
  const free = physical.free === null || physical.free === undefined ? null : Number(physical.free);
  const usableAvailable = available !== null && Number.isFinite(available) ? available : null;
  const usableFree = free !== null && Number.isFinite(free) ? free : null;
  const physicalFree = usableAvailable !== null ? usableAvailable : usableFree;
  const physicalUsed = hasPhysical && physicalFree !== null ? Math.max(0, total - physicalFree) : null;

  const swapTotal = Number(swap.total);
  const swapFree = Number(swap.free);
  const hasSwap = Number.isFinite(swapTotal) && swapTotal > 0 && Number.isFinite(swapFree);
  const swapUsed = hasSwap ? Math.max(0, swapTotal - swapFree) : null;
  const heapMax = Number(heap.max);
  const hasBoundedHeap = Number.isFinite(heapMax) && heapMax > 0;

  if (hasPhysical && physicalUsed !== null) {
    setMetric(view.physicalMetric,
        t('manager2.ui.monitoring.usedOfTotal', formatBytes(physicalUsed), formatBytes(total)),
        physicalUsed / total);
  } else {
    setMetric(view.physicalMetric, '-', null);
  }
  if (hasSwap) {
    setMetric(view.swapMetric,
        t('manager2.ui.monitoring.usedOfTotal', formatBytes(swapUsed), formatBytes(swapTotal)),
        swapUsed / swapTotal);
  } else {
    setMetric(view.swapMetric, t('manager2.ui.monitoring.none'), null);
  }
  if (hasBoundedHeap) {
    setMetric(view.heapMetric,
        t('manager2.ui.monitoring.usedOfTotal', formatBytes(heap.used), formatBytes(heapMax)),
        Number(heap.used) / heapMax);
  } else {
    setMetric(view.heapMetric, t('manager2.ui.monitoring.heapUnbounded', formatBytes(heap.used)), null);
  }
  setFact(view.facts[0], formatBytes(heap.committed));
  setFact(view.facts[1], formatBytes(nonHeap.used));
  setFact(view.facts[2], usableAvailable !== null ? formatBytes(usableAvailable) : '-');
  setFact(view.facts[3], hasPhysical && usableFree !== null ? formatBytes(usableFree) : '-');

  const pools = Array.isArray(mem.pools) ? mem.pools : [];
  const poolsSignature = JSON.stringify(pools);
  if (poolsSignature !== view.poolsSignature) {
    view.poolsSignature = poolsSignature;
    clear(view.poolsHolder);
    if (pools.length > 0) {
      view.poolsHolder.append(table({
        columns: [
          { key: 'name', label: t('manager2.ui.monitoring.pool'), render: (pool) => el('strong', {}, pool.name || '-') },
          { key: 'used', label: t('manager2.ui.col.used'), numeric: true, render: (pool) => formatBytes(pool.used) },
          { key: 'committed', label: t('manager2.ui.col.committed'), numeric: true,
            render: (pool) => formatBytes(pool.committed) },
          { key: 'max', label: t('manager2.ui.col.max'), numeric: true,
            render: (pool) => Number(pool.max) >= 0 ? formatBytes(pool.max) : '-' },
        ],
        rows: pools,
      }));
    }
  }
}

function connectorTable(connectors) {
  const rows = Array.isArray(connectors) ? connectors : [];
  return table({
    columns: [
      { key: 'name', label: t('manager2.ui.monitoring.col.connector'),
        render: (connector) => el('strong', {}, connector.name || '-') },
      { key: 'threads', label: t('manager2.ui.monitoring.col.threadsBusyCurrentMax'), numeric: true,
        render: (connector) => {
          const threads = connector.threads || {};
          return orDash(threads.busy) + ' / ' + orDash(threads.current) + ' / ' + orDash(threads.max);
        } },
      { key: 'keepAlive', label: t('manager2.ui.monitoring.col.keepAlive'), numeric: true,
        render: (connector) => orDash((connector.threads || {}).keepAlive) },
      { key: 'processingTime', label: t('manager2.ui.monitoring.col.processingTime'), numeric: true,
        render: (connector) => {
          const requests = connector.requests;
          if (!requests || (requests.processingTime === null || requests.processingTime === undefined)
              && (requests.maxTime === null || requests.maxTime === undefined)) return '-';
          return t('manager2.ui.monitoring.processingTime', formatMs(requests.processingTime), formatMs(requests.maxTime));
        } },
      { key: 'requests', label: t('manager2.ui.monitoring.col.requests'), numeric: true,
        render: (connector) => connector.requests ? orDash(connector.requests.count) : '-' },
      { key: 'errors', label: t('manager2.ui.monitoring.col.errors'), numeric: true,
        render: (connector) => connector.requests ? orDash(connector.requests.errors) : '-' },
      { key: 'bytesIn', label: t('manager2.ui.monitoring.col.bytesIn'), numeric: true,
        render: (connector) => connector.requests ? formatBytes(connector.requests.bytesReceived) : '-' },
      { key: 'bytesOut', label: t('manager2.ui.monitoring.col.bytesOut'), numeric: true,
        render: (connector) => connector.requests ? formatBytes(connector.requests.bytesSent) : '-' },
    ],
    rows,
    empty: t('manager2.ui.monitoring.noConnectors'),
    stackable: true,
  });
}

function workerTable(workers, countBadge) {
  const all = Array.isArray(workers) ? workers : [];
  const active = all.filter((worker) => ACTIVE_STAGES.has(worker.stage));
  countBadge.textContent = t('manager2.ui.monitoring.workerCount', active.length, all.length - active.length);
  return table({
    columns: [
      { key: 'stage', label: t('manager2.ui.monitoring.col.stage'),
        render: (worker) => {
          const stage = worker.stage || '?';
          const labelKey = STAGE_LABELS[stage] || STAGE_LABELS['?'];
          return el('span', { class: 'badge ' + (STAGE_BADGES[stage] || 'plain') },
              stage + ' · ' + t(labelKey));
        } },
      { key: 'time', label: t('manager2.ui.monitoring.col.time'), numeric: true,
        render: (worker) => formatMs(worker.time) },
      { key: 'bytesSent', label: t('manager2.ui.monitoring.col.sent'), numeric: true,
        render: (worker) => formatBytes(worker.bytesSent) },
      { key: 'bytesReceived', label: t('manager2.ui.monitoring.col.received'), numeric: true,
        render: (worker) => formatBytes(worker.bytesReceived) },
      { key: 'remoteAddress', label: t('manager2.ui.monitoring.col.remoteAddress'),
        render: (worker) => el('code', {}, worker.remoteAddrForwarded
            ? String(worker.remoteAddrForwarded) + ' (' + orDash(worker.remoteAddr) + ')'
            : orDash(worker.remoteAddr)) },
      { key: 'virtualHost', label: t('manager2.ui.monitoring.col.virtualHost'),
        render: (worker) => orDash(worker.virtualHost) },
      { key: 'request', label: t('manager2.ui.monitoring.col.request'), wide: true,
        render: (worker) => worker.method
            ? el('code', {}, worker.method + ' ' + (worker.uri || '-') +
                (worker.queryString ? '?' + worker.queryString : '') + ' ' + orDash(worker.protocol))
            : '-' },
    ],
    rows: active,
    empty: t('manager2.ui.monitoring.noWorkers'),
  });
}

export async function monitoring(container, params, path, lifecycle) {
  const pollStatus = el('span', { class: 'muted poll-status', role: 'status', 'aria-live': 'polite' });
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.nav.monitoring')),
          el('p', {}, t('manager2.ui.monitoring.subtitle')), pollStatus));
  container.append(view);

  const sysGrid = el('div', { class: 'grid charts' });
  const cpuCard = el('div', { class: 'card col-6' },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), t('manager2.ui.monitoring.cpu'))),
      el('div', { class: 'sys-body' }));
  const cpuBody = cpuCard.querySelector('.sys-body');
  const memoryCard = el('div', { class: 'card col-6' },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), t('manager2.ui.monitoring.memory'))),
      el('div', { class: 'sys-body' }));
  const memoryBody = memoryCard.querySelector('.sys-body');
  sysGrid.append(cpuCard, memoryCard);
  view.append(sysGrid);

  const connectorsCard = el('div', { class: 'card' },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), t('manager2.ui.monitoring.connectors'))),
      el('div', { class: 'connectors-holder' }));
  const connectorsHolder = connectorsCard.querySelector('.connectors-holder');
  view.append(connectorsCard);

  const workerCount = el('span', { id: 'worker-count', class: 'badge plain' });
  const workersCard = el('div', { class: 'card' },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), t('manager2.ui.monitoring.workers')),
          workerCount),
      el('div', { class: 'workers-holder' }));
  const workersHolder = workersCard.querySelector('.workers-holder');
  view.append(workersCard);

  let stopped = false;
  let stopPolling = null;
  let connectorsSnapshot = null;
  let systemSnapshot = null;
  let workersSnapshot = null;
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

  function renderConnectors(connectors) {
    clear(connectorsHolder);
    connectorsHolder.append(connectorTable(connectors));
  }

  function renderWorkers(workers) {
    clear(workersHolder);
    workersHolder.append(workerTable(workers, workerCount));
  }

  // Independent requests run in parallel. The next cycle is scheduled only
  // after this one settles, so an older response cannot overtake a newer one.
  async function tick() {
    if (!active() || document.hidden) return;

    const [snapshot, system, workers] = await Promise.allSettled([
      get('/api/status', { signal: lifecycle.signal, timeoutMs: 10000 }),
      get('/api/status/system', { signal: lifecycle.signal, timeoutMs: 10000 }),
      get('/api/status/workers', { signal: lifecycle.signal, timeoutMs: 10000 }),
    ]);
    if (!active()) return;
    const failures = [snapshot, system, workers].filter((result) => result.status === 'rejected');
    if (failures.length > 0) showPollError();
    else pollStatus.textContent = '';

    if (snapshot.status === 'fulfilled') {
      const connectors = snapshot.value && snapshot.value.connectors;
      const nextSnapshot = JSON.stringify(connectors);
      if (nextSnapshot !== connectorsSnapshot) {
        connectorsSnapshot = nextSnapshot;
        renderConnectors(connectors);
      }
    }
    if (system.status === 'fulfilled') {
      const nextSnapshot = JSON.stringify(system.value);
      if (nextSnapshot !== systemSnapshot) {
        systemSnapshot = nextSnapshot;
        renderCpu(cpuBody, system.value && system.value.cpu);
        renderMemory(memoryBody, system.value && system.value.memory);
      }
    }
    if (workers.status === 'fulfilled') {
      const nextSnapshot = JSON.stringify(workers.value);
      if (nextSnapshot !== workersSnapshot) {
        workersSnapshot = nextSnapshot;
        renderWorkers(workers.value);
      }
    }
    if (failures.length > 0) throw failures[0].reason;
  }

  try {
    await tick();
  } catch (error) {
    showPollError();
  }
  if (active()) stopPolling = lifecycle.poll(tick, POLL_MS, { immediate: false, onError: showPollError, backoff: true });
  return stop;
}
