/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { t } from './i18n.js';
import { formatDuration } from './format.js';

// Dependency-free canvas charts. The dashboard uses the summary and
// formatValue properties directly to provide its own localized description;
// canvases without such a description get a useful fallback here.

const LIGHT_PALETTE = [
  '#e7600c', '#2456a6', '#1a7f4b', '#9a3412', '#6d28d9',
  '#0e7490', '#b45309', '#be185d', '#4d7c0f', '#475569',
];
const DARK_PALETTE = [
  '#ff9d66', '#6ea8ff', '#4cc98a', '#f0a36b', '#c4b5fd',
  '#38bdf8', '#fbbf24', '#f472b6', '#a3e635', '#94a3b8',
];

function darkTheme() {
  if (typeof document === 'undefined') return false;
  const theme = document.documentElement.getAttribute('data-theme');
  if (theme === 'dark') return true;
  if (theme === 'light') return false;
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      && window.matchMedia('(prefers-color-scheme: dark)').matches;
}
const DEFAULT_WINDOW_MS = 5 * 60 * 1000;

let styleCacheTheme = null;
const styleCache = new Map();

function themeSignature() {
  if (typeof document === 'undefined') return '';
  const theme = document.documentElement.getAttribute('data-theme') || '';
  return theme + '|' + (darkTheme() ? 'dark' : 'light');
}

function cssVar(name, fallback) {
  if (typeof document === 'undefined' || typeof getComputedStyle !== 'function') return fallback;
  const signature = themeSignature();
  if (signature !== styleCacheTheme) {
    styleCache.clear();
    styleCacheTheme = signature;
  }
  if (styleCache.has(name)) return styleCache.get(name);
  try {
    const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    const result = value || fallback;
    styleCache.set(name, result);
    return result;
  } catch (error) {
    return fallback;
  }
}

function numberOrNull(value) {
  if (value === null || value === undefined || value === '') return null;
  const number = Number(value);
  return Number.isFinite(number) ? number : null;
}

function pixelRatio() {
  if (typeof window === 'undefined') return 1;
  const ratio = Number(window.devicePixelRatio);
  return Number.isFinite(ratio) && ratio > 0 ? ratio : 1;
}

function canvasSize(canvas) {
  const ratio = pixelRatio();
  const rect = typeof canvas.getBoundingClientRect === 'function'
      ? canvas.getBoundingClientRect() : null;
  if (rect && (!(rect.width > 0) || !(rect.height > 0))) return null;
  const width = rect ? rect.width : canvas.clientWidth || (canvas.width ? canvas.width / ratio : 0);
  const height = rect ? rect.height : canvas.clientHeight || (canvas.height ? canvas.height / ratio : 0);
  if (!(width > 0 && height > 0)) return null;
  return { width, height, ratio };
}

function prepareCanvas(canvas, fallbackLabel, explicitLabel = false) {
  if (!canvas || typeof canvas.setAttribute !== 'function') {
    throw new TypeError('A canvas element is required');
  }
  const existingRole = typeof canvas.getAttribute === 'function' ? canvas.getAttribute('role') : null;
  if (!existingRole) canvas.setAttribute('role', 'img');
  const existingLabel = typeof canvas.getAttribute === 'function'
      ? (canvas.getAttribute('aria-label') || '') : '';
  const baseLabel = explicitLabel ? fallbackLabel
      : (existingLabel || fallbackLabel || t('manager2.ui.common.noData'));
  const ownsLabel = explicitLabel || !existingLabel;
  if (ownsLabel) canvas.setAttribute('aria-label', baseLabel);
  // Canvas fallback content is read by browsers which do not support canvas.
  // Do not replace fallback content supplied by the caller.
  if (!existingLabel && !canvas.textContent && baseLabel) canvas.textContent = baseLabel;
  return { baseLabel, ownsLabel };
}

