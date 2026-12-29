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

// Small hand-written canvas charts: lines over a window of time. No dependencies.

const KIB = 1024;

/**
 * The values that the axis of a chart names: round ones, from zero to the first at or above the highest value. An axis
 * was divided into quarters of the highest value, whatever they were (72.9, 145.8, ...), and for a number of threads
 * that is 0 or 1 it read 1, 1, 1, 0, 0.
 *
 * @param {number} highest the highest value of the chart
 * @param {string} kind 'bytes' (steps of 1, 2, 4, ... 512 of a unit), 'whole' (whole numbers) or 'number'
 * @param {number} most the highest number of steps
 * @returns {number[]} the values, lowest first
 */
export function axisValues(highest, kind, most = 4) {
  // Nothing happened: a line along the bottom
  if (highest === 0) return [0, kind === 'bytes' ? KIB : 1];
  let step;
  if (kind === 'bytes') {
    step = 1;
    while (step * most < highest) step *= 2;
  } else {
    // 1, 2 or 5 of a power of ten
    const rough = Math.max(highest / most, kind === 'whole' ? 1 : 0.05);
    const power = Math.pow(10, Math.floor(Math.log10(rough) + 1e-9));
    step = [1, 2, 5, 10].find((factor) => factor * power >= rough - 1e-9) * power;
  }
  const count = Math.max(1, Math.ceil(highest / step - 1e-9));
  // Rounded: three steps of 0.1 are 0.30000000000000004
  return Array.from({ length: count + 1 }, (_, i) => Number((i * step).toPrecision(12)));
}

/**
 * How the axis writes one of its values.
 *
 * @param {number} value the value
 * @param {string} kind the kind of the values, see axisValues
 * @returns {string} the value, with its unit when it is a number of bytes
 */
export function axisText(value, kind) {
  if (kind !== 'bytes') return String(value);
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB'];
  let unit = 0;
  while (value >= KIB && unit < units.length - 1) {
    value /= KIB;
    unit++;
  }
  return Number(value.toFixed(2)) + ' ' + units[unit];
}

const SECOND = 1000;
const MINUTE = 60 * SECOND;
const HOUR = 60 * MINUTE;
const TIME_STEPS = [
  ...[1, 2, 5, 10, 15, 30].map((n) => n * SECOND), ...[1, 2, 5, 10, 15, 30].map((n) => n * MINUTE),
  ...[1, 2, 3, 6, 12, 24].map((n) => n * HOUR),
];

/**
 * The times that the axis of a large chart names: round ones in the time of the user, such as every full minute.
 *
 * @param {number} from the first moment of the chart
 * @param {number} to the last one
 * @param {number} most the highest number of steps
 * @returns {{step: number, values: number[]}} the milliseconds from one to the next, and the times
 */
export function timeValues(from, to, most) {
  const step = TIME_STEPS.find((ms) => (to - from) / ms <= most) || 24 * HOUR;
  const zone = new Date(to).getTimezoneOffset() * MINUTE;
  const values = [];
  for (let ts = Math.ceil((from - zone) / step) * step + zone; ts <= to; ts += step) values.push(ts);
  return { step, values };
}

/**
 * Lines over the last minutes. The chart draws; what it says in words is the business of the page, which is told when
 * a moment is pointed at: with the pointer, a finger, or the arrow keys.
 */
export class LineChart {

