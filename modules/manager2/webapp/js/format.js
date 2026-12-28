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

import { locale, numberFormatter } from './i18n.js';

function missing(value) {
  return value === null || value === undefined || value === '' || Number.isNaN(Number(value));
}

function integer() {
  return numberFormatter({ maximumFractionDigits: 0 });
}

function decimal(digits = 1) {
  return numberFormatter({ minimumFractionDigits: digits, maximumFractionDigits: digits });
}

export function formatBytes(value) {
  if (missing(value)) return '-';
  const number = Number(value);
  const absolute = Math.abs(number);
  if (absolute < 1024) return integer().format(number) + ' B';
  if (absolute < 1024 * 1024) return decimal().format(number / 1024) + ' KiB';
  if (absolute < 1024 * 1024 * 1024) return decimal().format(number / 1024 / 1024) + ' MiB';
  return decimal(2).format(number / 1024 / 1024 / 1024) + ' GiB';
}

export function formatRate(value) {
  if (missing(value)) return '-';
  return decimal().format(Number(value)) + '/s';
}

export function formatMs(value) {
  if (missing(value)) return '-';
  const number = Number(value);
  if (Math.abs(number) < 1000) return integer().format(number) + ' ms';
  return decimal(2).format(number / 1000) + ' s';
}

export function formatMicros(value) {
  if (missing(value)) return '-';
  const number = Number(value);
  if (Math.abs(number) < 1000) return integer().format(number) + ' \u00b5s';
  const milliseconds = number / 1000;
  if (Math.abs(milliseconds) < 10) {
    return numberFormatter({ maximumFractionDigits: 1 }).format(milliseconds) + ' ms';
  }
  return formatMs(milliseconds);
}

export function formatSeconds(value) {
  if (missing(value)) return '-';
  const number = Number(value);
  if (Math.abs(number) < 60) return integer().format(number) + ' s';
  if (Math.abs(number) < 3600) {
    return integer().format(Math.floor(number / 60)) + ' min ' + integer().format(Math.round(number % 60)) + ' s';
  }
  return integer().format(Math.floor(number / 3600)) + ' h ' +
      integer().format(Math.floor((number % 3600) / 60)) + ' min';
}

export function formatDuration(milliseconds) {
  if (missing(milliseconds)) return '-';
  const seconds = Math.max(0, Math.floor(Number(milliseconds) / 1000));
  const days = Math.floor(seconds / 86400);
  const hours = Math.floor((seconds % 86400) / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  if (days > 0) return integer().format(days) + ' d ' + integer().format(hours) + ' h';
  if (hours > 0) return integer().format(hours) + ' h ' + integer().format(minutes) + ' min';
  if (minutes > 0) return integer().format(minutes) + ' min';
  return integer().format(seconds) + ' s';
}

const dateFormatterCache = new Map();

function dateFormatter(kind, options) {
  const key = locale + '|' + kind;
  if (!dateFormatterCache.has(key)) {
    dateFormatterCache.set(key, new Intl.DateTimeFormat(locale, options));
  }
  return dateFormatterCache.get(key);
}

export function formatTimestamp(value) {
  if (!value) return '-';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '-' : dateFormatter('dateTime').format(date);
}

export function formatTime(value) {
  if (!value) return '-';
  const date = new Date(value);
  return Number.isNaN(date.getTime())
      ? '-' : dateFormatter('time', { timeStyle: 'medium' }).format(date);
}

export function orDash(value) {
  return value === null || value === undefined ? '-' : String(value);
}

/** The filename-like segment used by the application detail route. */
export function appSegment(contextPath, version) {
  contextPath = contextPath || '';
  const name = contextPath === '' ? 'ROOT' : contextPath.replace(/^\//, '').replace(/\//g, '#');
  return encodeURIComponent(version ? name + '##' + version : name);
}

/** Decode an application segment into the path and version sent to the API. */
export function appOf(segment) {
  const at = segment.indexOf('##');
  const name = at >= 0 ? segment.substring(0, at) : segment;
  return {
    path: name === 'ROOT' ? '' : '/' + name.replace(/#/g, '/'),
    version: at >= 0 ? segment.substring(at + 2) : '',
  };
}

export function appLabel(contextPath, version) {
  contextPath = contextPath || '';
  return (contextPath === '' ? '/' : contextPath) + (version ? '##' + version : '');
}

export function shortClassName(name) {
  if (!name) return '-';
  name = String(name);
  const dot = name.lastIndexOf('.');
  return dot >= 0 ? name.substring(dot + 1) : name;
}

export function parseList(value) {
  return String(value || '').split(',').map((item) => item.trim()).filter(Boolean);
}
