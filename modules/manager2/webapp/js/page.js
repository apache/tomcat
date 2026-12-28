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

import { isAuthenticationFailed } from './api.js';

/**
 * Owns everything a page registers while it is visible. A navigation disposes
 * the previous page before creating the next one. Pages therefore do not need
 * to remember to stop their own timers or remove their own listeners.
 */
export class PageLifecycle {
  constructor(signal) {
    this.signal = signal;
    this.cleanups = [];
    this.timeoutCleanups = new Map();
    this.disposed = false;
  }

  active() {
    return !this.disposed && !this.signal.aborted && !isAuthenticationFailed();
  }

  onCleanup(callback) {
    if (typeof callback !== 'function') return () => {};
    if (!this.active()) {
      callback();
      return () => {};
    }
    const registered = () => callback();
    this.cleanups.push(registered);
    return () => {
      const index = this.cleanups.indexOf(registered);
      if (index >= 0) this.cleanups.splice(index, 1);
    };
  }

  listen(target, type, callback, options) {
    if (!target || !this.active()) return () => {};
    target.addEventListener(type, callback, options);
    const unregister = this.onCleanup(() => target.removeEventListener(type, callback, options));
    return () => {
      target.removeEventListener(type, callback, options);
      unregister();
    };
  }

  setTimeout(callback, delay) {
    if (!this.active()) return 0;
    const entry = { id: 0, cleanup: null };
    entry.cleanup = () => clearTimeout(entry.id);
    entry.id = setTimeout(() => {
      // A polling page can schedule thousands of one-shot timers. Do not
      // retain an expired timer's cleanup for the life of the page.
      this.timeoutCleanups.delete(entry.id);
      if (entry.unregister) entry.unregister();
      if (this.active()) callback();
    }, delay);
    this.timeoutCleanups.set(entry.id, entry);
    entry.unregister = this.onCleanup(entry.cleanup);
    return entry.id;
  }

  /** Cancel a one-shot timer and remove its lifecycle cleanup as well. */
  cancelTimeout(id) {
    const entry = this.timeoutCleanups.get(id);
    if (!entry) {
      clearTimeout(id);
      return;
    }
    clearTimeout(entry.id);
    this.timeoutCleanups.delete(id);
    if (entry.unregister) entry.unregister();
  }

  setInterval(callback, delay) {
    if (!this.active()) return 0;
    const id = setInterval(() => {
      if (this.active()) callback();
    }, delay);
    this.onCleanup(() => clearInterval(id));
    return id;
  }

  /**
   * Run one request at a time, with the next request scheduled only after the
   * previous one settles. This prevents an older response from overwriting a
   * newer one when a request takes longer than the polling interval.
   */
  poll(callback, delay, { immediate = true, pauseWhenHidden = true, onError = null, backoff = false } = {}) {
    let timer = 0;
    let stopped = false;
    let running = false;
    let failures = 0;
    let removeVisibility = () => {};
    const clearTimer = () => {
      if (timer) {
        clearTimeout(timer);
        timer = 0;
      }
    };
    const stop = () => {
      stopped = true;
      clearTimer();
      removeVisibility();
    };
    this.onCleanup(stop);
    if (!this.active()) return stop;

    const schedule = (wait) => {
      if (stopped || !this.active() || timer) return;
      // While the document is hidden nothing is scheduled; the visibility
      // listener below resumes the poll when the tab becomes visible again.
      if (pauseWhenHidden && typeof document !== 'undefined' && document.hidden) return;
      timer = setTimeout(() => {
        timer = 0;
        loop();
      }, wait);
    };

    const loop = async () => {
      if (stopped || !this.active() || running) return;
      if (pauseWhenHidden && typeof document !== 'undefined' && document.hidden) return;
      running = true;
      try {
        await callback();
        failures = 0;
      } catch (error) {
        // Polling is best-effort. The current view stays intact and the next
        // cycle can recover; mutations should use their own error handling.
        failures++;
        if (onError) onError(error);
      } finally {
        running = false;
        if (!stopped && this.active()) {
          const wait = backoff ? Math.min(delay * (2 ** Math.min(failures, 4)), 30000) : delay;
          schedule(wait);
        }
      }
    };

    if (pauseWhenHidden && typeof document !== 'undefined' && typeof document.addEventListener === 'function') {
      const onVisibility = () => {
        if (stopped || !this.active()) return;
        if (document.hidden) {
          clearTimer();
          return;
        }
        if (!running) {
          clearTimer();
          loop();
        }
      };
      document.addEventListener('visibilitychange', onVisibility);
      removeVisibility = () => document.removeEventListener('visibilitychange', onVisibility);
    }

    if (immediate) loop();
    else schedule(delay);
    return stop;
  }

  dispose() {
    if (this.disposed) return;
    this.disposed = true;
    const callbacks = this.cleanups.splice(0).reverse();
    this.timeoutCleanups.clear();
    for (const callback of callbacks) {
      try {
        callback();
      } catch (error) {
        // Cleanup must not prevent the remaining resources from being freed.
      }
    }
  }
}