  /**
   * @param {HTMLCanvasElement} canvas where to draw
   * @param {object} opts {
   *          series: [{ name, color: the name of a colour of the style sheet, dashed }],
   *          hidden: the numbers of the series that are not drawn, a Set that can change before a draw(),
   *          kind: the kind of the values, see axisValues,
   *          formatTime(ts, seconds): how the axis writes a time, with its seconds or without,
   *          format(value): how a value is written next to the mark of a large chart,
   *          large: whether the chart has the room for a finer axis and for the values of the moment that is marked,
   *          onSelect(ts): called with the time of the sample that is pointed at, or with null }
   */
  constructor(canvas, opts) {
    this.canvas = canvas;
    this.series = opts.series;
    this.hidden = opts.hidden;
    this.kind = opts.kind;
    this.formatTime = opts.formatTime;
    this.format = opts.format;
    this.large = opts.large;
    this.onSelect = opts.onSelect;
    this.windowMs = 10 * 60 * 1000;
    // Samples that are further apart than this are not joined: nothing is known of the time between them.
    this.gapMs = Infinity;
    this.entries = []; // [ts, [the value of each series]], oldest first
    this.selected = null;
    this.plot = null;
    this.resizeObserver = new ResizeObserver(() => this.draw());
    this.resizeObserver.observe(canvas);
    canvas.addEventListener('pointermove', (event) => this.point(event));
    canvas.addEventListener('pointerdown', (event) => this.point(event));
    // A finger is taken away to read what it pointed at
    canvas.addEventListener('pointerleave', (event) => {
      if (event.pointerType === 'mouse') this.onSelect(null);
    });
    canvas.addEventListener('keydown', (event) => this.key(event));
  }

  /** Stop to follow the size of the page. */
  destroy() {
    this.resizeObserver.disconnect();
  }

  /**
   * @param {Array<[number, (number|null)[]]>} entries the samples, oldest first: the time and the value of each
   *          series, null where there is none
   */
  setData(entries) {
    this.entries = entries;
    if (this.selected !== null && (entries.length === 0 || this.selected < entries[0][0])) {
      this.selected = null;
    }
    this.draw();
  }

  /** Mark a moment, or none (null). */
  select(ts) {
    this.selected = ts;
    this.draw();
  }

  /** The values of all series at the moment that is marked, or the newest. */
  current() {
    return this.nearest(this.selected) || this.newest();
  }

  newest() {
    return this.entries[this.entries.length - 1] || null;
  }

  /**
   * What the chart shows, as figures, for who cannot see it: for every series the newest, the lowest and the highest
   * value and the average, or null for a series without values.
   *
   * @returns {Array<{last: number, min: number, max: number, average: number}|null>} one entry for each series
   */
  summary() {
    return this.series.map((s, i) => {
      const values = this.entries.map(([, all]) => all[i]).filter(isValue);
      if (values.length === 0) return null;
      return {
        last: values[values.length - 1],
        min: values.reduce((a, b) => Math.min(a, b)),
        max: values.reduce((a, b) => Math.max(a, b)),
        average: values.reduce((a, b) => a + b) / values.length,
      };
    });
  }

  /** The numbers of the series that are drawn. */
  shown() {
    return this.series.map((s, i) => i).filter((i) => !this.hidden.has(i));
  }

  isDrawn(value, i) {
    return isValue(value) && !this.hidden.has(i);
  }

  nearest(ts) {
    if (ts === null) return null;
    let best = null;
    for (const entry of this.entries) {
      if (best === null || Math.abs(entry[0] - ts) < Math.abs(best[0] - ts)) best = entry;
    }
    return best;
  }

  point(event) {
    if (!this.plot || this.entries.length === 0) return;
    const { left, width, from, to } = this.plot;
    const x = event.clientX - this.canvas.getBoundingClientRect().left;
    this.onSelect(this.nearest(from + (to - from) * (x - left) / width)[0]);
  }

  key(event) {
    const last = this.entries.length - 1;
    if (last < 0 || event.ctrlKey || event.metaKey || event.altKey) return;
    if (event.key === 'Escape') {
      this.onSelect(null);
      return;
    }
    const current = this.current();
    const at = this.entries.indexOf(current);
    // A tenth of the window
    const far = Math.max(1, Math.round(this.entries.length / 10));
    const to = {
      ArrowLeft: at - 1, ArrowDown: at - 1, ArrowRight: at + 1, ArrowUp: at + 1,
      PageDown: at - far, PageUp: at + far, Home: 0, End: last,
    }[event.key];
    if (to === undefined) return;
    event.preventDefault();
    this.onSelect(this.entries[Math.max(0, Math.min(to, last))][0]);
  }

