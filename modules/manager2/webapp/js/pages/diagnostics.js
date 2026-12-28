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

import { api } from '../api.js';
import { el, clear, table, toast, confirm, busy, tabList } from '../ui.js';
import { t } from '../i18n.js';

function errorText(error) {
  return error && error.message ? error.message : String(error);
}

function spinner() {
  return el('div', { class: 'spinner', role: 'status', 'aria-label': t('manager2.ui.common.loading') });
}

function eventTab(event, list) {
  const target = event.target;
  if (!target || typeof target.closest !== 'function') return null;
  const tab = target.closest('.tab');
  return tab && list.contains(tab) ? tab : null;
}

export async function diagnostics(container, params, path, lifecycle) {
  const view = el('div', {},
      el('div', { class: 'page-head' },
          el('h1', {}, t('manager2.ui.nav.diagnostics')),
          el('p', {}, t('manager2.ui.diagnostics.subtitle'))));

  const tabs = el('div', { class: 'tabs' },
      el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.diagnostics.tab.ssl')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.tab.leaks')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.tab.jndi')),
      el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.tab.jvm')));
  const panes = el('div', {},
      el('div', { class: 'pane' }),
      el('div', { class: 'pane', hidden: true }),
      el('div', { class: 'pane', hidden: true }),
      el('div', { class: 'pane', hidden: true }));
  view.append(tabs, panes);
  container.append(view);

  const tabButtons = Array.from(tabs.querySelectorAll('.tab'));
  const paneNodes = Array.from(panes.querySelectorAll('.pane'));
  const loaded = [false, false, false, false];
  const markTab = tabList(tabs, paneNodes);
  const loaders = [loadSsl, loadLeaks, loadResources, loadJvm];
  const active = () => lifecycle.active();

  function showTab(index) {
    tabButtons.forEach((tab, i) => tab.classList.toggle('active', i === index));
    paneNodes.forEach((pane, i) => {
      pane.hidden = i !== index;
      pane.setAttribute('aria-hidden', String(i !== index));
    });
    markTab(index);
  }

  function showPaneError(index, error) {
    if (!active() || !paneNodes[index]) return;
    // A failed lazy load may be retried by leaving and re-entering the tab.
    loaded[index] = false;
    paneNodes[index].append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
  }

  function switchTab(index) {
    if (!active() || index < 0 || index >= paneNodes.length) return;
    showTab(index);
    if (loaded[index]) return;
    // Mark it before starting the loader: rapid clicks cannot start the same
    // lazy pane twice. Each loader handles its own request errors.
    loaded[index] = true;
    try {
      const result = loaders[index]();
      if (result && typeof result.catch === 'function') {
        result.catch((error) => showPaneError(index, error));
      }
    } catch (error) {
      showPaneError(index, error);
    }
  }

  lifecycle.listen(tabs, 'click', (event) => {
    const tab = eventTab(event, tabs);
    if (tab) switchTab(tabButtons.indexOf(tab));
  });
  showTab(0);

  // ---------------- SSL ----------------
  async function loadSsl() {
    const pane = paneNodes[0];
    const hostInput = el('input', {
      type: 'text',
      placeholder: t('manager2.ui.diagnostics.tlsHostPlaceholder'),
      class: 'tls-host',
      id: 'tls-host',
      'aria-label': t('manager2.ui.diagnostics.tlsHostPlaceholder'),
    });
    const reloadButton = el('button', { type: 'button', class: 'btn btn-sm' },
        t('manager2.ui.diagnostics.sslReloadButton'));
    const reloadRow = el('div', { class: 'row-actions diagnostics-controls' }, hostInput, reloadButton);
    const list = el('div');
    const subTabs = el('div', { class: 'tabs' },
        el('button', { type: 'button', class: 'tab active' }, t('manager2.ui.diagnostics.cipherSuites')),
        el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.certificates')),
        el('button', { type: 'button', class: 'tab' }, t('manager2.ui.diagnostics.trustedCertificates')));
    const sslContent = el('div', { id: 'ssl-content' });
    list.append(subTabs, sslContent);
    pane.append(reloadRow, list);

    const subButtons = Array.from(subTabs.querySelectorAll('.tab'));
    const sources = [
      '/api/ssl/ciphers',
      '/api/ssl/certs',
      '/api/ssl/trusted',
    ];
    let current = 0;
    let requestVersion = 0;
    let reloadPending = false;
    const markSubTab = tabList(subTabs, [sslContent, sslContent, sslContent]);
    markSubTab(0);

    function showSubTab(index) {
      current = index;
      subButtons.forEach((button, i) => button.classList.toggle('active', i === index));
      markSubTab(index);
    }

    async function loadCurrent(index) {
      const version = ++requestVersion;
      const source = sources[index];
      if (!active() || !source) return;
      clear(sslContent);
      sslContent.setAttribute('aria-busy', 'true');
      sslContent.append(spinner());
      try {
        const data = await api('GET', source, undefined, { signal: lifecycle.signal });
        if (!active() || version !== requestVersion) return;
        clear(sslContent);
        const entries = data && typeof data === 'object' && !Array.isArray(data) ? Object.entries(data) : [];
        if (entries.length === 0) {
          sslContent.append(el('div', { class: 'empty' }, t('manager2.ui.diagnostics.noSslConnector')));
          return;
        }
        for (const [connector, values] of entries) {
          const rows = Array.isArray(values) ? values : [];
          sslContent.append(el('div', { class: 'card' },
              el('h3', {}, connector),
              el('div', { class: 'table-wrap' },
                  el('table', { class: 'data' },
                      el('tbody', {}, rows.map((value) => el('tr', {},
                          el('td', {}, el('code', {}, value)))))))));
        }
      } catch (error) {
        if (active() && version === requestVersion) {
          clear(sslContent);
          sslContent.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
        }
      } finally {
        if (version === requestVersion) sslContent.removeAttribute('aria-busy');
      }
    }

    lifecycle.listen(subTabs, 'click', (event) => {
      const button = eventTab(event, subTabs);
      if (!button) return;
      const index = subButtons.indexOf(button);
      if (index < 0) return;
      showSubTab(index);
      // A newer subtab invalidates older responses through requestVersion.
      const loading = loadCurrent(index);
      const version = requestVersion;
      loading.catch((error) => {
        if (active() && index === current && version === requestVersion) {
          clear(sslContent);
          sslContent.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
        }
      });
    });

    lifecycle.listen(reloadButton, 'click', async (event) => {
      const button = event.currentTarget;
      if (reloadPending || button.disabled) return;
      reloadPending = true;
      try {
        const ok = await confirm({
          title: t('manager2.ui.diagnostics.sslReloadTitle'),
          message: t('manager2.ui.diagnostics.sslReloadConfirm'),
          confirmLabel: t('manager2.ui.diagnostics.sslReloadConfirmButton'),
        });
        if (!ok || !active()) return;
        const body = {};
        const host = hostInput.value.trim();
        if (host) body.tlsHostName = host;
        button.disabled = true;
        try {
          const result = await api('POST', '/api/ssl/reload', body, { signal: lifecycle.signal });
          if (!active()) return;
          if (result && result.message) toast(result.message, 'ok');
          await loadCurrent(current);
        } catch (error) {
          if (active()) toast(errorText(error), 'error');
        }
      } catch (error) {
        if (active()) toast(errorText(error), 'error');
      } finally {
        button.disabled = false;
        reloadPending = false;
        if (active() && button.isConnected) button.focus({ preventScroll: true });
      }
    });

    await loadCurrent(0);
  }

  // ---------------- Memory leaks ----------------
  function loadLeaks() {
    const pane = paneNodes[1];
    const holder = el('div', { class: 'diagnostics-section' });
    const checkButton = el('button', { type: 'button', class: 'btn' }, t('manager2.ui.diagnostics.leaksCheck'));
    let requestVersion = 0;
    let checkPending = false;
    pane.append(el('div', { class: 'card' },
        el('p', { class: 'diagnostics-description' },
            t('manager2.ui.diagnostics.leaksDescription')),
        el('div', { class: 'row-actions' }, checkButton),
        holder));

    lifecycle.listen(checkButton, 'click', (event) => {
      if (checkPending || event.currentTarget.disabled) return;
      checkPending = true;
      busy(event.currentTarget, async () => {
        if (!active()) return;
        const version = ++requestVersion;
        clear(holder);
        holder.append(el('div', { class: 'empty', role: 'status' }, t('manager2.ui.diagnostics.leaksChecking')));
        try {
          const data = await api('POST', '/api/leaks', undefined, { signal: lifecycle.signal, timeoutMs: 120000 });
          if (!active() || version !== requestVersion) return;
          clear(holder);
          const leaks = data && Array.isArray(data.leaks) ? data.leaks : [];
          if (leaks.length === 0) {
            holder.append(el('div', { class: 'empty' }, t('manager2.ui.diagnostics.leaksNone')));
          } else {
            holder.append(el('pre', { class: 'block' }, leaks.join('\n')));
          }
        } catch (error) {
          if (active() && version === requestVersion) {
            clear(holder);
            holder.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
          }
        }
      }).catch((error) => {
        if (active()) toast(errorText(error), 'error');
      }).finally(() => {
        checkPending = false;
      });
    });
  }

  // ---------------- JNDI resources ----------------
  async function loadResources() {
    const pane = paneNodes[2];
    const typeSelect = el('select', {
      id: 'res-type',
      class: 'res-type',
      'aria-label': t('manager2.ui.diagnostics.resourceType'),
    },
        el('option', { value: '' }, t('manager2.ui.diagnostics.allTypes')),
        el('option', { value: 'env/java:comp/env' }, 'env/java:comp/env'),
        el('option', { value: 'env/ejb' }, 'env/ejb'),
        el('option', { value: 'env/jndi/kerberos' }, 'env/jndi/kerberos'));
    const refreshButton = el('button', { type: 'button', class: 'btn btn-sm' }, t('manager2.ui.common.refresh'));
    const holder = el('div', { id: 'resources-table' });
    pane.append(el('div', { class: 'card' },
        el('div', { class: 'row-actions diagnostics-controls' }, typeSelect, refreshButton),
        holder));

    let requestVersion = 0;
    let pending = false;

    async function loadResTable() {
      const version = ++requestVersion;
      const type = typeSelect.value;
      pending = true;
      if (active()) {
        clear(holder);
        holder.append(spinner());
      }
      try {
        const data = await api('GET', '/api/resources' + (type ? '?type=' + encodeURIComponent(type) : ''),
            undefined, { signal: lifecycle.signal });
        if (!active() || version !== requestVersion) return;
        clear(holder);
        const text = data && data.resources !== null && data.resources !== undefined ? String(data.resources) : '';
        const lines = text.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
        if (lines.length === 0) {
          holder.append(el('div', { class: 'empty' }, t('manager2.ui.diagnostics.noResources')));
          return;
        }
        const rows = lines.map((line) => {
          // The name can contain colons; the class name cannot. Split at the
          // last colon rather than losing the rest of a JNDI name.
          const at = line.lastIndexOf(':');
          return {
            name: at >= 0 ? line.substring(0, at).trim() : line,
            className: at >= 0 ? line.substring(at + 1).trim() : '',
          };
        });
        holder.append(table({
          columns: [
            { key: 'name', label: t('manager2.ui.col.name'), render: (row) => el('code', {}, row.name) },
            { key: 'className', label: t('manager2.ui.diagnostics.colClass'), muted: true,
              render: (row) => el('code', {}, row.className || '-') },
          ],
          rows,
          empty: t('manager2.ui.diagnostics.noResources'),
        }));
      } catch (error) {
        if (active() && version === requestVersion) {
          clear(holder);
          holder.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
        }
      } finally {
        if (version === requestVersion) pending = false;
      }
    }

    lifecycle.listen(refreshButton, 'click', (event) => {
      if (pending || event.currentTarget.disabled) return;
      busy(event.currentTarget, loadResTable).catch((error) => {
        if (active()) toast(errorText(error), 'error');
      });
    });
    // A filter change always starts a request for the new selection. The
    // requestVersion guard in loadResTable() makes any older response harmless.
    lifecycle.listen(typeSelect, 'change', () => {
      loadResTable().catch((error) => showPaneError(2, error));
    });

    await loadResTable();
  }

  // ---------------- JVM ----------------
  function loadJvm() {
    const pane = paneNodes[3];
    const holder = el('div');
    const infoButton = el('button', { type: 'button', class: 'btn' }, t('manager2.ui.diagnostics.vmInfo'));
    const dumpButton = el('button', { type: 'button', class: 'btn' }, t('manager2.ui.diagnostics.threadDump'));
    pane.append(el('div', { class: 'card' },
        el('p', { class: 'diagnostics-description' }, t('manager2.ui.diagnostics.jvmDescription')),
        el('div', { class: 'row-actions' }, infoButton, dumpButton),
        holder));

    const sections = { info: null, threaddump: null };
    const versions = { info: 0, threaddump: 0 };
    const pending = { info: false, threaddump: false };

    async function show(which, button) {
      if (!active() || pending[which]) return;
      pending[which] = true;
      const version = ++versions[which];
      const title = which === 'info' ? t('manager2.ui.diagnostics.vmInfo') : t('manager2.ui.diagnostics.threadDump');
      const url = which === 'info' ? '/api/diagnostics/vminfo' : '/api/diagnostics/threaddump';
      let section = sections[which];
      let body;
      if (!section) {
        body = el('div', { class: 'jvm-body' });
        section = el('div', { id: 'jvm-' + which, class: 'diagnostics-section' }, el('h3', {}, title), body);
        sections[which] = section;
        holder.append(section);
      } else {
        body = section.querySelector('.jvm-body');
      }
      clear(body);
      body.append(spinner());
      try {
        await busy(button, async () => {
          const data = await api('GET', url, undefined, { signal: lifecycle.signal });
          if (!active() || version !== versions[which]) return;
          const text = typeof data === 'string' ? data
              : which === 'info' ? data && data.info : data && data.dump;
          clear(body);
          body.append(el('pre', { class: 'block' }, text || t('manager2.ui.common.empty')));
        });
      } catch (error) {
        if (active() && version === versions[which]) {
          clear(body);
          body.append(el('div', { class: 'empty', role: 'alert' }, errorText(error)));
        }
      } finally {
        if (version === versions[which]) pending[which] = false;
      }
    }

    lifecycle.listen(infoButton, 'click', (event) => {
      show('info', event.currentTarget).catch((error) => {
        if (active()) toast(errorText(error), 'error');
      });
    });
    lifecycle.listen(dumpButton, 'click', (event) => {
      show('threaddump', event.currentTarget).catch((error) => {
        if (active()) toast(errorText(error), 'error');
      });
    });
  }

  // SSL is the default tab and is loaded immediately. The other three panes
  // are built and fetched only when their tab is first selected.
  loaded[0] = true;
  try {
    await loadSsl();
  } catch (error) {
    showPaneError(0, error);
  }
  return null;
}
