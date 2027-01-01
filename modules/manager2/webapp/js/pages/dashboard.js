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
import { t, locale, numberFormatter } from '../i18n.js';
import { el, icon, formatBytes, formatRate, formatDuration, formatTime, appStateBadge, drawn, modal, orDash,
    pageHead, said } from '../ui.js';
import { LineChart } from '../charts.js';
import { pageEnd } from '../page.js';
import { live } from '../live.js';
import { appName, appPlace, appUrl, logLink, pageLink } from './apps.js';

// How long to wait for the next samples while the server has not said how often it takes one.
const FALLBACK_TICK_MS = 2000;

// How many problems are listed; the applications among the others are on their own page.
const PROBLEMS_MAX = 5;

const formatBytesRate = (value) => formatBytes(value) + '/s';
// A number of things: whole, but for an average
const formatCount = (value) => numberFormatter({ maximumFractionDigits: 1, useGrouping: false }).format(value);

// The charts: the figures of a sample they show, first what a chart is about. The second line is dashed, so that the
// two can be told apart without their colours.
const CHARTS = [
  {
    title: 'manager2.ui.dashboard.chart.heap', kind: 'bytes', format: formatBytes,
    lines: [
      ['heapUsed', 'manager2.ui.dashboard.legend.used'], ['heapCommitted', 'manager2.ui.dashboard.legend.reserved'],
    ],
  },
  {
    title: 'manager2.ui.dashboard.chart.threads', kind: 'whole', format: formatCount,
    lines: [['threadsBusy', 'manager2.ui.dashboard.legend.busy']],
  },
  {
    title: 'manager2.ui.dashboard.chart.requestRate', kind: 'number', format: formatRate,
    lines: [['rps', 'manager2.ui.dashboard.legend.requests'], ['eps', 'manager2.ui.dashboard.legend.errors']],
  },
  {
    title: 'manager2.ui.dashboard.chart.network', kind: 'bytes', format: formatBytesRate,
    lines: [['bpsSent', 'manager2.ui.dashboard.legend.sent'], ['bpsRecv', 'manager2.ui.dashboard.legend.received']],
  },
];

/**
 * A figure: what it is, its value, a line about it, and how much of its limit it is when it has one. The line stays as
 * it is when it is given here, and changes with the value otherwise.
 */
function tile(label, line = null) {
  const value = el('span', { class: 'kpi-value' }, '-');
  const sub = el('span', { class: 'kpi-sub' }, line);
  const bar = el('div', {});
  const meter = el('div', { class: 'progress', hidden: true, 'aria-hidden': 'true' }, bar);
  return {
    card: el('div', { class: 'card kpi' }, el('span', { class: 'kpi-label' }, label), value, sub, meter),
    show(text, note = '', part = null) {
      value.textContent = text;
      if (line === null) sub.textContent = note;
      meter.hidden = part === null;
      if (part !== null) bar.style.width = Math.min(100, part * 100) + '%';
    },
  };
}

/**
 * A chart, and its figures at the moment that is pointed at, or else the newest: what a card and the large view of a
 * chart have in common.
 *
 * @param {object} spec one of CHARTS
 * @param {object} page {
 *          hidden: for each of CHARTS the numbers of the lines that are not shown,
 *          select(ts): called with the time of the sample that is pointed at, or null,
 *          toggle(spec, i): called to show a line, or to hide it }
 * @param {boolean} large whether it is the large view
 */
