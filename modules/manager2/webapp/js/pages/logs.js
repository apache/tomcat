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

import { logConfigPanel } from '../logconfig.js';
import { logPage } from '../logpage.js';
import { t } from '../i18n.js';

export function logs(container) {
  return logPage(container, {
    title: t('manager2.ui.nav.logs'),
    about: t('manager2.ui.logs.subtitle'),
    files: t('manager2.ui.logs.tab.files'),
    view: { kind: 'log', listUrl: '/api/logs', fileUrl: '/api/logs/file' },
    config: t('manager2.ui.logs.tab.config'),
    panel: logConfigPanel,
  });
}