function watchResize(canvas, callback, onRemoved = null) {
  let observer = null;
  let removalObserver = null;
  let themeObserver = null;
  let removeWindowListener = null;
  let removeMediaListener = null;
  let disposed = false;
  let wasConnected = Boolean(canvas.isConnected);
  const target = canvas.parentElement || canvas;
  const redraw = () => {
    if (!disposed) callback();
  };
  const dispose = () => {
    if (disposed) return;
    disposed = true;
    if (observer) {
      observer.disconnect();
      observer = null;
    }
    if (removalObserver) {
      removalObserver.disconnect();
      removalObserver = null;
    }
    if (themeObserver) {
      themeObserver.disconnect();
      themeObserver = null;
    }
    if (removeWindowListener) {
      removeWindowListener();
      removeWindowListener = null;
    }
    if (removeMediaListener) {
      removeMediaListener();
      removeMediaListener = null;
    }
  };

  if (typeof ResizeObserver !== 'undefined' && target) {
    try {
      observer = new ResizeObserver(redraw);
      observer.observe(target);
    } catch (error) {
      observer = null;
    }
  }
  if (!observer && typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
    window.addEventListener('resize', redraw);
    removeWindowListener = () => window.removeEventListener('resize', redraw);
  }

  // A route can be left without an explicit chart cleanup callback. Watching
  // removal as well as resizing releases the observer when that happens.
  if (onRemoved && typeof MutationObserver !== 'undefined') {
    const ownerDocument = canvas.ownerDocument;
    const root = ownerDocument && (ownerDocument.documentElement || ownerDocument);
    if (root) {
      try {
        removalObserver = new MutationObserver(() => {
          if (disposed) return;
          if (canvas.isConnected) {
            wasConnected = true;
            return;
          }
          if (wasConnected) {
            dispose();
            onRemoved();
          }
        });
        removalObserver.observe(root, { childList: true, subtree: true });
      } catch (error) {
        if (removalObserver) removalObserver.disconnect();
        removalObserver = null;
      }
    }
  }

  // Redraw when the explicit theme or the operating-system theme changes.
  if (typeof document !== 'undefined' && typeof MutationObserver !== 'undefined') {
    try {
      themeObserver = new MutationObserver(redraw);
      themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    } catch (error) {
      themeObserver = null;
    }
  }
  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const listener = () => redraw();
    if (media.addEventListener) {
      media.addEventListener('change', listener);
      removeMediaListener = () => media.removeEventListener('change', listener);
    } else if (media.addListener) {
      media.addListener(listener);
      removeMediaListener = () => media.removeListener(listener);
    }
  }

  return { observer, dispose };
}

function chartLifecycle(opts, lifecycle) {
  return lifecycle || (opts && (opts.lifecycle || opts.pageLifecycle)) || null;
}

function registerCleanup(chart, lifecycle) {
  if (lifecycle && typeof lifecycle.onCleanup === 'function') {
    lifecycle.onCleanup(() => chart.destroy());
  }
}

function formatted(chart, value) {
  try {
    return String(chart.formatValue(value));
  } catch (error) {
    return String(value);
  }
}

function rollingWindow(chart) {
  const value = Number(chart.windowMs);
  return Number.isFinite(value) && value > 0 ? value : DEFAULT_WINDOW_MS;
}

function trimPoints(points, windowMs) {
  let latest = -Infinity;
  for (const pointsForSeries of points.values()) {
    if (pointsForSeries.length > 0) {
      latest = Math.max(latest, pointsForSeries[pointsForSeries.length - 1][0]);
    }
  }
  if (!Number.isFinite(latest)) return;
  const cutoff = latest - windowMs;
  for (const [index, pointsForSeries] of points.entries()) {
    let first = 0;
    while (first < pointsForSeries.length && pointsForSeries[first][0] < cutoff) first++;
    if (first > 0) pointsForSeries.splice(0, first);
    if (pointsForSeries.length === 0) points.delete(index);
  }
}

function sortPoints(points) {
  for (const pointsForSeries of points.values()) {
    pointsForSeries.sort((left, right) => left[0] - right[0]);
  }
}

function niceStep(rawStep) {
  if (!(rawStep > 0) || !Number.isFinite(rawStep)) return 1;
  const exponent = Math.floor(Math.log10(rawStep));
  const fraction = rawStep / Math.pow(10, exponent);
  let nice;
  if (fraction <= 1) nice = 1;
  else if (fraction <= 2) nice = 2;
  else if (fraction <= 2.5) nice = 2.5;
  else if (fraction <= 5) nice = 5;
  else nice = 10;
  return nice * Math.pow(10, exponent);
}

