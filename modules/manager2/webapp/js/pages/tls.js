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
// The SSL tab of Diagnostics: the certificates that the connectors use and when they end, the ciphers, and the
// certificates that they trust.

import { api } from '../api.js';
import { el, clear, toast, confirm, busy, labelled, tabList, marked, said, table, drawer,
    formatTimestamp } from '../ui.js';
import { t, locale } from '../i18n.js';
import { pageLink } from './apps.js';

const DAY = 24 * 60 * 60 * 1000;
// The name that a connector gives the TLS settings that are for no name of their own
const ANY_HOST = '_default_';

const hostText = (name) => (name === ANY_HOST ? t('manager2.ui.tls.anyHost') : name);

/** Which requests use the certificate: the ones for a name, and on one of the names all the others as well. */
function hostLabel(host, several) {
  return host.isDefault && several && host.name !== ANY_HOST
      ? said('manager2.ui.tls.andOthers', hostText(host.name)) : hostText(host.name);
}

function keyText(certificate) {
  return certificate.keyBits ? t('manager2.ui.tls.keyBits', certificate.key, certificate.keyBits) : certificate.key;
}

/** What is wrong with the time in which a certificate can be used, or null. The server decides what "soon" is. */
function timeBadge({ validity, until }) {
  if (validity === 'VALID') return null;
  if (validity === 'EXPIRED') return el('span', { class: 'badge danger' }, t('manager2.ui.tls.expired'));
  if (validity === 'NOT_YET') return el('span', { class: 'badge warn' }, t('manager2.ui.tls.notYet'));
  const days = Math.max(0, Math.floor((until - Date.now()) / DAY));
  return el('span', { class: 'badge warn' },
      days === 1 ? t('manager2.ui.tls.dayLeft') : t('manager2.ui.tls.daysLeft', days));
}

function untilCell(certificate) {
  const until = new Date(certificate.until).toLocaleDateString(locale, { dateStyle: 'medium' });
  return el('span', { class: 'tls-until' }, until, timeBadge(certificate));
}

/** The columns that say what a certificate is. A row is { certificate, … }. */
const certificateColumns = () => [
  {
    key: 'name', label: t('manager2.ui.tls.issuedTo'), wide: true, rowAction: 'dialog',
    render: ({ certificate }) => (certificate ? el('span', {}, certificate.name) : null),
  },
  { key: 'issuer', label: t('manager2.ui.tls.issuedBy'), wide: true, render: (row) => row.certificate?.issuerName },
  { key: 'key', label: t('manager2.ui.tls.key'), render: (row) => (row.certificate ? keyText(row.certificate) : null) },
  {
    key: 'until', label: t('manager2.ui.tls.validUntil'),
    render: (row) => (row.certificate ? untilCell(row.certificate) : null),
  },
];

function certificateDrawer(certificate, chain, where) {
  const line = (label, value) => (value ? [el('dt', {}, label), el('dd', {}, value)] : []);
  drawer({
    title: certificate.name,
    wide: true,
    content: el('div', {},
        el('dl', { class: 'kv' },
            ...where.flatMap(([label, value]) => line(label, value)),
            ...line(t('manager2.ui.tls.validFor'), certificate.names.join(', ')),
            ...line(t('manager2.ui.tls.validFrom'), formatTimestamp(certificate.from)),
            ...line(t('manager2.ui.tls.validUntil'),
                el('span', { class: 'tls-until' }, formatTimestamp(certificate.until), timeBadge(certificate))),
            ...line(t('manager2.ui.tls.issuedTo'), certificate.subject),
            ...line(t('manager2.ui.tls.issuedBy'), certificate.issuer),
            ...line(t('manager2.ui.tls.key'), keyText(certificate)),
            ...line(t('manager2.ui.tls.serial'), el('code', {}, certificate.serial)),
            ...line(t('manager2.ui.tls.fingerprint'), el('code', {}, certificate.sha256))),
        el('h4', {}, t(chain.length > 1 ? 'manager2.ui.tls.chain' : 'manager2.ui.tls.allDetails')),
        chain.map((c) => el('details', { class: 'setting-group' },
            el('summary', {}, c.name, el('span', { class: 'hint' }, untilCell(c))),
            el('pre', { class: 'block' }, c.text)))),
  });
}

function drawCertificates(data) {
  const rows = data.connectors.flatMap((connector) => connector.hosts.flatMap((host) =>
    host.certificates.map((entry) => ({
      connector, host, chain: entry.chain, certificate: entry.chain[0], problem: entry.problem,
      wrongKey: entry.wrongKey,
    }))));
  return [table({
    columns: [
      {
        key: 'host', label: t('manager2.ui.tls.host'), part: 'title',
        render: (row) => el('div', {}, hostLabel(row.host, row.connector.hosts.length > 1),
            row.wrongKey ? el('div', { class: 'field-error' }, t('manager2.ui.tls.wrongKey')) : null,
            row.problem ? el('div', { class: 'hint' }, row.problem) : null),
      },
      ...certificateColumns(),
    ],
    rows,
    group: (row) => row.connector.name,
    rowKey: (row) => row.connector.name + ' ' + row.host.name + ' ' + (row.certificate ? row.certificate.sha256 : ''),
    onRowClick: (row) => {
      if (!row.certificate) return;
      certificateDrawer(row.certificate, row.chain, [
        [t('manager2.ui.tls.host'), hostLabel(row.host, row.connector.hosts.length > 1)],
        [t('manager2.ui.tls.connector'), row.connector.name]]);
    },
    empty: t('manager2.ui.tls.noCertificates'),
    stackable: true,
  })];
}

