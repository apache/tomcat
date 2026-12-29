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

// The classes of Tomcat that can be added on the Configuration page. Any other class can be typed. What a class does is
// said by the text manager2.ui.class.<name without its package>. The names are written in full: a test compares them
// with the classes that Tomcat has (TestManager2ClassLists).

import { has, t } from '../i18n.js';

// By the type of the component. Where a class can only be used in some places, `in` has the types of the components it
// can be added to: valves by the container they are in, listeners by the component whose events they wait for.
const CLASSES = {
  valve: [
    { title: 'manager2.ui.config.classes.accessLogs', classes: [
      'org.apache.catalina.valves.AccessLogValve',
      'org.apache.catalina.valves.JsonAccessLogValve',
      'org.apache.catalina.valves.ExtendedAccessLogValve',
    ] },
    { title: 'manager2.ui.config.classes.access', classes: [
      'org.apache.catalina.valves.RemoteCIDRValve',
      'org.apache.catalina.valves.RemoteHostValve',
      'org.apache.catalina.valves.SemaphoreValve',
      'org.apache.catalina.valves.ParameterLimitValve',
    ] },
    { title: 'manager2.ui.config.classes.proxy', classes: [
      'org.apache.catalina.valves.RemoteIpValve',
      'org.apache.catalina.valves.SSLValve',
      'org.apache.catalina.valves.HealthCheckValve',
    ] },
    { title: 'manager2.ui.config.classes.proxy', in: ['context'], classes: [
      'org.apache.catalina.valves.LoadBalancerDrainingValve',
    ] },
    { title: 'manager2.ui.config.classes.signIn', in: ['engine', 'host'], classes: [
      'org.apache.catalina.authenticator.SingleSignOn',
    ] },
    { title: 'manager2.ui.config.classes.signIn', in: ['context'], classes: [
      'org.apache.catalina.authenticator.BasicAuthenticator',
      'org.apache.catalina.authenticator.DigestAuthenticator',
      'org.apache.catalina.authenticator.FormAuthenticator',
      'org.apache.catalina.authenticator.SSLAuthenticator',
      'org.apache.catalina.authenticator.SpnegoAuthenticator',
      'org.apache.catalina.authenticator.NonLoginAuthenticator',
    ] },
    { title: 'manager2.ui.config.classes.errors', classes: [
      'org.apache.catalina.valves.ErrorReportValve',
      'org.apache.catalina.valves.JsonErrorReportValve',
      'org.apache.catalina.valves.ProxyErrorReportValve',
    ] },
    { title: 'manager2.ui.config.classes.others', classes: [
      'org.apache.catalina.valves.rewrite.RewriteValve',
      'org.apache.catalina.valves.StuckThreadDetectionValve',
      'org.apache.catalina.valves.CrawlerSessionManagerValve',
      'org.apache.catalina.valves.PersistentValve',
    ] },
  ],
  listener: [
    { in: ['server'], classes: [
      'org.apache.catalina.startup.VersionLoggerListener',
      'org.apache.catalina.security.SecurityListener',
      'org.apache.catalina.security.TLSCertificateReloadListener',
      'org.apache.catalina.core.JreMemoryLeakPreventionListener',
      'org.apache.catalina.core.ThreadLocalLeakPreventionListener',
      'org.apache.catalina.mbeans.GlobalResourcesLifecycleListener',
      'org.apache.catalina.core.AprLifecycleListener',
      'org.apache.catalina.core.OpenSSLLifecycleListener',
      'org.apache.catalina.storeconfig.StoreConfigLifecycleListener',
      'org.apache.catalina.ha.backend.HeartbeatListener',
    ] },
    { in: ['host'], classes: [
      'org.apache.catalina.startup.UserConfig',
    ] },
    { in: ['context'], classes: [
      'org.apache.catalina.core.ContextNamingInfoListener',
      'org.apache.catalina.core.PropertiesRoleMappingListener',
    ] },
    { in: ['server', 'host', 'context'], classes: [
      'org.apache.catalina.core.JniLifecycleListener',
    ] },
  ],
  realm: [
    { classes: [
      'org.apache.catalina.realm.UserDatabaseRealm',
      'org.apache.catalina.realm.DataSourceRealm',
      'org.apache.catalina.realm.JNDIRealm',
      'org.apache.catalina.realm.MemoryRealm',
      'org.apache.catalina.realm.AuthenticatedUserRealm',
      'org.apache.catalina.realm.LockOutRealm',
      'org.apache.catalina.realm.CombinedRealm',
      'org.apache.catalina.realm.NullRealm',
    ] },
  ],
  manager: [
    { classes: [
      'org.apache.catalina.session.StandardManager',
      'org.apache.catalina.session.PersistentManager',
    ] },
  ],
  sessionIdGenerator: [
    { classes: [
      'org.apache.catalina.util.StandardSessionIdGenerator',
    ] },
  ],
  resources: [
    { classes: [
      'org.apache.catalina.webresources.StandardRoot',
      'org.apache.catalina.webresources.ExtractingRoot',
    ] },
  ],
  loader: [
    { classes: [
      'org.apache.catalina.loader.WebappLoader',
    ] },
  ],
  cookieProcessor: [
    { classes: [
      'org.apache.tomcat.util.http.Rfc6265CookieProcessor',
    ] },
  ],
  upgradeProtocol: [
    { classes: [
      'org.apache.coyote.http2.Http2Protocol',
    ] },
  ],
  cluster: [
    { classes: [
      'org.apache.catalina.ha.tcp.SimpleTcpCluster',
    ] },
  ],
  clusterValve: [
    { classes: [
      'org.apache.catalina.ha.tcp.ReplicationValve',
      'org.apache.catalina.ha.session.JvmRouteBinderValve',
      'org.apache.catalina.ha.authenticator.ClusterSingleSignOn',
    ] },
  ],
  clusterManager: [
    { classes: [
      'org.apache.catalina.ha.session.DeltaManager',
      'org.apache.catalina.ha.session.BackupManager',
    ] },
  ],
  clusterListener: [
    { classes: [
      'org.apache.catalina.ha.session.ClusterSessionListener',
    ] },
  ],
  deployer: [
    { classes: [
      'org.apache.catalina.ha.deploy.FarmWarDeployer',
    ] },
  ],
  channel: [
    { classes: [
      'org.apache.catalina.tribes.group.GroupChannel',
    ] },
  ],
  membership: [
    { classes: [
      'org.apache.catalina.tribes.membership.McastService',
      'org.apache.catalina.tribes.membership.StaticMembershipService',
      'org.apache.catalina.tribes.membership.cloud.CloudMembershipService',
    ] },
  ],
  sender: [
    { classes: [
      'org.apache.catalina.tribes.transport.ReplicationTransmitter',
    ] },
  ],
  receiver: [
    { classes: [
      'org.apache.catalina.tribes.transport.nio.NioReceiver',
    ] },
  ],
  transport: [
    { classes: [
      'org.apache.catalina.tribes.transport.nio.PooledParallelSender',
      'org.apache.catalina.tribes.transport.nio.ParallelNioSender',
    ] },
  ],
  interceptor: [
    { classes: [
      'org.apache.catalina.tribes.group.interceptors.TcpFailureDetector',
      'org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor',
      'org.apache.catalina.tribes.group.interceptors.TcpPingInterceptor',
      'org.apache.catalina.tribes.group.interceptors.StaticMembershipInterceptor',
      'org.apache.catalina.tribes.group.interceptors.DomainFilterInterceptor',
      'org.apache.catalina.tribes.group.interceptors.ThroughputInterceptor',
      'org.apache.catalina.tribes.group.interceptors.GzipInterceptor',
      'org.apache.catalina.tribes.group.interceptors.FragmentationInterceptor',
      'org.apache.catalina.tribes.group.interceptors.OrderInterceptor',
      'org.apache.catalina.tribes.group.interceptors.TwoPhaseCommitInterceptor',
      'org.apache.catalina.tribes.group.interceptors.SimpleCoordinator',
      'org.apache.catalina.tribes.group.interceptors.NonBlockingCoordinator',
    ] },
  ],
};

/** What a class does, or null for a class that the page does not know. */
export function aboutClass(className) {
  const key = 'manager2.ui.class.' + className.substring(className.lastIndexOf('.') + 1);
  return has(key) ? t(key) : null;
}

/**
 * The classes that can be added to a component.
 *
 * @param {string} type the type of what is added
 * @param {string} parent the type of the component it is added to
 * @returns {Array|null} the choices (see choiceField), or null for a type that is not made from the name of a class
 */
export function classChoices(type, parent) {
  if (!CLASSES[type]) return null;
  const choices = [];
  for (const { title, in: places, classes } of CLASSES[type]) {
    if (places && !places.includes(parent)) continue;
    const usable = classes.map((name) => ({ value: name, label: name.substring(name.lastIndexOf('.') + 1) }));
    const group = title && choices.find((c) => c.group === t(title));
    if (group) group.choices.push(...usable);
    else if (title) choices.push({ group: t(title), choices: usable });
    else choices.push(...usable);
  }
  return choices;
}
