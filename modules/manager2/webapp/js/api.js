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

// Base path of the web application, derived from the location of this
// script so the webapp can be deployed under any context path.
// e.g. this file lives at {context}/js/api.js -> BASE = {context}
export const BASE = new URL('.', import.meta.url).pathname.replace(/js\/$/, '').replace(/\/$/, '');

import { t } from './i18n.js';
import { hasUnsent, pageEnd } from './page.js';

let csrfToken = null;

// How long a page waits for an answer. Without an end, a request that is never answered left the page empty for good.
const ANSWER_MS = 30000;

/**
 * What the account can do, as far as a page has to know: `manage` is whether it can do more than look at the status
 * of the server. What an account can never use is left out of the pages. The server decides about each request, all
 * the same.
 */
export const account = { manage: false };

/**
 * Perform a JSON API request.
 * <p>
 * What a page asks for ends with the page: a browser has only a few connections to a server, and the next page had to
 * wait for the answers that nobody wanted any more. Whoever asked gets no answer then, neither a result nor an error.
 * A change is never given up. The server makes it whether or not somebody waits, and it can take long: some
 * applications need minutes to start.
 *
 * @param {string} method HTTP method
 * @param {string} path   API path, e.g. /api/apps
 * @param {object|FormData} [body] JSON body or multipart data
 * @param {boolean} [again] whether this is the second try with the token of a new session
 * @returns {Promise<object|string>} parsed JSON payload (or raw text for
 *          endpoints that return plain text)
 */
export async function api(method, path, body, again = false) {
  const headers = { Accept: 'application/json' };

  if (body instanceof FormData) {
    // multipart: the browser sets the content type with the boundary
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (method !== 'GET' && method !== 'HEAD') {
    if (!csrfToken) {
      throw new Error(t('manager2.ui.api.csrfTokenMissing'));
    }
    headers['X-CSRF-Token'] = csrfToken;
  }

  let payload;
  if (body instanceof FormData) {
    payload = body;
  } else if (body !== undefined) {
    payload = JSON.stringify(body);
  }

  const page = pageEnd();
  const reads = method === 'GET';
  let resp;
  let text;
  try {
    resp = await fetch(BASE + path, {
      method,
      headers,
      body: payload,
      credentials: 'same-origin',
      signal: reads ? AbortSignal.any([page, AbortSignal.timeout(ANSWER_MS)]) : null,
    });
    text = await resp.text();
  } catch (err) {
    if (reads && page.aborted) return new Promise(() => {});
    // The browser says "Failed to fetch", or something else that is not for a reader.
    throw new Error(err.name === 'TimeoutError' ? t('manager2.ui.api.noAnswer', ANSWER_MS / 1000)
        : t('manager2.ui.api.unreachable'));
  }

  const token = resp.headers.get('X-CSRF-Token');
  if (token) {
    csrfToken = token;
  }

  // Unauthenticated: the container redirected to the login page, or the
  // response is a 401.
  if (resp.redirected || resp.status === 401) {
    return signedOut();
  }

  const isHtml = isPage(resp.headers.get('Content-Type'), text);

  // Error (4xx/5xx): surface the message to the page. Even when the error
  // body is HTML (the container's error page), this is not an
  // unauthenticated condition and must not trigger a login redirect.
  if (!resp.ok) {
    let data = null;
    try {
      data = JSON.parse(text);
    } catch (e) {
      data = null;
    }
    // The operations of the classic manager begin the reason with a mark for scripts, which is not for a reader.
    let message = (data && data.message && data.message.replace(/^FAIL - /gm, ''))
        || t('manager2.ui.api.requestFailed', resp.status);
    if (resp.status === 403 && !data) {
      // The container's HTML 403 page: the signed-in account lacks the
      // role required for this endpoint (e.g. manager-status on a
      // manager-gui-only API).
      message = t('manager2.ui.api.forbidden');
    }
    // The session is another one than before: somebody has signed in again in another tab, to go on here (see
    // signedOut). The answer has brought the token of that session.
    if (!again && data && data.error === 'CSRF') return api(method, path, body, true);
    const err = new Error(message);
    err.code = data && data.error;
    err.status = resp.status;
    err.data = data;
    throw err;
  }

  // Unauthenticated: with FORM authentication the container does not answer
  // a 401, it forwards the request to the login page, so the response is a
  // 200 with the login page HTML instead of JSON (the API servlets only
  // ever produce JSON, so a 200 HTML response can only be the login page).
  if (isHtml) {
    return signedOut();
  }

  let data = null;
  try {
    data = JSON.parse(text);
  } catch (e) {
    data = null;
  }

  return data !== null ? data : text;
}

/**
 * Whether an answer is a page and not data. The API only ever answers with JSON, so a page that comes back with
 * the status of a success can only be the login page, which the server shows in place of any answer when nobody is
 * signed in.
 *
 * @param {string|null} contentType the Content-Type of the answer
 * @param {string} text the body of the answer
 * @returns {boolean} true for an HTML page
 */
export function isPage(contentType, text) {
  return (contentType || '').toLowerCase().includes('text/html')
      || /^\s*<!DOCTYPE/i.test(text)
      || /^\s*<html/i.test(text);
}

/**
 * Nobody is signed in any more: the browser is sent to the login page, and whoever asked gets no answer, neither
 * a result nor an error. The page is on its way out. An error at this point was shown by every page the way it
 * shows a request that failed, with the one word "unauthenticated" as its message, until the login page came.
 * <p>
 * The page stays when something on it would be lost: a text that somebody had worked on for longer than the session
 * lasts was gone at the moment it was to be saved.
 *
 * @returns {Promise<never>} a promise that is never settled, or one with the error that says what to do
 */
export function signedOut() {
  if (hasUnsent()) return Promise.reject(new Error(t('manager2.ui.api.signedOut')));
  redirectToLogin();
  return new Promise(() => {});
}

export function getCsrfToken() {
  return csrfToken;
}

/**
 * Update the CSRF token (used by XHR-based uploads, which cannot go
 * through fetch()).
 */
export function setCsrfToken(token) {
  csrfToken = token;
}

/**
 * Fetch and parse a JSON API endpoint (GET).
 */
export const get = (path) => api('GET', path);

let redirected = false;

const BOUNCE_GUARD_MS = 8000;
const BOUNCE_GUARD_KEY = 'manager2.authBounce';

/**
 * Send the browser to the login page while preserving the current page.
 * <p>
 * A full navigation to the current URL is performed: the server gates every
 * page (see HomeServlet) and shows the login page at that same URL, so a
 * successful login returns the user to exactly the page they were on
 * (instead of dropping them at the application root).
 * <p>
 * A short guard against reload loops: if authentication keeps failing
 * (e.g. bad credentials), the second bounce within the guard window is
 * suppressed so the browser does not spin in a reload cycle.
 */
export function redirectToLogin() {
  if (redirected) {
    return;
  }
  redirected = true;
  let last = 0;
  try {
    last = Number(window.sessionStorage.getItem(BOUNCE_GUARD_KEY)) || 0;
  } catch (e) {
    // sessionStorage unavailable: bounce once, guarded by 'redirected'
  }
  const now = Date.now();
  try {
    window.sessionStorage.setItem(BOUNCE_GUARD_KEY, String(now));
  } catch (e) {
    // ignore
  }
  if (now - last < BOUNCE_GUARD_MS) {
    // Authentication failed again right after a bounce: the reload of the
    // current page did not help. Fall back to the application root, which
    // always renders the login page (a blank shell would otherwise leave
    // the user without a way to sign in).
    window.location.replace(BASE + '/');
    return;
  }
  window.location.assign(window.location.href);
}