function chartView(spec, page, large = false) {
  const title = t(spec.title);
  const canvas = el('canvas', {
    tabindex: '0', role: 'slider', 'aria-label': title, 'aria-roledescription': t('manager2.ui.dashboard.chart.role'),
    'aria-valuemin': '0', 'aria-valuemax': '0', 'aria-valuenow': '0', 'aria-valuetext': '-',
  });
  const figures = spec.lines.map(() => el('strong', {}, '-'));
  const time = el('span', { class: 'chart-time' });
  const textOf = (value) => (value === null || value === undefined ? '-' : spec.format(value));
  const hidden = page.hidden.get(spec);
  const chart = new LineChart(canvas, {
    series: spec.lines.map(([, label], i) => (
      { name: t(label), color: i === 0 ? '--chart-1' : '--chart-2', dashed: i > 0 })),
    hidden,
    kind: spec.kind,
    formatTime: (ts, seconds) => (seconds ? formatTime(ts)
        : new Date(ts).toLocaleTimeString(locale, { hour: 'numeric', minute: '2-digit' })),
    format: textOf,
    large,
    onSelect: page.select,
  });
  // What the lines are, with a piece of each. One that is in the way of another can be hidden.
  const names = chart.series.map((s, i) => {
    const name = [el('span', { class: 'chart-key' + (s.dashed ? ' second' : '') }), s.name];
    return chart.series.length === 1 ? name : el('button', {
      type: 'button', class: 'chart-switch', title: t('manager2.ui.dashboard.chart.switch', s.name),
      onclick: () => page.toggle(spec, i),
    }, el('span', {}), name);
  });

  /** What a screen reader says for the chart: the moment that was gone to, or else what the whole of it shows. */
  function describe() {
    const { entries, selected, windowMs } = chart;
    const current = chart.current();
    if (!current) return;
    canvas.setAttribute('aria-valuemax', String(entries.length - 1));
    canvas.setAttribute('aria-valuenow', String(entries.indexOf(current)));
    if (hidden.size === chart.series.length) {
      canvas.setAttribute('aria-valuetext', t('manager2.ui.dashboard.chart.none'));
      return;
    }
    const ofLines = (text) => chart.series.map((s, i) => (hidden.has(i) ? null : text(s.name, i))).filter(Boolean);
    const summary = chart.summary();
    canvas.setAttribute('aria-valuetext', selected !== null
        ? t('manager2.ui.dashboard.chart.at', formatTime(current[0]),
            ofLines((name, i) => name + ' ' + textOf(current[1][i])).join(', '))
        : t('manager2.ui.dashboard.chart.alt', formatDuration(windowMs), ofLines((name, i) => (summary[i]
            ? t('manager2.ui.dashboard.chart.altSeries', name, textOf(summary[i].last), textOf(summary[i].min),
                textOf(summary[i].max)) : null)).join('; ')));
  }

  /** The lines that are to be seen, after one of them was hidden or shown. */
  function showLines() {
    if (names.length > 1) {
      names.forEach((button, i) => {
        button.setAttribute('aria-pressed', String(!hidden.has(i)));
        button.firstChild.replaceChildren(icon(hidden.has(i) ? 'eye-off' : 'eye', 16));
      });
    }
    chart.draw();
    describe();
  }
  showLines();

  function showFigures() {
    // The large view has the moment that is pointed at in the chart itself
    const current = large ? chart.newest() : chart.current();
    figures.forEach((node, i) => { node.textContent = textOf(current ? current[1][i] : null); });
    time.textContent = !large && current && chart.selected !== null ? formatTime(current[0])
        : t('manager2.ui.dashboard.now');
  }

  return {
    spec,
    title,
    canvas,
    time,
    figures,
    names,
    textOf,
    chart,
    showLines,
    show(data) {
      chart.windowMs = data.windowMs;
      chart.gapMs = Math.max(30000, 3 * data.tickMs);
      chart.setData(data.samples.map((s) => [s.ts, spec.lines.map(([figure]) => s[figure])]));
      showFigures();
      // Not while the keyboard is on the chart: every new sample would be read out
      if (document.activeElement !== canvas) describe();
    },
    select(ts) {
      chart.select(ts);
      showFigures();
      describe();
    },
  };
}

/** A chart in a card of the page. */
function chartCard(spec, page) {
  const view = chartView(spec, page);
  const label = t('manager2.ui.dashboard.chart.enlarge', view.title);
  view.card = el('div', { class: 'card chart-card' },
      el('div', { class: 'card-title-row' }, el('h3', {}, view.title), view.time,
          el('button', {
            type: 'button', class: 'icon-btn', 'aria-label': label, title: label, 'aria-haspopup': 'dialog',
            onclick: () => page.enlarge(spec),
          }, icon('expand'))),
      view.canvas,
      el('div', { class: 'chart-legend' },
          view.names.map((name, i) => el('span', {}, name, ' ', view.figures[i]))));
  return view;
}