  draw() {
    const canvas = this.canvas;
    const dpr = window.devicePixelRatio || 1;
    const rect = canvas.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return;
    // In whole pixels, which is what a canvas has: compared with a size that is not a whole number (a zoom of
    // 125%), the canvas never had the size that was wanted and was made anew at every drawing.
    const pixelWidth = Math.round(rect.width * dpr);
    const pixelHeight = Math.round(rect.height * dpr);
    if (canvas.width !== pixelWidth || canvas.height !== pixelHeight) {
      canvas.width = pixelWidth;
      canvas.height = pixelHeight;
    }
    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, rect.width, rect.height);

    // Of what is drawn only: next to a line of megabytes, one of a few bytes lies on the bottom
    const highest = this.entries.reduce((max, [, values]) => values.reduce(
        (a, b, i) => (this.isDrawn(b, i) ? Math.max(a, b) : a), max), 0);
    const ticks = axisValues(highest, this.kind, this.large ? 8 : 4);
    const texts = ticks.map((value) => axisText(value, this.kind));
    const top = ticks[ticks.length - 1];

    ctx.font = (this.large ? '12.5px ' : '11.5px ') + getComputedStyle(canvas).fontFamily;
    // As much room as the longest text needs: with a fixed one the first digits were cut off
    let left = Math.ceil(Math.max(...texts.map((text) => ctx.measureText(text).width))) + 8;
    let right = 6;
    // The whole window, also when there are samples for a part of it only
    const to = this.entries.length > 0 ? this.entries[this.entries.length - 1][0] : Date.now();
    const from = to - this.windowMs;
    // The times of a large chart can be at its very ends, with half of their text outside
    const timeWidth = this.large ? Math.ceil(ctx.measureText(this.formatTime(to, true)).width) : 0;
    left = Math.max(left, timeWidth / 2);
    right = Math.max(right, timeWidth / 2);
    const plotTop = 8;
    const width = rect.width - left - right;
    const height = rect.height - plotTop - 22;
    this.plot = { left, width, from, to };
    const xOf = (ts) => left + width * (ts - from) / (to - from);
    const yOf = (value) => plotTop + height - height * value / top;

    const textColor = cssColor(canvas, '--text-faint');
    ctx.strokeStyle = cssColor(canvas, '--border');
    ctx.fillStyle = textColor;
    ctx.lineWidth = 1;
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    ticks.forEach((value, i) => {
      const y = Math.round(yOf(value)) + 0.5;
      line(ctx, left, y, left + width, y);
      ctx.fillText(texts[i], left - 8, y);
    });
    ctx.textBaseline = 'top';
    if (this.large) {
      const { step, values } = timeValues(from, to, Math.max(1, Math.floor(width / (timeWidth + 16))));
      ctx.textAlign = 'center';
      values.forEach((ts) => {
        const x = Math.round(xOf(ts)) + 0.5;
        line(ctx, x, plotTop, x, plotTop + height);
        ctx.fillText(this.formatTime(ts, step < MINUTE), x, plotTop + height + 8);
      });
    } else {
      // The first and the last time inside the ends of the axis: centred on them, the last one was cut off
      ['left', 'center', 'right'].forEach((align, i) => {
        ctx.textAlign = align;
        ctx.fillText(this.formatTime(from + (to - from) * i / 2), left + width * i / 2, plotTop + height + 8);
      });
    }

