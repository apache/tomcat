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
import { t } from './i18n.js';

export { BASE } from './config.js';

let csrfToken = null;
let redirected = false;
let authenticationFailed = false;

const BOUNCE_GUARD_MS = 8000;
const BOUNCE_GUARD_KEY = 'manager2.authBounce';

export class ApiError extends Error {
  constructor(message, { status = 0, code = null, auth = false } = {}) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.auth = auth;
  }
}

export class AuthError extends ApiError {
  constructor() {
    super(t('manager2.ui.api.unauthenticated'), { status: 401, code: 'UNAUTHENTICATED', auth: true });
    this.name = 'AuthError';
  }
}

export function isAuthError(error) {
  return error instanceof AuthError || Boolean(error && error.auth);
}

export function isPage(contentType, text) {
  return (contentType || '').toLowerCase().includes('text/html')
      || /^\s*<!DOCTYPE/i.test(text || '')
      || /^\s*<html/i.test(text || '');
}

function rememberToken(response) {
  const token = response.headers.get('X-CSRF-Token');
  if (token) csrfToken = token;
}

function authenticationRequired() {
  redirectToLogin();
  throw new AuthError();
}

export function isAuthenticationFailed() {
  return authenticationFailed;
}

export function resetAuthenticationState() {
  redirected = false;
  authenticationFailed = false;
}

async function errorFromResponse(response, text) {
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch (error) {
    data = null;
  }
  let message = data && data.message ? data.message : t('manager2.ui.api.requestFailed', response.status);
  if (response.status === 403 && !data) message = t('manager2.ui.api.forbidden');
  return new ApiError(message, {
    status: response.status,
    code: data && data.error ? data.error : null,
  });
}

function parseBody(text) {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch (error) {
    // A few diagnostic endpoints intentionally return text. Returning the
    // text here keeps the client useful without weakening error handling.
    return text;
  }
}

function linkedRequestSignal(externalSignal, timeoutMs) {
  const controller = new AbortController();
  let removeExternalListener = () => {};
  if (externalSignal) {
    if (externalSignal.aborted) controller.abort();
    else {
      const abort = () => controller.abort();
      externalSignal.addEventListener('abort', abort, { once: true });
      removeExternalListener = () => externalSignal.removeEventListener('abort', abort);
    }
  }
  const timer = timeoutMs > 0 ? setTimeout(() => controller.abort(), timeoutMs) : 0;
  return {
    signal: controller.signal,
    timedOut: () => controller.signal.aborted && !(externalSignal && externalSignal.aborted),
    cancel: () => {
      if (timer) clearTimeout(timer);
      removeExternalListener();
    },
  };
}

/**
 * Perform an API request. `options.signal` is normally the PageLifecycle
 * signal, so leaving a page also cancels its in-flight request.
 */
export async function api(method, path, body, options = {}) {
  method = method.toUpperCase();
  const headers = new Headers(options.headers || {});
  headers.set('Accept', 'application/json');
  const multipart = typeof FormData !== 'undefined' && body instanceof FormData;
  if (body !== undefined && body !== null && !multipart) headers.set('Content-Type', 'application/json');
  if (method !== 'GET' && method !== 'HEAD') {
    if (!csrfToken) throw new ApiError(t('manager2.ui.api.csrfTokenMissing'));
    headers.set('X-CSRF-Token', csrfToken);
  }

  let payload;
  if (multipart) payload = body;
  else if (body !== undefined && body !== null) payload = JSON.stringify(body);

  const request = linkedRequestSignal(options.signal,
      options.timeoutMs === undefined ? 30000 : options.timeoutMs);
  let response;
  let text;
  try {
    response = await fetch(appUrl(path), {
      method,
      headers,
      body: payload,
      credentials: 'same-origin',
      signal: request.signal,
    });
    rememberToken(response);
    text = await response.text();
  } catch (error) {
    if (request.timedOut()) {
      throw new ApiError(t('manager2.ui.api.requestTimeout'), { code: 'TIMEOUT' });
    }
    throw error;
  } finally {
    request.cancel();
  }

  if (response.redirected || response.status === 401) authenticationRequired();
  const html = isPage(response.headers.get('Content-Type'), text);
  if (!response.ok) throw await errorFromResponse(response, text);
  // FORM authentication forwards to the login page with status 200. An API
  // never returns HTML, so this is always an expired session, not data.
  if (html) authenticationRequired();
  if (options.responseType === 'text') return text;
  return parseBody(text);
}