/** The large view of a chart, for a dialog: with the figures of the whole time that it shows. */
function chartDetail(spec, page) {
  const view = chartView(spec, page, true);
  const row = (name, cells) => el('tr', {}, el('th', { scope: 'row' }, name), cells.map((cell) => el('td', {}, cell)));
  const overall = ['min', 'average', 'max'].map((figure) => [figure, spec.lines.map(() => el('span', {}, '-'))]);
  const words = {
    min: 'manager2.ui.dashboard.chart.lowest', average: 'manager2.ui.dashboard.chart.average',
    max: 'manager2.ui.dashboard.chart.highest',
  };
  view.content = el('div', { class: 'chart-detail' },
      view.canvas,
      el('table', { class: 'chart-figures' },
          el('thead', {}, el('tr', {}, el('td', {}),
              view.names.map((name) => el('th', { scope: 'col' }, name)))),
          el('tbody', {}, row(view.time, view.figures),
              overall.map(([figure, cells]) => row(t(words[figure]), cells)))));
  return {
    ...view,
    show(data) {
      view.show(data);
      const summary = view.chart.summary();
      overall.forEach(([figure, cells]) => cells.forEach((cell, i) => {
        cell.textContent = view.textOf(summary[i] ? summary[i][figure] : null);
      }));
    },
  };
}

const CERTIFICATE_PROBLEMS = {
  ENDS_SOON: 'manager2.ui.dashboard.problem.certificateSoon',
  EXPIRED: 'manager2.ui.dashboard.problem.certificateExpired',
  NOT_YET: 'manager2.ui.dashboard.problem.certificateNotYet',
};

/** Whether nothing is wrong yet, but will be if nobody does anything. */
const isWarning = (problem) => problem.validity === 'ENDS_SOON';

/** The text of a problem, for el (see said). */
function problemText(problem) {
  switch (problem.type) {
    case 'application':
      return said('manager2.ui.dashboard.problem.application', appName(problem));
    case 'connector':
      return problem.state === 'failed' ? said('manager2.ui.dashboard.problem.connectorFailed', problem.name)
          : said('manager2.ui.dashboard.problem.connectorStopped', problem.name);
    case 'threads':
      return said('manager2.ui.dashboard.problem.threads', problem.max, problem.connectors.join(', '));
    case 'certificate':
      return said(CERTIFICATE_PROBLEMS[problem.validity], problem.name, problem.connectors.join(', '),
          new Date(problem.ts).toLocaleDateString(locale, { dateStyle: 'medium' }));
    default:
      return said('manager2.ui.dashboard.problem.memory', formatBytes(problem.used), formatBytes(problem.max));
  }
}

/** The way to where more is known about a problem, or null when the account cannot go there. */
function problemLink(problem) {
  if (problem.type === 'threads' || problem.type === 'memory') {
    return pageLink('/monitoring', {}, t('manager2.ui.nav.monitoring'));
  }
  if (!account.manage) return null;
  if (problem.type === 'certificate') return pageLink('/diagnostics', {}, t('manager2.ui.nav.diagnostics'));
  return problem.log !== undefined ? logLink(problem)
      : pageLink('/configuration', {}, t('manager2.ui.nav.configuration'));
}

