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

// What ends with a page: its requests, its timers, and what was changed on it and not sent. Every navigation starts a
// new page, also one to the page that is shown.

let end = new AbortController();
let unsent = [];

/**
 * The end of the page that is shown. What the page has started takes this signal, or listens to it, and needs nobody
 * who stops it.
 *
 * @returns {AbortSignal} is aborted when the user leaves the page
 */
export function pageEnd() {
  return end.signal;
}

/**
 * Ask before the page is left, for as long as something on it would be lost.
 *
 * @param {function} isUnsent whether there is something that was changed here and is not on the server
 */
export function askBeforeLeaving(isUnsent) {
  unsent.push(isUnsent);
}

export function hasUnsent() {
  return unsent.some((isUnsent) => isUnsent());
}

/** The page that is shown is over. */
export function leavePage() {
  unsent = [];
  end.abort();
  end = new AbortController();
}

// The browser asks when the tab is closed, or when another address is typed. It has words of its own for that.
window.addEventListener('beforeunload', (event) => {
  if (hasUnsent()) event.preventDefault();
});
