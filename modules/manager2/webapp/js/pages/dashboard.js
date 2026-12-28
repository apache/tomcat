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

import { BASE, get } from '../api.js';
import { t } from '../i18n.js';
import { el, clear, table, stateBadge, formatBytes, formatRate, formatDuration, appSegment, appLabel,
    orDash } from '../ui.js';
import { LineChart } from '../charts.js';
import { navigate } from '../router.js';

// The server normally supplies these values. The fallback is also used while
// a request is failing and there is no new configuration to go by.
const FALLBACK_TICK_MS = 2000;
const DEFAULT_WINDOW_MS = 10 * 60 * 1000;

function chartCard(title, extra) {
  return el('div', { class: 'card chart-card' + (extra ? ' ' + extra : '') },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), title)),
      // The canvas is a picture, not just an unlabelled drawing surface. Its
      // label is replaced with a textual summary after each history update.
      el('canvas', { role: 'img', 'aria-label': title }),
      el('details', { class: 'chart-details' },
          el('summary', {}, t('manager2.ui.dashboard.chart.showSummary')),
          el('p', { class: 'chart-summary muted' }, '')));
}

function legendItem(index, label) {
  return el('span', {},
      el('span', {
        class: 'swatch', style: 'background:var(--chart-' + (index + 1) + ')', 'aria-hidden': 'true',
      }), label);
}

/** Describe every series in words for users who cannot see the canvas. */
function describe(canvas, title, chart, names, windowMs) {
  const format = typeof chart.formatValue === 'function' ? chart.formatValue : (value) => String(value);
  const summaries = typeof chart.summary === 'function' ? chart.summary() : [];
  const series = summaries
      .map((summary, index) => (summary ? t('manager2.ui.dashboard.chart.altSeries', names[index],
          format(summary.last), format(summary.min), format(summary.max)) : null))
      .filter(Boolean);
  const text = series.length > 0
      ? t('manager2.ui.dashboard.chart.alt', title, formatDuration(windowMs), series.join('; '))
      : title;
  canvas.setAttribute('aria-label', text);
  // A visible text alternative is useful on touch devices where exploring a
  // canvas is hard. It lives behind a disclosure so it does not dominate the
  // desktop dashboard.
  const card = typeof canvas.closest === 'function' ? canvas.closest('.chart-card') : null;
  const summaryNode = card ? card.querySelector('.chart-summary') : null;
  if (summaryNode) summaryNode.textContent = text;
}

function positiveNumber(value, fallback) {
  const number = Number(value);
  return Number.isFinite(number) && number > 0 ? number : fallback;
}

function appRoute(app) {
  return '/apps/' + encodeURIComponent(app.host || '') + '/' +
      appSegment(app.path || '', app.version || '');
}

function appUrl(app) {
  return BASE + appRoute(app);
}