function binaryScale(value) {
  let scale = 1;
  const absolute = Math.abs(value);
  while (absolute >= scale * 1024) scale *= 1024;
  return scale;
}

function chartDomain(points, windowMs, axis = {}) {
  let minimumTime = Infinity;
  let maximumTime = -Infinity;
  let minimumValue = Infinity;
  let maximumValue = -Infinity;
  for (const pointsForSeries of points.values()) {
    for (const [time, value] of pointsForSeries) {
      minimumTime = Math.min(minimumTime, time);
      maximumTime = Math.max(maximumTime, time);
      minimumValue = Math.min(minimumValue, value);
      maximumValue = Math.max(maximumValue, value);
    }
  }
  if (!Number.isFinite(minimumTime)) {
    const now = Date.now();
    return { timeMin: now - windowMs, timeMax: now,
      valueMin: 0, valueMax: 1, valueStep: 1, divisions: 1 };
  }
  if (maximumTime - minimumTime < 1000) {
    const middle = (minimumTime + maximumTime) / 2;
    minimumTime = middle - 500;
    maximumTime = middle + 500;
  }
  const base = axis.base === 1024 ? 1024 : 10;
  const integerAxis = Boolean(axis.integer);
  const targetDivisions = Number.isInteger(axis.divisions) && axis.divisions > 0
      ? axis.divisions : 5;

  // Including zero makes rates and byte counts readable without hiding
  // negative values when a series actually goes below zero.
  let valueMin = Math.min(0, minimumValue);
  let valueMax = Math.max(0, maximumValue);
  if (valueMin === valueMax) valueMax = valueMin + 1;

  const range = valueMax - valueMin;
  const scale = base === 1024 ? binaryScale(Math.max(Math.abs(valueMin), Math.abs(valueMax))) : 1;
  let step;
  if (integerAxis) {
    step = Math.max(1, Math.ceil(niceStep(range / targetDivisions)));
  } else {
    step = niceStep((range / scale) / targetDivisions) * scale;
    if (base === 1024 && scale === 1) step = Math.max(1, step);
  }
  if (!(step > 0) || !Number.isFinite(step)) step = 1;

  const floorSteps = Math.floor(valueMin / step + 1e-9);
  const ceilSteps = Math.ceil(valueMax / step - 1e-9);
  valueMin = floorSteps * step;
  valueMax = ceilSteps * step;
  if (Math.abs(valueMin) < step * 1e-9) valueMin = 0;
  if (valueMax <= valueMin) valueMax = valueMin + step;
  const divisions = Math.max(1, Math.round((valueMax - valueMin) / step));
  return { timeMin: minimumTime, timeMax: maximumTime,
    valueMin, valueMax, valueStep: step, divisions };
}

/** Multi-series rolling line chart. */
export class LineChart {
  /**
   * @param {HTMLCanvasElement} canvas
   * @param {object} opts { series, windowMs, formatValue, label, lifecycle }
   * @param {object} lifecycle optional PageLifecycle (or pass it in opts)
   */
  constructor(canvas, opts = {}, lifecycle = null) {
    opts = opts || {};
    this.canvas = canvas;
    this.series = Array.isArray(opts.series) ? opts.series.map((series) => {
      if (series && typeof series === 'object') return series;
      return { name: String(series == null ? '' : series) };
    }) : [];
    this.windowMs = numberOrNull(opts.windowMs) || DEFAULT_WINDOW_MS;
    this.formatValue = typeof opts.formatValue === 'function'
        ? opts.formatValue : (value) => String(value);
    this.axisBase = opts.axisBase === 1024 ? 1024 : 10;
    this.integerAxis = Boolean(opts.integerAxis);
    this.axisDivisions = Number.isInteger(opts.axisDivisions) && opts.axisDivisions > 0
        ? opts.axisDivisions : 5;
    this.points = new Map();
    this.disposed = false;

    const seriesLabel = this.series.map((series) => series.name).filter(Boolean).join(', ');
    const explicitLabel = opts.label || opts.title || '';
    const accessibility = prepareCanvas(canvas,
        explicitLabel || seriesLabel || t('manager2.ui.common.noData'), Boolean(explicitLabel));
    this.baseLabel = accessibility.baseLabel;
    this.ownsLabel = accessibility.ownsLabel;

    const pageLifecycle = chartLifecycle(opts, lifecycle);
    this.resize = watchResize(canvas, () => this.draw(), pageLifecycle ? null : () => this.destroy());
    this.resizeObserver = this.resize.observer;
    registerCleanup(this, pageLifecycle);
    this.updateAccessibleLabel();
    this.draw();
  }