/** A card for each TLS host name of each connector. */
function hostCards(data, content) {
  return data.connectors.flatMap((connector) => connector.hosts.map((host) => el('div', { class: 'card' },
      el('div', { class: 'card-title-row' }, el('h3', {}, hostLabel(host, connector.hosts.length > 1)),
          el('span', { class: 'hint' }, connector.name)),
      content(host))));
}

const drawCiphers = (data) => hostCards(data, (host) => [
  el('p', { class: 'hint' }, host.protocols.join(', ')),
  el('ul', { class: 'cipher-list' }, host.ciphers.map((cipher) => el('li', {}, el('code', {}, cipher))))]);

const drawTrusted = (data) => hostCards(data, (host) => (host.problem || host.trusted.length === 0
    ? el('div', { class: 'hint' }, host.problem || t('manager2.ui.tls.noTrusted'))
    : table({
      columns: certificateColumns(),
      rows: host.trusted.map((certificate) => ({ certificate })),
      rowKey: (row) => row.certificate.sha256,
      onRowClick: (row) => certificateDrawer(row.certificate, [row.certificate], []),
      stackable: true,
    })));

const TABS = [
  { label: 'manager2.ui.diagnostics.certificates', url: '/api/ssl/certs', draw: drawCertificates },
  { label: 'manager2.ui.diagnostics.cipherSuites', url: '/api/ssl/ciphers', draw: drawCiphers },
  { label: 'manager2.ui.diagnostics.trustedCertificates', url: '/api/ssl/trusted', draw: drawTrusted },
];

/**
 * Show the tab.
 *
 * @param {HTMLElement} pane the element to draw it in
 */
export async function tls(pane) {
  const tabs = el('div', { class: 'tabs' }, TABS.map((tab, i) => el('button', {
    type: 'button', class: 'tab', onclick: () => show(i),
  }, t(tab.label))));
  const which = el('select', {});
  const choice = el('div', { class: 'field' }, labelled(t('manager2.ui.tls.host'), which));
  const reload = el('div', { class: 'tls-reload' }, choice,
      el('button', { type: 'button', class: 'btn', onclick: (event) => readAgain(event.currentTarget) },
          t('manager2.ui.tls.reload')));
  const content = el('div', {});
  // The three tabs show what they load in one area.
  const markTab = tabList(tabs, TABS.map(() => content));
  let current = 0;

  async function show(index) {
    current = index;
    tabs.querySelectorAll('.tab').forEach((tab, i) => tab.classList.toggle('active', i === index));
    markTab(index);
    let data;
    try {
      data = await api('GET', TABS[index].url);
    } catch (err) {
      if (index === current) content.replaceChildren(el('div', { class: 'empty' }, marked(err.message)));
      return;
    }
    // Another tab was chosen in the meantime.
    if (index !== current) return;
    clear(content);
    content.append(...TABS[index].draw(data));
    if (data.withoutTls.length > 0) {
      content.append(el('p', { class: 'hint' }, said('manager2.ui.tls.without', data.withoutTls.join(', '))));
    }
  }

  async function readAgain(button) {
    const host = which.value;
    const ok = await confirm({
      title: t('manager2.ui.tls.reloadTitle'),
      message: t('manager2.ui.tls.reloadMessage'),
      confirmLabel: t('manager2.ui.tls.reload'),
    });
    if (!ok) return;
    await busy(button, async () => {
      try {
        const answer = await api('POST', '/api/ssl/reload', host ? { tlsHostName: host } : {});
        toast(answer.message, 'ok');
      } catch (err) {
        toast(err.message, 'error');
      }
      // After an error too: some of the certificates can have been read.
      await show(current);
    });
  }

  let data;
  try {
    data = await api('GET', TABS[0].url);
  } catch (err) {
    pane.append(el('div', { class: 'empty' }, marked(err.message)));
    return;
  }
  if (data.connectors.length === 0) {
    pane.append(el('div', { class: 'card' }, el('div', { class: 'empty' }, t('manager2.ui.tls.none'), ' ',
        ...said('manager2.ui.tls.noneHelp', pageLink('/configuration', {}, t('manager2.ui.nav.configuration'))))));
    return;
  }
  const names = [...new Set(data.connectors.flatMap((connector) => connector.hosts.map((host) => host.name)))];
  which.append(el('option', { value: '' }, t('manager2.ui.tls.all')),
      ...names.map((name) => el('option', { value: name }, hostText(name))));
  choice.hidden = names.length < 2;
  pane.append(el('div', { class: 'tls-head' }, tabs, reload), content);
  await show(0);
}
