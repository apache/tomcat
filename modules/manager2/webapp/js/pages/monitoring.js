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

import { account, get } from '../api.js';
import { el, busy, clear, copyButton, drawer, drawn, formatBytes, formatDuration, formatMs, iconButton, marked, orDash,
    pageHead, requestText, table, toast } from '../ui.js';
import { live } from '../live.js';
import { t, numberFormatter } from '../i18n.js';

const EVERY_MS = 5000;

// How many requests are listed before the others are asked for: a server without a free thread has hundreds.
const REQUESTS_FIRST = 20;

const whole = (value) => numberFormatter({ maximumFractionDigits: 0 }).format(value);

function percent(part) {
  if (part === null || part === undefined) return '-';
  return part > 0 && part < 0.01 ? t('manager2.ui.monitoring.belowOnePercent') : whole(part * 100) + ' %';
}

/** How long a request has been running: to a tenth of a second, and from a minute on to a second. */
function runningFor(ms) {
  if (ms === null || ms === undefined || ms < 1000) return formatMs(ms);
  if (ms >= 3600000) return formatDuration(ms);
  const seconds = Math.floor(ms / 1000);
  if (seconds >= 60) return formatDuration(ms) + (seconds % 60 > 0 ? ' ' + whole(seconds % 60) + ' s' : '');
  return numberFormatter({ minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(ms / 1000) + ' s';
}

const usedOf = (used, total) => (total > 0
    ? t('manager2.ui.monitoring.usedOf', formatBytes(used), formatBytes(total)) : formatBytes(used));

/** A bar with its name and its value. Without a limit there is no bar. */
function meter(label) {
  const value = el('span', { class: 'sys-value' }, '-');
  const fill = el('div', {});
  const bar = el('div', { class: 'progress' }, fill);
  return {
    node: el('div', { class: 'sys-metric' },
        el('div', { class: 'sys-metric-head' }, el('span', { class: 'sys-label' }, label), value), bar),
    show(text, part) {
      value.textContent = text;
      bar.hidden = part === null || part === undefined;
      fill.style.width = Math.min(100, Math.max(0, (part || 0) * 100)) + '%';
    },
  };
}

/** A figure with its name, and a line about it where it needs one. */
function fact(label) {
  const value = el('span', { class: 'sys-fact-value' }, '-');
  const note = el('span', { class: 'sys-fact-note' });
  return {
    node: el('div', { class: 'sys-fact' }, el('span', { class: 'sys-fact-label' }, label), value, note),
    show(text, more = '') {
      value.textContent = text;
      note.textContent = more;
    },
  };
}

const nodesOf = (parts) => Object.values(parts).map((part) => part.node);

// ============================ Connectors ===============================

/** How many threads of a connector are busy, and whether there is one left for the next request. */
function threadsCell({ running, threads }) {
  if (running === false) return el('span', { class: 'muted' }, t('manager2.ui.monitoring.notRunning'));
  const { busy, max } = threads;
  if (busy === null || !(max > 0)) return orDash(busy);
  const full = busy >= max;
  return el('div', { class: 'thread-use' },
      el('div', { class: 'progress' + (full ? ' danger' : ''), 'aria-hidden': 'true' },
          el('div', { style: 'width:' + Math.min(100, busy / max * 100) + '%' })),
      el('span', {}, t('manager2.ui.monitoring.usedOf', whole(busy), whole(max))),
      full ? el('span', { class: 'badge danger' }, t('manager2.ui.monitoring.noneFree')) : null);
}

function connectorColumns() {
  const counted = (value) => (c) => (c.requests ? value(c.requests) : '-');
  return [
    { key: 'name', label: t('manager2.ui.monitoring.col.connector'), short: true, place: 'name',
      render: (c) => el('strong', {}, c.name) },
    { key: 'threads', label: t('manager2.ui.monitoring.col.busyThreads'), place: 'threads', render: threadsCell },
    { key: 'keepAlive', label: t('manager2.ui.monitoring.col.idleConnections'), numeric: true, extra: true,
      render: (c) => (c.running === false ? '-' : whole(c.threads.keepAlive)) },
    { key: 'requests', label: t('manager2.ui.monitoring.col.requests'), numeric: true,
      render: counted((r) => whole(r.count)) },
    { key: 'errors', label: t('manager2.ui.monitoring.col.errors'), numeric: true,
      render: counted((r) => whole(r.errors)) },
    { key: 'average', label: t('manager2.ui.monitoring.col.averageTime'), numeric: true,
      render: counted((r) => formatMs(Math.round(r.processingTime / r.count))) },
    { key: 'longest', label: t('manager2.ui.monitoring.col.longestTime'), numeric: true,
      render: counted((r) => (r.count > 0 ? formatMs(r.maxTime) : '-')) },
    { key: 'received', label: t('manager2.ui.monitoring.col.received'), numeric: true, extra: true,
      render: counted((r) => formatBytes(r.bytesReceived)) },
    { key: 'sent', label: t('manager2.ui.monitoring.col.sent'), numeric: true, extra: true,
      render: counted((r) => formatBytes(r.bytesSent)) },
  ];
}

// ============================ Requests =================================

// What the server is doing for a request: P reads it, S has an application at work on it, F has the end of it left.
// The others (R, K and ?) are connections without a request, and so is one without an address: it ended while the
// server was asked about it.
const STAGES = {
  P: ['info', 'manager2.ui.monitoring.stage.reading'],
  S: ['ok', 'manager2.ui.monitoring.stage.working'],
  F: ['warn', 'manager2.ui.monitoring.stage.finishing'],
};
const inProgress = ({ stage, uri }) => stage === 'P' || ((stage === 'S' || stage === 'F') && Boolean(uri));

/** Where a request comes from. A proxy in between says for whom it asks. */
function clientCell({ remoteAddr, remoteAddrForwarded }) {
  if (!remoteAddrForwarded || !remoteAddr || remoteAddrForwarded === remoteAddr) {
    return orDash(remoteAddrForwarded || remoteAddr);
  }
  return el('div', {}, el('div', {}, remoteAddrForwarded),
      el('div', { class: 'log-cause' }, t('manager2.ui.monitoring.through', remoteAddr)));
}

function stageBadge({ stage }) {
  const [look, text] = STAGES[stage];
  return el('span', { class: 'badge ' + look }, t(text));
}

function requestColumns() {
  const size = (bytes) => (bytes === null || bytes === undefined ? '-' : formatBytes(bytes));
  return [
    { key: 'stage', label: t('manager2.ui.monitoring.col.stage'), short: true, render: stageBadge },
    { key: 'time', label: t('manager2.ui.monitoring.col.runningFor'), numeric: true, short: true, place: 'running',
      render: (w) => runningFor(w.time) },
    { key: 'client', label: t('manager2.ui.monitoring.col.client'), short: true, muted: true, place: 'client',
      render: clientCell },
    { key: 'host', label: t('manager2.ui.monitoring.col.host'), short: true, muted: true, place: 'host',
      render: (w) => orDash(w.virtualHost) },
    { key: 'received', label: t('manager2.ui.monitoring.col.received'), numeric: true, short: true, place: 'size',
      render: (w) => size(w.bytesReceived) },
    { key: 'sent', label: t('manager2.ui.monitoring.col.sent'), numeric: true, short: true, place: 'size',
      render: (w) => size(w.bytesSent) },
    { key: 'request', label: t('manager2.ui.monitoring.col.request'), wide: true,
      render: (w) => (w.uri ? el('div', {}, requestText(w.method, w.uri, w.queryString)) : '-') },
  ];
}

// ============================ The memory areas =========================

function poolsTable(pools) {
  return table({
    columns: [
      { key: 'name', label: t('manager2.ui.monitoring.pool'), place: 'area' },
      { key: 'used', label: t('manager2.ui.col.used'), numeric: true, short: true, render: (p) => formatBytes(p.used) },
      { key: 'committed', label: t('manager2.ui.col.committed'), numeric: true, short: true, place: 'committed',
        render: (p) => formatBytes(p.committed) },
      { key: 'max', label: t('manager2.ui.col.max'), numeric: true, short: true,
        render: (p) => (p.max >= 0 ? formatBytes(p.max) : '-') },
    ],
    rows: pools,
  });
}

// ============================ The threads ==============================

/** A long text of the server in a drawer, without its first line, which is for scripts. */
const plainText = (text) => text.replace(/^OK - .*\n/, '');
const showText = (title, text) => drawer({
  title, wide: true,
  content: el('div', {}, el('div', { class: 'row-actions' }, copyButton(() => text)),
      el('pre', { class: 'block whole' }, text)),
});

/** What the JVM says about itself: how it was started, its memory and its system properties. */
function vmInfoButton() {
  const title = t('manager2.ui.monitoring.vmInfo');
  return el('button', {
    type: 'button', class: 'btn', 'aria-haspopup': 'dialog',
    onclick: async (event) => {
      try {
        // Opened when the button can be used again: the keyboard goes back to it afterwards
        const { info } = await busy(event.currentTarget, () => get('/api/diagnostics/vminfo'));
        showText(title, plainText(info));
      } catch (err) {
        toast(err.message, 'error');
      }
    },
  }, title);
}

/** What every thread is doing: as it was when it was asked for. It does not go on by itself, since it is read. */
function threadDump() {
  const name = t('manager2.ui.monitoring.threadDump');
  const text = el('pre', { class: 'block', role: 'region', tabindex: '0', 'aria-label': name });

  async function load() {
    try {
      const { dump } = await get('/api/diagnostics/threaddump');
      text.textContent = plainText(dump);
      text.scrollTop = 0;
    } catch (err) {
      clear(text).append(marked(err.message));
    }
  }

  const enlarge = () => showText(name, text.textContent);
  const node = el('div', { class: 'thread-dump' },
      el('div', { class: 'card-title-row' }, el('h4', {}, name), el('div', { class: 'row-actions' },
          iconButton('refresh', t('manager2.ui.common.refresh'), load),
          iconButton('expand', t('manager2.ui.monitoring.enlargeDump'), enlarge))),
      text);
  return { node, load };
}

// ============================ The page =================================

export async function monitoring(container) {
  let data = null;
  let allRequests = false;

  const updates = live({
    // One after the other: each of them needs a thread, and is one of the busy threads that the page shows
    async load() {
      const system = await get('/api/status/system');
      const workers = await get('/api/status/workers');
      return { system, workers, status: await get('/api/status') };
    },
    show(answer) {
      data = answer;
      drawCpu(data.system.cpu);
      drawMemory(data.system.memory);
      drawConnectors(data.status.connectors);
      drawRequests();
      return data.status.ts;
    },
    every: () => EVERY_MS,
    about: () => t('manager2.ui.monitoring.subtitle', EVERY_MS / 1000),
  });

  const cpu = {
    process: meter(t('manager2.ui.monitoring.tomcat')),
    system: meter(t('manager2.ui.monitoring.computer')),
  };
  const cpuFacts = {
    cores: fact(t('manager2.ui.monitoring.cores')),
    load: fact(t('manager2.ui.monitoring.loadAverage')),
    threads: fact(t('manager2.ui.monitoring.threads')),
  };
  const memory = {
    heap: meter(t('manager2.ui.monitoring.heap')),
    physical: meter(t('manager2.ui.monitoring.computer')),
  };
  const memoryFacts = {
    collected: fact(t('manager2.ui.monitoring.afterCollection')),
    nonHeap: fact(t('manager2.ui.monitoring.nonHeap')),
    swap: fact(t('manager2.ui.monitoring.swap')),
  };
  const pools = el('div', { class: 'memory-pools' });
  const dump = account.manage ? threadDump() : null;
  const connectors = el('div', { class: 'connectors' });
  const requestCount = el('span', { class: 'hint' });
  const requests = el('div', {});

  /** A card with its title, and at the end of the title what belongs to it. */
  const card = (name, title, aside, ...content) => el('section', { class: 'card area-' + name },
      el('div', { class: 'card-title-row' }, el('h3', {}, title), aside), content);

  container.append(el('div', { class: 'monitoring' },
      pageHead(t('manager2.ui.nav.monitoring'), updates.subtitle, account.manage ? vmInfoButton() : null,
          updates.button),
      updates.warning,
      card('cpu', t('manager2.ui.monitoring.cpu'),
          null, nodesOf(cpu), el('div', { class: 'sys-facts' }, nodesOf(cpuFacts)), dump?.node),
      card('memory', t('manager2.ui.monitoring.memory'),
          null, nodesOf(memory), el('div', { class: 'sys-facts' }, nodesOf(memoryFacts)), pools),
      card('connectors', t('manager2.ui.monitoring.connectors'),
          el('span', { class: 'hint' }, t('manager2.ui.monitoring.sinceStart')), connectors),
      card('requests', t('manager2.ui.monitoring.inProgress'), requestCount, requests)));

  // ---------------- Drawing ----------------

  function drawCpu(figures) {
    cpu.process.show(percent(figures.processLoad), figures.processLoad);
    cpu.system.show(percent(figures.systemLoad), figures.systemLoad);
    cpuFacts.cores.show(whole(figures.availableProcessors));
    cpuFacts.load.show(figures.loadAverage === null ? '-'
        : numberFormatter({ minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(figures.loadAverage));
    cpuFacts.threads.show(whole(figures.threads), t('manager2.ui.monitoring.peak', whole(figures.peakThreads)));
  }

  function drawMemory({ heap, nonHeap, physical, swap, pools: areas }) {
    memory.heap.show(usedOf(heap.used, heap.max), heap.max > 0 ? heap.used / heap.max : null);
    if (physical && physical.total > 0) {
      // What the kernel calls available, where it does: total minus free would count caches as used, which are given
      // back as soon as something needs the memory.
      const used = physical.total - (physical.available ?? physical.free);
      memory.physical.show(usedOf(used, physical.total), used / physical.total);
    } else {
      memory.physical.show('-', null);
    }
    memoryFacts.collected.show(heap.afterCollection === null ? '-' : formatBytes(heap.afterCollection));
    memoryFacts.nonHeap.show(formatBytes(nonHeap.used));
    if (!swap) {
      memoryFacts.swap.show('-');
    } else if (!(swap.total > 0)) {
      memoryFacts.swap.show(t('manager2.ui.monitoring.none'));
    } else {
      memoryFacts.swap.show(formatBytes(swap.total - swap.free), t('manager2.ui.live.of', formatBytes(swap.total)));
    }
    drawPools(areas);
  }

  const drawPools = drawn(pools, (areas) => pools.append(poolsTable(areas)));

  const drawConnectors = drawn(connectors, (list) => connectors.append(table({
    columns: connectorColumns(), rows: list, stackable: true, empty: t('manager2.ui.monitoring.noConnectors'),
  })));

  function drawRequests() {
    const list = data.workers.filter(inProgress);
    // The longest first: that is the one to look at. Those that are still being read have no time.
    list.sort((a, b) => (b.time ?? -1) - (a.time ?? -1));
    requestCount.textContent = t('manager2.ui.monitoring.activeAndIdle', whole(list.length),
        whole(data.workers.length - list.length));
    drawList(allRequests ? list : list.slice(0, REQUESTS_FIRST), list.length,
        data.status.connectors.some((c) => c.requests && c.requests.http2 > 0));
  }

  const drawList = drawn(requests, (list, total, http2) => {
    if (list.length === 0) {
      requests.append(el('p', { class: 'empty' }, t('manager2.ui.monitoring.noRequests')));
    } else {
      const rows = table({ columns: requestColumns(), rows: list });
      rows.classList.add('log-table');
      requests.append(rows);
    }
    if (total > list.length) {
      const showAll = () => {
        allRequests = true;
        drawRequests();
      };
      requests.append(el('button', { type: 'button', class: 'btn', onclick: showAll },
          t('manager2.ui.monitoring.showAll', whole(total))));
    }
    if (http2) requests.append(el('p', { class: 'hint' }, t('manager2.ui.monitoring.withoutHttp2')));
  });

  await updates.start();
  // After the figures, so that it is not one of the requests that they show
  await dump?.load();
}
