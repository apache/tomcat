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

import { appUrl } from './config.js';

let messages = Object.create(null);
const formatterCache = new Map();

/** The locale selected by the server, not the browser's raw header. */
export let locale = 'en';

/**
 * Load only the public manager2.ui messages. Rendering is deliberately
 * explicit: callers await this once during boot instead of each component
 * independently requesting translations.
 */
export async function loadMessages() {
  try {
    const response = await fetch(appUrl('/i18n'), {
      headers: { Accept: 'application/json' },
      credentials: 'same-origin',
    });
    if (response.ok) {
      const data = await response.json();
      if (data && data.messages && typeof data.messages === 'object') {
        messages = Object.assign(Object.create(null), data.messages);
        if (typeof data.locale === 'string' && data.locale !== locale) {
          locale = data.locale;
          formatterCache.clear();
        }
      }
    }
  } catch (error) {
    // A missing bundle must not prevent the application from booting. The
    // translation function returns the key, which is more useful than a
    // blank page and makes a deployment problem visible.
  }
  document.documentElement.setAttribute('lang', locale);
  return messages;
}

/** Translate a message and replace {0}, {1}, ... placeholders. */
export function t(key, ...args) {
  let text = messages[key];
  if (text === undefined) return key;
  if (args.length > 0) {
    text = text.replace(/\{(\d+)\}/g, (match, index) => {
      const value = args[Number(index)];
      return value === undefined ? match : String(value);
    });
  }
  return text;
}

export function has(key) {
  return Object.prototype.hasOwnProperty.call(messages, key);
}

export function numberFormatter(options = {}) {
  const key = locale + '|' + JSON.stringify(options);
  if (!formatterCache.has(key)) formatterCache.set(key, new Intl.NumberFormat(locale, options));
  return formatterCache.get(key);
}