export function get(path, options = {}) {
  return api('GET', path, undefined, options);
}

export function getCsrfToken() {
  return csrfToken;
}

export function setCsrfToken(token) {
  csrfToken = token || null;
}

/** Keep the old helper available to callers which used the original client. */
export function signedOut() {
  authenticationFailed = true;
  redirectToLogin();
  return Promise.reject(new AuthError());
}

/** Send the browser through FORM authentication without losing the deep link. */
export function redirectToLogin() {
  authenticationFailed = true;
  if (redirected) return;
  redirected = true;
  let last = 0;
  try {
    last = Number(window.sessionStorage.getItem(BOUNCE_GUARD_KEY)) || 0;
    window.sessionStorage.setItem(BOUNCE_GUARD_KEY, String(Date.now()));
  } catch (error) {
    // Storage can be unavailable in a locked-down browser. The in-memory
    // guard still prevents a loop for this document.
  }
  const now = Date.now();
  if (now - last < BOUNCE_GUARD_MS) {
    window.location.replace(appUrl('/'));
  } else {
    window.location.assign(window.location.href);
  }
}

/**
 * Download a file without ever saving an HTML login/error page as the file.
 * The caller supplies the desired filename; the server remains authoritative
 * for the actual bytes.
 */
export async function download(path, filename, options = {}) {
  const request = linkedRequestSignal(options.signal,
      options.timeoutMs === undefined ? 0 : options.timeoutMs);
  let response;
  let blob;
  try {
    response = await fetch(appUrl(path), { credentials: 'same-origin', signal: request.signal });
    rememberToken(response);
    const contentType = response.headers.get('Content-Type') || '';
    if (response.redirected || response.status === 401) {
      if (response.body && typeof response.body.cancel === 'function') {
        try {
          await response.body.cancel();
        } catch (error) {
          // The redirect is handled below even when the body cannot be cancelled.
        }
      }
      authenticationRequired();
    }
    if (!response.ok) {
      throw await errorFromResponse(response, await response.text());
    }
    const reader = response.body && typeof response.body.getReader === 'function'
        ? response.body.getReader() : null;
    if (!reader) {
      const buffer = await response.arrayBuffer();
      const prefix = new TextDecoder().decode(buffer.slice(0, 512));
      if (isPage(contentType, prefix)) authenticationRequired();
      // Keep the original bytes. Decoding and re-encoding a log as text could
      // change a non-UTF-8 file or a file containing a BOM.
      blob = new Blob([buffer], { type: contentType || 'application/octet-stream' });
    } else {
      // Read the prefix before turning the chunks into a Blob so a login or
      // error page is never saved as a log file. The original chunks are kept
      // intact, and no whole-file ArrayBuffer copy is needed.
      const chunks = [];
      let prefixBytes = new Uint8Array(0);
      let prefixChecked = false;
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value && value.length > 0) chunks.push(value);
        if (!prefixChecked && value && value.length > 0) {
          const remaining = 512 - prefixBytes.length;
          if (remaining > 0) {
            const part = value.length > remaining ? value.subarray(0, remaining) : value;
            const merged = new Uint8Array(prefixBytes.length + part.length);
            merged.set(prefixBytes);
            merged.set(part, prefixBytes.length);
            prefixBytes = merged;
          }
          if (prefixBytes.length >= 512) {
            prefixChecked = true;
            if (isPage(contentType, new TextDecoder().decode(prefixBytes))) {
              try {
                await reader.cancel();
              } catch (error) {
                // The authentication response still takes precedence.
              }
              authenticationRequired();
            }
          }
        }
      }
      if (!prefixChecked && isPage(contentType, new TextDecoder().decode(prefixBytes))) {
        authenticationRequired();
      }
      blob = new Blob(chunks, { type: contentType || 'application/octet-stream' });
    }
  } catch (error) {
    if (request.timedOut()) throw new ApiError(t('manager2.ui.api.requestTimeout'), { code: 'TIMEOUT' });
    throw error;
  } finally {
    request.cancel();
  }
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename || path.split('/').pop() || 'download';
  anchor.hidden = true;
  document.body.append(anchor);
  anchor.click();
  anchor.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/**
 * Multipart upload with progress. XHR is intentionally used here: fetch does
 * not expose upload progress in all supported browsers. Authentication and
 * response parsing follow the same rules as api().
 */