  /** Replace the rolling history with `[timestamp, values]` entries. */
  setData(entries) {
    if (this.disposed) return;
    const points = new Map();
    const list = Array.isArray(entries) ? entries : [];
    for (const entry of list) {
      if (!Array.isArray(entry)) continue;
      const time = numberOrNull(entry[0]);
      if (time === null) continue;
      const values = Array.isArray(entry[1]) ? entry[1] : [];
      values.forEach((value, index) => {
        const number = numberOrNull(value);
        if (number === null) return;
        if (!points.has(index)) points.set(index, []);
        points.get(index).push([time, number]);
      });
    }
    sortPoints(points);
    trimPoints(points, rollingWindow(this));
    this.points = points;
    this.updateAccessibleLabel();
    this.draw();
  }

  /** Add one sample, with values aligned to the series array. */
  push(timestamp, values) {
    if (this.disposed) return;
    const time = numberOrNull(timestamp);
    if (time === null) return;
    const samples = Array.isArray(values) ? values : (this.series.length === 1 ? [values] : []);
    let needsSort = false;
    samples.forEach((value, index) => {
      const number = numberOrNull(value);
      if (number === null) return;
      if (!this.points.has(index)) this.points.set(index, []);
      const points = this.points.get(index);
      // Polling appends in time order; only sort when a caller supplies an
      // older timestamp.
      if (points.length > 0 && points[points.length - 1][0] > time) needsSort = true;
      points.push([time, number]);
    });
    if (needsSort) sortPoints(this.points);
    trimPoints(this.points, rollingWindow(this));
    this.updateAccessibleLabel();
    this.draw();
  }

  clear() {
    if (this.disposed) return;
    this.points.clear();
    this.updateAccessibleLabel();
    this.draw();
  }

  /**
   * Return newest/minimum/maximum values for each series, or null when a
   * series has no samples. This is also the data source for accessible text.
   */
  summary() {
    return this.series.map((series, index) => {
      const points = this.points.get(index) || [];
      if (points.length === 0) return null;
      let minimum = points[0][1];
      let maximum = points[0][1];
      for (const [, value] of points) {
        minimum = Math.min(minimum, value);
        maximum = Math.max(maximum, value);
      }
      return { last: points[points.length - 1][1], min: minimum, max: maximum };
    });
  }

  accessibleText() {
    const descriptions = this.summary().map((summary, index) => {
      if (!summary) return null;
      const name = this.series[index] && this.series[index].name
          ? this.series[index].name : String(index + 1);
      return t('manager2.ui.dashboard.chart.altSeries', name, formatted(this, summary.last),
          formatted(this, summary.min), formatted(this, summary.max));
    }).filter(Boolean);
    return descriptions.length > 0 ? t('manager2.ui.dashboard.chart.alt', this.baseLabel,
        formatDuration(rollingWindow(this)), descriptions.join('; ')) : this.baseLabel;
  }

  updateAccessibleLabel() {
    // An externally supplied label (the dashboard supplies a localized one)
    // remains authoritative. Only canvases without one are updated here.
    if (!this.ownsLabel || this.disposed) return;
    this.canvas.setAttribute('aria-label', this.accessibleText());
  }

