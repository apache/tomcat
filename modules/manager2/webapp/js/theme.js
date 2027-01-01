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

// Puts the theme that the user chose on the page before it is drawn. Loaded in the head of every page, the login and
// error pages included, and not a module: a module runs after the page has been drawn, and the page flashed in the
// other theme first. Without a choice the style sheet follows the system.
(function () {
  let theme = null;
  try {
    theme = window.localStorage.getItem('manager2.theme');
  } catch (e) {
    // No storage (blocked by the browser): the theme of the system.
  }
  if (theme === 'light' || theme === 'dark') {
    document.documentElement.setAttribute('data-theme', theme);
  }
})();