export async function dashboard(container) {
  // The samples of the window, as the server has sent them so far, and its last answer
  let samples = [];
  let data = null;

  const updates = live({
    load: () => get('/api/status/history' + (samples.length > 0 ? '?since=' + lastTime() : '')),
    show(answer) {
      data = answer;
      // What the page has, plus what is new, as far as it is still in the window
      samples = samples.concat(data.samples.filter((s) => s.ts > lastTime()));
      samples = samples.filter((s) => s.ts >= lastTime() - data.windowMs);
      drawFigures();
      drawApps(data.apps);
      return lastTime();
    },
    every: () => (data ? data.tickMs : FALLBACK_TICK_MS),
    about: () => (data
        ? t('manager2.ui.dashboard.subtitle', formatDuration(data.windowMs), data.tickMs / 1000) : ''),
    // What the server says about itself, or that it says nothing any more
    changed() {
      about.textContent = updates.subtitle.textContent;
      if (updates.silent) drawHealth([], updates.time);
      else if (data) drawHealth(data.problems, null);
    },
  });
  // The line below the title once more, for the large view of a chart, which covers the page
  const about = el('p', { class: 'chart-about' });
  const health = el('div', { class: 'card health', role: 'status' });
  const tiles = {
    heap: tile(t('manager2.ui.dashboard.kpi.heapUsed')),
    threads: tile(t('manager2.ui.dashboard.kpi.busyThreads')),
    sessions: tile(t('manager2.ui.dashboard.kpi.activeSessions')),
    rps: tile(t('manager2.ui.dashboard.kpi.requests')),
    // Which requests they were is in the access log, for who may see it
    eps: tile(t('manager2.ui.dashboard.kpi.errors'), account.manage
        ? pageLink('/access-log?status=errors', {}, t('manager2.ui.dashboard.errorsAre'))
        : t('manager2.ui.dashboard.errorsAre')),
  };
  // The mark goes with the keyboard: it is kept from chart to chart, and taken away when the keyboard leaves them all
  const onLeave = (event) => {
    if (!event.currentTarget.contains(event.relatedTarget)) select(null);
  };
  // The four charts show the same time: what is pointed at in one of them is marked in all.
  const page = { hidden: new Map(CHARTS.map((spec) => [spec, new Set()])), select, toggle, enlarge };
  const charts = CHARTS.map((spec) => chartCard(spec, page));
  const appCounts = el('span', { class: 'hint' });
  const appList = el('ul', { class: 'app-list' });
  container.append(el('div', { class: 'dashboard' },
      pageHead(t('manager2.ui.dashboard.title'), updates.subtitle, updates.button),
      health,
      el('div', { class: 'grid tiles' }, Object.values(tiles).map((figure) => figure.card)),
      el('div', { class: 'grid chart-grid', onfocusout: onLeave }, charts.map((chart) => chart.card)),
      el('div', { class: 'card' },
          el('div', { class: 'card-title-row' }, el('h3', {}, t('manager2.ui.nav.apps')), appCounts), appList)));

  function select(ts) {
    charts.forEach((chart) => chart.select(ts));
  }

  /** Show a line of a chart, or hide it: in its card and in its large view. */
  function toggle(spec, i) {
    const hidden = page.hidden.get(spec);
    if (!hidden.delete(i)) hidden.add(i);
    charts.filter((chart) => chart.spec === spec).forEach((chart) => chart.showLines());
  }

  /** Show a chart as large as the window allows. It goes on with the others while it is open. */
  function enlarge(spec) {
    const detail = chartDetail(spec, page);
    detail.content.addEventListener('focusout', onLeave);
    charts.push(detail);
    if (data) detail.show({ ...data, samples });
    modal({
      title: detail.title,
      content: [about, updates.warning, detail.content],
      onClose() {
        charts.splice(charts.indexOf(detail), 1);
        detail.chart.destroy();
        select(null);
      },
    });
    // The arrow keys go along the chart at once
    detail.canvas.focus();
  }

  // ---------------- Drawing ----------------

  /** The first line of the page: whether something is wrong. */
  const drawHealth = drawn(health, (problems, oldFrom) => {
    const warning = problems.length > 0 && problems.every(isWarning);
    const look = oldFrom !== null || warning ? 'warn' : problems.length > 0 ? 'bad' : 'good';
    health.className = 'card health ' + look;
    const row = (name, ...content) => health.append(icon(name, 22), el('div', {}, content));
    if (oldFrom !== null) {
      row('warning', el('strong', {}, t('manager2.ui.live.noAnswer')),
          oldFrom > 0 ? el('p', {}, said('manager2.ui.live.oldFigures', formatTime(oldFrom))) : null);
    } else if (problems.length === 0) {
      row('check', el('strong', {}, t('manager2.ui.dashboard.noProblems')),
          el('p', {}, t('manager2.ui.dashboard.checked')));
    } else {
      const more = problems.slice(PROBLEMS_MAX);
      const [one, several] = warning
          ? ['manager2.ui.dashboard.certificateSoon', 'manager2.ui.dashboard.certificatesSoon']
          : ['manager2.ui.dashboard.oneProblem', 'manager2.ui.dashboard.problems'];
      row(warning ? 'warning' : 'error', el('strong', {},
          problems.length === 1 ? t(one) : t(several, problems.length)),
      el('ul', {}, problems.slice(0, PROBLEMS_MAX)
          .map((problem) => el('li', {}, el('span', {}, problemText(problem)), problemLink(problem))),
          more.length > 0 ? el('li', {}, t('manager2.ui.dashboard.moreProblems', more.length)) : null));
    }
  });

  const drawApps = drawn(appList, (apps) => {
    const states = ['running', 'starting', 'failed', 'stopped']
        .map((state) => [state, apps.filter((app) => app.state === state).length])
        .filter(([, count]) => count > 0);
    const words = {
      running: 'manager2.ui.dashboard.count.running', starting: 'manager2.ui.dashboard.count.starting',
      failed: 'manager2.ui.dashboard.count.failed', stopped: 'manager2.ui.dashboard.count.stopped',
    };
    appCounts.textContent = states.map(([state, count]) => t(words[state], count)).join(', ');
    appList.append(...(apps.length === 0 ? [el('li', { class: 'empty' }, t('manager2.ui.apps.noApps'))]
        : apps.map((app) => el('li', {},
            el('div', {},
                account.manage ? pageLink(appUrl(app), { class: 'app-name' }, appName(app))
                    : el('span', { class: 'app-name' }, appName(app)),
                el('div', { class: 'app-place' }, app.displayName ? appPlace(app) + ' \u00b7 ' : '',
                    app.activeSessions === 1 ? t('manager2.ui.dashboard.oneSession')
                        : t('manager2.ui.apps.sessionCount', app.activeSessions))),
            appStateBadge(app.state)))));
  });

  const lastTime = () => (samples.length > 0 ? samples[samples.length - 1].ts : 0);

  function drawFigures() {
    const sample = samples[samples.length - 1];
    if (!sample) return;
    const highest = (figure, format) => {
      const values = samples.map((s) => s[figure]).filter((value) => value !== null);
      return values.length === 0 ? '' : t('manager2.ui.dashboard.highest', format(Math.max(...values)));
    };
    const limit = (max, format) => (max > 0 ? t('manager2.ui.live.of', format(max)) : '');
    tiles.heap.show(formatBytes(sample.heapUsed), limit(sample.heapMax, formatBytes),
        sample.heapMax > 0 ? sample.heapUsed / sample.heapMax : null);
    tiles.threads.show(orDash(sample.threadsBusy), limit(sample.threadsMax, String),
        sample.threadsMax > 0 ? sample.threadsBusy / sample.threadsMax : null);
    tiles.sessions.show(String(sample.sessions), highest('sessions', String));
    // The server works out the rates from two samples: the first one has none
    tiles.rps.show(formatRate(sample.rps), highest('rps', formatRate));
    tiles.eps.show(formatRate(sample.eps));
    charts.forEach((chart) => chart.show({ ...data, samples }));
  }

  // A finger that taps next to the charts takes the mark away
  const onTap = (event) => {
    if (event.pointerType !== 'mouse' && !(event.target instanceof HTMLCanvasElement)) select(null);
  };
  // The charts are drawn with the colours of the theme, also while nothing new comes in
  const redraw = () => charts.forEach((chart) => chart.chart.draw());
  const themeObserver = new MutationObserver(redraw);
  themeObserver.observe(document.documentElement, { attributeFilter: ['data-theme'] });
  const end = pageEnd();
  window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', redraw, { signal: end });
  document.addEventListener('pointerdown', onTap, { signal: end });
  end.addEventListener('abort', () => {
    themeObserver.disconnect();
    charts.forEach((chart) => chart.chart.destroy());
  });

  await updates.start();
}