    ctx.save();
    ctx.beginPath();
    ctx.rect(left, 0, width + 6, plotTop + height + 2);
    ctx.clip();
    // The first series on top
    this.shown().reverse().forEach((i) => {
      ctx.beginPath();
      let previous = null;
      for (const [ts, values] of this.entries) {
        if (!isValue(values[i])) continue;
        if (previous === null || ts - previous > this.gapMs) ctx.moveTo(xOf(ts), yOf(values[i]));
        else ctx.lineTo(xOf(ts), yOf(values[i]));
        previous = ts;
      }
      ctx.strokeStyle = cssColor(canvas, this.series[i].color);
      ctx.lineWidth = 2;
      ctx.lineJoin = 'round';
      ctx.setLineDash(this.series[i].dashed ? [5, 4] : []);
      ctx.stroke();
      ctx.setLineDash([]);
    });
    ctx.restore();

    const marked = this.nearest(this.selected);
    if (marked) {
      ctx.strokeStyle = textColor;
      ctx.lineWidth = 1;
      const x = Math.round(xOf(marked[0])) + 0.5;
      line(ctx, x, plotTop, x, plotTop + height);
      marked[1].forEach((value, i) => {
        if (!this.isDrawn(value, i)) return;
        ctx.beginPath();
        ctx.arc(x, yOf(value), 4, 0, 2 * Math.PI);
        ctx.fillStyle = cssColor(canvas, this.series[i].color);
        ctx.fill();
        // A ring in the colour of the card keeps the points apart from the lines and from each other
        ctx.strokeStyle = cssColor(canvas, '--bg-card');
        ctx.lineWidth = 2;
        ctx.stroke();
      });
      if (this.large) this.drawValues(ctx, marked, x, plotTop + 8);
    }
  }

  /** The time and the values of the moment that is marked, in a box next to the mark. */
  drawValues(ctx, [ts, values], x, y) {
    const rowHeight = 20;
    const shown = this.shown();
    const rows = shown.map((i) => this.series[i].name + ' ' + this.format(values[i]));
    const time = this.formatTime(ts, true);
    const width = 20 + Math.ceil(Math.max(ctx.measureText(time).width,
        ...rows.map((row) => ctx.measureText(row).width + 24)));
    const height = rowHeight * (rows.length + 1) + 12;
    // On the other side of the mark where there is no room
    const left = x + 12 + width > this.plot.left + this.plot.width ? x - 12 - width : x + 12;
    ctx.beginPath();
    ctx.roundRect(left, y, width, height, 6);
    ctx.fillStyle = cssColor(this.canvas, '--bg-card');
    ctx.fill();
    ctx.strokeStyle = cssColor(this.canvas, '--border-control');
    ctx.lineWidth = 1;
    ctx.stroke();
    ctx.textAlign = 'left';
    ctx.textBaseline = 'middle';
    ctx.fillStyle = cssColor(this.canvas, '--text-soft');
    ctx.fillText(time, left + 10, y + 6 + rowHeight / 2);
    rows.forEach((row, i) => {
      const series = this.series[shown[i]];
      const middle = y + 6 + rowHeight * (i + 1.5);
      ctx.strokeStyle = cssColor(this.canvas, series.color);
      ctx.lineWidth = 3;
      ctx.setLineDash(series.dashed ? [5, 4] : []);
      line(ctx, left + 10, middle, left + 26, middle);
      ctx.setLineDash([]);
      ctx.fillStyle = cssColor(this.canvas, '--text');
      ctx.fillText(row, left + 34, middle);
    });
  }
}

function isValue(value) {
  return value !== null && value !== undefined && !Number.isNaN(value);
}

function line(ctx, x1, y1, x2, y2) {
  ctx.beginPath();
  ctx.moveTo(x1, y1);
  ctx.lineTo(x2, y2);
  ctx.stroke();
}

// A colour of the style sheet as the canvas understands it. The value of a colour is light-dark(...), which only the
// style sheet resolves: it is read back from the canvas element, which has the theme of the page.
function cssColor(canvas, name) {
  canvas.style.color = 'var(' + name + ')';
  return getComputedStyle(canvas).color;
}