export async function dashboard(container, params, path, lifecycle) {
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.dashboard.title')),
          el('p', {}, '')));
  const subtitle = view.querySelector('.page-head p');
  container.append(view);

  // ---------------- KPI cards ----------------
  const kpiGrid = el('div', { class: 'grid kpis' });
  const kpiRefs = {};
  function kpi(key, label) {
    const card = el('div', { class: 'card kpi' },
        el('span', { class: 'kpi-label' }, label),
        el('span', { class: 'kpi-value' }, '-'),
        el('span', { class: 'kpi-sub' }, ''));
    kpiRefs[key] = {
      value: card.querySelector('.kpi-value'),
      sub: card.querySelector('.kpi-sub'),
    };
    kpiGrid.append(card);
  }
  kpi('heap', t('manager2.ui.dashboard.kpi.heapUsed'));
  kpi('threads', t('manager2.ui.dashboard.kpi.busyThreads'));
  kpi('sessions', t('manager2.ui.dashboard.kpi.activeSessions'));
  kpi('rps', t('manager2.ui.dashboard.kpi.requestsPerSecond'));
  kpi('errors', t('manager2.ui.dashboard.kpi.errorsPerSecond'));
  view.append(kpiGrid);

  // ---------------- Charts ----------------
  function liveChart(card, options) {
    const canvas = card.querySelector('canvas');
    const chart = new LineChart(canvas, options, lifecycle);
    return { canvas, chart };
  }

  const grid = el('div', { class: 'grid charts' });
  const heapCard = chartCard(t('manager2.ui.dashboard.chart.heap'), 'col-6');
  const heap = liveChart(heapCard, {
    series: [
      { name: 'used' },
      { name: 'committed' },
    ],
    windowMs: DEFAULT_WINDOW_MS,
    axisBase: 1024,
    formatValue: (value) => formatBytes(value),
  });
  heapCard.append(el('div', { class: 'chart-legend' },
      legendItem(0, t('manager2.ui.dashboard.legend.used')),
      legendItem(1, t('manager2.ui.dashboard.legend.committed'))));

  const threadsCard = chartCard(t('manager2.ui.dashboard.chart.threads'), 'col-6');
  const threads = liveChart(threadsCard, {
    series: [{ name: 'busy' }],
    windowMs: DEFAULT_WINDOW_MS,
    integerAxis: true,
    formatValue: (value) => String(Math.round(value)),
  });

  const rateCard = chartCard(t('manager2.ui.dashboard.chart.requestRate'), 'col-6');
  const rate = liveChart(rateCard, {
    series: [
      { name: 'requests' },
      { name: 'errors' },
    ],
    windowMs: DEFAULT_WINDOW_MS,
    formatValue: (value) => {
      const number = Number(value);
      if (!Number.isFinite(number)) return '-';
      if (number === 0) return '0';
      return number.toFixed(Math.abs(number) < 1 ? 2 : 1);
    },
  });
  rateCard.append(el('div', { class: 'chart-legend' },
      legendItem(1, t('manager2.ui.dashboard.legend.requestsPerSecond')),
      legendItem(3, t('manager2.ui.dashboard.legend.errorsPerSecond'))));

  const bytesCard = chartCard(t('manager2.ui.dashboard.chart.network'), 'col-6');
  const bytes = liveChart(bytesCard, {
    series: [
      { name: 'sent' },
      { name: 'received' },
    ],
    windowMs: DEFAULT_WINDOW_MS,
    axisBase: 1024,
    formatValue: (value) => formatBytes(value),
  });
  bytesCard.append(el('div', { class: 'chart-legend' },
      legendItem(4, t('manager2.ui.dashboard.legend.sentPerSecond')),
      legendItem(5, t('manager2.ui.dashboard.legend.receivedPerSecond'))));

  grid.append(heapCard, threadsCard, rateCard, bytesCard);
  view.append(grid);

  // ---------------- Applications strip ----------------
  const appsHolder = el('div');
  const appsCard = el('div', { class: 'card' },
      el('div', { class: 'card-title-row' },
          el('h3', {}, el('span', { class: 'live-dot', 'aria-hidden': 'true' }), t('manager2.ui.nav.apps'))),
      appsHolder);
  view.append(appsCard);

  let appsShown = null;
  let samples = [];
  let chartsDataInitialized = false;
  let renderedThrough = -Infinity;
  let renderedWindowMs = DEFAULT_WINDOW_MS;
  let windowMs = DEFAULT_WINDOW_MS;
  let tickMs = FALLBACK_TICK_MS;
  let stopped = false;
  let timer = 0;
  let failures = 0;
  let running = false;

  const active = () => !stopped && lifecycle.active();
  const stop = () => {
    if (stopped) return;
    stopped = true;
    if (timer) lifecycle.cancelTimeout(timer);
    timer = 0;
  };
  lifecycle.onCleanup(stop);

  function renderApps(apps) {
    const answer = JSON.stringify(apps);
    if (answer === appsShown) return;
    appsShown = answer;

    // Do not replace a focused application link on every poll. When the list
    // really changes, put focus back on the same link if it still exists.
    const focused = appsHolder.contains(document.activeElement)
        ? document.activeElement.getAttribute('href') : null;
    clear(appsHolder);
    appsHolder.append(table({
      columns: [
        {
          key: 'path',
          label: t('manager2.ui.col.path'),
          render: (app) => el('a', {
            href: appUrl(app),
            onclick: (event) => {
              event.preventDefault();
              navigate(appRoute(app));
            },
          }, appLabel(app.path || '', app.version || '')),
        },
        {
          key: 'state',
          label: t('manager2.ui.col.state'),
          render: (app) => stateBadge(app.state || (app.available ? 'RUNNABLE' : 'STOPPED')),
        },
        {
          key: 'activeSessions',
          label: t('manager2.ui.col.sessions'),
          numeric: true,
          render: (app) => orDash(app.activeSessions),
        },
      ],
      rows: apps,
      rowKey: (app) => (app.host || '') + ' ' + appLabel(app.path || '', app.version || ''),
      empty: t('manager2.ui.apps.noApps'),
    }));
    if (focused) {
      const again = Array.from(appsHolder.querySelectorAll('a'))
          .find((link) => link.getAttribute('href') === focused);
      if (again) again.focus();
    }
  }

  function render(data) {
    windowMs = positiveNumber(data.windowMs, windowMs);
    tickMs = positiveNumber(data.tickMs, tickMs);
    subtitle.textContent = t('manager2.ui.dashboard.subtitle', formatDuration(windowMs), tickMs / 1000);

    const sample = samples.length > 0 ? samples[samples.length - 1] : null;
    if (sample) {
      kpiRefs.heap.value.textContent = formatBytes(sample.heapUsed);
      kpiRefs.heap.sub.textContent = t('manager2.ui.dashboard.of', formatBytes(sample.heapMax));
      kpiRefs.threads.value.textContent = orDash(sample.threadsBusy) + ' / ' + orDash(sample.threadsMax);
      kpiRefs.sessions.value.textContent = orDash(sample.sessions);
      // The first sample has no baseline, so its rates are null and the
      // formatting helpers deliberately show a dash.
      kpiRefs.rps.value.textContent = formatRate(sample.rps);
      kpiRefs.errors.value.textContent = formatRate(sample.eps);
    }

    for (const chart of [heap.chart, threads.chart, rate.chart, bytes.chart]) chart.windowMs = windowMs;
    const latestTimestamp = samples.length > 0 ? samples[samples.length - 1].ts : -Infinity;
    const resetCharts = !chartsDataInitialized || windowMs !== renderedWindowMs || latestTimestamp < renderedThrough;
    if (resetCharts) {
      heap.chart.setData(samples.map((sample) => [sample.ts, [sample.heapUsed, sample.heapCommitted]]));
      threads.chart.setData(samples.map((sample) => [sample.ts, [sample.threadsBusy]]));
      rate.chart.setData(samples.map((sample) => [sample.ts, [sample.rps, sample.eps]]));
      bytes.chart.setData(samples.map((sample) => [sample.ts, [sample.bpsSent, sample.bpsRecv]]));
      chartsDataInitialized = true;
    } else {
      for (const sample of samples) {
        if (sample.ts <= renderedThrough) continue;
        heap.chart.push(sample.ts, [sample.heapUsed, sample.heapCommitted]);
        threads.chart.push(sample.ts, [sample.threadsBusy]);
        rate.chart.push(sample.ts, [sample.rps, sample.eps]);
        bytes.chart.push(sample.ts, [sample.bpsSent, sample.bpsRecv]);
      }
    }
    renderedThrough = latestTimestamp;
    renderedWindowMs = windowMs;
    describe(heap.canvas, t('manager2.ui.dashboard.chart.heap'), heap.chart,
        [t('manager2.ui.dashboard.legend.used'), t('manager2.ui.dashboard.legend.committed')], windowMs);
    describe(threads.canvas, t('manager2.ui.dashboard.chart.threads'), threads.chart,
        [t('manager2.ui.dashboard.kpi.busyThreads')], windowMs);
    describe(rate.canvas, t('manager2.ui.dashboard.chart.requestRate'), rate.chart,
        [t('manager2.ui.dashboard.legend.requestsPerSecond'), t('manager2.ui.dashboard.legend.errorsPerSecond')],
        windowMs);
    describe(bytes.canvas, t('manager2.ui.dashboard.chart.network'), bytes.chart,
        [t('manager2.ui.dashboard.legend.sentPerSecond'), t('manager2.ui.dashboard.legend.receivedPerSecond')],
        windowMs);

    renderApps(Array.isArray(data.apps) ? data.apps : []);
  }

  function schedule(delay) {
    if (!active() || document.hidden || timer) return;
    const wait = positiveNumber(delay, FALLBACK_TICK_MS);
    timer = lifecycle.setTimeout(() => {
      timer = 0;
      tick().catch(() => {
        // A malformed response or a rendering error must not permanently stop
        // the live view. The next cycle can recover.
        if (active()) schedule(FALLBACK_TICK_MS);
      });
    }, wait);
  }

  async function tick() {
    if (!active() || running || document.hidden) return;
    running = true;
    try {
      const since = samples.length > 0 ? samples[samples.length - 1].ts : 0;
      const path = '/api/status/history' + (since > 0 ? '?since=' + encodeURIComponent(since) : '');
      try {
        const data = await get(path, { signal: lifecycle.signal });
        if (!active()) return;

        windowMs = positiveNumber(data && data.windowMs, windowMs);
        tickMs = positiveNumber(data && data.tickMs, tickMs);
        const incoming = data && Array.isArray(data.samples) ? data.samples : [];
        const byTimestamp = new Map(samples.map((sample) => [sample.ts, sample]));
        for (const sample of incoming) {
          if (!sample) continue;
          const timestamp = Number(sample.ts);
          if (!Number.isFinite(timestamp)) continue;
          // The first request asks for the whole window. Later requests use the
          // last timestamp and must only add samples newer than that timestamp.
          if (since > 0 && timestamp <= since) continue;
          byTimestamp.set(timestamp, { ...sample, ts: timestamp });
        }
        samples = Array.from(byTimestamp.values()).sort((left, right) => left.ts - right.ts);
        if (samples.length > 0) {
          const cutoff = samples[samples.length - 1].ts - windowMs;
          samples = samples.filter((sample) => sample.ts >= cutoff);
        }
        render({ ...(data || {}), samples });
        failures = 0;
        schedule(tickMs);
      } catch (error) {
        // Keep the last good snapshot and retry after the normal fallback
        // interval. Navigation also lands here after aborting the request, but
        // active() then prevents any new render or timer.
        if (active()) {
          failures++;
          subtitle.textContent = t('manager2.ui.common.staleData');
          const delay = Math.min(FALLBACK_TICK_MS * (2 ** Math.min(failures - 1, 4)), 30000);
          schedule(delay);
        }
      }
    } finally {
      running = false;
    }
  }

  lifecycle.listen(document, 'visibilitychange', () => {
    if (document.hidden) {
      if (timer) {
        lifecycle.cancelTimeout(timer);
        timer = 0;
      }
      return;
    }
    if (active() && !running && !timer) {
      tick().catch(() => {
        if (active()) schedule(FALLBACK_TICK_MS);
      });
    }
  });

  await tick();
  return stop;
}