export function uploadWithProgress(path, formData, onProgress, options = {}) {
  return new Promise((resolve, reject) => {
    if (!csrfToken) {
      reject(new ApiError(t('manager2.ui.api.csrfTokenMissing')));
      return;
    }
    if (options.signal && options.signal.aborted) {
      reject(new ApiError(t('manager2.ui.common.cancel'), { status: 0 }));
      return;
    }
    const xhr = new XMLHttpRequest();
    const abort = () => xhr.abort();
    const removeAbortListener = () => {
      if (options.signal) options.signal.removeEventListener('abort', abort);
    };
    xhr.open('POST', appUrl(path));
    // Large uploads over slow links must not be cut off by a fixed total
    // timeout. Callers can opt into one explicitly by passing timeoutMs.
    xhr.timeout = options.timeoutMs === undefined ? 0 : options.timeoutMs;
    xhr.responseType = 'text';
    xhr.setRequestHeader('Accept', 'application/json');
    xhr.setRequestHeader('X-CSRF-Token', csrfToken);
    if (options.signal) options.signal.addEventListener('abort', abort, { once: true });
    xhr.addEventListener('loadend', removeAbortListener);
    xhr.upload.addEventListener('progress', (event) => {
      if (event.lengthComputable && onProgress) onProgress(Math.round(event.loaded / event.total * 100));
    });
    xhr.addEventListener('load', () => {
      const token = xhr.getResponseHeader('X-CSRF-Token');
      if (token) csrfToken = token;
      const text = xhr.responseText || '';
      const html = isPage(xhr.getResponseHeader('Content-Type'), text);
      if (xhr.status === 401 || (xhr.status >= 200 && xhr.status < 300 && html)) {
        redirectToLogin();
        reject(new AuthError());
        return;
      }
      if (xhr.status === 403 && html) {
        reject(new ApiError(t('manager2.ui.api.forbidden'), { status: xhr.status, code: 'FORBIDDEN' }));
        return;
      }
      let data = null;
      try {
        data = text ? JSON.parse(text) : null;
      } catch (error) {
        data = null;
      }
      if (xhr.status < 200 || xhr.status >= 300) {
        const message = data && data.message ? data.message : t('manager2.ui.apps.uploadFailedStatus', xhr.status);
        reject(new ApiError(message, { status: xhr.status, code: data && data.error }));
        return;
      }
      resolve(data !== null ? data : text);
    });
    xhr.addEventListener('timeout', () => reject(new ApiError(t('manager2.ui.api.requestTimeout'), { code: 'TIMEOUT' })));
    xhr.addEventListener('error', () => reject(new ApiError(t('manager2.ui.apps.uploadNetworkError'))));
    xhr.addEventListener('abort', () => reject(new ApiError(t('manager2.ui.common.cancel'), { status: 0 })));
    try {
      xhr.send(formData);
    } catch (error) {
      removeAbortListener();
      reject(error);
    }
  });
}