  draw() {
    if (this.disposed) return;
    const size = canvasSize(this.canvas);
    if (!size) return;
    const { width, height, ratio } = size;
    const pixelWidth = Math.max(1, Math.round(width * ratio));
    const pixelHeight = Math.max(1, Math.round(height * ratio));
    if (this.canvas.width !== pixelWidth) this.canvas.width = pixelWidth;
    if (this.canvas.height !== pixelHeight) this.canvas.height = pixelHeight;
    const context = typeof this.canvas.getContext === 'function'
        ? this.canvas.getContext('2d') : null;
    if (!context) return;
    if (typeof context.setTransform === 'function') context.setTransform(ratio, 0, 0, ratio, 0, 0);
    context.clearRect(0, 0, width, height);

    const paddingTop = 8;
    const paddingBottom = 20;
    const domain = chartDomain(this.points, rollingWindow(this), {
      base: this.axisBase,
      integer: this.integerAxis,
      divisions: this.axisDivisions,
    });
    const gridColor = cssVar('--border', '#ddd');
    const textColor = cssVar('--text-faint', '#888');
    context.font = '11px ' + cssVar('--font', 'sans-serif');
    context.fillStyle = textColor;
    context.strokeStyle = gridColor;
    context.lineWidth = 1;

    const divisions = domain.divisions;
    const yLabels = Array.from({ length: divisions + 1 }, (unused, index) => formatted(this,
        domain.valueMin + domain.valueStep * index));
    const maxYLabelWidth = yLabels.reduce((maximum, label) => {
      const measured = typeof context.measureText === 'function' ? context.measureText(label).width : 40;
      return Math.max(maximum, measured);
    }, 0);
    const paddingLeft = Math.min(width * 0.45, Math.max(46, maxYLabelWidth + 12));
    const paddingRight = 8;
    const plotWidth = width - paddingLeft - paddingRight;
    const plotHeight = height - paddingTop - paddingBottom;
    if (plotWidth <= 0 || plotHeight <= 0) return;

    for (let index = 0; index <= divisions; index++) {
      const y = paddingTop + plotHeight - plotHeight * index / divisions;
      context.beginPath();
      context.moveTo(paddingLeft, y);
      context.lineTo(paddingLeft + plotWidth, y);
      context.stroke();
      context.textAlign = 'right';
      context.textBaseline = 'middle';
      context.fillText(yLabels[index], paddingLeft - 6, y);
    }

    context.textBaseline = 'top';
    for (let index = 0; index <= 2; index++) {
      const time = domain.timeMin + (domain.timeMax - domain.timeMin) * index / 2;
      const x = index === 0 ? paddingLeft : index === 2 ? paddingLeft + plotWidth : paddingLeft + plotWidth / 2;
      const date = new Date(time);
      const label = Number.isNaN(date.getTime()) ? ''
          : date.toLocaleTimeString([], { hour12: false });
      context.textAlign = index === 0 ? 'left' : index === 2 ? 'right' : 'center';
      context.fillText(label, x, paddingTop + plotHeight + 6);
    }

    this.series.forEach((series, index) => {
      const points = this.points.get(index);
      if (!points || points.length === 0) return;
      const color = series.color || palette(index);
      context.strokeStyle = color;
      context.fillStyle = color;
      context.lineWidth = 1.8;
      context.lineJoin = 'round';
      context.lineCap = 'round';
      if (points.length === 1) {
        const [time, value] = points[0];
        const x = paddingLeft + plotWidth * (time - domain.timeMin)
            / (domain.timeMax - domain.timeMin);
        const y = paddingTop + plotHeight - plotHeight * (value - domain.valueMin)
            / (domain.valueMax - domain.valueMin);
        if (typeof context.arc === 'function' && typeof context.fill === 'function') {
          context.beginPath();
          context.arc(x, y, 2.5, 0, 2 * Math.PI);
          context.fill();
        }
        return;
      }
      context.beginPath();
      points.forEach(([time, value], pointIndex) => {
        const x = paddingLeft + plotWidth * (time - domain.timeMin)
            / (domain.timeMax - domain.timeMin);
        const y = paddingTop + plotHeight - plotHeight * (value - domain.valueMin)
            / (domain.valueMax - domain.valueMin);
        if (pointIndex === 0) context.moveTo(x, y);
        else context.lineTo(x, y);
      });
      context.stroke();
    });
  }

  /** Disconnect observers and remove fallback listeners. Idempotent. */
  destroy() {
    if (this.disposed) return;
    this.disposed = true;
    if (this.resize) this.resize.dispose();
  }

  dispose() {
    this.destroy();
  }
}

/** Semicircular radial gauge. */
export class Gauge {
  constructor(canvas, opts = {}, lifecycle = null) {
    opts = opts || {};
    this.canvas = canvas;
    this.value = 0;
    this.max = 1;
    this.formatValue = typeof opts.formatValue === 'function'
        ? opts.formatValue : (value) => String(value);
    this.disposed = false;
    const explicitLabel = opts.label || opts.title || '';
    const accessibility = prepareCanvas(canvas,
        explicitLabel || t('manager2.ui.common.noData'), Boolean(explicitLabel));
    this.baseLabel = accessibility.baseLabel;
    // A gauge's value is the useful part of its accessible name, even when
    // the caller supplied a short label such as "CPU".
    this.ownsLabel = true;

    const pageLifecycle = chartLifecycle(opts, lifecycle);
    this.resize = watchResize(canvas, () => this.draw(), pageLifecycle ? null : () => this.destroy());
    this.resizeObserver = this.resize.observer;
    registerCleanup(this, pageLifecycle);
    this.updateAccessibleLabel();
    this.draw();
  }

  set(value, max) {
    if (this.disposed) return;
    const nextValue = numberOrNull(value);
    this.value = nextValue === null ? 0 : nextValue;
    if (max !== undefined) {
      const nextMax = numberOrNull(max);
      if (nextMax !== null) this.max = nextMax;
    }
    this.updateAccessibleLabel();
    this.draw();
  }

  ratio() {
    return this.max > 0 ? Math.max(0, Math.min(1, this.value / this.max)) : 0;
  }

  summary() {
    return { value: this.value, max: this.max, ratio: this.ratio() };
  }

  updateAccessibleLabel() {
    if (this.disposed) return;
    this.canvas.setAttribute('aria-label', this.baseLabel + ': '
        + formatted(this, this.value) + ' / ' + formatted(this, this.max));
  }

  draw() {
    if (this.disposed) return;
    const size = canvasSize(this.canvas);
    if (!size) return;
    const { width, height, ratio: pixelRatioValue } = size;
    const pixelWidth = Math.max(1, Math.round(width * pixelRatioValue));
    const pixelHeight = Math.max(1, Math.round(height * pixelRatioValue));
    if (this.canvas.width !== pixelWidth) this.canvas.width = pixelWidth;
    if (this.canvas.height !== pixelHeight) this.canvas.height = pixelHeight;
    const context = typeof this.canvas.getContext === 'function'
        ? this.canvas.getContext('2d') : null;
    if (!context || typeof context.arc !== 'function') return;
    if (typeof context.setTransform === 'function') {
      context.setTransform(pixelRatioValue, 0, 0, pixelRatioValue, 0, 0);
    }
    context.clearRect(0, 0, width, height);

    const centerX = width / 2;
    const centerY = height - 8;
    const radius = Math.min(width / 2 - 10, height - 18);
    if (radius <= 0) return;
    const start = Math.PI;
    const end = 2 * Math.PI;
    const valueRatio = this.ratio();

    context.lineCap = 'round';
    context.lineWidth = 10;
    context.beginPath();
    context.arc(centerX, centerY, radius, start, end);
    context.strokeStyle = cssVar('--bg-inset', '#eee');
    context.stroke();

    if (valueRatio > 0) {
      const color = valueRatio > 0.9 ? cssVar('--danger', '#c00')
          : valueRatio > 0.75 ? cssVar('--warn', '#a60') : cssVar('--ok', '#1a7');
      context.beginPath();
      context.arc(centerX, centerY, radius, start, start + (end - start) * valueRatio);
      context.strokeStyle = color;
      context.stroke();
    }
  }

  destroy() {
    if (this.disposed) return;
    this.disposed = true;
    if (this.resize) this.resize.dispose();
  }

  dispose() {
    this.destroy();
  }
}

export function palette(index) {
  const number = Number(index);
  const integer = Number.isFinite(number) ? Math.trunc(number) : 0;
  const normalized = ((integer % LIGHT_PALETTE.length) + LIGHT_PALETTE.length) % LIGHT_PALETTE.length;
  const fallback = (darkTheme() ? DARK_PALETTE : LIGHT_PALETTE)[normalized];
  return cssVar('--chart-' + (normalized + 1), fallback);
}
