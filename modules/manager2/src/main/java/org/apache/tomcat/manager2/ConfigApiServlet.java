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
package org.apache.tomcat.manager2;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Serial;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import javax.naming.NamingException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Authenticator;
import org.apache.catalina.Cluster;
import org.apache.catalina.Container;
import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Executor;
import org.apache.catalina.Globals;
import org.apache.catalina.Host;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.Loader;
import org.apache.catalina.Manager;
import org.apache.catalina.Pipeline;
import org.apache.catalina.Realm;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.SessionIdGenerator;
import org.apache.catalina.UserDatabase;
import org.apache.catalina.Valve;
import org.apache.catalina.WebResourceRoot;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardEngine;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.core.StandardServer;
import org.apache.catalina.core.StandardService;
import org.apache.catalina.core.StandardThreadExecutor;
import org.apache.catalina.core.StandardWrapper;
import org.apache.catalina.core.ThreadLocalLeakPreventionListener;
import org.apache.catalina.deploy.NamingResourcesImpl;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.ha.ClusterDeployer;
import org.apache.catalina.ha.ClusterListener;
import org.apache.catalina.ha.ClusterManager;
import org.apache.catalina.ha.ClusterValve;
import org.apache.catalina.ha.tcp.SimpleTcpCluster;
import org.apache.catalina.loader.WebappLoader;
import org.apache.catalina.realm.CombinedRealm;
import org.apache.catalina.realm.MemoryRealm;
import org.apache.catalina.realm.RealmBase;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.startup.Bootstrap;
import org.apache.catalina.startup.ContextConfig;
import org.apache.catalina.startup.FailedContext;
import org.apache.catalina.startup.HostConfig;
import org.apache.catalina.storeconfig.ConnectorStoreAppender;
import org.apache.catalina.storeconfig.IStoreFactory;
import org.apache.catalina.storeconfig.StandardContextSF;
import org.apache.catalina.storeconfig.StoreConfig;
import org.apache.catalina.storeconfig.StoreDescription;
import org.apache.catalina.storeconfig.StoreFileMover;
import org.apache.catalina.storeconfig.StoreLoader;
import org.apache.catalina.storeconfig.XMLFormatPreserver;
import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelInterceptor;
import org.apache.catalina.tribes.ChannelReceiver;
import org.apache.catalina.tribes.ChannelSender;
import org.apache.catalina.tribes.ManagedChannel;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.MembershipService;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor;
import org.apache.catalina.tribes.group.interceptors.StaticMembershipInterceptor;
import org.apache.catalina.tribes.group.interceptors.TcpFailureDetector;
import org.apache.catalina.tribes.membership.McastService;
import org.apache.catalina.tribes.membership.StaticMember;
import org.apache.catalina.tribes.membership.StaticMembershipService;
import org.apache.catalina.tribes.transport.AbstractSender;
import org.apache.catalina.tribes.transport.MultiPointSender;
import org.apache.catalina.tribes.transport.ReceiverBase;
import org.apache.catalina.tribes.transport.ReplicationTransmitter;
import org.apache.catalina.util.ContextName;
import org.apache.catalina.util.LifecycleBase;
import org.apache.catalina.util.SessionIdGeneratorBase;
import org.apache.catalina.valves.AccessLogValve;
import org.apache.catalina.valves.RemoteCIDRValve;
import org.apache.catalina.valves.RemoteHostValve;
import org.apache.catalina.valves.RequestFilterValve;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.UpgradeProtocol;
import org.apache.coyote.ajp.AbstractAjpProtocol;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.coyote.http2.Http2Protocol;
import org.apache.tomcat.manager2.StartSettings.UsedAfter;
import org.apache.tomcat.util.IntrospectionUtils;
import org.apache.tomcat.util.descriptor.web.ContextEjb;
import org.apache.tomcat.util.descriptor.web.ContextEnvironment;
import org.apache.tomcat.util.descriptor.web.ContextLocalEjb;
import org.apache.tomcat.util.descriptor.web.ContextResource;
import org.apache.tomcat.util.descriptor.web.ContextResourceEnvRef;
import org.apache.tomcat.util.descriptor.web.ContextResourceLink;
import org.apache.tomcat.util.descriptor.web.ContextService;
import org.apache.tomcat.util.descriptor.web.ResourceBase;
import org.apache.tomcat.util.http.CookieProcessor;
import org.apache.tomcat.util.http.CookieProcessorBase;
import org.apache.tomcat.util.modeler.AttributeInfo;
import org.apache.tomcat.util.modeler.ManagedBean;
import org.apache.tomcat.util.modeler.Registry;
import org.apache.tomcat.util.net.AbstractEndpoint;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;


/**
 * The Manager2 configuration API. Exposes the complete component tree of the Catalina {@code Server} (services,
 * engines, hosts, contexts, wrappers, valves, connectors, executors, listeners, host aliases, realms, TLS host
 * configurations, the upgrade protocols of a connector, the context sub components manager, session id generator,
 * resources, loader and cookie processor, and the JNDI naming resources of the server and of the contexts), allows
 * reading and updating the descriptor defined attributes of any component, adding and removing child components,
 * starting, stopping and restarting any component that implements {@code Lifecycle}, and persisting the live state to
 * {@code conf/server.xml} through the storeconfig mechanism. The text of the file can be read and edited as well,
 * which changes nothing before the next start of Tomcat (see {@link ServerXml}).
 * <p>
 * Changes are applied to the running server immediately. Persisting (store) rewrites {@code conf/server.xml} from the
 * live state and keeps a timestamped backup of the previous file.
 * <p>
 * <b>Lifecycle operations.</b> Not every change takes effect until the affected component is restarted (which
 * attributes apply live is not documented), so the API offers explicit lifecycle operations: {@code start}, {@code
 * stop} and {@code restart} (a stop followed by a start) for every component that implements {@code Lifecycle}, except
 * the server: it cannot be restarted from inside, as stopping it ends a standalone Tomcat (400 {@code
 * SERVER_COMPONENT}). A {@code start} or {@code stop} of a component that would interrupt access to this web
 * application (the service, engine, host or context that route it, the connector that serves it and the wrappers of
 * the context it runs in) is refused (403 {@code SELF_COMPONENT}): the request would lose its way back. A {@code
 * restart} of such a component is still allowed: the client's connection may be interrupted during the operation, but
 * the component is running again at the end and the client reconnects (re-logging in when the admin session was reset
 * by the restart).
 * <p>
 * <b>Contexts keep their storage location</b> when the configuration is persisted, mirroring regular StoreConfig
 * behavior: a context that is backed by its own configuration file (its {@code META-INF/context.xml} or
 * {@code conf/Catalina/.../context.xml}) is written back to that file, and a context defined inline in
 * {@code server.xml} stays inline. A context restarts when its own file is (re)written, so a save that rewrites the
 * file of this web application restarts the manager and resets the admin session; the UI warns about this before the
 * save. The store preview is read-only: it reports the resulting {@code server.xml} and the external context files that
 * would be rewritten, without touching the configuration on disk.
 * <p>
 * <b>Node addressing.</b> Every node of the tree carries a path based {@code id} made of named segments (URL encoded,
 * where a {@code /} inside a value - e.g. in the name of a context - is written as {@code +}) and, for components that
 * have no name (valves, connectors, listeners), a positional index:
 *
 * <pre>
 *   server
 *   server/service/{name}
 *   server/service/{s}/engine/{name}
 *   server/service/{s}/engine/{e}/host/{name}
 *   server/service/{s}/engine/{e}/host/{h}/alias/{alias}
 *   server/service/{s}/engine/{e}/host/{h}/context/{name}
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/wrapper/{name}
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/valve/{index}
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/manager/0
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/manager/0/sessionIdGenerator/0
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/resources/0
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/loader/0
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/cookieProcessor/0
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/namingResources/0
 *   server/namingResources/0
 *   server/namingResources/0/resource/{name}
 *   server/namingResources/0/resourceLink/{name}
 *   server/namingResources/0/resourceEnvRef/{name}
 *   server/namingResources/0/environment/{name}
 *   server/namingResources/0/ejb/{name}
 *   server/namingResources/0/localEjb/{name}
 *   server/namingResources/0/serviceRef/{name}
 *   server/service/{s}/engine/{e}/host/{h}/context/{c}/namingResources/0/resource/{name}
 *   ...
 *   server/service/{s}/engine/{e}/host/{h}/valve/{index}
 *   server/service/{s}/engine/{e}/valve/{index}
 *   server/service/{s}/engine/{e}/listener/{index}
 *   server/service/{s}/connector/{index}
 *   server/service/{s}/connector/{i}/sslHostConfig/{hostName}
 *   server/service/{s}/connector/{i}/sslHostConfig/{h}/certificate/{index}
 *   server/service/{s}/connector/{i}/sslHostConfig/{h}/preSharedKey/{index}
 *   server/service/{s}/connector/{i}/upgradeProtocol/{index}
 *   server/service/{s}/executor/{name}
 *   server/service/{s}/listener/{index}
 *   server/listener/{index}
 * </pre>
 *
 * The tree endpoint generates these ids; clients only echo them back. A node has no other id than the one the tree
 * gives it. The name of a context is the name its host holds
 * it under: the context path, followed by {@code ##} and the version for a versioned web application ({@code /app##2},
 * written as {@code +app%23%232}). The context path is not used: the versions of a web application that are deployed
 * side by side share it.
 * <p>
 * <b>Attributes.</b> The property list of a node is derived from the modeler MBean descriptor of the component's class
 * (the same contract that defines the {@code Catalina:*} MBeans). The TLS components ({@code SSLHostConfig},
 * {@code SSLHostConfigCertificate} and {@code SSLHostConfigPreSharedKey}), the context sub components
 * ({@code WebappLoader}, {@code CookieProcessorBase}
 * subclasses and {@code SessionIdGeneratorBase} subclasses), the HTTP/2 upgrade protocol
 * ({@code org.apache.coyote.http2.Http2Protocol}) and the JNDI entry nodes have no (complete) modeler descriptor; their
 * editable attribute list is defined explicitly by this servlet. Only attributes that map to a simple UI type (boolean,
 * integral, string, string array) are editable; everything else is reported read-only.
 * <p>
 * <b>Context sub components.</b> A running context always has exactly one manager, one resource root, one loader and
 * one cookie processor (the defaults are created at context start). Adding one of these to a context therefore replaces
 * the current instance with a new instance of the given class; the current instance is stopped first (where it has a
 * lifecycle). These components are required by the context and cannot be removed - only replaced. Replacing the
 * resources of a running context is refused (the context must be stopped first). The manager's session id generator is
 * replaced the same way.
 * <p>
 * <b>TLS.</b> Adding an {@code sslHostConfig} to a connector enables TLS on that connector. On a connector that holds
 * its port, the operations that change the TLS state (add or remove an {@code sslHostConfig}, add or remove a
 * {@code certificate} or {@code preSharedKey}, change one of their attributes) are applied at once and without a
 * restart of the connector: the TLS configuration of its endpoint is initialised, or the configuration of the host is
 * loaded again, which is also what validates it, and the change is rolled back when that fails (for example because
 * the keystore does not exist or the password is wrong). The connector that the request arrived on is never touched:
 * the answer has to travel back on it.
 * <p>
 * <b>Upgrade protocols.</b> A connector whose protocol handler is the HTTP/1.1 variant can carry upgrade protocols (the
 * {@code UpgradeProtocol} interface; the only implementation shipped with Tomcat is the HTTP/2 one,
 * {@code org.apache.coyote.http2.Http2Protocol}). A connector reads its upgrade protocols once, when it is initialised,
 * which is when Tomcat starts: adding one does not change a running connector, and stopping and starting the
 * connector does not initialise it again. The new protocol is used from the next start of Tomcat, and the answer says
 * so. No live activation is attempted.
 * <p>
 * <b>JNDI naming resources.</b> The server and every context have a {@code namingResources} node (a
 * {@code NamingResourcesImpl}) that holds the JNDI entries: {@code resource}, {@code resourceLink},
 * {@code resourceEnvRef}, {@code environment}, {@code ejb}, {@code localEjb} and {@code service}. A server level node
 * does not accept {@code resourceLink} entries (they only exist in the context JNDI environment and are not parsed from
 * {@code <GlobalNamingResources>}). Adding and removing an entry updates the live JNDI environment of the server (the
 * global context) or of the context ({@code java:comp/env}) immediately; the container's {@code NamingContextListener}
 * performs the JNDI bind/unbind on the property change event. Updating an attribute of an existing entry does not fire
 * such an event, so the update is implemented as a remove plus re-add of the entry (the change is rolled back if the
 * re-add fails). The factory specific options of a {@code resource} (e.g. {@code url}, {@code driverClassName},
 * {@code maxTotal}) are free form string parameters; for the first party JNDI {@code ObjectFactory} implementations
 * shipped with Tomcat ({@code BasicDataSourceFactory}, {@code MemoryUserDatabaseFactory},
 * {@code DataSourceUserDatabaseFactory} and the per user / shared pool data source factories) the parameters they
 * actually consume are listed in the node's property set, with validation.
 * <p>
 * Like the rest of the mutable API, this API requires the {@code manager-gui} role and, for the mutating methods, a
 * valid CSRF token.
 */
public class ConfigApiServlet extends HttpServlet implements ContainerServlet {


    @Serial
    private static final long serialVersionUID = 1L;


    /**
     * A component name that may be used for new hosts, wrappers, executors and services (and that is accepted for
     * engines).
     */
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    /**
     * The name of the host of a TLS configuration: a host name, or one that stands for the hosts of a domain
     * ({@code *.example.com}), which is how Tomcat finds the configuration for a host that has none of its own.
     */
    private static final Pattern TLS_HOST_NAME = Pattern.compile("(\\*\\.)?[A-Za-z0-9._-]+");

    /**
     * The attribute types that can be edited through the API.
     */
    private static final Set<String> EDITABLE_TYPES = Set.of("boolean", "int", "long", "short", "byte", "float",
            "double", "java.lang.String", "[Ljava.lang.String;");

    /**
     * The attribute types whose values are written to the log with a change (see {@link #auditAttribute}).
     */
    private static final Set<String> AUDITED_VALUE_TYPES = Set.of("boolean", "int", "long", "short", "byte", "float",
            "double");

    /**
     * Attribute names whose update requires a type to confirm (renames and the like).
     */
    private static final Set<String> RISKY_ATTRIBUTES = Set.of("name", "path", "defaultHost");

    /**
     * The node types whose component implements {@code Lifecycle} without having a life of its own: it is started and
     * stopped by the component it belongs to, and stopped alone it takes that component apart while it runs. A class
     * loader that is stopped leaves the application without its classes, and one that is started again is a new class
     * loader that the loaded servlets do not belong to. Stopped resources leave the application without its files.
     * Stopping the naming resources of the server closes every shared resource (the database pools) and leaves the
     * closed objects bound; those of a context would look for their resources in the naming context of this web
     * application. A lifecycle listener that has a lifecycle is the listener that keeps the request mapping up to
     * date: stopped, it misses every later deployment.
     */
    private static final Set<String> DEPENDENT_LIFECYCLE_TYPES = Set.of("loader", "resources", "namingResources",
            "listener");

    /**
     * The cluster sub component types. They are excluded from the generic "accepts a lifecycle listener" flag: only the
     * cluster itself (not its channel, manager, ...) accepts a {@code <Listener>} in the cluster model, even when the
     * sub component is itself a lifecycle.
     */
    private static final Set<String> CLUSTER_SUB_TYPES = Set.of("channel", "membership", "sender", "receiver",
            "transport", "interceptor", "deployer", "clusterManager", "clusterValve", "clusterListener", "member");

    /**
     * The parts a cluster is wired with when it starts. They are put in place, and taken out, by plain setters: the
     * cluster and its channel only keep the reference, and start and connect what they hold when they are started.
     * On a running cluster a part that is replaced goes on running (the old channel stays a member of the group)
     * while the new one is never started and has none of the listeners of the cluster, an added interceptor or valve
     * is never put to work, and a part that is removed leaves the cluster with nothing where it expects one:
     * replication stops, without an error. These parts are only changed while the cluster is stopped. The template
     * of the session managers and the listeners of the cluster are read when they are needed and can be changed at
     * any time.
     */
    private static final Set<String> CLUSTER_WIRING_TYPES = Set.of("channel", "membership", "sender", "receiver",
            "transport", "interceptor", "deployer", "clusterValve");

    /**
     * How many Realm elements inside each other server.xml is read with. It is the bound of
     * org.apache.catalina.startup.RealmRuleSet, which keeps it to itself, so it is read from the system property
     * that sets it there.
     */
    private static final int MAX_NESTED_REALM_LEVELS =
            Integer.getInteger("org.apache.catalina.startup.RealmRuleSet.MAX_NESTED_REALM_LEVELS", 3).intValue();


    private transient Wrapper wrapper = null;

    private transient Context selfContext = null;

    private transient Host selfHost = null;

    private transient Server server = null;


    // ------------------------------------------------ ContainerServlet API


    @Override
    public Wrapper getWrapper() {
        return wrapper;
    }


    @Override
    public void setWrapper(Wrapper wrapper) {
        this.wrapper = wrapper;
        if (wrapper == null) {
            selfContext = null;
            selfHost = null;
            server = null;
        } else {
            selfContext = (Context) wrapper.getParent();
            selfHost = (Host) selfContext.getParent();
            Engine engine = (Engine) selfHost.getParent();
            Service service = engine.getService();
            server = (service != null) ? service.getServer() : null;
            if (server != null) {
                try {
                    // What the file has now is what is in use, unless somebody was faster.
                    ServerXml.isEdited(server, serverXml());
                } catch (IOException e) {
                    // Whoever asks for the file is told why.
                }
            }
        }
    }


    // ------------------------------------------------------------ Request API


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = path(request);

        try {
            requireServer();
            if ("/api/config/tree".equals(path)) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("tree", build(server, "server", "server"));
                payload.put("unsaved", Boolean.valueOf(Unsaved.isMarked(server)));
                payload.put("hasFile", Boolean.valueOf(serverXml().isFile()));
                payload.put("fileEdited", Boolean.valueOf(ServerXml.isEdited(server, serverXml())));
                Api.json(response, payload);
            } else if (path.startsWith("/api/config/node/")) {
                NodeRef ref = resolve(path.substring("/api/config/node/".length()));
                Api.json(response, node(request, ref));
            } else if ("/api/config/changes".equals(path)) {
                Api.json(response, Map.of("changes", changes()));
            } else if ("/api/config/file".equals(path)) {
                file(response);
            } else if ("/api/config/store/preview".equals(path)) {
                preview(response);
            } else {
                Api.notFound(response);
            }
        } catch (ConfigException e) {
            Api.error(response, e.status, e.code, e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ServletException(e);
        }
    }


    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = path(request);

        try {
            Map<String, Object> body = Api.readJson(request);
            requireServer();
            if ("/api/config/attribute".equals(path)) {
                String id = string(body.get("id"));
                Context changed = enclosingContext(id);
                Change change = new Change(request, id);
                updateAttribute(request, response, body);
                markChanged(changed);
                change.settings(Set.of(string(body.get("name"))));
            } else if ("/api/config/attributes".equals(path)) {
                String id = string(body.get("id"));
                Context changed = enclosingContext(id);
                Change change = new Change(request, id);
                if (updateAttributes(request, response, body)) {
                    markChanged(changed);
                    change.settings(((Map<?, ?>) body.get("values")).keySet());
                }
            } else if ("/api/config/child".equals(path)) {
                String id = string(body.get("parent"));
                Context changed = enclosingContext(id);
                Change change = new Change(request, id);
                addChild(request, response, body);
                markChanged(changed);
                change.children(string(body.get("type")));
            } else if ("/api/config/file".equals(path)) {
                saveFile(response, body);
            } else if ("/api/config/store".equals(path)) {
                store(response);
            } else if ("/api/config/lifecycle".equals(path)) {
                lifecycle(request, response, body);
            } else {
                Api.notFound(response);
            }
        } catch (ConfigException e) {
            Api.error(response, e.status, e.code, e.getMessage());
        } catch (IllegalArgumentException e) {
            // A body that is not JSON, or an argument that a component refused: the code says which
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST,
                    e instanceof Api.InvalidJson ? "INVALID_JSON" : "INVALID_VALUE", e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ServletException(e);
        }
    }


    @Override
    protected void doDelete(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = path(request);

        try {
            requireServer();
            if ("/api/config/child".equals(path)) {
                Map<String, Object> body = Api.readJson(request);
                String id = string(body.get("id"));
                Context changed = enclosingContext(id);
                Change change = new Change(request, id);
                removeChild(request, response, body);
                markChanged(changed);
                change.removal();
            } else {
                Api.notFound(response);
            }
        } catch (ConfigException e) {
            Api.error(response, e.status, e.code, e.getMessage());
        } catch (IllegalArgumentException e) {
            // A body that is not JSON, or an argument that a component refused: the code says which
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST,
                    e instanceof Api.InvalidJson ? "INVALID_JSON" : "INVALID_VALUE", e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ServletException(e);
        }
    }


    // ------------------------------------------------------- Tree building


    /**
     * Build the tree entry of one component, including its children.
     */
    private Map<String, Object> build(Object component, String id, String type) {

        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("ref", markOf(component));
        node.put("type", type);
        node.put("className", component.getClass().getName());
        node.put("name", displayName(component, type));
        if (component instanceof Lifecycle lifecycle) {
            node.put("state", lifecycle.getState().toString());
        }
        if ("context".equals(type) && component == selfContext) {
            node.put("self", Boolean.TRUE);
        }
        if ("namingResources".equals(type) && component instanceof NamingResourcesImpl namingResources) {
            // The server level node (container is the Server) does not
            // accept resourceLink entries; the client filters them out.
            node.put("global", Boolean.valueOf(namingResources.getContainer() instanceof Server));
        }

        // The node type identifies the component kind; the tree is built from
        // components of exactly these types (and resolve() enforces the same
        // types for the node endpoint). Only the cluster (whose implementation
        // class is not constrained beyond the Cluster interface), the managed
        // nature of a channel and the static membership interceptor remain
        // instanceof checks: they are capability probes, not type dispatch.
        List<Map<String, Object>> children = new ArrayList<>();
        switch (type) {
            case "server" -> {
                StandardServer s = (StandardServer) component;
                children.add(build(s.getGlobalNamingResources(), id + "/namingResources/0", "namingResources"));
                for (Service service : s.findServices()) {
                    children.add(build(service, id + "/service/" + enc(service.getName()), "service"));
                }
                children.addAll(childrenOfListeners(s, id));
            }
            case "service" -> {
                StandardService service = (StandardService) component;
                Engine engine = service.getContainer();
                if (engine != null) {
                    children.add(build(engine, id + "/engine/" + enc(engine.getName()), "engine"));
                }
                children.addAll(childrenOfConnectors(service, id));
                children.addAll(childrenOfExecutors(service, id));
                children.addAll(childrenOfListeners(service, id));
            }
            case "engine" -> {
                StandardEngine engine = (StandardEngine) component;
                for (Container child : engine.findChildren()) {
                    if (child instanceof Host) {
                        children.add(build(child, id + "/host/" + enc(child.getName()), "host"));
                    }
                }
                children.addAll(childrenOfRealm(engine, id));
                children.addAll(childrenOfCluster(engine, id));
                children.addAll(childrenOfValves(engine, id));
                children.addAll(childrenOfListeners(engine, id));
            }
            case "host" -> {
                Host host = (Host) component;
                for (String alias : host.findAliases()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("id", id + "/alias/" + enc(alias));
                    entry.put("ref", markOfAlias(component, alias));
                    entry.put("type", "alias");
                    // No class: an alias is a name, and the class of a name says nothing about the server.
                    entry.put("name", alias);
                    entry.put("children", new ArrayList<Map<String, Object>>());
                    children.add(entry);
                }
                for (Container child : host.findChildren()) {
                    if (child instanceof Context context) {
                        // The name is unique within the host, the path is not: the versions of a web application
                        // that are deployed side by side share the path.
                        children.add(build(context, id + "/context/" + encContextName(context.getName()), "context"));
                    }
                }
                children.addAll(childrenOfRealm(host, id));
                children.addAll(childrenOfCluster(host, id));
                children.addAll(childrenOfValves(host, id));
                children.addAll(childrenOfListeners((LifecycleBase) host, id));
            }
            case "context" -> {
                Context context = (Context) component;
                // What stands in for an application that could not be deployed has none of the parts of one.
                if (!isPlaceholder(context)) {
                    for (Container child : context.findChildren()) {
                        if (child instanceof Wrapper wrapper) {
                            children.add(build(wrapper, id + "/wrapper/" + enc(wrapper.getName()), "wrapper"));
                        }
                    }
                    children.addAll(childrenOfRealm(context, id));
                    children.addAll(childrenOfCluster(context, id));
                    children.addAll(childrenOfContextComponents(context, id));
                    children.add(build(context.getNamingResources(), id + "/namingResources/0", "namingResources"));
                    children.addAll(childrenOfValves(context, id));
                    children.addAll(childrenOfListeners((LifecycleBase) context, id));
                }
            }
            case "connector" -> {
                Connector connector = (Connector) component;
                children.addAll(sslHostConfigChildren(connector, id));
                children.addAll(upgradeProtocolChildren(connector, id));
            }
            case "sslHostConfig" -> {
                SSLHostConfig hostConfig = (SSLHostConfig) component;
                children.addAll(certificateChildren(hostConfig, id));
                children.addAll(preSharedKeyChildren(hostConfig, id));
            }
            case "cluster" -> {
                if (component instanceof CatalinaCluster cluster) {
                    children.addAll(clusterChildren(cluster, id));
                }
            }
            case "channel" -> {
                if (component instanceof ManagedChannel managed) {
                    children.addAll(channelChildren(managed, id));
                }
            }
            case "sender" -> children.addAll(senderChildren((ChannelSender) component, id));
            case "membership" -> children.addAll(membershipChildren((MembershipService) component, id));
            case "interceptor" -> {
                if (component instanceof StaticMembershipInterceptor interceptor) {
                    children.addAll(interceptorChildren(interceptor, id));
                }
            }
            case "realm" -> children.addAll(childrenOfSubRealms((Realm) component, id));
            // A cluster manager template is a Manager as well; its session id
            // generator is shown (and can be replaced) the same way.
            case "manager", "clusterManager" ->
                    children.addAll(sessionIdGeneratorChildren((Manager) component, id));
            case "namingResources" ->
                    children.addAll(childrenOfNamingResources((NamingResourcesImpl) component, id));
            default -> {
            }
        }
        node.put("children", children);
        return node;
    }


    /**
     * The tree entries of the TLS (SSL) host configurations of a connector, each with its certificate and pre-shared
     * key children.
     */
    private List<Map<String, Object>> sslHostConfigChildren(Connector connector, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        SSLHostConfig[] hostConfigs = connector.findSslHostConfigs();
        if (hostConfigs == null || hostConfigs.length == 0) {
            return result;
        }
        // The configurations are held in a hash map; sort them by host
        // name so that the tree (and the order in which they are
        // displayed) is stable across requests and restarts.
        SSLHostConfig[] sorted = hostConfigs.clone();
        Arrays.sort(sorted, (a, b) -> a.getHostName().compareTo(b.getHostName()));
        for (SSLHostConfig hostConfig : sorted) {
            Map<String, Object> entry = new LinkedHashMap<>();
            String id = parentId + "/sslHostConfig/" + enc(hostConfig.getHostName());
            entry.put("id", id);
            entry.put("ref", markOf(hostConfig));
            entry.put("type", "sslHostConfig");
            entry.put("className", hostConfig.getClass().getName());
            entry.put("name", hostConfig.getHostName());
            List<Map<String, Object>> hostConfigChildren = certificateChildren(hostConfig, id);
            hostConfigChildren.addAll(preSharedKeyChildren(hostConfig, id));
            entry.put("children", hostConfigChildren);
            result.add(entry);
        }
        return result;
    }


    /**
     * The tree entries of the certificates of an SSL host configuration.
     */
    private List<Map<String, Object>> certificateChildren(SSLHostConfig hostConfig, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        SSLHostConfigCertificate[] certificates = hostConfig.getCertificates().toArray(new SSLHostConfigCertificate[0]);
        for (int i = 0; i < certificates.length; i++) {
            SSLHostConfigCertificate certificate = certificates[i];
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/certificate/" + i);
            entry.put("ref", markOf(certificate));
            entry.put("type", "certificate");
            entry.put("className", certificate.getClass().getName());
            entry.put("name", certificateLabel(certificate));
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    /**
     * A human readable name for a certificate configuration: the certificate type, with the (typeless) default
     * certificate shown as "default".
     */
    private static String certificateLabel(SSLHostConfigCertificate certificate) {
        if (certificate.getType() == SSLHostConfigCertificate.Type.UNDEFINED) {
            return "default";
        }
        return certificate.getType().name();
    }


    /**
     * The tree entries of the pre-shared keys of an SSL host configuration, addressed by a positional index in the
     * order they were added.
     */
    private List<Map<String, Object>> preSharedKeyChildren(SSLHostConfig hostConfig, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        SSLHostConfigPreSharedKey[] preSharedKeys =
                hostConfig.getPreSharedKeys().toArray(new SSLHostConfigPreSharedKey[0]);
        for (int i = 0; i < preSharedKeys.length; i++) {
            SSLHostConfigPreSharedKey preSharedKey = preSharedKeys[i];
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/preSharedKey/" + i);
            entry.put("ref", markOf(preSharedKey));
            entry.put("type", "preSharedKey");
            entry.put("className", preSharedKey.getClass().getName());
            entry.put("name", preSharedKeyLabel(preSharedKey));
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    /**
     * A human readable name for a pre-shared key configuration: its identity.
     */
    private static String preSharedKeyLabel(SSLHostConfigPreSharedKey preSharedKey) {
        String label = preSharedKey.getIdentity();
        if (label == null || label.isEmpty()) {
            label = preSharedKey.getClass().getSimpleName();
        }
        return label;
    }


    /**
     * The tree entries of the upgrade protocols of a connector, addressed by a positional index in the order they were
     * added.
     */
    private List<Map<String, Object>> upgradeProtocolChildren(Connector connector, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        UpgradeProtocol[] upgradeProtocols = connector.findUpgradeProtocols();
        for (int i = 0; i < upgradeProtocols.length; i++) {
            UpgradeProtocol upgradeProtocol = upgradeProtocols[i];
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/upgradeProtocol/" + i);
            entry.put("ref", markOf(upgradeProtocol));
            entry.put("type", "upgradeProtocol");
            entry.put("className", upgradeProtocol.getClass().getName());
            entry.put("name", upgradeProtocolLabel(upgradeProtocol));
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    /**
     * A human readable name for an upgrade protocol: the ALPN name (e.g. h2), then the HTTP upgrade name (e.g. h2c),
     * then the simple name of the class.
     */
    private static String upgradeProtocolLabel(UpgradeProtocol upgradeProtocol) {
        String label = upgradeProtocol.getAlpnName();
        if (label == null || label.isEmpty()) {
            label = upgradeProtocol.getHttpUpgradeName(false);
        }
        if (label == null || label.isEmpty()) {
            label = upgradeProtocol.getHttpUpgradeName(true);
        }
        if (label == null || label.isEmpty()) {
            label = upgradeProtocol.getClass().getSimpleName();
        }
        return label;
    }


    private List<Map<String, Object>> childrenOfConnectors(StandardService service, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Connector[] connectors = service.findConnectors();
        for (int i = 0; i < connectors.length; i++) {
            Connector connector = connectors[i];
            String id = parentId + "/connector/" + i;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", id);
            entry.put("ref", markOf(connector));
            entry.put("type", "connector");
            entry.put("className", connector.getClass().getName());
            entry.put("name", StatusSnapshot.connectorLabel(connector));
            entry.put("state", connector.getState().toString());
            List<Map<String, Object>> connectorChildren = sslHostConfigChildren(connector, id);
            connectorChildren.addAll(upgradeProtocolChildren(connector, id));
            entry.put("children", connectorChildren);
            result.add(entry);
        }
        return result;
    }


    private List<Map<String, Object>> childrenOfExecutors(StandardService service, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Executor executor : service.findExecutors()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/executor/" + enc(executor.getName()));
            entry.put("ref", markOf(executor));
            entry.put("type", "executor");
            entry.put("className", executor.getClass().getName());
            entry.put("name", executor.getName());
            entry.put("state", executor.getState().toString());
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    private List<Map<String, Object>> childrenOfValves(Container container, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Pipeline pipeline = container.getPipeline();
        Valve[] valves = pipeline.getValves();
        // The valves are listed in the order of the pipeline, which ends with the basic valve.
        Valve basic = pipeline.getBasic();
        for (int i = 0; i < valves.length; i++) {
            Valve valve = valves[i];
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/valve/" + i);
            entry.put("ref", markOf(valve));
            entry.put("type", "valve");
            entry.put("className", valve.getClass().getName());
            entry.put("name", valve.getClass().getSimpleName());
            entry.put("basic", Boolean.valueOf(valve == basic));
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    private List<Map<String, Object>> childrenOfListeners(LifecycleBase component, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        LifecycleListener[] listeners = component.findLifecycleListeners();
        for (int i = 0; i < listeners.length; i++) {
            LifecycleListener listener = listeners[i];
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", parentId + "/listener/" + i);
            entry.put("ref", markOf(listener));
            entry.put("type", "listener");
            entry.put("className", listener.getClass().getName());
            entry.put("name", listener.getClass().getSimpleName());
            if (isInternalListener(component, listener)) {
                entry.put("internal", Boolean.TRUE);
            }
            entry.put("children", new ArrayList<Map<String, Object>>());
            result.add(entry);
        }
        return result;
    }


    /**
     * The realm directly attached to the container, or {@code null} when the container has none of its own.
     * {@code getRealm()} falls back to the parent container's realm, so the fallback (the same comparison storeconfig
     * uses) must be excluded.
     */
    private static Realm ownRealm(Container container) {
        Realm realm = container.getRealm();
        if (realm == null) {
            return null;
        }
        Container parent = container.getParent();
        if (parent != null && realm == parent.getRealm()) {
            return null;
        }
        return realm;
    }


    /**
     * The realm the container resolves to (via {@code getRealm()}) once its own realm has been detached.
     */
    private static Realm fallbackRealm(Container container) {
        Container parent = container.getParent();
        return parent != null ? parent.getRealm() : null;
    }


    /**
     * The tree entry for the realm directly attached to the container, if it has one.
     */
    private List<Map<String, Object>> childrenOfRealm(Container container, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Realm realm = ownRealm(container);
        if (realm != null) {
            result.add(realmEntry(realm, parentId + "/realm/0"));
        }
        return result;
    }


    /**
     * The tree entries of the (sub) realms nested in the given realm. Only combined realms hold sub realms.
     */
    private List<Map<String, Object>> childrenOfSubRealms(Realm realm, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!(realm instanceof CombinedRealm combined)) {
            return result;
        }
        Realm[] nested = combined.getNestedRealms();
        for (int i = 0; i < nested.length; i++) {
            result.add(realmEntry(nested[i], parentId + "/realm/" + i));
        }
        return result;
    }


    private Map<String, Object> realmEntry(Realm realm, String id) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("ref", markOf(realm));
        entry.put("type", "realm");
        entry.put("className", realm.getClass().getName());
        entry.put("name", realm.getClass().getSimpleName());
        if (realm instanceof Lifecycle lifecycle) {
            entry.put("state", lifecycle.getState().toString());
        }
        entry.put("children", childrenOfSubRealms(realm, id));
        return entry;
    }


    /**
     * The tree entries of the sub components of a context (manager, resources, loader, cookie processor). A running
     * context always has all of them (the defaults are created at context start), so they are always shown once the
     * context has started.
     */
    private List<Map<String, Object>> childrenOfContextComponents(Context context, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Manager manager = context.getManager();
        if (manager != null) {
            result.add(build(manager, parentId + "/manager/0", "manager"));
        }
        WebResourceRoot resources = context.getResources();
        if (resources != null) {
            result.add(build(resources, parentId + "/resources/0", "resources"));
        }
        Loader loader = context.getLoader();
        if (loader != null) {
            result.add(build(loader, parentId + "/loader/0", "loader"));
        }
        CookieProcessor cookieProcessor = context.getCookieProcessor();
        if (cookieProcessor != null) {
            result.add(build(cookieProcessor, parentId + "/cookieProcessor/0", "cookieProcessor"));
        }
        return result;
    }


    /**
     * The tree entry of the session id generator of a manager, if it has one (a running manager always does; the
     * manager creates a default one at start).
     */
    private List<Map<String, Object>> sessionIdGeneratorChildren(Manager manager, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        SessionIdGenerator generator = manager.getSessionIdGenerator();
        if (generator != null) {
            result.add(build(generator, parentId + "/sessionIdGenerator/0", "sessionIdGenerator"));
        }
        return result;
    }


    /**
     * The tree entries of the JNDI entries of a {@code NamingResourcesImpl}, keyed by their JNDI names. A server level
     * instance (container is the {@code Server}) does not expose resource links: they are only part of a context JNDI
     * environment and are not parsed from {@code <GlobalNamingResources>}.
     */
    private List<Map<String, Object>> childrenOfNamingResources(NamingResourcesImpl namingResources, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        boolean global = namingResources.getContainer() instanceof Server;
        for (ContextResource resource : namingResources.findResources()) {
            result.add(namingEntry(resource, "resource", parentId));
        }
        if (!global) {
            for (ContextResourceLink link : namingResources.findResourceLinks()) {
                result.add(namingEntry(link, "resourceLink", parentId));
            }
        }
        for (ContextResourceEnvRef resourceEnvRef : namingResources.findResourceEnvRefs()) {
            result.add(namingEntry(resourceEnvRef, "resourceEnvRef", parentId));
        }
        for (ContextEnvironment environment : namingResources.findEnvironments()) {
            result.add(namingEntry(environment, "environment", parentId));
        }
        for (ContextEjb ejb : namingResources.findEjbs()) {
            result.add(namingEntry(ejb, "ejb", parentId));
        }
        for (ContextLocalEjb localEjb : namingResources.findLocalEjbs()) {
            result.add(namingEntry(localEjb, "localEjb", parentId));
        }
        for (ContextService service : namingResources.findServices()) {
            result.add(namingEntry(service, "serviceRef", parentId));
        }
        return result;
    }


    private Map<String, Object> namingEntry(ResourceBase entry, String type, String parentId) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", parentId + "/" + type + "/" + enc(entry.getName()));
        node.put("ref", markOf(entry));
        node.put("type", type);
        node.put("className", entry.getClass().getName());
        node.put("name", entry.getName());
        node.put("children", new ArrayList<Map<String, Object>>());
        return node;
    }


    // ------------------------------------------------------ Cluster children


    /**
     * The cluster directly attached to the container, or {@code null} when the container has none of its own.
     * {@code getCluster()} falls back to the parent container's cluster, so the fallback (the same comparison
     * storeconfig uses) must be excluded.
     */
    private static Cluster ownCluster(Container container) {
        Cluster cluster = container.getCluster();
        if (cluster == null) {
            return null;
        }
        Container parent = container.getParent();
        if (parent != null && cluster == parent.getCluster()) {
            return null;
        }
        return cluster;
    }


    /**
     * The tree entry for the cluster directly attached to the container, if it has one.
     */
    private List<Map<String, Object>> childrenOfCluster(Container container, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Cluster cluster = ownCluster(container);
        if (cluster != null) {
            result.add(build(cluster, parentId + "/cluster/0", "cluster"));
        }
        return result;
    }


    /**
     * The tree children of a cluster: channel, deployer, valves, manager template (SimpleTcpCluster), lifecycle
     * listeners and cluster listeners.
     */
    private List<Map<String, Object>> clusterChildren(CatalinaCluster cluster, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Channel channel = cluster.getChannel();
        if (channel != null) {
            result.add(build(channel, parentId + "/channel/0", "channel"));
        }
        ClusterDeployer deployer = cluster.getClusterDeployer();
        if (deployer != null) {
            result.add(build(deployer, parentId + "/deployer/0", "deployer"));
        }
        Valve[] valves = cluster.getValves();
        for (int i = 0; i < valves.length; i++) {
            result.add(build(valves[i], parentId + "/clusterValve/" + i, "clusterValve"));
        }
        if (cluster instanceof SimpleTcpCluster tcp) {
            ClusterManager manager = tcp.getManagerTemplate();
            if (manager != null) {
                result.add(build(manager, parentId + "/clusterManager/0", "clusterManager"));
            }
            if (cluster instanceof LifecycleBase base) {
                LifecycleListener[] listeners = base.findLifecycleListeners();
                for (int i = 0; i < listeners.length; i++) {
                    result.add(build(listeners[i], parentId + "/listener/" + i, "listener"));
                }
            }
            int idx = 0;
            for (ClusterListener listener : tcp.findClusterListeners()) {
                if (listener == deployer) {
                    // The deployer is already shown as its own child.
                    continue;
                }
                result.add(build(listener, parentId + "/clusterListener/" + idx, "clusterListener"));
                idx++;
            }
        }
        return result;
    }


    /**
     * The tree children of a channel: membership, sender, receiver and the (user configured) interceptors.
     */
    private List<Map<String, Object>> channelChildren(ManagedChannel channel, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        MembershipService membership = channel.getMembershipService();
        if (membership != null) {
            result.add(build(membership, parentId + "/membership/0", "membership"));
        }
        ChannelSender sender = channel.getChannelSender();
        if (sender != null) {
            result.add(build(sender, parentId + "/sender/0", "sender"));
        }
        ChannelReceiver receiver = channel.getChannelReceiver();
        if (receiver != null) {
            result.add(build(receiver, parentId + "/receiver/0", "receiver"));
        }
        Iterator<ChannelInterceptor> interceptors = channel.getInterceptors();
        int i = 0;
        while (interceptors.hasNext()) {
            result.add(build(interceptors.next(), parentId + "/interceptor/" + i, "interceptor"));
            i++;
        }
        return result;
    }


    /**
     * The tree children of a channel sender: the transport (a replication transmitter holds one).
     */
    private List<Map<String, Object>> senderChildren(ChannelSender sender, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (sender instanceof ReplicationTransmitter transmitter) {
            MultiPointSender transport = transmitter.getTransport();
            if (transport != null) {
                result.add(build(transport, parentId + "/transport/0", "transport"));
            }
        }
        return result;
    }


    /**
     * The tree children of a membership service: the static members when the service is a static membership service.
     */
    private List<Map<String, Object>> membershipChildren(MembershipService membership, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (membership instanceof StaticMembershipService sms) {
            Member local = sms.getLocalMember(false);
            if (local != null) {
                result.add(build(local, parentId + "/localMember/0", "member"));
            }
            List<StaticMember> members = sms.getStaticMembers();
            for (int i = 0; i < members.size(); i++) {
                result.add(build(members.get(i), parentId + "/member/" + i, "member"));
            }
        }
        return result;
    }


    /**
     * The tree children of an interceptor: the local member when the interceptor is a static membership interceptor.
     */
    private List<Map<String, Object>> interceptorChildren(ChannelInterceptor interceptor, String parentId) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (interceptor instanceof StaticMembershipInterceptor smi) {
            Member local = smi.getLocalMember(false);
            if (local != null) {
                result.add(build(local, parentId + "/localMember/0", "member"));
            }
        }
        return result;
    }


    private static String memberLabel(Member member) {
        byte[] hostBytes = member.getHost();
        String host = hostBytes == null ? null : new String(hostBytes);
        if (host == null || host.isEmpty()) {
            return member.getName();
        }
        return host + ":" + member.getPort();
    }


    private static String displayName(Object component, String type) {

        // Same reasoning as in build(): the node type identifies the component
        // kind, so dispatch on it instead of an instanceof chain.
        return switch (type) {
            case "service" -> ((Service) component).getName();
            case "engine" -> ((Engine) component).getName();
            case "host" -> ((Host) component).getName();
            case "context" -> {
                // The root context has the empty path; display it as "/".
                Context context = (Context) component;
                String path = context.getPath().isEmpty() ? "/" : context.getPath();
                // The versions of a web application that are deployed side by side share the path. The version
                // tells them apart, as in "/app##2".
                String version = context.getWebappVersion();
                yield version == null || version.isEmpty() ? path : path + "##" + version;
            }
            case "wrapper" -> ((Wrapper) component).getName();
            case "executor" -> ((Executor) component).getName();
            case "connector" -> StatusSnapshot.connectorLabel((Connector) component);
            case "sslHostConfig" -> ((SSLHostConfig) component).getHostName();
            case "certificate" -> certificateLabel((SSLHostConfigCertificate) component);
            case "preSharedKey" -> preSharedKeyLabel((SSLHostConfigPreSharedKey) component);
            case "upgradeProtocol" -> upgradeProtocolLabel((UpgradeProtocol) component);
            case "member" -> memberLabel((Member) component);
            default -> isNamingEntry(type) ? ((ResourceBase) component).getName()
                    : component.getClass().getSimpleName();
        };
    }


    // --------------------------------------------------------- Node details


    /**
     * Whether people still sign in with the accounts that a user database had before it was changed (see
     * {@link DatabaseRealms#isSignInOutdated}).
     */
    private boolean isSignInOutdated(ContextResource resource) {
        if (!UserDatabase.class.getName().equals(resource.getType()) || server.getGlobalNamingContext() == null) {
            return false;
        }
        try {
            return server.getGlobalNamingContext().lookup(resource.getName()) instanceof UserDatabase database &&
                    new DatabaseRealms(server, resource.getName()).isSignInOutdated(database);
        } catch (NamingException e) {
            // There is no database to sign in with. The Users page says so.
            return false;
        }
    }


    private Map<String, Object> node(HttpServletRequest request, NodeRef ref) throws ConfigException {

        Object component = ref.component;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ref.id);
        out.put("type", ref.type);
        out.put("name", ref.aliasValue != null ? ref.aliasValue : displayName(component, ref.type));
        // An alias is a name of its host and not a component: it has no class to report (the class of the name
        // itself, java.lang.String, was shown by the page as if it were one).
        if (ref.aliasValue == null) {
            out.put("className", component.getClass().getName());
        }
        out.put("ref", markOf(ref));
        if (component instanceof Lifecycle lifecycle) {
            out.put("state", lifecycle.getState().toString());
        }
        if ("context".equals(ref.type) && component == selfContext) {
            out.put("self", Boolean.TRUE);
        }
        // Whether a lifecycle listener can be added to this component.
        // Not derivable on the client for a listener node, whose class may
        // or may not implement Lifecycle (e.g. a valve used as a listener).
        // An alias is excluded: it is just a name of its host, not a
        // component that holds listeners.
        out.put("acceptsListener", !"alias".equals(ref.type) && !CLUSTER_SUB_TYPES.contains(ref.type) &&
                component instanceof Lifecycle && !isPlaceholder(component));
        // Whether the component supports the start / stop / restart
        // operations: it has a lifecycle, it is not the server, which
        // cannot be restarted from inside, and it is not a part that is
        // started and stopped by the component it belongs to (see the
        // lifecycle operations).
        if (component instanceof Lifecycle && !"server".equals(ref.type) &&
                !DEPENDENT_LIFECYCLE_TYPES.contains(ref.type) && !isPlaceholder(component)) {
            out.put("lifecycle", Boolean.TRUE);
            // Whether a start or stop of the component would interrupt
            // access to this web application (only a restart is allowed
            // for it; the client reconnects at the end of the operation).
            // Not derivable on the client for the service, the engine
            // and the connector (which of them route the requests of
            // this web application is a server-side decision).
            if (affectsSelf(ref, request)) {
                out.put("affectsSelf", Boolean.TRUE);
            }
        }

        if ("connector".equals(ref.type) && component instanceof Connector connector) {
            out.put("sslEnabled", isSslEnabled(connector));
        }
        if ("realm".equals(ref.type)) {
            // Only combined realms can hold (sub) realms. Not derivable on
            // the client from the class name alone (subclasses).
            out.put("acceptsSubRealm", component instanceof CombinedRealm);
        }
        if (component instanceof ContextResource resource && ref.parent == server.getGlobalNamingResources() &&
                isSignInOutdated(resource)) {
            out.put("signInOutdated", Boolean.TRUE);
        }
        if ("namingResources".equals(ref.type) && component instanceof NamingResourcesImpl namingResources) {
            // The server level node does not accept resourceLink entries.
            out.put("global", Boolean.valueOf(namingResources.getContainer() instanceof Server));
        }
        if ("sslHostConfig".equals(ref.type) && component instanceof SSLHostConfig hostConfig) {
            Connector owner = connectorOfSsl(hostConfig);
            if (owner != null) {
                try {
                    out.put("isDefault", Boolean
                            .valueOf(endpointOf(owner).getDefaultSSLHostConfigName().equals(hostConfig.getHostName())));
                } catch (ConfigException e) {
                    // No endpoint: leave isDefault out.
                }
            }
        }

        List<Map<String, Object>> properties = new ArrayList<>();
        // Some components have no modeler descriptor; their attribute
        // list is defined explicitly. They are handled before the
        // descriptor branch because the registry falls back to an
        // introspected ManagedBean for them, which would otherwise
        // shadow the (more complete) explicit list.
        ExplicitSpec explicit = explicitAttributes(component, ref.type);
        Object fresh = freshInstance(component, ref.type);
        if (!explicit.attributes().isEmpty()) {
            // Factory options of a resource are localized per factory (the
            // same parameter name may carry a different text depending on
            // the factory that consumes it).
            String paramScope = "resource".equals(ref.type) && component instanceof ContextResource resource
                    ? factoryKey(effectiveFactory(resource)) : null;
            for (ExplicitAttribute attribute : explicit.attributes()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", attribute.getName());
                entry.put("type", attribute.getType());
                String description = attributeDescription(explicit.scope(), paramScope, attribute);
                if (description != null) {
                    entry.put("description", description);
                }
                entry.put("writable", Boolean.valueOf(attribute.isWritable()));
                if (attribute.isParam()) {
                    entry.put("param", Boolean.TRUE);
                }
                entry.put("value", jsonSafe(readExplicitValue(component, attribute)));
                if (fresh != null && attribute.isWritable() && !attribute.isParam()) {
                    putDefault(entry, readExplicitValue(fresh, attribute));
                }
                putUsedAfter(entry, component, attribute.getName(), attribute.isWritable());
                properties.add(entry);
            }
        } else {
            for (AttributeInfo attribute : attributesOf(component)) {
                if (!attribute.isReadable()) {
                    continue;
                }
                // The descriptor of a connector lists the attributes of every protocol. The ones that the
                // protocol of this connector does not have are not its attributes.
                if (component instanceof Connector connector && !hasProperty(connector, attribute, "get", "is")) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", attribute.getName());
                entry.put("type", attribute.getType());
                // The bundle wins when it defines the attribute (the
                // hook that lets the standard, descriptor-provided
                // descriptions be localized); otherwise the descriptor
                // text is used as-is.
                String description = Strings.sm().getString("manager2.attr." + ref.type + "." + attribute.getName());
                if (description == null) {
                    description = attribute.getDescription();
                }
                if (description != null) {
                    entry.put("description", description);
                }
                boolean writable = isWritable(component, attribute);
                entry.put("writable", Boolean.valueOf(writable));
                entry.put("value", jsonSafe(readValue(component, attribute)));
                // A connector says 1 for this one as long as its port is not open, which is not its default.
                if (fresh != null && writable && !(fresh instanceof Connector &&
                        "maxKeepAliveRequests".equals(attribute.getName()))) {
                    putDefault(entry, readValue(fresh, attribute));
                }
                putUsedAfter(entry, component, attribute.getName(), writable);
                properties.add(entry);
            }
        }
        if ("connector".equals(ref.type) && component instanceof Connector connector) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", "sslEnabled");
            entry.put("type", "boolean");
            entry.put("writable", Boolean.FALSE);
            entry.put("value", Boolean.valueOf(isSslEnabled(connector)));
            properties.add(entry);
        }
        out.put("properties", properties);

        // The direct children of this node, each without what is below it: that is in the tree. (The whole part of
        // the tree below the node was sent with it, so that the detail of the server was the tree once more.)
        List<Map<String, Object>> children = new ArrayList<>();
        if (build(component, ref.id, ref.type).get("children") instanceof List<?> below) {
            for (Object child : below) {
                if (child instanceof Map<?, ?> entry) {
                    Map<String, Object> shallow = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> field : entry.entrySet()) {
                        if (!"children".equals(field.getKey())) {
                            shallow.put(String.valueOf(field.getKey()), field.getValue());
                        }
                    }
                    children.add(shallow);
                }
            }
        }
        out.put("children", children);
        return out;
    }


    /**
     * A component of the same class that nothing was set on: what its attributes say is their default. Only for the
     * components that are a part of Tomcat, whose constructors are known to do nothing else, and not for the entries of
     * the JNDI environment, which have no settings that Tomcat fills in.
     *
     * @return the component, or {@code null} when there is none
     */
    private static Object freshInstance(Object component, String type) {
        Class<?> kind = component.getClass();
        if ("server".equals(type) || "alias".equals(type) || isNamingEntry(type) ||
                kind.getClassLoader() != Container.class.getClassLoader()) {
            return null;
        }
        try {
            if (component instanceof Connector connector) {
                return new Connector(connector.getProtocolHandlerClassName());
            }
            return kind.getConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }


    private static void putDefault(Map<String, Object> entry, Object value) {
        Object shown = jsonSafe(value);
        if (shown != null) {
            entry.put("default", shown);
        }
    }


    private static void putUsedAfter(Map<String, Object> entry, Object component, String name, boolean writable) {
        UsedAfter usedAfter = writable ? StartSettings.usedAfter(component, name) : null;
        if (usedAfter != null) {
            entry.put("usedAfter", usedAfter.name().toLowerCase(Locale.ENGLISH));
        }
    }


    /**
     * What has to be said about changed settings that are not in use yet, because Tomcat reads them only when
     * something starts. Without it the answer would read as if they were.
     *
     * @return the notes, or an empty text when all the changes are in use
     */
    private static String notInUseYet(Object component, List<String> names) {
        Map<UsedAfter, List<String>> waiting = new EnumMap<>(UsedAfter.class);
        for (String name : names) {
            UsedAfter usedAfter = StartSettings.waitsFor(component, name);
            if (usedAfter != null) {
                waiting.computeIfAbsent(usedAfter, key -> new ArrayList<>()).add(name);
            }
        }
        List<String> notes = new ArrayList<>();
        waiting.forEach((usedAfter, settings) -> notes.add(Strings.sm().getString(switch (usedAfter) {
            case TOMCAT -> "manager2.configUsedAfterTomcat";
            case COMPONENT -> "manager2.configUsedAfterComponent";
            case APPLICATION -> "manager2.configUsedAfterApplication";
            case CLUSTER -> "manager2.configUsedAfterCluster";
            case LOG_FILE -> "manager2.configUsedAfterLogFile";
        }, String.join(", ", settings))));
        return String.join(" ", notes);
    }


    /**
     * The modeler descriptor (MBean contract) of the component's class, or {@code null} for classes without a
     * descriptor.
     */
    private static ManagedBean descriptor(Object component) {
        return Registry.getRegistry(null).findManagedBean(component.getClass().getName());
    }


    /**
     * The attributes of a component: the ones of its descriptor, and for an access log the number of days that its
     * files are kept, which the descriptor does not list.
     */
    private static List<AttributeInfo> attributesOf(Object component) {
        ManagedBean descriptor = descriptor(component);
        if (descriptor == null) {
            return List.of();
        }
        List<AttributeInfo> attributes = new ArrayList<>(List.of(descriptor.getAttributes()));
        if (component instanceof AccessLogValve &&
                attributes.stream().noneMatch(attribute -> "maxDays".equals(attribute.getName()))) {
            AttributeInfo maxDays = new AttributeInfo();
            maxDays.setName("maxDays");
            maxDays.setType("int");
            attributes.add(maxDays);
        }
        return attributes;
    }


    private static AttributeInfo findAttribute(Object component, String name) {
        for (AttributeInfo attribute : attributesOf(component)) {
            if (attribute.getName().equals(name)) {
                return attribute;
            }
        }
        return null;
    }


    private static Object readValue(Object component, AttributeInfo attribute) {
        PreviousValue current = previousValue(component, attribute);
        return current == null ? null : current.value();
    }


    /**
     * Whether the attribute can be changed: the descriptor of the component says so, its type is one that can be
     * edited, and the component has a way to set it. The descriptors list about a hundred attributes as writable for
     * which the component has no setter (the MBean of the component answers them, or nothing does).
     */
    private static boolean isWritable(Object component, AttributeInfo attribute) {
        if (!attribute.isWriteable() || !EDITABLE_TYPES.contains(attribute.getType())) {
            return false;
        }
        // An engine, a host, an application and a servlet are known by the name they had when they were added: the
        // parent keeps its children by that name, and so do the mapper and JMX. The setter only stores a new name
        // (and a new path of an application): nothing would find the component under the name it then shows.
        if (component instanceof Container && ("name".equals(attribute.getName()) ||
                (component instanceof Context && "path".equals(attribute.getName())))) {
            return false;
        }
        if (component instanceof Connector connector) {
            return hasProperty(connector, attribute, "set");
        }
        return setter(component, attribute) != null;
    }


    /**
     * Whether a connector has the attribute. A connector hands most of its attributes on to its protocol handler (the
     * number of threads, the timeouts, the queue of waiting connections) and has no method of its own for them. Like
     * the MBean of the connector, this servlet therefore reads and writes the attributes of a connector by name, on
     * the connector and through it on the protocol handler, and an attribute exists when one of the two has a method
     * for it.
     */
    private static boolean hasProperty(Connector connector, AttributeInfo attribute, String... prefixes) {
        Object handler = connector.getProtocolHandler();
        for (String prefix : prefixes) {
            String method = prefix + capitalize(attribute.getName());
            int parameters = "set".equals(prefix) ? 1 : 0;
            if (hasMethod(connector.getClass(), method, parameters) ||
                    (handler != null && hasMethod(handler.getClass(), method, parameters))) {
                return true;
            }
        }
        return false;
    }


    private static boolean hasMethod(Class<?> type, String name, int parameters) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) {
                return true;
            }
        }
        return false;
    }


    /**
     * The method that sets the attribute, or {@code null} when the component has none.
     */
    private static Method setter(Object component, AttributeInfo attribute) {
        String method = attribute.getSetMethod();
        if (method == null) {
            method = "set" + capitalize(attribute.getName());
        }
        try {
            return component.getClass().getMethod(method, classForType(attribute.getType()));
        } catch (Exception e) {
            return null;
        }
    }


    /**
     * The method that reads the attribute, or {@code null} when the component has none.
     */
    private static Method getter(Object component, AttributeInfo attribute) {
        String method = attribute.getGetMethod();
        if (method == null) {
            method = ("boolean".equals(attribute.getType()) || attribute.isIs())
                    ? "is" + capitalize(attribute.getName())
                    : "get" + capitalize(attribute.getName());
        }
        try {
            return component.getClass().getMethod(method);
        } catch (Exception e) {
            return null;
        }
    }


    // ------------------------------------- Explicit component attributes


    /**
     * One explicitly defined attribute of a component whose class has no modeler MBean descriptor (the TLS components
     * {@code SSLHostConfig}/{@code SSLHostConfigCertificate} and the context sub components {@code WebappLoader},
     * {@code CookieProcessorBase} and {@code SessionIdGeneratorBase}), defined here instead of being derived.
     * Descriptions are not carried here: they are looked up from the message bundle by scope and attribute name (see
     * {@link #attributeDescription}).
     */
    private static final class ExplicitAttribute {

        private final String name;

        private final String type;

        private final boolean writable;

        private final boolean param;


        ExplicitAttribute(String name, String type, boolean writable) {
            this(name, type, writable, false);
        }


        ExplicitAttribute(String name, String type, boolean writable, boolean param) {
            this.name = name;
            this.type = type;
            this.writable = writable;
            this.param = param;
        }


        String getName() {
            return name;
        }


        String getType() {
            return type;
        }


        boolean isWritable() {
            return writable;
        }


        /**
         * {@code true} for attributes that are not bean properties but string parameters of the generic property map of
         * a JNDI entry (the {@code ResourceBase} properties).
         */
        boolean isParam() {
            return param;
        }
    }


    private static final List<ExplicitAttribute> SSL_HOST_CONFIG_ATTRIBUTES = List.of(
            new ExplicitAttribute("hostName", "java.lang.String", false),
            new ExplicitAttribute("protocols", "java.lang.String", true),
            new ExplicitAttribute("certificateVerification", "java.lang.String", true),
            new ExplicitAttribute("certificateVerificationDepth", "int", true),
            new ExplicitAttribute("ciphers", "java.lang.String", true),
            new ExplicitAttribute("cipherSuites", "java.lang.String", true),
            new ExplicitAttribute("honorCipherOrder", "boolean", true),
            new ExplicitAttribute("sessionCacheSize", "int", true),
            new ExplicitAttribute("sessionTimeout", "int", true),
            new ExplicitAttribute("groups", "java.lang.String", true),
            new ExplicitAttribute("keyManagerAlgorithm", "java.lang.String", true),
            new ExplicitAttribute("sslProtocol", "java.lang.String", true),
            new ExplicitAttribute("revocationEnabled", "boolean", true),
            new ExplicitAttribute("trustManagerClassName", "java.lang.String", true),
            new ExplicitAttribute("truststoreAlgorithm", "java.lang.String", true),
            new ExplicitAttribute("truststoreFile", "java.lang.String", true),
            new ExplicitAttribute("truststorePassword", "java.lang.String", true),
            new ExplicitAttribute("truststoreProvider", "java.lang.String", true),
            new ExplicitAttribute("truststoreType", "java.lang.String", true),
            new ExplicitAttribute("caCertificateFile", "java.lang.String", true),
            new ExplicitAttribute("caCertificatePath", "java.lang.String", true),
            new ExplicitAttribute("certificateRevocationListPath", "java.lang.String", true),
            new ExplicitAttribute("disableCompression", "boolean", true),
            new ExplicitAttribute("disableSessionTickets", "boolean", true),
            new ExplicitAttribute("insecureRenegotiation", "boolean", true));


    private static final List<ExplicitAttribute> CERTIFICATE_ATTRIBUTES = List.of(
            new ExplicitAttribute("type", "java.lang.String", false),
            new ExplicitAttribute("certificateKeystoreFile", "java.lang.String", true),
            new ExplicitAttribute("certificateKeystorePassword", "java.lang.String", true),
            new ExplicitAttribute("certificateKeystorePasswordFile", "java.lang.String", true),
            new ExplicitAttribute("certificateKeystoreType", "java.lang.String", true),
            new ExplicitAttribute("certificateKeystoreProvider", "java.lang.String", true),
            new ExplicitAttribute("certificateKeyAlias", "java.lang.String", true),
            new ExplicitAttribute("certificateKeyPassword", "java.lang.String", true),
            new ExplicitAttribute("certificateKeyPasswordFile", "java.lang.String", true),
            new ExplicitAttribute("certificateFile", "java.lang.String", true),
            new ExplicitAttribute("certificateChainFile", "java.lang.String", true),
            new ExplicitAttribute("certificateKeyFile", "java.lang.String", true));

    // The editable attributes of a pre-shared key configuration (the
    // SSLHostConfigPreSharedKey class has no modeler descriptor). The key
    // is the hexadecimal string form the setter and the store use.

    private static final List<ExplicitAttribute> PRE_SHARED_KEY_ATTRIBUTES = List.of(
            new ExplicitAttribute("identity", "java.lang.String", true),
            new ExplicitAttribute("key", "java.lang.String", true),
            new ExplicitAttribute("digest", "java.lang.String", true));


    private static final List<ExplicitAttribute> WEBAPP_LOADER_ATTRIBUTES = List.of(
            new ExplicitAttribute("delegate", "boolean", true),
            new ExplicitAttribute("loaderClass", "java.lang.String", true),
            new ExplicitAttribute("jakartaConverter", "java.lang.String", true));


    /**
     * What is known about an application that could not be deployed (see {@link #isPlaceholder}): where it would be
     * and where its files are. None of it can be changed here.
     */
    private static final List<ExplicitAttribute> FAILED_CONTEXT_ATTRIBUTES = List.of(
            new ExplicitAttribute("path", "java.lang.String", false),
            new ExplicitAttribute("webappVersion", "java.lang.String", false),
            new ExplicitAttribute("docBase", "java.lang.String", false),
            new ExplicitAttribute("configFile", "java.lang.String", false));


    private static final List<ExplicitAttribute> COOKIE_PROCESSOR_ATTRIBUTES = List.of(
            new ExplicitAttribute("cookiesWithoutEquals", "java.lang.String", true),
            new ExplicitAttribute("sameSiteCookies", "java.lang.String", true),
            new ExplicitAttribute("partitioned", "boolean", true));


    private static final List<ExplicitAttribute> SESSION_ID_GENERATOR_ATTRIBUTES = List.of(
            new ExplicitAttribute("secureRandomClass", "java.lang.String", true),
            new ExplicitAttribute("jvmRoute", "java.lang.String", true),
            new ExplicitAttribute("sessionIdLength", "int", true));


    // The HTTP/2 upgrade protocol has no modeler descriptor either. Only the
    // common, documented knobs are listed (like the cluster channel
    // components). All changes take effect when the owning connector is
    // (re)started, the same as the protocol itself.
    private static final List<ExplicitAttribute> HTTP2_PROTOCOL_ATTRIBUTES = List.of(
            new ExplicitAttribute("readTimeout", "long", true),
            new ExplicitAttribute("writeTimeout", "long", true),
            new ExplicitAttribute("keepAliveTimeout", "long", true),
            new ExplicitAttribute("streamReadTimeout", "long", true),
            new ExplicitAttribute("streamWriteTimeout", "long", true),
            new ExplicitAttribute("maxConcurrentStreams", "long", true),
            new ExplicitAttribute("maxConcurrentStreamExecution", "int", true),
            new ExplicitAttribute("initialWindowSize", "int", true),
            new ExplicitAttribute("useSendfile", "boolean", true),
            new ExplicitAttribute("allowSchemeMismatch", "boolean", true),
            new ExplicitAttribute("maxHeaderCount", "int", true),
            new ExplicitAttribute("maxHeaderSize", "int", false),
            new ExplicitAttribute("maxTrailerCount", "int", true),
            new ExplicitAttribute("maxTrailerSize", "int", false),
            new ExplicitAttribute("overheadCountFactor", "int", true),
            new ExplicitAttribute("overheadResetFactor", "int", true),
            new ExplicitAttribute("overheadContinuationThreshold", "int", true),
            new ExplicitAttribute("overheadDataThreshold", "int", true),
            new ExplicitAttribute("overheadWindowUpdateThreshold", "int", true),
            new ExplicitAttribute("initiatePingDisabled", "boolean", true),
            new ExplicitAttribute("discardRequestsAndResponses", "boolean", true),
            new ExplicitAttribute("drainTimeout", "long", true));


    // --------------------------------- Cluster channel attributes

    // The sub components of a cluster channel (GroupChannel, the multicast
    // membership service, the receiver, the sender transport and the
    // interceptors) have no modeler descriptors, so their attributes are
    // defined explicitly. Only the common, documented knobs are listed.

    private static final List<ExplicitAttribute> CHANNEL_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("heartbeat", "boolean", true),
            new ExplicitAttribute("heartbeatSleeptime", "long", true),
            new ExplicitAttribute("jmxDomain", "java.lang.String", true),
            new ExplicitAttribute("jmxPrefix", "java.lang.String", true),
            new ExplicitAttribute("optionCheck", "boolean", true));

    private static final List<ExplicitAttribute> MCAST_ATTRIBUTES = List.of(
            new ExplicitAttribute("address", "java.lang.String", true),
            new ExplicitAttribute("port", "int", true),
            new ExplicitAttribute("frequency", "long", true),
            new ExplicitAttribute("dropTime", "long", true),
            new ExplicitAttribute("ttl", "int", true),
            new ExplicitAttribute("soTimeout", "int", true),
            new ExplicitAttribute("recoveryEnabled", "boolean", true),
            new ExplicitAttribute("recoverySleepTime", "long", true),
            new ExplicitAttribute("localLoopbackDisabled", "boolean", true));

    private static final List<ExplicitAttribute> RECEIVER_ATTRIBUTES = List.of(
            new ExplicitAttribute("port", "int", true),
            new ExplicitAttribute("autoBind", "int", true),
            new ExplicitAttribute("address", "java.lang.String", true),
            new ExplicitAttribute("udpPort", "int", true),
            new ExplicitAttribute("maxThreads", "int", true),
            new ExplicitAttribute("minThreads", "int", true),
            new ExplicitAttribute("selectorTimeout", "long", true),
            new ExplicitAttribute("tcpNoDelay", "boolean", true),
            new ExplicitAttribute("soKeepAlive", "boolean", true),
            new ExplicitAttribute("soReuseAddress", "boolean", true));

    private static final List<ExplicitAttribute> TRANSPORT_ATTRIBUTES = List.of(
            new ExplicitAttribute("poolSize", "int", true),
            new ExplicitAttribute("timeout", "long", true),
            new ExplicitAttribute("maxRetryAttempts", "int", true),
            new ExplicitAttribute("udpPort", "int", true),
            new ExplicitAttribute("directBuffer", "boolean", true),
            new ExplicitAttribute("tcpNoDelay", "boolean", true),
            new ExplicitAttribute("soKeepAlive", "boolean", true),
            new ExplicitAttribute("soReuseAddress", "boolean", true));

    private static final List<ExplicitAttribute> MESSAGE_DISPATCH_INTERCEPTOR_ATTRIBUTES = List.of(
            new ExplicitAttribute("maxQueueSize", "long", true),
            new ExplicitAttribute("maxThreads", "int", true),
            new ExplicitAttribute("maxSpareThreads", "int", true),
            new ExplicitAttribute("keepAliveTime", "long", true),
            new ExplicitAttribute("useDeepClone", "boolean", true),
            new ExplicitAttribute("alwaysSend", "boolean", true));

    private static final List<ExplicitAttribute> TCP_FAILURE_DETECTOR_ATTRIBUTES = List.of(
            new ExplicitAttribute("connectTimeout", "long", true),
            new ExplicitAttribute("readTestTimeout", "long", true),
            new ExplicitAttribute("performSendTest", "boolean", true),
            new ExplicitAttribute("performReadTest", "boolean", true),
            new ExplicitAttribute("removeSuspectsTimeout", "int", true));

    private static final List<ExplicitAttribute> INTERCEPTOR_ATTRIBUTES = List.of(new ExplicitAttribute("optionFlag", "int", true));


    // ------------------------------------------------- JNDI entry attributes

    // The JNDI entry types (children of a namingResources node).

    private static final List<ExplicitAttribute> RESOURCE_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("auth", "java.lang.String", true),
            new ExplicitAttribute("scope", "java.lang.String", true),
            new ExplicitAttribute("singleton", "boolean", true),
            new ExplicitAttribute("closeMethod", "java.lang.String", true),
            new ExplicitAttribute("lookupName", "java.lang.String", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> RESOURCE_LINK_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("global", "java.lang.String", true),
            new ExplicitAttribute("factory", "java.lang.String", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> RESOURCE_ENV_REF_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("override", "boolean", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> ENVIRONMENT_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("value", "java.lang.String", true),
            new ExplicitAttribute("override", "boolean", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> EJB_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("home", "java.lang.String", true),
            new ExplicitAttribute("link", "java.lang.String", true),
            new ExplicitAttribute("remote", "java.lang.String", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> LOCAL_EJB_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("local", "java.lang.String", true),
            new ExplicitAttribute("home", "java.lang.String", true),
            new ExplicitAttribute("link", "java.lang.String", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    private static final List<ExplicitAttribute> SERVICE_ATTRIBUTES = List.of(
            new ExplicitAttribute("name", "java.lang.String", true),
            new ExplicitAttribute("type", "java.lang.String", true),
            new ExplicitAttribute("interface", "java.lang.String", true),
            new ExplicitAttribute("displayname", "java.lang.String", true),
            new ExplicitAttribute("wsdlfile", "java.lang.String", true),
            new ExplicitAttribute("description", "java.lang.String", true));

    // The first party JNDI ObjectFactory implementations shipped with
    // Tomcat and the string parameters (RefAddr keys) each one consumes.

    private static final String BASIC_DATA_SOURCE_FACTORY = "org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory";

    private static final String MEMORY_USER_DATABASE_FACTORY = "org.apache.catalina.users.MemoryUserDatabaseFactory";

    private static final String DATA_SOURCE_USER_DATABASE_FACTORY = "org.apache.catalina.users.DataSourceUserDatabaseFactory";

    private static final String PER_USER_POOL_DATA_SOURCE_FACTORY = "org.apache.tomcat.dbcp.dbcp2.datasources.PerUserPoolDataSourceFactory";

    private static final String SHARED_POOL_DATA_SOURCE_FACTORY = "org.apache.tomcat.dbcp.dbcp2.datasources.SharedPoolDataSourceFactory";

    private static final List<ExplicitAttribute> BASIC_DATA_SOURCE_FACTORY_OPTIONS = List.of(
            option("defaultAutoCommit", "boolean"),
            option("defaultReadOnly", "boolean"),
            option("defaultTransactionIsolation", "java.lang.String"),
            option("defaultCatalog", "java.lang.String"),
            option("defaultSchema", "java.lang.String"),
            option("cacheState", "boolean"),
            option("driverClassName", "java.lang.String"),
            option("lifo", "boolean"),
            option("maxTotal", "int"),
            option("maxIdle", "int"),
            option("minIdle", "int"),
            option("initialSize", "int"),
            option("maxWaitMillis", "long"),
            option("testOnCreate", "boolean"),
            option("testOnBorrow", "boolean"),
            option("testOnReturn", "boolean"),
            option("timeBetweenEvictionRunsMillis", "long"),
            option("numTestsPerEvictionRun", "int"),
            option("minEvictableIdleTimeMillis", "long"),
            option("softMinEvictableIdleTimeMillis", "long"),
            option("evictionPolicyClassName", "java.lang.String"),
            option("testWhileIdle", "boolean"),
            option("password", "java.lang.String"),
            option("url", "java.lang.String"),
            option("username", "java.lang.String"),
            option("validationQuery", "java.lang.String"),
            option("validationQueryTimeout", "long"),
            option("connectionInitSqls", "java.lang.String"),
            option("accessToUnderlyingConnectionAllowed", "boolean"),
            option("removeAbandonedOnBorrow", "boolean"),
            option("removeAbandonedOnMaintenance", "boolean"),
            option("removeAbandonedTimeout", "long"),
            option("logAbandoned", "boolean"),
            option("abandonedUsageTracking", "java.lang.String"),
            option("poolPreparedStatements", "boolean"),
            option("clearStatementPoolOnReturn", "boolean"),
            option("maxOpenPreparedStatements", "int"),
            option("connectionProperties", "java.lang.String"),
            option("maxConnLifetimeMillis", "long"),
            option("logExpiredConnections", "boolean"),
            option("rollbackOnReturn", "boolean"),
            option("enableAutoCommitOnReturn", "boolean"),
            option("defaultQueryTimeout", "long"),
            option("fastFailValidation", "boolean"),
            option("disconnectionSqlCodes", "java.lang.String"),
            option("disconnectionIgnoreSqlCodes", "java.lang.String"),
            option("jmxName", "java.lang.String"),
            option("registerConnectionMBean", "boolean"),
            option("connectionFactoryClassName", "java.lang.String"));

    private static final List<ExplicitAttribute> MEMORY_USER_DATABASE_FACTORY_OPTIONS = List.of(
            option("pathname", "java.lang.String"),
            option("readonly", "boolean"),
            option("watchSource", "boolean"));

    private static final List<ExplicitAttribute> DATA_SOURCE_USER_DATABASE_FACTORY_OPTIONS = List.of(
            option("dataSourceName", "java.lang.String"),
            option("readonly", "boolean"),
            option("userTable", "java.lang.String"),
            option("groupTable", "java.lang.String"),
            option("roleTable", "java.lang.String"),
            option("userRoleTable", "java.lang.String"),
            option("userGroupTable", "java.lang.String"),
            option("groupRoleTable", "java.lang.String"),
            option("roleNameCol", "java.lang.String"),
            option("roleAndGroupDescriptionCol", "java.lang.String"),
            option("groupNameCol", "java.lang.String"),
            option("userCredCol", "java.lang.String"),
            option("userFullNameCol", "java.lang.String"),
            option("userNameCol", "java.lang.String"));

    private static final List<ExplicitAttribute> POOL_DATA_SOURCE_FACTORY_OPTIONS = List.of(
            option("instanceKey", "java.lang.String"),
            option("description", "java.lang.String"),
            option("loginTimeout", "int"),
            option("blockWhenExhausted", "boolean"),
            option("evictionPolicyClassName", "java.lang.String"),
            option("lifo", "boolean"),
            option("maxIdlePerKey", "int"),
            option("maxTotalPerKey", "int"),
            option("maxWaitMillis", "long"),
            option("minEvictableIdleTimeMillis", "long"),
            option("minIdlePerKey", "int"),
            option("numTestsPerEvictionRun", "int"),
            option("softMinEvictableIdleTimeMillis", "long"),
            option("testOnCreate", "boolean"),
            option("testOnBorrow", "boolean"),
            option("testOnReturn", "boolean"),
            option("testWhileIdle", "boolean"),
            option("timeBetweenEvictionRunsMillis", "long"),
            option("validationQuery", "java.lang.String"),
            option("validationQueryTimeout", "int"),
            option("rollbackAfterValidation", "boolean"),
            option("maxConnLifetimeMillis", "long"),
            option("defaultAutoCommit", "boolean"),
            option("defaultTransactionIsolation", "int"),
            option("defaultReadOnly", "boolean"));

    private static final List<ExplicitAttribute> PER_USER_POOL_DATA_SOURCE_FACTORY_OPTIONS = poolOptions(
            option("defaultMaxTotal", "int"),
            option("defaultMaxIdle", "int"),
            option("defaultMaxWaitMillis", "long"));

    private static final List<ExplicitAttribute> SHARED_POOL_DATA_SOURCE_FACTORY_OPTIONS = poolOptions(
            option("maxTotal", "int"));

    private static List<ExplicitAttribute> poolOptions(ExplicitAttribute... first) {
        List<ExplicitAttribute> result = new ArrayList<>(Arrays.asList(first));
        result.addAll(POOL_DATA_SOURCE_FACTORY_OPTIONS);
        return List.copyOf(result);
    }

    private static ExplicitAttribute option(String name, String type) {
        return new ExplicitAttribute(name, type, true, true);
    }


    /**
     * The factory options (RefAddr keys) of the given first party JNDI factory, or {@code null} when the factory is not
     * one of the factories shipped with Tomcat (their parameters stay free form).
     */
    private static List<ExplicitAttribute> factoryOptions(String factory) {
        if (factory == null) {
            return null;
        }
        return switch (factory) {
            case BASIC_DATA_SOURCE_FACTORY -> BASIC_DATA_SOURCE_FACTORY_OPTIONS;
            case MEMORY_USER_DATABASE_FACTORY -> MEMORY_USER_DATABASE_FACTORY_OPTIONS;
            case DATA_SOURCE_USER_DATABASE_FACTORY -> DATA_SOURCE_USER_DATABASE_FACTORY_OPTIONS;
            case PER_USER_POOL_DATA_SOURCE_FACTORY -> PER_USER_POOL_DATA_SOURCE_FACTORY_OPTIONS;
            case SHARED_POOL_DATA_SOURCE_FACTORY -> SHARED_POOL_DATA_SOURCE_FACTORY_OPTIONS;
            default -> null;
        };
    }


    /**
     * The factory a resource resolves to: the explicit {@code factory} parameter, or the default factory the
     * {@code ResourceFactory} dispatches the resource type to.
     */
    private static String effectiveFactory(ContextResource resource) {
        Object factory = resource.getProperty("factory");
        if (factory != null && !String.valueOf(factory).isEmpty()) {
            return String.valueOf(factory);
        }
        // Default dispatch of org.apache.naming.factory.ResourceFactory.
        if ("javax.sql.DataSource".equals(resource.getType())) {
            return BASIC_DATA_SOURCE_FACTORY;
        }
        return null;
    }


    private static boolean isNamingEntry(String type) {
        return "resource".equals(type) || "resourceLink".equals(type) || "resourceEnvRef".equals(type) ||
                "environment".equals(type) || "ejb".equals(type) || "localEjb".equals(type) ||
                "serviceRef".equals(type);
    }


    /**
     * The attribute list of one JNDI entry: the core attributes of the entry type, plus - for a resource whose factory
     * is one of the first party factories with a closed set of parameters - the factory options, plus the free form
     * parameters that are set but not covered by the list.
     */
    private static List<ExplicitAttribute> namingEntryAttributes(Object component, String type) {
        List<ExplicitAttribute> result;
        if ("resource".equals(type)) {
            ContextResource resource = (ContextResource) component;
            result = new ArrayList<>(RESOURCE_ATTRIBUTES);
            List<ExplicitAttribute> options = factoryOptions(effectiveFactory(resource));
            if (options != null) {
                result.addAll(options);
            }
        } else {
            result = new ArrayList<>(switch (type) {
                        case "resourceLink" -> RESOURCE_LINK_ATTRIBUTES;
                        case "resourceEnvRef" -> RESOURCE_ENV_REF_ATTRIBUTES;
                        case "environment" -> ENVIRONMENT_ATTRIBUTES;
                        case "ejb" -> EJB_ATTRIBUTES;
                        case "localEjb" -> LOCAL_EJB_ATTRIBUTES;
                        case "serviceRef" -> SERVICE_ATTRIBUTES;
                        default -> List.of();
                    });
        }
        // The string parameters of the entry (the ResourceBase properties)
        // that are not covered by the explicit attribute tables above.
        appendParams((ResourceBase) component, result);
        return result;
    }


    /**
     * Append the string parameters of the given JNDI entry that are not already part of its explicit attribute list.
     */
    private static void appendParams(ResourceBase entry, List<ExplicitAttribute> result) {
        Set<String> covered = new HashSet<>();
        for (ExplicitAttribute attribute : result) {
            covered.add(attribute.getName());
        }
        for (Iterator<String> it = entry.listProperties(); it.hasNext();) {
            String key = it.next();
            if (covered.add(key)) {
                result.add(new ExplicitAttribute(key, "java.lang.String", true, true));
            }
        }
    }


    /**
     * The explicitly defined attributes of the given component, or an empty list when the component's class has a
     * modeler descriptor (or is not one of the explicitly supported classes).
     */
    private static ExplicitSpec explicitAttributes(Object component, String type) {
        if (isPlaceholder(component)) {
            return new ExplicitSpec("failedContext", FAILED_CONTEXT_ATTRIBUTES);
        }
        if ("sslHostConfig".equals(type)) {
            return new ExplicitSpec("sslHostConfig", SSL_HOST_CONFIG_ATTRIBUTES);
        }
        if ("certificate".equals(type)) {
            return new ExplicitSpec("certificate", CERTIFICATE_ATTRIBUTES);
        }
        if ("preSharedKey".equals(type)) {
            return new ExplicitSpec("preSharedKey", PRE_SHARED_KEY_ATTRIBUTES);
        }
        if (component instanceof WebappLoader) {
            return new ExplicitSpec("loader", WEBAPP_LOADER_ATTRIBUTES);
        }
        if (component instanceof CookieProcessorBase) {
            return new ExplicitSpec("cookieProcessor", COOKIE_PROCESSOR_ATTRIBUTES);
        }
        if (component instanceof SessionIdGeneratorBase) {
            return new ExplicitSpec("sessionIdGenerator", SESSION_ID_GENERATOR_ATTRIBUTES);
        }
        if (component instanceof Http2Protocol) {
            return new ExplicitSpec("http2Protocol", HTTP2_PROTOCOL_ATTRIBUTES);
        }
        if (component instanceof GroupChannel) {
            return new ExplicitSpec("channel", CHANNEL_ATTRIBUTES);
        }
        if (component instanceof McastService) {
            return new ExplicitSpec("membership", MCAST_ATTRIBUTES);
        }
        if (component instanceof ReceiverBase) {
            return new ExplicitSpec("receiver", RECEIVER_ATTRIBUTES);
        }
        if (component instanceof AbstractSender) {
            return new ExplicitSpec("transport", TRANSPORT_ATTRIBUTES);
        }
        if (component instanceof MessageDispatchInterceptor) {
            return new ExplicitSpec("messageDispatchInterceptor", MESSAGE_DISPATCH_INTERCEPTOR_ATTRIBUTES);
        }
        if (component instanceof TcpFailureDetector) {
            return new ExplicitSpec("tcpFailureDetector", TCP_FAILURE_DETECTOR_ATTRIBUTES);
        }
        if (component instanceof ChannelInterceptor) {
            return new ExplicitSpec("channelInterceptor", INTERCEPTOR_ATTRIBUTES);
        }
        if (isNamingEntry(type) && component instanceof ResourceBase) {
            return new ExplicitSpec(type, namingEntryAttributes(component, type));
        }
        return new ExplicitSpec(type, List.of());
    }


    /**
     * The names in the attribute list that this servlet keeps by hand for a component, each with whether the
     * attribute can be changed. For the test that compares these lists with the classes of Tomcat they stand for
     * ({@code TestManager2AttributeLists}): a list goes out of step with its class without anybody noticing.
     *
     * @param component the component
     * @param type      the type of its node
     *
     * @return the names, in the order of the list; empty for a component whose attributes are not listed here
     */
    static Map<String, Boolean> explicitAttributeNames(Object component, String type) {
        Map<String, Boolean> names = new LinkedHashMap<>();
        for (ExplicitAttribute attribute : explicitAttributes(component, type).attributes()) {
            if (!attribute.isParam()) {
                names.put(attribute.getName(), Boolean.valueOf(attribute.isWritable()));
            }
        }
        return names;
    }


    /**
     * The explicit attribute list of a component together with the key scope its descriptions are looked up under
     * (see {@link #attributeDescription}).
     */
    private record ExplicitSpec(String scope, List<ExplicitAttribute> attributes) {
    }


    /**
     * The localized description of one explicitly defined attribute, looked up from the message bundle by its
     * {@code name}: {@code manager2.attr.<scope>.<name>} for a bean attribute; for a string parameter,
     * {@code manager2.param.<factoryKey>.<name>} first (a factory with a closed parameter set may give the name its
     * own text) and then {@code manager2.param.<name>}.
     *
     * @param scope      the key scope of the attribute list the attribute belongs to
     * @param paramScope the factory key scope for the parameters of a resource bound to a first party factory, or
     *                   {@code null}
     * @param attribute  the attribute
     *
     * @return the localized description, or {@code null} when the bundle defines no message for the attribute
     */
    private static String attributeDescription(String scope, String paramScope, ExplicitAttribute attribute) {
        var sm = Strings.sm();
        if (attribute.isParam()) {
            if (paramScope != null) {
                String scoped = sm.getString("manager2.param." + paramScope + "." + attribute.getName());
                if (scoped != null) {
                    return scoped;
                }
            }
            return sm.getString("manager2.param." + attribute.getName());
        }
        return sm.getString("manager2.attr." + scope + "." + attribute.getName());
    }


    /**
     * The bundle key scope of the parameters of a first party JNDI factory (see
     * {@link #attributeDescription(String, String, ExplicitAttribute)}).
     *
     * @param factory the factory class name, possibly {@code null}
     *
     * @return the key scope of the factory, or {@code null} for a factory that is not shipped with Tomcat
     */
    private static String factoryKey(String factory) {
        if (factory == null) {
            return null;
        }
        return switch (factory) {
            case BASIC_DATA_SOURCE_FACTORY -> "basicDataSource";
            case MEMORY_USER_DATABASE_FACTORY -> "memoryUserDatabase";
            case DATA_SOURCE_USER_DATABASE_FACTORY -> "dataSourceUserDatabase";
            case PER_USER_POOL_DATA_SOURCE_FACTORY -> "perUserPoolDataSource";
            case SHARED_POOL_DATA_SOURCE_FACTORY -> "sharedPoolDataSource";
            default -> null;
        };
    }


    private static ExplicitAttribute findExplicitAttribute(Object component, String type, String name) {
        for (ExplicitAttribute attribute : explicitAttributes(component, type).attributes()) {
            if (attribute.getName().equals(name)) {
                return attribute;
            }
        }
        return null;
    }


    /**
     * Read the value of one explicitly defined attribute. A few attributes need a dedicated reader: the protocol set is
     * shown as the {@code +} separated list that {@code setProtocols} accepts, and the certificate verification level
     * as its string form.
     */
    private static Object readExplicitValue(Object component, ExplicitAttribute attribute) {
        String name = attribute.getName();
        if (attribute.isParam()) {
            Object value = ((ResourceBase) component).getProperty(name);
            return value == null ? null : String.valueOf(value);
        }
        try {
            if ("protocols".equals(name) && component instanceof SSLHostConfig hostConfig) {
                StringBuilder protocols = new StringBuilder();
                for (String protocol : hostConfig.getProtocols()) {
                    if (!protocols.isEmpty()) {
                        protocols.append('+');
                    }
                    protocols.append(protocol);
                }
                return protocols.toString();
            }
            if ("certificateVerification".equals(name) && component instanceof SSLHostConfig hostConfig) {
                return hostConfig.getCertificateVerificationAsString();
            }
            try {
                return component.getClass().getMethod("get" + capitalize(name)).invoke(component);
            } catch (NoSuchMethodException nsm) {
                return component.getClass().getMethod("is" + capitalize(name)).invoke(component);
            }
        } catch (Exception e) {
            return null;
        }
    }


    private static void setExplicitValue(Object component, ExplicitAttribute attribute, Object value)
            throws ConfigException {
        if (attribute.isParam()) {
            // A string parameter of the generic property map of a JNDI
            // entry; an empty value removes the parameter.
            ResourceBase base = (ResourceBase) component;
            if (value == null || (value instanceof String s && s.isEmpty())) {
                base.removeProperty(attribute.getName());
            } else {
                base.setProperty(attribute.getName(), String.valueOf(value));
            }
            return;
        }
        String method = "set" + capitalize(attribute.getName());
        try {
            Method m = component.getClass().getMethod(method, classForType(attribute.getType()));
            m.invoke(component, value);
        } catch (NoSuchMethodException e) {
            throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "NO_SETTER",
                    Strings.sm().getString("manager2.configNoSetter", method));
        } catch (InvocationTargetException e) {
            Throwable t = e.getTargetException();
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SET_FAILED",
                    Strings.sm().getString("manager2.configSetFailed", attribute.getName(),
                            t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
        } catch (IllegalAccessException e) {
            throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "NO_SETTER",
                    Strings.sm().getString("manager2.configNoSetter", method));
        }
    }


    /**
     * Convert an arbitrary component value to a JSON safe representation (null, String, Number, Boolean, List or Map).
     */
    private static Object jsonSafe(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Number && !(value instanceof Double d && (d.isNaN() || d.isInfinite()))) {
            return value;
        }
        if (value instanceof String[] array) {
            return List.of(array);
        }
        if (value instanceof Object[] array) {
            List<String> list = new ArrayList<>(array.length);
            for (Object item : array) {
                list.add(String.valueOf(item));
            }
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, String> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                result.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
            return result;
        }
        if (value instanceof Double d && (d.isNaN() || d.isInfinite())) {
            return String.valueOf(value);
        }
        return String.valueOf(value);
    }


    // ---------------------------------------------------------- Resolving


    /**
     * A resolved tree node: the component, its parent (if it has one), the node type and, for alias nodes, the alias
     * value. An alias is a name and not a component, so the component of an alias node is that name and its parent is
     * the host.
     */
    private static final class NodeRef {

        private final Object component;
        private final Object parent;
        private final String type;
        private final String aliasValue;
        private final String id;


        NodeRef(Object component, Object parent, String type, String aliasValue, String id) {
            this.component = component;
            this.parent = parent;
            this.type = type;
            this.aliasValue = aliasValue;
            this.id = id;
        }
    }


    /**
     * Resolve a node id (see the class javadoc for the grammar) to a component.
     */
    private NodeRef resolve(String id) throws ConfigException {

        if (id == null || id.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }

        String[] segments = id.split("/", -1);
        if (!"server".equals(segments[0])) {
            throw new ConfigException(HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND",
                    Strings.sm().getString("manager2.configNotFound"));
        }

        Object current = server;
        Object parent = null;
        String type = "server";

        for (int i = 1; i < segments.length; i += 2) {
            if (i + 1 >= segments.length) {
                throw new ConfigException(HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND",
                        Strings.sm().getString("manager2.configNotFound"));
            }
            String kind = segments[i];
            String value = dec(segments[i + 1]);
            if (isPlaceholder(current)) {
                // Nothing is below what stands in for an application that could not be deployed.
                throw notFound();
            }

            switch (kind) {
                case "service" -> {
                    // Where the tree has it: directly below the server. It was accepted after anything, so that
                    // "server/service/A/engine/A/service/B" was one more id of the service B.
                    Service service = current == server ? server.findService(value) : null;
                    if (service == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = service;
                }
                case "engine" -> {
                    // By its name, as the tree writes it: any text led to the engine of the service.
                    if (!(current instanceof StandardService service) ||
                            !(service.getContainer() instanceof Engine engine) || !engine.getName().equals(value)) {
                        throw notFound();
                    }
                    parent = current;
                    current = engine;
                }
                case "host" -> {
                    if (!(current instanceof StandardEngine engine) ||
                            !(engine.findChild(value) instanceof Host host)) {
                        throw notFound();
                    }
                    parent = current;
                    current = host;
                }
                case "context" -> {
                    // The root context is registered under the empty name,
                    // not "/", so map the bare "+" segment accordingly.
                    String contextName = "+".equals(segments[i + 1]) ? "" : value;
                    if (!(current instanceof Host host) || !(host.findChild(contextName) instanceof Context context)) {
                        throw notFound();
                    }
                    parent = current;
                    current = context;
                }
                case "wrapper" -> {
                    if (!(current instanceof Context context) ||
                            !(context.findChild(value) instanceof Wrapper wrapper)) {
                        throw notFound();
                    }
                    parent = current;
                    current = wrapper;
                }
                case "alias" -> {
                    if (!(current instanceof Host host)) {
                        throw notFound();
                    }
                    // The name is the end of the id, there is nothing below an alias: whatever followed was not
                    // looked at, so that an alias had as many ids as one cared to write.
                    if (!Arrays.asList(host.findAliases()).contains(value) || i + 2 < segments.length) {
                        throw notFound();
                    }
                    // An alias is one more name of its host, not a component of its own: the node is the name, and
                    // the host is only its parent. If the node were the host, everything that is addressed to the
                    // alias would reach the host: its attributes, its children, and a stop that the host refuses
                    // when it is asked directly.
                    return new NodeRef(value, host, "alias", value, id);
                }
                case "valve" -> {
                    if (!(current instanceof Container container)) {
                        throw notFound();
                    }
                    Valve[] valves = container.getPipeline().getValves();
                    int index = index(value);
                    if (index < 0 || index >= valves.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = valves[index];
                }
                case "connector" -> {
                    if (!(current instanceof StandardService service)) {
                        throw notFound();
                    }
                    Connector[] connectors = service.findConnectors();
                    int idx = index(value);
                    if (idx < 0 || idx >= connectors.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = connectors[idx];
                }
                case "executor" -> {
                    if (!(current instanceof StandardService service)) {
                        throw notFound();
                    }
                    Executor found = null;
                    for (Executor executor : service.findExecutors()) {
                        if (executor.getName().equals(value)) {
                            found = executor;
                            break;
                        }
                    }
                    if (found == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = found;
                }
                case "listener" -> {
                    if (!(current instanceof LifecycleBase base)) {
                        throw notFound();
                    }
                    LifecycleListener[] listeners = base.findLifecycleListeners();
                    int index = index(value);
                    if (index < 0 || index >= listeners.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = listeners[index];
                }
                case "realm" -> {
                    int index = index(value);
                    Realm found = null;
                    if (current instanceof Container container) {
                        // A container holds at most one directly attached
                        // realm, addressed as index 0.
                        if (index == 0) {
                            found = ownRealm(container);
                        }
                    } else if (current instanceof CombinedRealm combined) {
                        Realm[] nested = combined.getNestedRealms();
                        if (index >= 0 && index < nested.length) {
                            found = nested[index];
                        }
                    }
                    if (found == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = found;
                }
                case "sslHostConfig" -> {
                    if (!(current instanceof Connector connector)) {
                        throw notFound();
                    }
                    SSLHostConfig[] hostConfigs = connector.findSslHostConfigs();
                    SSLHostConfig found = null;
                    if (hostConfigs != null) {
                        for (SSLHostConfig hostConfig : hostConfigs) {
                            // Host names are case-insensitive and stored
                            // in lower case.
                            if (hostConfig.getHostName().equalsIgnoreCase(value)) {
                                found = hostConfig;
                                break;
                            }
                        }
                    }
                    if (found == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = found;
                }
                case "upgradeProtocol" -> {
                    if (!(current instanceof Connector connector)) {
                        throw notFound();
                    }
                    UpgradeProtocol[] upgradeProtocols = connector.findUpgradeProtocols();
                    int index = index(value);
                    if (index < 0 || index >= upgradeProtocols.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = upgradeProtocols[index];
                }
                case "certificate" -> {
                    if (!(current instanceof SSLHostConfig hostConfig)) {
                        throw notFound();
                    }
                    SSLHostConfigCertificate[] certificates = hostConfig.getCertificates()
                            .toArray(new SSLHostConfigCertificate[0]);
                    int index = index(value);
                    if (index < 0 || index >= certificates.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = certificates[index];
                }
                case "preSharedKey" -> {
                    if (!(current instanceof SSLHostConfig hostConfig)) {
                        throw notFound();
                    }
                    SSLHostConfigPreSharedKey[] preSharedKeys =
                            hostConfig.getPreSharedKeys().toArray(new SSLHostConfigPreSharedKey[0]);
                    int index = index(value);
                    if (index < 0 || index >= preSharedKeys.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = preSharedKeys[index];
                }
                case "manager" -> {
                    // A context holds exactly one manager, addressed as
                    // index 0.
                    if (!(current instanceof Context context) || index(value) != 0) {
                        throw notFound();
                    }
                    Manager manager = context.getManager();
                    if (manager == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = manager;
                }
                case "resources" -> {
                    if (!(current instanceof Context context) || index(value) != 0) {
                        throw notFound();
                    }
                    WebResourceRoot resources = context.getResources();
                    if (resources == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = resources;
                }
                case "loader" -> {
                    if (!(current instanceof Context context) || index(value) != 0) {
                        throw notFound();
                    }
                    Loader loader = context.getLoader();
                    if (loader == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = loader;
                }
                case "cookieProcessor" -> {
                    if (!(current instanceof Context context) || index(value) != 0) {
                        throw notFound();
                    }
                    CookieProcessor cookieProcessor = context.getCookieProcessor();
                    if (cookieProcessor == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = cookieProcessor;
                }
                case "sessionIdGenerator" -> {
                    // A manager holds at most one session id generator,
                    // addressed as index 0.
                    if (!(current instanceof Manager manager) || index(value) != 0) {
                        throw notFound();
                    }
                    SessionIdGenerator generator = manager.getSessionIdGenerator();
                    if (generator == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = generator;
                }
                case "namingResources" -> {
                    // The server and each context hold exactly one
                    // NamingResourcesImpl, addressed as index 0.
                    if (index(value) != 0) {
                        throw notFound();
                    }
                    NamingResourcesImpl namingResources = null;
                    if (current instanceof StandardServer s) {
                        namingResources = s.getGlobalNamingResources();
                    } else if (current instanceof Context context) {
                        namingResources = context.getNamingResources();
                    }
                    if (namingResources == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources;
                }
                case "resource" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findResource(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findResource(value);
                }
                case "resourceLink" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findResourceLink(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findResourceLink(value);
                }
                case "resourceEnvRef" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findResourceEnvRef(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findResourceEnvRef(value);
                }
                case "environment" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findEnvironment(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findEnvironment(value);
                }
                case "ejb" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findEjb(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findEjb(value);
                }
                case "localEjb" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findLocalEjb(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findLocalEjb(value);
                }
                case "serviceRef" -> {
                    if (!(current instanceof NamingResourcesImpl namingResources) ||
                            namingResources.findService(value) == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = namingResources.findService(value);
                }
                case "cluster" -> {
                    if (!(current instanceof Container container) || ownCluster(container) == null ||
                            index(value) != 0) {
                        throw notFound();
                    }
                    parent = current;
                    current = container.getCluster();
                }
                case "channel" -> {
                    if (!(current instanceof CatalinaCluster cluster) || index(value) != 0) {
                        throw notFound();
                    }
                    Channel channel = cluster.getChannel();
                    if (channel == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = channel;
                }
                case "membership" -> {
                    if (!(current instanceof ManagedChannel managed) || index(value) != 0) {
                        throw notFound();
                    }
                    MembershipService membership = managed.getMembershipService();
                    if (membership == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = membership;
                }
                case "sender" -> {
                    if (!(current instanceof ManagedChannel managed) || index(value) != 0) {
                        throw notFound();
                    }
                    ChannelSender sender = managed.getChannelSender();
                    if (sender == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = sender;
                }
                case "transport" -> {
                    if (!(current instanceof ReplicationTransmitter transmitter) || index(value) != 0) {
                        throw notFound();
                    }
                    MultiPointSender transport = transmitter.getTransport();
                    if (transport == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = transport;
                }
                case "receiver" -> {
                    if (!(current instanceof ManagedChannel managed) || index(value) != 0) {
                        throw notFound();
                    }
                    ChannelReceiver receiver = managed.getChannelReceiver();
                    if (receiver == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = receiver;
                }
                case "interceptor" -> {
                    if (!(current instanceof ManagedChannel managed)) {
                        throw notFound();
                    }
                    int wantedInterceptor = index(value);
                    Iterator<ChannelInterceptor> interceptorIter = managed.getInterceptors();
                    int interceptorIndex = 0;
                    ChannelInterceptor foundInterceptor = null;
                    while (interceptorIter.hasNext()) {
                        ChannelInterceptor interceptor = interceptorIter.next();
                        if (interceptorIndex == wantedInterceptor) {
                            foundInterceptor = interceptor;
                            break;
                        }
                        interceptorIndex++;
                    }
                    if (foundInterceptor == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = foundInterceptor;
                }
                case "clusterValve" -> {
                    if (!(current instanceof CatalinaCluster cluster)) {
                        throw notFound();
                    }
                    Valve[] clusterValves = cluster.getValves();
                    int valveIndex = index(value);
                    if (valveIndex < 0 || valveIndex >= clusterValves.length) {
                        throw notFound();
                    }
                    parent = current;
                    current = clusterValves[valveIndex];
                }
                case "deployer" -> {
                    if (!(current instanceof CatalinaCluster cluster) || index(value) != 0) {
                        throw notFound();
                    }
                    ClusterDeployer deployer = cluster.getClusterDeployer();
                    if (deployer == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = deployer;
                }
                case "clusterManager" -> {
                    if (!(current instanceof SimpleTcpCluster tcp) || index(value) != 0) {
                        throw notFound();
                    }
                    ClusterManager manager = tcp.getManagerTemplate();
                    if (manager == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = manager;
                }
                case "clusterListener" -> {
                    if (!(current instanceof SimpleTcpCluster tcp)) {
                        throw notFound();
                    }
                    int wantedListener = index(value);
                    int listenerIndex = 0;
                    ClusterListener foundListener = null;
                    for (ClusterListener listener : tcp.findClusterListeners()) {
                        if (listener == tcp.getClusterDeployer()) {
                            continue;
                        }
                        if (listenerIndex == wantedListener) {
                            foundListener = listener;
                            break;
                        }
                        listenerIndex++;
                    }
                    if (foundListener == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = foundListener;
                }
                case "localMember" -> {
                    Member foundLocalMember = null;
                    if (current instanceof StaticMembershipService sms) {
                        foundLocalMember = sms.getLocalMember(false);
                    } else if (current instanceof StaticMembershipInterceptor smi) {
                        foundLocalMember = smi.getLocalMember(false);
                    }
                    if (foundLocalMember == null) {
                        throw notFound();
                    }
                    parent = current;
                    current = foundLocalMember;
                }
                case "member" -> {
                    if (!(current instanceof StaticMembershipService sms)) {
                        throw notFound();
                    }
                    List<StaticMember> staticMembers = sms.getStaticMembers();
                    int memberIndex = index(value);
                    if (memberIndex < 0 || memberIndex >= staticMembers.size()) {
                        throw notFound();
                    }
                    parent = current;
                    current = staticMembers.get(memberIndex);
                }
                default -> throw notFound();
            }

            type = "localMember".equals(kind) ? "member" : kind;
        }

        return new NodeRef(current, parent, type, null, id);
    }


    /**
     * A new object of a class of the server that a request names, when the class is of the kind that is asked for.
     * The class is found without being made ready, and it is looked at before anything of it runs: made ready and
     * constructed first and looked at afterwards, any class of the server with a constructor without parameters ran
     * what it does at loading and at construction for a request that then was refused.
     * <p>
     * These are classes of the server: the class loader of this web application is never used for them.
     *
     * @param <T>       the kind of object
     * @param className the name of the class
     * @param kind      what the class has to be
     *
     * @return the new object
     *
     * @throws ReflectiveOperationException when there is no such class, it is of another kind, or it cannot be made
     *                                          ready or constructed
     */
    private <T> T create(String className, Class<T> kind) throws ReflectiveOperationException {
        try {
            Class<?> found = Class.forName(className, false, server.getClass().getClassLoader());
            if (!kind.isAssignableFrom(found)) {
                throw new ClassNotFoundException(className);
            }
            return kind.cast(found.getConstructor().newInstance());
        } catch (LinkageError e) {
            throw new ReflectiveOperationException(e);
        }
    }


    private static ConfigException notFound() {
        return new ConfigException(HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND",
                Strings.sm().getString("manager2.configNotFound"));
    }


    /**
     * A mark of the component that a node stands for at this moment. Valves, listeners, connectors, certificates and
     * other parts that have no name are addressed by their position, and a position is another component after one
     * before it was removed or added: by a second administrator, in another tab, or by the server itself. A page that
     * still shows the old tree would stop, change or remove something else than what it shows. A node therefore carries
     * this mark, in the tree and in its detail, and a change that sends it back ({@code ref}, or {@code parentRef} for
     * the parent of a new child) is only made when the id still leads to the component the mark was taken from. The
     * mark says nothing about the component: it tells two objects apart.
     */
    private static String markOf(NodeRef ref) {
        return ref.aliasValue != null ? markOfAlias(ref.parent, ref.aliasValue) : markOf(ref.component);
    }


    private static String markOf(Object component) {
        return Unsaved.markOf(component);
    }


    /**
     * An alias is a name of its host and has no object of its own.
     */
    private static String markOfAlias(Object host, String alias) {
        return markOf(host) + '-' + Integer.toHexString(alias.hashCode());
    }


    /**
     * Refuse a change when the node is not the component any more that the request was made for (see
     * {@link #markOf}). A request without a mark is made as it is.
     */
    private static void requireSame(NodeRef ref, Object mark) throws ConfigException {
        if (mark instanceof String expected && !expected.isEmpty() && !expected.equals(markOf(ref))) {
            throw new ConfigException(HttpServletResponse.SC_CONFLICT, "STALE_ID",
                    Strings.sm().getString("manager2.configStale", ref.id));
        }
    }


    /**
     * Whether the component stands in for an application that could not be deployed. When the context file of an
     * application cannot be read, the deployer of the host keeps a placeholder for it, so that the application is
     * listed and can be removed or deployed again. The placeholder has a name, a path, a version, the place of its
     * files and a state (FAILED), and none of the parts of an application: no pipeline, no JNDI resources, no
     * manager, loader or resources. It cannot be started. It is listed as it is, with what is known about it, and
     * can be removed; it is not started, stopped, changed or given parts.
     */
    private static boolean isPlaceholder(Object component) {
        return component instanceof FailedContext;
    }


    private static ConfigException notDeployed(Object placeholder) {
        return new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "NOT_DEPLOYED",
                Strings.sm().getString("manager2.configNotDeployed", displayName(placeholder, "context")));
    }


    /**
     * The position that a part of an id names, or -1 when it names none. A position is written in one way, the way
     * the tree writes it: "0", and not "00" or "+0".
     */
    private static int index(String value) {
        try {
            int index = Integer.parseInt(value);
            return String.valueOf(index).equals(value) ? index : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }


    // ------------------------------------------------- Attribute updating


    /**
     * Change one attribute of a component. A change that is refused changes nothing: the value is tried on a fresh
     * instance first where that is possible (see {@link #tryOnFreshInstance}), and when the component itself refuses
     * it, or when the change would shut out the caller (see {@link #deniesCaller}), the previous value is put back.
     */
    private void updateAttribute(HttpServletRequest request, HttpServletResponse response, Map<String, Object> body)
            throws Exception {

        String id = string(body.get("id"));
        String name = string(body.get("name"));
        Audit.detail("id", id);
        Audit.detail("attribute", name);
        if (id == null || name == null || name.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }

        NodeRef ref = resolve(id);
        requireSame(ref, body.get("ref"));
        String message = changeAttribute(request, ref, name, body.get("value"), body.get("confirm"), null);
        Api.ok(response, (message + " " + notInUseYet(ref.component, List.of(name))).trim());
    }


    /**
     * Change several attributes of a component with one request. Each of them is changed on its own: what is refused
     * is named in the answer with its reason, and the others are changed all the same.
     * <p>
     * Some attributes only fit together, and which of them has to go first depends on their values: the smallest and
     * the largest number of threads, or the type and the value of an environment entry. What is refused is therefore
     * tried again for as long as another change was made in the meantime. The attributes of a certificate do not fit in
     * any order: a new certificate cannot be used with the old key, nor the new key with the old certificate. Where TLS
     * is in use, its attributes are changed together and the connector reads them once, afterwards.
     *
     * @return whether anything was changed
     */
    private boolean updateAttributes(HttpServletRequest request, HttpServletResponse response,
            Map<String, Object> body) throws Exception {

        String id = string(body.get("id"));
        Audit.detail("id", id);
        if (id == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }
        if (!(body.get("values") instanceof Map<?, ?> values) || values.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configNoValues"));
        }
        NodeRef ref = resolve(id);
        requireSame(ref, body.get("ref"));

        Map<String, Object> open = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            open.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        // The name goes last: a component is found by it, so the others are changed under the name they came with.
        if (open.containsKey("name")) {
            open.put("name", open.remove("name"));
        }
        Audit.detail("attribute", String.join(", ", open.keySet()));

        String label = displayName(ref.component, ref.type);
        List<Runnable> undo = open.size() > 1 && tlsInUse(ref) != null ? new ArrayList<>() : null;
        List<String> changed = new ArrayList<>();
        Map<String, Object> refused = new LinkedHashMap<>();
        String message = null;
        String code = null;
        int before;
        do {
            before = changed.size();
            refused.clear();
            for (String name : List.copyOf(open.keySet())) {
                try {
                    message = changeAttribute(request, ref, name, open.get(name), body.get("confirm"), undo);
                    open.remove(name);
                    changed.add(name);
                } catch (ConfigException e) {
                    code = e.code;
                    refused.put(name, e.getMessage());
                } catch (IllegalArgumentException e) {
                    code = "INVALID_VALUE";
                    refused.put(name, String.valueOf(e.getMessage()));
                }
            }
        } while (!open.isEmpty() && changed.size() > before);

        if (undo != null && !changed.isEmpty()) {
            try {
                reloadTls(ref);
            } catch (Exception e) {
                for (int i = undo.size() - 1; i >= 0; i--) {
                    undo.get(i).run();
                }
                code = "UPDATE_FAILED";
                String reason = Strings.sm().getString("manager2.configSslReloadFailed", String.join(", ", changed),
                        label, rootMessage(e));
                for (String name : changed) {
                    refused.put(name, reason);
                }
                changed.clear();
            }
        }

        if (changed.isEmpty()) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, code,
                    refused.size() == 1
                            ? Strings.sm().getString("manager2.configOneRefused", refused.keySet().iterator().next(),
                                    refused.values().iterator().next())
                            : Strings.sm().getString("manager2.configNoneUpdated", label),
                    Map.of("errors", refused));
            return false;
        }
        if (!refused.isEmpty()) {
            message = Strings.sm().getString("manager2.configSomeUpdated", Integer.valueOf(changed.size()),
                    Integer.valueOf(changed.size() + refused.size()), label);
        } else {
            if (changed.size() > 1) {
                message = Strings.sm().getString("manager2.configAttributesUpdated", Integer.valueOf(changed.size()),
                        label);
            }
            message = (message + " " + notInUseYet(ref.component, changed)).trim();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.valueOf(refused.isEmpty()));
        payload.put("message", message);
        payload.put("id", idNow(ref));
        payload.put("changed", changed);
        payload.put("errors", refused);
        Api.json(response, payload);
        return true;
    }


    /**
     * The id of a component whose attributes were changed. The id of a component that is found by its name has a new
     * end when the name was one of them.
     */
    private static String idNow(NodeRef ref) {
        if ("service".equals(ref.type) || "executor".equals(ref.type) || isNamingEntry(ref.type)) {
            return ref.id.substring(0, ref.id.lastIndexOf('/') + 1) + enc(displayName(ref.component, ref.type));
        }
        return ref.id;
    }


    /**
     * Change one attribute.
     *
     * @param confirm the text that confirms the change of an attribute that can break routing or a lookup
     * @param undo    collects what puts the changes back, for a caller that changes several TLS attributes and has the
     *                    connector read them afterwards; {@code null} when the change stands alone
     *
     * @return the message that says what was changed
     */
    private String changeAttribute(HttpServletRequest request, NodeRef ref, String name, Object asked, Object confirm,
            List<Runnable> undo) throws Exception {

        if (!"server".equals(ref.type) && ref.component == selfContext &&
                ("name".equals(name) || "path".equals(name))) {
            throw new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_COMPONENT",
                    Strings.sm().getString("manager2.configSelfComponent"));
        }
        // What this web application needs as it is: without the privileged flag its servlets do not load at its next
        // start, with another document base it is another application then, and a servlet that is marked as
        // unavailable answers no request.
        if ((ref.component == selfContext && ("privileged".equals(name) || "docBase".equals(name))) ||
                ("available".equals(name) && ref.component instanceof Wrapper wrapper &&
                        wrapper.getParent() == selfContext)) {
            throw new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_COMPONENT",
                    Strings.sm().getString("manager2.configSelfAttribute", name));
        }

        // Components without a modeler descriptor take their attributes
        // from the explicit list.
        if (!explicitAttributes(ref.component, ref.type).attributes().isEmpty()) {
            return changeExplicitAttribute(request, ref, name, asked, confirm, undo);
        }

        AttributeInfo attribute = writableAttribute(ref.component, name);

        if (RISKY_ATTRIBUTES.contains(name)) {
            // For a context the display name is the (possibly normalized)
            // context path, followed by "##" and the version when the web
            // application has one.
            String expected = displayName(ref.component, ref.type);
            if (!expected.equals(string(confirm))) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "CONFIRM_REQUIRED",
                        Strings.sm().getString("manager2.configConfirmRequired", expected));
            }
        }

        Object value = convert(attribute.getType(), asked);
        if (ref.component instanceof Valve valve) {
            tryOnFreshInstance(valve, attribute, value);
        }
        // Whether the change could shut out the caller: a valve on the way to this web application that lets him in.
        boolean guardsCaller = ref.component instanceof Valve valve && onOwnRequestPath(ref.parent) &&
                !deniesCaller(valve, request);
        PreviousValue previous = previousValue(ref.component, attribute);
        try {
            setValue(ref.component, attribute, value);
        } catch (ConfigException e) {
            // A setter may change the component before it notices that the value is not valid (an executor takes a
            // new thread limit and then hands it to its pool, which may refuse it).
            if ("SET_FAILED".equals(e.code)) {
                restoreValue(ref.component, attribute, previous);
            }
            throw e;
        }
        if (guardsCaller && deniesCaller((Valve) ref.component, request)) {
            restoreValue(ref.component, attribute, previous);
            throw new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_LOCKOUT",
                    Strings.sm().getString("manager2.configSelfLockout", name, request.getRemoteAddr()));
        }
        PreviousValue now = previous == null ? null : previousValue(ref.component, attribute);
        if (now != null) {
            requireTaken(name, previous.value(), now.value(), value);
        }

        auditAttribute(ref, name, attribute.getType(), value);
        return Strings.sm().getString("manager2.configAttributeUpdated", name, displayName(ref.component, ref.type));
    }


    /**
     * Check that a component took a new value. A setter that does not take a value does not always say so: the length
     * of a session id below two is answered with a line in the log, a queue length of zero for a connector with
     * nothing, and the thread limit of a connector that uses a shared thread pool is kept and never used. The answer
     * said "updated" all the same. So the value is read again after the change: when it is what it was before, and
     * that is not what was asked for, the component did not take it.
     * <p>
     * What is compared is the text of the values, without regard to case and to the order of a list: a getter does not
     * always return what its setter takes (an enum for its name, a set for a list).
     *
     * @param name   the name of the attribute
     * @param before the value before the change
     * @param after  the value after it
     * @param asked  the value that was asked for
     *
     * @throws ConfigException when the component kept its value
     */
    private static void requireTaken(String name, Object before, Object after, Object asked) throws ConfigException {
        if (comparable(after).equals(comparable(before)) && !comparable(after).equals(comparable(asked))) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "VALUE_NOT_TAKEN",
                    Strings.sm().getString("manager2.configSetFailed", name,
                            Strings.sm().getString("manager2.configValueKept")));
        }
    }


    private static List<String> comparable(Object value) {
        String text;
        if (value == null) {
            text = "";
        } else if (value instanceof Object[] array) {
            text = Arrays.toString(array);
        } else {
            text = String.valueOf(value);
        }
        List<String> parts = new ArrayList<>();
        for (String part : text.toLowerCase(Locale.ENGLISH).split("[\\s,+\\[\\]]+")) {
            if (!part.isEmpty()) {
                parts.add(part);
            }
        }
        Collections.sort(parts);
        return parts;
    }


    /**
     * Write the change of an attribute to the log. The log has more readers than this web application has
     * administrators, and a value that is text may be a secret: the password of a keystore, of a database or of a
     * directory, a shared key, the shutdown command, a connection URL with credentials in it. Nothing tells such a
     * value from other text, and a list of the names that secrets go by is never complete, so the value of an
     * attribute is only logged when its type cannot hold a secret: a number or a boolean.
     */
    private void auditAttribute(NodeRef ref, String name, String type, Object value) {
        String label = displayName(ref.component, ref.type);
        if (AUDITED_VALUE_TYPES.contains(type)) {
            log(Strings.sm().getString("manager2.configAuditAttribute", name, label, String.valueOf(value)));
        } else {
            log(Strings.sm().getString("manager2.configAuditAttributeText", name, label));
        }
    }


    /**
     * The attribute of the given name in the modeler descriptor of the component, when it can be changed.
     */
    private static AttributeInfo writableAttribute(Object component, String name) throws ConfigException {
        AttributeInfo attribute = findAttribute(component, name);
        if (attribute == null) {
            throw new ConfigException(HttpServletResponse.SC_NOT_FOUND, "ATTRIBUTE_NOT_FOUND",
                    Strings.sm().getString("manager2.configAttributeNotFound", name));
        }
        if (!isWritable(component, attribute)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "READ_ONLY",
                    Strings.sm().getString("manager2.configReadOnly", name));
        }
        return attribute;
    }


    /**
     * Try a new attribute value on a fresh instance of the class of a valve. A valve stands in the way of requests
     * while it is being changed, and its setter may change it before it notices that the value is not valid. The
     * address filter that takes networks ({@code RemoteCIDRValve}) empties its list first: it then denies every
     * request, and it remembers the failure, so that it does not start again even after a valid list has been set. A
     * value that a fresh instance refuses therefore never reaches the valve that is in use. A fresh instance is what
     * the parser of {@code server.xml} sets the same value on, so a value it accepts is one the valve accepts.
     */
    private static void tryOnFreshInstance(Valve valve, AttributeInfo attribute, Object value)
            throws ConfigException {
        Object fresh;
        try {
            fresh = valve.getClass().getConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Not a class that can be created like this: the value goes to the valve itself.
            return;
        }
        setValue(fresh, attribute, value);
    }


    /**
     * The value of an attribute before a change, to put it back when the change is not kept.
     */
    private record PreviousValue(Object value) {
    }


    /**
     * The current value of the attribute, or {@code null} when it cannot be read (a value that cannot be read cannot
     * be put back either).
     */
    private static PreviousValue previousValue(Object component, AttributeInfo attribute) {
        if (component instanceof Connector connector) {
            return hasProperty(connector, attribute, "get", "is")
                    ? new PreviousValue(IntrospectionUtils.getProperty(connector, attribute.getName()))
                    : null;
        }
        Method getter = getter(component, attribute);
        if (getter == null) {
            return null;
        }
        try {
            return new PreviousValue(getter.invoke(component));
        } catch (Exception e) {
            return null;
        }
    }


    /**
     * Put back the value an attribute had before a change that is not kept. Best effort: a failure is logged, and the
     * request is answered with the reason the change was not kept.
     */
    private void restoreValue(Object component, AttributeInfo attribute, PreviousValue previous) {
        if (previous == null) {
            return;
        }
        try {
            setValue(component, attribute, previous.value());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.configRestoreFailed", attribute.getName(), e.getMessage()), e);
        }
    }


    /**
     * Whether the valves of the given container see the requests to this web application: its context, the host and
     * the engine above it, and its servlets.
     */
    private boolean onOwnRequestPath(Object holder) {
        if (!(holder instanceof Container container) || selfContext == null) {
            return false;
        }
        for (Container current = selfContext; current != null; current = current.getParent()) {
            if (current == container) {
                return true;
            }
        }
        return container.getParent() == selfContext;
    }


    /**
     * Whether an address filter valve denies the request that is being served. Such a valve on the way to this web
     * application would deny every later request of the caller as well, including the one that corrects the valve or
     * removes it. An unconfigured filter denies every request.
     * <p>
     * The check asks the valve, with the address the valve itself would look at. It knows the two address filters of
     * Tomcat. For any other valve the answer is no, and so it is where the filter looks at the address of the
     * connection instead of the address of the client ({@code usePeerAddress}), which a servlet cannot see.
     */
    private boolean deniesCaller(Valve valve, HttpServletRequest request) {
        String property;
        if (valve instanceof RemoteCIDRValve byNetwork) {
            if (byNetwork.getUsePeerAddress()) {
                return false;
            }
            property = request.getRemoteAddr();
        } else if (valve instanceof RemoteHostValve) {
            property = request.getRemoteHost();
        } else {
            return false;
        }
        RequestFilterValve filter = (RequestFilterValve) valve;
        if (filter.getAddConnectorPort()) {
            property = property + ";" + connectorPort(request);
        }
        return !filter.isAllowed(property);
    }


    /**
     * The port of the connector that received the request, as the address filters see it: the configured port, which
     * is not the port in use when the connector picks a free one.
     */
    private int connectorPort(HttpServletRequest request) {
        Connector serving = servingConnector(request);
        return serving == null ? request.getLocalPort() : serving.getPortWithOffset();
    }


    /**
     * Update one attribute of a component without a modeler descriptor (the {@code sslHostConfig}, {@code certificate}
     * and {@code preSharedKey} node types, and the {@code loader}, {@code cookieProcessor} and {@code sessionIdGenerator}
     * node types of the standard implementations).
     */
    private String changeExplicitAttribute(HttpServletRequest request, NodeRef ref, String name, Object asked,
            Object confirm, List<Runnable> undo) throws Exception {

        Object component = ref.component;
        boolean namingEntry = isNamingEntry(ref.type);
        ResourceBase entry = namingEntry ? (ResourceBase) component : null;
        String oldEntryName = entry == null ? null : entry.getName();

        // Renaming a JNDI entry changes its JNDI name; require the same
        // type-to-confirm as the other renames.
        if (namingEntry && RISKY_ATTRIBUTES.contains(name)) {
            String expected = displayName(component, ref.type);
            if (!expected.equals(string(confirm))) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "CONFIRM_REQUIRED",
                        Strings.sm().getString("manager2.configConfirmRequired", expected));
            }
        }

        ExplicitAttribute attribute = findExplicitAttribute(component, ref.type, name);
        boolean param = false;
        String oldParamValue = null;
        if (attribute == null) {
            // A free form string parameter of a JNDI entry: any parameter
            // name is accepted, the JNDI factory decides which ones it
            // consumes.
            if (!namingEntry) {
                throw new ConfigException(HttpServletResponse.SC_NOT_FOUND, "ATTRIBUTE_NOT_FOUND",
                        Strings.sm().getString("manager2.configAttributeNotFound", name));
            }
            param = true;
            Object current = entry.getProperty(name);
            oldParamValue = current == null ? null : String.valueOf(current);
            attribute = new ExplicitAttribute(name, "java.lang.String", true, true);
        } else if (!attribute.isWritable()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "READ_ONLY",
                    Strings.sm().getString("manager2.configReadOnly", name));
        }

        Object value;
        if (attribute.isParam()) {
            // Parameters (the free form parameters of a JNDI entry and
            // the typed factory options) are stored as string properties
            // of the entry: keep the raw string form (an empty value
            // removes the parameter, see setExplicitValue) and validate
            // it against the declared type of the option (free form
            // parameters are strings and always pass).
            String paramValue = string(asked);
            if (paramValue != null && !paramValue.isEmpty()) {
                validateParamValue(name, paramValue, attribute.getType());
            }
            value = paramValue;
        } else {
            value = convert(attribute.getType(), asked);
        }
        // A connector that asks every client for a certificate turns away who has none. On the connector the
        // request arrived on, for a request that comes without one, that shuts out who makes the change: no later
        // request gets through, also not the one that would take the setting back.
        if (component instanceof SSLHostConfig && "certificateVerification".equals(name) &&
                ref.parent instanceof Connector tls && isSelfConnector(tls, request) &&
                demandsCertificate(String.valueOf(value)) &&
                request.getAttribute(Globals.CERTIFICATES_ATTR) == null) {
            throw new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_LOCKOUT",
                    Strings.sm().getString("manager2.configSelfLockoutTls"));
        }
        if (component instanceof ContextEnvironment environment && value instanceof String text) {
            // The value and the type of an environment entry have to fit each other (see validateEnvironmentValue).
            if ("value".equals(name)) {
                validateEnvironmentValue(environment.getName(), environment.getType(), text);
            } else if ("type".equals(name)) {
                validateEnvironmentValue(environment.getName(), text, environment.getValue());
            }
        }
        Object oldValue = param ? null : readExplicitValue(component, attribute);
        try {
            setExplicitValue(component, attribute, value);
        } catch (ConfigException e) {
            // A setter may change the component before it refuses the value. The setting that says whether a client
            // is asked for a certificate takes a value it does not know as "required", the strictest one, and then
            // throws: after a typo every new TLS connection to that host would have to present a certificate.
            if (!param && "SET_FAILED".equals(e.code)) {
                restoreExplicitValue(component, attribute, oldValue);
            }
            throw e;
        }
        // Only where the value before is known: one that is not set and one that cannot be read look the same
        if (!param && oldValue != null) {
            requireTaken(name, oldValue, readExplicitValue(component, attribute), value);
        }

        // A JNDI entry update is only visible to the live JNDI
        // environment (the NamingContextListener reacts to the property
        // change events) when the entry is removed and re-added.
        if (namingEntry) {
            try {
                rebindEntry(ref, oldEntryName);
            } catch (Exception e) {
                // Roll the change back and re-register the entry as it
                // was before the update.
                try {
                    if (param) {
                        if (oldParamValue == null) {
                            entry.removeProperty(name);
                        } else {
                            entry.setProperty(name, oldParamValue);
                        }
                    } else {
                        setExplicitValue(component, attribute, oldValue);
                    }
                    entry.setName(oldEntryName);
                    rebindEntry(ref, oldEntryName);
                } catch (Exception rollbackError) {
                    log(Strings.sm().getString("manager2.error.config"), rollbackError);
                }
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "UPDATE_FAILED",
                        Strings.sm().getString("manager2.configSetFailed", name, rootMessage(e)));
            }
        }

        // On a running, TLS enabled connector the change is applied (and
        // validated) at once by re-creating the SSL context of the
        // affected host configuration. When the new value does not
        // validate the previous value is restored.
        if (undo != null) {
            ExplicitAttribute changed = attribute;
            undo.add(() -> {
                try {
                    setExplicitValue(component, changed, oldValue);
                } catch (Exception e) {
                    log(Strings.sm().getString("manager2.configRestoreFailed", name, e.getMessage()), e);
                }
            });
        } else if (tlsInUse(ref) != null) {
            try {
                reloadTls(ref);
            } catch (Exception e) {
                setExplicitValue(ref.component, attribute, oldValue);
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "UPDATE_FAILED", Strings.sm().getString(
                        "manager2.configSslReloadFailed", name, displayName(ref.component, ref.type), rootMessage(e)));
            }
        }

        auditAttribute(ref, name, attribute.getType(), value);
        return Strings.sm().getString("manager2.configAttributeUpdated", name, displayName(ref.component, ref.type));
    }


    /**
     * The connector that uses the TLS settings of the node, or {@code null} when the node has none, or when its
     * connector does not use them now.
     */
    private Connector tlsInUse(NodeRef ref) {
        Connector connector = null;
        if ("sslHostConfig".equals(ref.type)) {
            if (ref.parent instanceof Connector parent) {
                connector = parent;
            }
        } else if (("certificate".equals(ref.type) || "preSharedKey".equals(ref.type)) &&
                ref.parent instanceof SSLHostConfig parent) {
            connector = connectorOfSsl(parent);
        }
        return connector != null && holdsItsPort(connector) && isSslEnabled(connector) ? connector : null;
    }


    /**
     * Have the connector read the TLS settings that the node belongs to. It fails when they cannot be used.
     */
    private void reloadTls(NodeRef ref) throws Exception {
        SSLHostConfig settings = (SSLHostConfig) ("sslHostConfig".equals(ref.type) ? ref.component : ref.parent);
        Connector connector = tlsInUse(ref);
        TlsConnectors.checkKeys(connector, settings);
        endpointOf(connector).reloadSslHostConfig(settings.getHostName());
    }


    /**
     * Whether the value makes a client certificate a requirement. A value that is none is left to the setter, which
     * refuses it.
     */
    private static boolean demandsCertificate(String value) {
        try {
            return SSLHostConfig.CertificateVerification.fromString(value) ==
                    SSLHostConfig.CertificateVerification.REQUIRED;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }


    /**
     * Put back the value that an explicitly listed attribute had before its setter refused a new one, when the
     * refusal left another value behind. A getter does not always return what its setter takes (an enum, for a
     * setter that takes its name), so the value goes back the way a new one comes in: in the form it is shown in,
     * converted to the type of the attribute. A value that was not set or could not be read is left alone: there is
     * nothing that could be put back with certainty.
     */
    private void restoreExplicitValue(Object component, ExplicitAttribute attribute, Object oldValue) {
        if (oldValue == null || Objects.deepEquals(oldValue, readExplicitValue(component, attribute))) {
            return;
        }
        try {
            setExplicitValue(component, attribute, convert(attribute.getType(), jsonSafe(oldValue)));
        } catch (ConfigException | RuntimeException e) {
            log(Strings.sm().getString("manager2.configRestoreFailed", attribute.getName(), e.getMessage()), e);
        }
    }


    /**
     * Re-register a JNDI entry whose state has changed in place: remove it (by the name it was registered under) and
     * add it again. The remove and add fire the property change events that the {@code NamingContextListener} uses to
     * update the live JNDI environment.
     */
    private void rebindEntry(NodeRef ref, String registeredName) throws Exception {
        NamingResourcesImpl namingResources = (NamingResourcesImpl) ref.parent;
        ResourceBase entry = (ResourceBase) ref.component;
        String newName = entry.getName();
        boolean renamed = !registeredName.equals(newName);
        if (renamed) {
            // The removal event carries the entry and the NamingContextListener
            // unbinds the JNDI name the entry reports. Restore the name the
            // entry was registered under so the old binding (not the new one)
            // is the one that is removed.
            entry.setName(registeredName);
        }
        try {
            removeNamingEntry(namingResources, ref.type, registeredName);
        } finally {
            if (renamed) {
                entry.setName(newName);
            }
        }
        addNamingEntryTo(namingResources, ref.type, entry);
        // The add is a silent no-op when the (new) name is already used
        // by another entry; detect that so the caller can roll back.
        if (findNamingEntry(namingResources, ref.type, newName) != entry) {
            throw new IllegalStateException(Strings.sm().getString("manager2.configJndiNameTaken", newName));
        }
    }


    /**
     * Whether a JNDI name is in use in the given naming resources, by an entry of any type. The entries of all types
     * share their names, and an entry whose name is in use is left out by the naming resources without an error
     * (the rule that lets the entries of a context file win over those of a web.xml): the add of an environment entry
     * with the name of a resource would be answered as done, and nothing would be added.
     */
    private static boolean namingNameInUse(NamingResourcesImpl namingResources, String name) {
        return namingResources.findResource(name) != null || namingResources.findResourceLink(name) != null ||
                namingResources.findResourceEnvRef(name) != null || namingResources.findEnvironment(name) != null ||
                namingResources.findEjb(name) != null || namingResources.findLocalEjb(name) != null ||
                namingResources.findService(name) != null || namingResources.findMessageDestinationRef(name) != null;
    }


    /**
     * Check that the value of an environment entry can be turned into the type of the entry. The listener that binds
     * the entries converts the text. A value that does not convert is written to the log there and the entry is not
     * bound, without an error for who added it: the entry is listed, and no application can look it up. The
     * conversions are those of the listener ({@code NamingContextListener.addEnvironment}) for the types of the
     * specification. An entry of another type is made by the listener from a constructor of its class, which only
     * the application has. An entry without a value is fine: the listener binds the default of the type for it (and
     * nothing for text, as the specification says).
     */
    private static void validateEnvironmentValue(String name, String type, String value) throws ConfigException {
        if (type == null || value == null) {
            return;
        }
        try {
            switch (type) {
                case "java.lang.Byte" -> Byte.decode(value);
                case "java.lang.Short" -> Short.decode(value);
                case "java.lang.Integer" -> Integer.decode(value);
                case "java.lang.Long" -> Long.decode(value);
                case "java.lang.Float" -> Float.valueOf(value);
                case "java.lang.Double" -> Double.valueOf(value);
                case "java.lang.Character" -> {
                    if (value.length() != 1) {
                        throw new IllegalArgumentException();
                    }
                }
                default -> {
                    // Text and a boolean take any value.
                }
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configEnvironmentValue", name, type));
        }
    }


    private static ResourceBase findNamingEntry(NamingResourcesImpl namingResources, String type, String name) {
        return switch (type) {
            case "resource" -> namingResources.findResource(name);
            case "resourceLink" -> namingResources.findResourceLink(name);
            case "resourceEnvRef" -> namingResources.findResourceEnvRef(name);
            case "environment" -> namingResources.findEnvironment(name);
            case "ejb" -> namingResources.findEjb(name);
            case "localEjb" -> namingResources.findLocalEjb(name);
            case "serviceRef" -> namingResources.findService(name);
            default -> null;
        };
    }


    private static void removeNamingEntry(NamingResourcesImpl namingResources, String type, String name) {
        switch (type) {
            case "resource" -> namingResources.removeResource(name);
            case "resourceLink" -> namingResources.removeResourceLink(name);
            case "resourceEnvRef" -> namingResources.removeResourceEnvRef(name);
            case "environment" -> namingResources.removeEnvironment(name);
            case "ejb" -> namingResources.removeEjb(name);
            case "localEjb" -> namingResources.removeLocalEjb(name);
            case "serviceRef" -> namingResources.removeService(name);
            default -> {
            }
        }
    }


    private static void addNamingEntryTo(NamingResourcesImpl namingResources, String type, ResourceBase entry) {
        switch (type) {
            case "resource" -> namingResources.addResource((ContextResource) entry);
            case "resourceLink" -> namingResources.addResourceLink((ContextResourceLink) entry);
            case "resourceEnvRef" -> namingResources.addResourceEnvRef((ContextResourceEnvRef) entry);
            case "environment" -> namingResources.addEnvironment((ContextEnvironment) entry);
            case "ejb" -> namingResources.addEjb((ContextEjb) entry);
            case "localEjb" -> namingResources.addLocalEjb((ContextLocalEjb) entry);
            case "serviceRef" -> namingResources.addService((ContextService) entry);
            default -> {
            }
        }
    }


    /**
     * Convert a JSON value to the Java type of the attribute.
     */
    private static Object convert(String type, Object json) throws ConfigException {
        try {
            switch (type) {
                case "boolean":
                    if (json instanceof Boolean b) {
                        return b;
                    }
                    // "true" or "false", as text as well, and nothing else: whatever was not "true" used to be
                    // false, a slip of the pen included.
                    if (json instanceof String text && "true".equalsIgnoreCase(text.strip())) {
                        return Boolean.TRUE;
                    }
                    if (json instanceof String text && "false".equalsIgnoreCase(text.strip())) {
                        return Boolean.FALSE;
                    }
                    throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                            Strings.sm().getString("manager2.configNotBoolean"));
                case "int":
                    return Integer.valueOf(Integer.parseInt(String.valueOf(json).strip()));
                case "long":
                    return Long.valueOf(Long.parseLong(String.valueOf(json).strip()));
                case "short":
                    return Short.valueOf(Short.parseShort(String.valueOf(json).strip()));
                case "byte":
                    return Byte.valueOf(Byte.parseByte(String.valueOf(json).strip()));
                case "float":
                    return Float.valueOf(Float.parseFloat(String.valueOf(json).strip()));
                case "double":
                    return Double.valueOf(Double.parseDouble(String.valueOf(json).strip()));
                case "java.lang.String":
                    // Nothing is no text, not the text "null"
                    return json == null ? null : String.valueOf(json);
                case "[Ljava.lang.String;":
                    if (json == null) {
                        return null;
                    }
                    if (json instanceof List<?> list) {
                        String[] result = new String[list.size()];
                        for (int i = 0; i < list.size(); i++) {
                            result[i] = String.valueOf(list.get(i));
                        }
                        return result;
                    }
                    // No text is no entries, not one entry that is empty
                    return String.valueOf(json).isEmpty() ? new String[0] : String.valueOf(json).split(",");
                default:
                    throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "UNSUPPORTED_TYPE",
                            Strings.sm().getString("manager2.configInvalidValue", type));
            }
        } catch (NumberFormatException e) {
            String key;
            if ("float".equals(type) || "double".equals(type)) {
                key = "manager2.configNotNumber";
            } else if (String.valueOf(json).strip().matches("[+-]?\\d+")) {
                key = "manager2.configNumberTooLarge";
            } else {
                key = "manager2.configNotWholeNumber";
            }
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE", Strings.sm().getString(key));
        }
    }


    private static void setValue(Object component, AttributeInfo attribute, Object value) throws ConfigException {

        if (component instanceof Connector connector) {
            // By name, on the connector or its protocol handler (see hasProperty). The value travels as text, as
            // it does from server.xml.
            String text = value instanceof String[] array ? String.join(",", array)
                    : (value == null ? null : String.valueOf(value));
            if (!IntrospectionUtils.setProperty(connector, attribute.getName(), text)) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SET_FAILED",
                        Strings.sm().getString("manager2.configSetFailed", attribute.getName(),
                                Strings.sm().getString("manager2.configValueRefused")));
            }
            return;
        }
        Method m = setter(component, attribute);
        if (m == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "READ_ONLY",
                    Strings.sm().getString("manager2.configReadOnly", attribute.getName()));
        }
        String method = m.getName();
        try {
            m.invoke(component, value);
        } catch (InvocationTargetException e) {
            Throwable t = e.getTargetException();
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SET_FAILED",
                    Strings.sm().getString("manager2.configSetFailed", attribute.getName(),
                            t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
        } catch (IllegalAccessException e) {
            throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "NO_SETTER",
                    Strings.sm().getString("manager2.configNoSetter", method));
        }
    }


    private static Class<?> classForType(String type) {
        switch (type) {
            case "boolean":
                return boolean.class;
            case "int":
                return int.class;
            case "long":
                return long.class;
            case "short":
                return short.class;
            case "byte":
                return byte.class;
            case "float":
                return float.class;
            case "double":
                return double.class;
            case "java.lang.String":
                return String.class;
            case "[Ljava.lang.String;":
                return String[].class;
            default:
                try {
                    return Class.forName(type);
                } catch (ClassNotFoundException e) {
                    return Object.class;
                }
        }
    }


    // ----------------------------------------------------- Structural ops


    /**
     * Take away the folder that was made for a host or an application that then was not added. Left behind, it is a
     * folder that nobody asked for, and in the application folder of a host it is an application: the host deploys
     * it the next time it looks there. Only a folder that this request made, and that is still empty, goes.
     */
    private static void removeFolderOfWhatWasNotAdded(boolean madeHere, File folder) {
        if (!madeHere || folder == null || !folder.isDirectory()) {
            return;
        }
        String[] content = folder.list();
        if (content != null && content.length == 0) {
            // A folder that cannot be taken away stays: the next request for the same name finds it and uses it.
            folder.delete();
        }
    }


    /**
     * Register a new component (the {@code add} operation) and verify that it actually started. The register operations
     * of the core components report a failed start inconsistently: some throw, some log and leave a failed component
     * behind, the valve pipeline even cleans up silently. All cases are handled here: on a failed start the
     * {@code undo} operation is attempted and a controlled error is raised, so that no broken component is left
     * registered.
     * <p>
     * A component is started by what it is added to when that is running. Below something that is stopped it is added
     * and left as it is, to be started with it, and that is no failure. (It was taken for one: nothing could be added
     * below a component that was stopped, and the answer said that the new component did not start.)
     *
     * @param label     the name of the new component, for messages
     * @param component the new component
     * @param parent    what it is added to
     * @param add       the operation that adds it
     * @param undo      the operation that takes it out again
     */
    private void addChecked(String label, Object component, Lifecycle parent, Runnable add, Runnable undo)
            throws ConfigException {
        boolean starts = parent.getState().isAvailable();
        try {
            add.run();
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            rollback(label, undo);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "START_FAILED",
                    Strings.sm().getString("manager2.configStartFailed", label, rootMessage(e)));
        }
        if (starts && component instanceof Lifecycle lifecycle && !lifecycle.getState().isAvailable()) {
            rollback(label, undo);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "START_FAILED",
                    Strings.sm().getString("manager2.configStartFailed", label, Strings.sm().getString("manager2.configNotStarted")));
        }
    }


    private void rollback(String label, Runnable undo) {
        try {
            undo.run();
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.configRollbackFailed", label,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        }
    }


    /**
     * Undo the addition of a child container. A container removes a child by its name, whichever component it holds
     * under that name. When the addition was refused because the name is taken, that component is another one (added
     * in the meantime by the automatic deployment or by another request) and it has to stay: the child is only removed
     * when the container holds this very child.
     */
    private static void removeAdded(Container parent, Container child) {
        if (parent.findChild(child.getName()) == child) {
            parent.removeChild(child);
        }
    }


    /**
     * The message of the deepest cause of the given exception.
     */
    private static String rootMessage(Throwable t) {
        Throwable current = t;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return (message == null || message.isEmpty()) ? current.getClass().getSimpleName() : message;
    }


    private void addChild(HttpServletRequest request, HttpServletResponse response, Map<String, Object> body)
            throws Exception {

        String parentId = string(body.get("parent"));
        String type = string(body.get("type"));
        Audit.detail("parent", parentId);
        Audit.detail("type", type);
        if (parentId == null || type == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }
        NodeRef parent = resolve(parentId);
        requireSame(parent, body.get("parentRef"));
        if (isPlaceholder(parent.component)) {
            throw notDeployed(parent.component);
        }
        requireStoppedCluster(parentId, type);

        // The children of an SSL host configuration are a certificate or a
        // pre-shared key. For a certificate the request body carries the
        // certificate type (RSA, DSA, ...) in the "type" field instead of a
        // child component type (a pre-shared key has no such type), so the
        // two are told apart by whether "type" names the pre-shared key
        // component type.
        if (parent.component instanceof SSLHostConfig) {
            if ("preSharedKey".equals(type)) {
                addPreSharedKey(response, parent, body);
            } else {
                addCertificate(response, parent, body);
            }
            return;
        }

        switch (type) {
            case "service" -> addService(response, parent, body);
            case "host" -> addHost(response, parent, body);
            case "context" -> addContext(response, parent, body);
            case "wrapper" -> addWrapper(response, parent, body);
            case "valve" -> addValve(request, response, parent, body);
            case "connector" -> addConnector(response, parent, body);
            case "executor" -> addExecutor(response, parent, body);
            case "alias" -> addAlias(response, parent, body);
            case "listener" -> addListener(response, parent, body);
            case "realm" -> addRealm(response, parent, body);
            case "manager" -> addContextComponent(response, parent, body, "manager");
            case "resources" -> addContextComponent(response, parent, body, "resources");
            case "loader" -> addContextComponent(response, parent, body, "loader");
            case "cookieProcessor" -> addContextComponent(response, parent, body, "cookieProcessor");
            case "sessionIdGenerator" -> addSessionIdGenerator(response, parent, body);
            case "resource" -> addNamingEntry(response, parent, body, "resource");
            case "resourceLink" -> addNamingEntry(response, parent, body, "resourceLink");
            case "resourceEnvRef" -> addNamingEntry(response, parent, body, "resourceEnvRef");
            case "environment" -> addNamingEntry(response, parent, body, "environment");
            case "ejb" -> addNamingEntry(response, parent, body, "ejb");
            case "localEjb" -> addNamingEntry(response, parent, body, "localEjb");
            case "serviceRef" -> addNamingEntry(response, parent, body, "serviceRef");
            case "sslHostConfig" -> addSslHostConfig(request, response, parent, body);
            case "upgradeProtocol" -> addUpgradeProtocol(response, parent, body);
            case "certificate" -> addCertificate(response, parent, body);
            case "preSharedKey" -> addPreSharedKey(response, parent, body);
            case "cluster" -> addCluster(response, parent, body);
            case "clusterValve" -> addClusterValve(response, parent, body);
            case "channel" -> addClusterChannel(response, parent, body);
            case "membership" -> addClusterMembership(response, parent, body);
            case "sender" -> addClusterSender(response, parent, body);
            case "receiver" -> addClusterReceiver(response, parent, body);
            case "interceptor" -> addInterceptor(response, parent, body);
            case "deployer" -> addClusterDeployer(response, parent, body);
            case "clusterManager" -> addClusterManager(response, parent, body);
            case "transport" -> addClusterTransport(response, parent, body);
            case "clusterListener" -> addClusterListener(response, parent, body);
            default -> throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "UNSUPPORTED_TYPE",
                    Strings.sm().getString("manager2.configTypeUnsupported", type));
        }
    }


    private void addAlias(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Host host)) {
            throw badParent("alias");
        }
        String alias = string(body.get("alias"));
        if (!Api.isHostAlias(alias)) {
            throw invalidHostName(alias);
        }
        requireFreeHostName(host.getParent(), alias);
        host.addAlias(alias);
        // The host keeps the alias in lower case, which is also how its row is addressed.
        String stored = alias.toLowerCase(Locale.ENGLISH);
        log(Strings.sm().getString("manager2.configAuditAdd", "alias", stored));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", stored));
    }


    private static ConfigException invalidHostName(String name) {
        return new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                Strings.sm().getString("manager2.hostNameInvalid", name == null ? "" : name));
    }


    /**
     * Check that a name is free to become the name or an alias of a host of the engine (see
     * {@link Api#hostWithName}). An alias that was added to a second host would be shown there without ever leading
     * to it, and removing it would take the name away from the host that has it.
     */
    private static void requireFreeHostName(Container engine, String name) throws ConfigException {
        Host owner = Api.hostWithName(engine, name);
        if (owner != null) {
            throw new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE", Strings.sm()
                    .getString("manager2.hostNameTaken", name.toLowerCase(Locale.ENGLISH), owner.getName()));
        }
    }


    /**
     * Remove an alias from a host. The mapper removes an alias by its name, whichever host the name leads to. Two
     * hosts can list the same alias when a configuration file says so (this API refuses it): the name then leads to
     * one of them, and removing it from either takes that away. A host that still lists the alias is given it again,
     * so that the name leads where the configuration says it does.
     */
    private static void removeAlias(Host host, String alias) {
        host.removeAlias(alias);
        for (Container child : host.getParent().findChildren()) {
            if (child instanceof Host other && other != host && Arrays.asList(other.findAliases()).contains(alias)) {
                other.removeAlias(alias);
                other.addAlias(alias);
                return;
            }
        }
    }


    /**
     * A service in this Tomcat version holds exactly one engine (its {@code container}), so adding a service creates
     * the service together with a new engine of the same name.
     */
    private void addService(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Server)) {
            throw badParent("service");
        }
        String name = requiredName(body.get("name"));
        if (server.findService(name) != null) {
            throw duplicate(name);
        }
        StandardService service = new StandardService();
        service.setName(name);
        StandardEngine engine = new StandardEngine();
        engine.setName(name);
        engine.setRealm(new MemoryRealm());
        service.setContainer(engine);
        Server serverComponent = (Server) parent.component;
        addChecked(name, service, serverComponent, () -> serverComponent.addService(service),
                () -> serverComponent.removeService(service));
        log(Strings.sm().getString("manager2.configAuditAdd", "service", name));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", name));
    }


    private void addHost(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof StandardEngine engine)) {
            throw badParent("host");
        }
        String requested = string(body.get("name"));
        if (!Api.isHostName(requested)) {
            throw invalidHostName(requested);
        }
        // An engine knows a host by the name the host stores, which is the given name in lower case. The host is
        // asked for that name and it is used from here on: to look for an existing host, as the default appBase and
        // in the messages.
        StandardHost host = new StandardHost();
        host.setName(requested);
        String name = host.getName();
        if (engine.findChild(name) instanceof Host) {
            throw duplicate(name);
        }
        // The name and the aliases of the new host must not be names of the hosts that are there. Checked before
        // anything is created.
        requireFreeHostName(engine, name);
        List<String> aliases = stringList(body.get("aliases"));
        for (String alias : aliases) {
            if (!Api.isHostAlias(alias)) {
                throw invalidHostName(alias);
            }
            requireFreeHostName(engine, alias);
        }

        String appBase = string(body.get("appBase"));
        if (appBase == null || appBase.isEmpty()) {
            appBase = name;
        }
        File appBaseFile = new File(appBase);
        if (!appBaseFile.isAbsolute()) {
            appBaseFile = new File(engine.getCatalinaBase(), appBaseFile.getPath());
        }
        appBaseFile = appBaseFile.getCanonicalFile();
        if (!appBaseFile.getPath().startsWith(engine.getCatalinaBase().getPath() + File.separator) &&
                !appBaseFile.getPath().equals(engine.getCatalinaBase().getPath())) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                    Strings.sm().getString("manager2.configInvalidPath", appBase));
        }
        boolean madeHere = !appBaseFile.isDirectory();
        if (!appBaseFile.mkdirs() && !appBaseFile.isDirectory()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                    Strings.sm().getString("manager2.configInvalidPath", appBase));
        }

        host.setAppBase(appBase);
        host.addLifecycleListener(new HostConfig());
        for (String alias : aliases) {
            host.addAlias(alias);
        }
        host.setAutoDeploy(bool(body.get("autoDeploy"), true));
        host.setDeployOnStartup(bool(body.get("deployOnStartup"), true));
        host.setDeployXML(bool(body.get("deployXML"), true));
        host.setUnpackWARs(bool(body.get("unpackWARs"), true));
        host.setCopyXML(bool(body.get("copyXML"), false));
        try {
            addChecked(name, host, engine, () -> engine.addChild(host), () -> removeAdded(engine, host));
        } catch (ConfigException e) {
            removeFolderOfWhatWasNotAdded(madeHere, appBaseFile);
            throw e;
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "host", name));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", name));
    }


    private void addContext(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Host)) {
            throw badParent("context");
        }
        Host host = (Host) parent.component;
        String requested = string(body.get("path"));
        // A "#" stands for a slash in the name of the folder of an application, and two of them mark its version.
        if (requested == null || !requested.startsWith("/") || requested.contains("..") || requested.contains(" ") ||
                requested.contains("#") || requested.replaceAll("/+$", "").contains("//")) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                    Strings.sm().getString("manager2.configInvalidPath", requested));
        }
        // Tomcat knows an application by the name it derives from the path: without the slashes at the end, and
        // with the empty path for the root application, which is shown as "/" and can also be written "/ROOT". The
        // context takes the path as it is given, but the host holds it by its name, and the mapper replaces the
        // application that is mapped to the same path. Added under the path as it was typed, "/shop/" would be a
        // second application next to "/shop" that the check below does not see and that takes its requests.
        ContextName contextName = new ContextName(requested, null);
        String path = contextName.getDisplayName();
        if (host.findChild(contextName.getName()) instanceof Context) {
            throw duplicate(path);
        }

        StandardContext context = new StandardContext();
        context.setPath(contextName.getPath());
        context.setName(contextName.getName());
        // A docBase is interpreted exactly like in server.xml: a relative
        // value is resolved against the appBase of the host. The default
        // is the folder the automatic deployment of the host would deploy
        // this application from: "ROOT" for the root application, and
        // "api#v1" for the path "/api/v1" (a folder "api/v1" would make it
        // deploy a second application, "/api").
        String docBase = string(body.get("docBase"));
        if (docBase != null && !docBase.isEmpty()) {
            context.setDocBase(docBase);
        } else {
            context.setDocBase(contextName.getBaseName());
        }
        context.setParent(host);
        File docBaseFile = contextDocBaseFile(context);
        boolean madeHere = docBaseFile != null && !docBaseFile.exists();
        if (docBaseFile != null && !docBaseFile.getName().endsWith(".war") && !docBaseFile.isDirectory() &&
                !docBaseFile.mkdirs()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                    Strings.sm().getString("manager2.configDocBaseMissing", docBaseFile.getPath()));
        }
        String displayName = string(body.get("displayName"));
        if (displayName != null && !displayName.isEmpty()) {
            context.setDisplayName(displayName);
        }
        context.addLifecycleListener(new ContextConfig());
        try {
            addChecked(path, context, host, () -> host.addChild(context), () -> removeAdded(host, context));
        } catch (ConfigException e) {
            removeFolderOfWhatWasNotAdded(madeHere, docBaseFile);
            throw e;
        }
        // A web application that was added here exists nowhere else until it is saved.
        markChanged(context);
        log(Strings.sm().getString("manager2.configAuditAdd", "context", path));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", path));
    }


    /**
     * The resolved location of the context document base (a relative {@code docBase} is resolved against the appBase of
     * the host).
     */
    private static File contextDocBaseFile(StandardContext context) {
        File file = new File(context.getDocBase());
        if (!file.isAbsolute() && context.getParent() instanceof Host host) {
            file = new File(host.getAppBaseFile(), file.getPath());
        }
        return file;
    }


    private void addWrapper(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Context)) {
            throw badParent("wrapper");
        }
        Context context = (Context) parent.component;
        String servletClass = string(body.get("servletClass"));
        if (servletClass == null || servletClass.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "servletClass"));
        }
        String name = string(body.get("name"));
        if (name == null || name.isEmpty()) {
            name = servletClass;
        }
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", name));
        }
        if (context.findChild(name) instanceof Wrapper) {
            throw duplicate(name);
        }

        // A URL pattern leads to one servlet. Tomcat gives a pattern that is in use to the newcomer without a word
        // (the rule that lets a web.xml replace a default), which is not what an add may do to a running
        // application.
        List<String> patterns = stringList(body.get("urlPatterns"));
        for (String pattern : patterns) {
            String owner = context.findServletMapping(pattern);
            if (owner != null && context.findChild(owner) != null) {
                throw new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE",
                        Strings.sm().getString("manager2.configPatternTaken", pattern, owner));
            }
        }

        StandardWrapper wrapper = new StandardWrapper();
        wrapper.setName(name);
        wrapper.setServletClass(servletClass);
        wrapper.setLoadOnStartup(intValue(body.get("loadOnStartup"), 0));
        addChecked(name, wrapper, context, () -> context.addChild(wrapper), () -> removeAdded(context, wrapper));
        // The context says what a URL pattern is. When it refuses one, the servlet goes again, with the patterns it
        // was given before that one: an add that is answered as failed has added nothing.
        List<String> mapped = new ArrayList<>();
        try {
            for (String pattern : patterns) {
                if (context.findServletMapping(pattern) != null) {
                    // Still listed for a servlet that is gone: a context keeps the patterns of a servlet that is
                    // removed from it, and stumbles over them when the pattern is given to another servlet.
                    context.removeServletMapping(pattern);
                }
                context.addServletMapping(pattern, name);
                mapped.add(pattern);
            }
        } catch (RuntimeException e) {
            for (String pattern : mapped) {
                context.removeServletMapping(pattern);
            }
            removeAdded(context, wrapper);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configAddFailed", name, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "wrapper", name));
        Api.ok(response, Strings.sm().getString("manager2.configWrapperAdded", name));
    }


    /**
     * Remove a servlet together with the URL patterns that lead to it. The context keeps the patterns of a servlet
     * that is removed from it: they would lead nowhere, and the next servlet that is given one of them would make
     * the context look for the servlet that is gone.
     */
    private static void removeWrapper(Context context, Wrapper wrapper) {
        String[] patterns = wrapper.findMappings();
        context.removeChild(wrapper);
        for (String pattern : patterns) {
            if (wrapper.getName().equals(context.findServletMapping(pattern))) {
                context.removeServletMapping(pattern);
            }
        }
    }


    /**
     * Add a valve to the pipeline of a container. A valve works from the moment it is added, so the settings it needs
     * to work as intended can come with the request ({@code attributes}, by the names of the node detail) and are
     * applied before the valve sees a request. An address filter denies every request it is not told to allow: on the
     * way to this web application it is only added when it lets the caller in (see {@link #deniesCaller}).
     */
    private void addValve(HttpServletRequest request, HttpServletResponse response, NodeRef parent,
            Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Container)) {
            throw badParent("valve");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        Valve valve;
        try {
            // Valves are server level classes: never use the webapp class
            // loader.
            valve = create(className, Valve.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }
        Object attributes = body.get("attributes");
        if (attributes instanceof Map<?,?> map) {
            for (Map.Entry<?,?> entry : map.entrySet()) {
                AttributeInfo attribute = writableAttribute(valve, String.valueOf(entry.getKey()));
                setValue(valve, attribute, convert(attribute.getType(), entry.getValue()));
            }
        } else if (attributes != null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configInvalidValue", "attributes"));
        }
        if (onOwnRequestPath(parent.component) && deniesCaller(valve, request)) {
            throw new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_LOCKOUT",
                    Strings.sm().getString("manager2.configSelfLockoutAdd", className, request.getRemoteAddr()));
        }
        Pipeline pipeline = ((Container) parent.component).getPipeline();
        addChecked(className, valve, (Container) parent.component, () -> pipeline.addValve(valve),
                () -> pipeline.removeValve(valve));
        log(Strings.sm().getString("manager2.configAuditAdd", "valve", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    private void addListener(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        // Every component that implements Lifecycle accepts a lifecycle
        // listener (containers, valves, connectors, executors, ...). An
        // alias is excluded: it is just a name on the host, not a
        // component that holds listeners.
        if ("alias".equals(parent.type) || !(parent.component instanceof Lifecycle lifecycle)) {
            throw badParent("listener");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        LifecycleListener listener;
        try {
            // Listeners are server level classes: never use the webapp
            // class loader.
            listener = create(className, LifecycleListener.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }
        // A listener is registered, not started: the parent never drives
        // its lifecycle (a listener that is itself a Lifecycle, such as a
        // valve used as a listener, legitimately stays not started).
        try {
            lifecycle.addLifecycleListener(listener);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "listener", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    // ------------------------------------------- Cluster components


    /**
     * Instantiate a cluster component (a class from the clustering jars) using the server class loader, or a sensible
     * default when no class name is given.
     */
    private <T> T newClusterComponent(String className, String defaultClassName, Class<T> type) throws ConfigException {
        String name = (className == null || className.isEmpty()) ? defaultClassName : className;
        try {
            return create(name, type);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", name));
        }
    }


    /**
     * Add a cluster to a container (engine, host or context). The cluster is a lifecycle component: when the container
     * is running, {@code setCluster} starts it (which starts the channel and applies the cluster defaults), so the
     * start is verified and rolled back on failure.
     */
    private void addCluster(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {
        if (!(parent.component instanceof Container container)) {
            throw badParent("cluster");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? SimpleTcpCluster.class.getName() : className;
        // A container has one cluster. The setter would put the new one in the place of a cluster that is there,
        // without a word, and when the new one did not start the container would end with none.
        if (ownCluster(container) != null) {
            throw new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE",
                    Strings.sm().getString("manager2.configClusterExists"));
        }
        CatalinaCluster cluster = newClusterComponent(className, SimpleTcpCluster.class.getName(),
                CatalinaCluster.class);
        addChecked(label, cluster, container, () -> container.setCluster(cluster), () -> container.setCluster(null));
        log(Strings.sm().getString("manager2.configAuditAdd", "cluster", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Add a cluster valve (a {@code Valve} that implements {@code ClusterValve}) to the cluster.
     */
    private void addClusterValve(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof CatalinaCluster cluster)) {
            throw badParent("clusterValve");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        Valve valve;
        try {
            valve = create(className, Valve.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }
        if (!(valve instanceof ClusterValve)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }
        try {
            cluster.addValve(valve);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "clusterValve", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    /**
     * Replace the channel of the cluster.
     */
    private void addClusterChannel(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof CatalinaCluster cluster)) {
            throw badParent("channel");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? GroupChannel.class.getName() : className;
        Channel channel = newClusterComponent(className, GroupChannel.class.getName(), Channel.class);
        Channel previous = cluster.getChannel();
        try {
            cluster.setChannel(channel);
        } catch (Exception e) {
            cluster.setChannel(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "channel", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Replace the membership service of the channel.
     */
    private void addClusterMembership(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof ManagedChannel managed)) {
            throw badParent("membership");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? McastService.class.getName() : className;
        MembershipService membership = newClusterComponent(className, McastService.class.getName(),
                MembershipService.class);
        MembershipService previous = managed.getMembershipService();
        try {
            managed.setMembershipService(membership);
        } catch (Exception e) {
            managed.setMembershipService(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "membership", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Replace the sender of the channel.
     */
    private void addClusterSender(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof ManagedChannel managed)) {
            throw badParent("sender");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? ReplicationTransmitter.class.getName() : className;
        ChannelSender sender = newClusterComponent(className, ReplicationTransmitter.class.getName(),
                ChannelSender.class);
        ChannelSender previous = managed.getChannelSender();
        try {
            managed.setChannelSender(sender);
        } catch (Exception e) {
            managed.setChannelSender(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "sender", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Replace the receiver of the channel.
     */
    private void addClusterReceiver(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof ManagedChannel managed)) {
            throw badParent("receiver");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty())
                ? "org.apache.catalina.tribes.transport.nio.NioReceiver"
                : className;
        ChannelReceiver receiver = newClusterComponent(className,
                "org.apache.catalina.tribes.transport.nio.NioReceiver", ChannelReceiver.class);
        ChannelReceiver previous = managed.getChannelReceiver();
        try {
            managed.setChannelReceiver(receiver);
        } catch (Exception e) {
            managed.setChannelReceiver(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "receiver", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Add an interceptor to the channel.
     */
    private void addInterceptor(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof ManagedChannel managed)) {
            throw badParent("interceptor");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        ChannelInterceptor interceptor = newClusterComponent(className, null, ChannelInterceptor.class);
        try {
            managed.addInterceptor(interceptor);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw addFailed(className, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "interceptor", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    /**
     * Replace the deployer of the cluster.
     */
    private void addClusterDeployer(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof CatalinaCluster cluster)) {
            throw badParent("deployer");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? "org.apache.catalina.ha.deploy.FarmWarDeployer"
                : className;
        ClusterDeployer deployer = newClusterComponent(className, "org.apache.catalina.ha.deploy.FarmWarDeployer",
                ClusterDeployer.class);
        ClusterDeployer previous = cluster.getClusterDeployer();
        try {
            cluster.setClusterDeployer(deployer);
        } catch (Exception e) {
            cluster.setClusterDeployer(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "deployer", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Replace the manager template of the cluster.
     */
    private void addClusterManager(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof SimpleTcpCluster tcp)) {
            throw badParent("clusterManager");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty()) ? "org.apache.catalina.ha.session.DeltaManager"
                : className;
        ClusterManager manager = newClusterComponent(className, "org.apache.catalina.ha.session.DeltaManager",
                ClusterManager.class);
        ClusterManager previous = tcp.getManagerTemplate();
        try {
            tcp.setManagerTemplate(manager);
        } catch (Exception e) {
            tcp.setManagerTemplate(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "clusterManager", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Replace the transport of the sender (a replication transmitter).
     */
    private void addClusterTransport(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof ReplicationTransmitter transmitter)) {
            throw badParent("transport");
        }
        String className = string(body.get("className"));
        String label = (className == null || className.isEmpty())
                ? "org.apache.catalina.tribes.transport.nio.PooledParallelSender"
                : className;
        MultiPointSender transport = newClusterComponent(className,
                "org.apache.catalina.tribes.transport.nio.PooledParallelSender", MultiPointSender.class);
        MultiPointSender previous = transmitter.getTransport();
        try {
            transmitter.setTransport(transport);
        } catch (Exception e) {
            transmitter.setTransport(previous);
            throw addFailed(label, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "transport", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Add a cluster listener to the cluster.
     */
    private void addClusterListener(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {
        if (!(parent.component instanceof CatalinaCluster cluster)) {
            throw badParent("clusterListener");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        ClusterListener listener = newClusterComponent(className, null, ClusterListener.class);
        try {
            cluster.addClusterListener(listener);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw addFailed(className, e);
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "clusterListener", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    private static ConfigException addFailed(String label, Exception e) {
        return new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                Strings.sm().getString("manager2.configAddFailed", label, rootMessage(e)));
    }


    /**
     * Add a realm: to a container (the container's own realm) or to a combined realm (a sub realm). The realm class is
     * a server level class and is identified by its class name.
     */
    private void addRealm(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        Realm realm;
        try {
            // Realms are server level classes: never use the webapp class
            // loader.
            realm = create(className, Realm.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }

        if (parent.component instanceof Container container) {
            addContainerRealm(response, container, realm, className);
        } else if (parent.component instanceof CombinedRealm combined) {
            addSubRealm(response, combined, realm, className);
        } else {
            throw badParent("realm");
        }
    }


    private void addContainerRealm(HttpServletResponse response, Container container, Realm realm, String className)
            throws Exception {

        if (ownRealm(container) != null) {
            throw duplicate(className);
        }
        boolean running = container.getState().isAvailable();
        try {
            // setRealm wires the realm to the container and, on a running
            // container, starts it.
            container.setRealm(realm);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        // A realm that does not start on a running container is not
        // useful; roll the change back. On a stopped container the realm
        // is started when the container starts, so no check is needed.
        // The container had no realm of its own (the realm it used was
        // the one of the container above it), so it goes back to having
        // none. Handing it the realm it used before would make it the
        // holder of its parent's realm, which it would then stop and
        // destroy with itself.
        if (running && realm instanceof Lifecycle lifecycle && !lifecycle.getState().isAvailable()) {
            container.setRealm(null);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "START_FAILED",
                    Strings.sm().getString("manager2.configStartFailed", className, Strings.sm().getString("manager2.configNotStarted")));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "realm", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    private void addSubRealm(HttpServletResponse response, CombinedRealm combined, Realm realm, String className)
            throws Exception {

        // server.xml is read with at most this many Realm elements inside each other: a realm that is added deeper
        // is written by a save and left out at the next start. What counts is where the realm is that gets the new
        // one, counted from the realm of the container, because the new one is one level below it. (The levels
        // below it were counted, along its first sub realm: a realm at the last level was given a realm, and a
        // realm at the first level was refused one when its first sub realm had a realm of its own.)
        if (realmLevel(combined) >= MAX_NESTED_REALM_LEVELS) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configMaxNestedRealms"));
        }
        boolean running = combined.getState().isAvailable();
        try {
            combined.addRealm(realm);
            // Mirror what the XML flow achieves when the container
            // attaches the combined realm: give the sub realm a container
            // (for logging) and a distinct realm path (for JMX naming),
            // and start it while the combined realm is running (the
            // combined realm only starts sub realms at its own start).
            Container owner = combined.getContainer();
            if (owner != null) {
                realm.setContainer(owner);
                if (realm instanceof RealmBase realmBase) {
                    realmBase
                            .setRealmPath(combined.getRealmPath() + "/realm" + (combined.getNestedRealms().length - 1));
                }
            }
            if (running && realm instanceof Lifecycle lifecycle) {
                lifecycle.start();
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            combined.removeRealm(realm);
            if (realm instanceof Lifecycle lifecycle && lifecycle.getState().isAvailable()) {
                try {
                    lifecycle.stop();
                } catch (Exception ignored) {
                    // Best effort; the removal failure is already logged.
                }
            }
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "realm", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    /**
     * The level of a realm among the realms of its container: 1 for the realm of the container, 2 for the realms in
     * it, and so on. A realm that is not found there counts as the first.
     */
    private static int realmLevel(Realm realm) {
        Container owner = realm.getContainer();
        return Math.max(1, realmLevel(owner == null ? null : ownRealm(owner), realm));
    }


    private static int realmLevel(Realm from, Realm wanted) {
        if (from == wanted) {
            return 1;
        }
        if (from instanceof CombinedRealm combined) {
            for (Realm nested : combined.getNestedRealms()) {
                int level = realmLevel(nested, wanted);
                if (level > 0) {
                    return level + 1;
                }
            }
        }
        return 0;
    }


    /**
     * Add (replace) one of the sub components that a context holds exactly one of: the manager, the resources, the
     * loader or the cookie processor. A context always has one of each (the defaults are created at context start), so
     * the current instance is replaced by a new instance of the given class. The component class is a server level
     * class and is identified by its class name. The manager, the loader and the resources are only replaced while
     * the context is stopped (400 {@code CONTEXT_RUNNING} otherwise).
     */
    private void addContextComponent(HttpServletResponse response, NodeRef parent, Map<String, Object> body,
            String type) throws Exception {

        if (!(parent.component instanceof Context context)) {
            throw badParent(type);
        }
        // Replacing the session manager (or the class loader) of this
        // web application's own context would destroy the admin session
        // (or the classes of the running application) mid-request.
        if (context == selfContext && ("manager".equals(type) || "loader".equals(type))) {
            throw self();
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        Object component;
        try {
            // These are server level classes: never use the webapp class
            // loader.
            switch (type) {
                case "manager" -> component = create(className, Manager.class);
                case "resources" -> component = create(className, WebResourceRoot.class);
                case "loader" -> component = create(className, Loader.class);
                default -> component = create(className, CookieProcessor.class);
            }
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }

        // The session manager, the class loader and the resources are what a running application runs on, and a
        // context has no way back from replacing them. It destroys the manager it gives up, so when the new one
        // does not start there is nothing to return to, and the application runs on with a destroyed manager until
        // it fails at its next start. A new class loader does not hold the classes of the servlets that are
        // already loaded. They are therefore replaced while the application is stopped, and started with it.
        if (context.getState().isAvailable() && !"cookieProcessor".equals(type)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "CONTEXT_RUNNING", Strings.sm().getString(
                    "manager2.configContextMustBeStopped", displayName(context, "context"), type));
        }
        try {
            switch (type) {
                case "manager" -> context.setManager((Manager) component);
                case "loader" -> context.setLoader((Loader) component);
                case "resources" -> context.setResources((WebResourceRoot) component);
                // The cookie processor has no lifecycle; the context uses it from the moment it is set.
                default -> context.setCookieProcessor((CookieProcessor) component);
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", type, className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    /**
     * Add (replace) the session id generator of a manager. The manager uses it from the moment it is set; on a running
     * manager the old generator is stopped and the new one started.
     */
    private void addSessionIdGenerator(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {

        if (!(parent.component instanceof Manager manager)) {
            throw badParent("sessionIdGenerator");
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", "className"));
        }
        SessionIdGenerator generator;
        try {
            // Session id generators are server level classes: never use
            // the webapp class loader.
            generator = create(className, SessionIdGenerator.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }

        // The Manager interface does not extend Lifecycle; all standard
        // managers do (ManagerBase), so the state is read conditionally.
        boolean running = manager instanceof Lifecycle && ((Lifecycle) manager).getState().isAvailable();
        SessionIdGenerator old = manager.getSessionIdGenerator();
        boolean oldRunning = running && old instanceof Lifecycle && ((Lifecycle) old).getState().isAvailable();
        try {
            if (oldRunning) {
                ((Lifecycle) old).stop();
            }
            manager.setSessionIdGenerator(generator);
            // The manager stamps its jvm route onto the generator at
            // start; mirror that for a live replacement.
            if (manager instanceof ManagerBase managerBase) {
                generator.setJvmRoute(managerBase.getJvmRoute());
            }
            if (running && generator instanceof Lifecycle lifecycle) {
                lifecycle.start();
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            // Best effort rollback: stop the new generator (if it
            // started) and restore the previous one (the setter rejects
            // null, so "none" cannot be restored).
            try {
                if (generator instanceof Lifecycle lifecycle && lifecycle.getState().isAvailable()) {
                    lifecycle.stop();
                }
                if (manager.getSessionIdGenerator() == generator && old != null) {
                    manager.setSessionIdGenerator(old);
                }
                if (oldRunning && old instanceof Lifecycle lifecycle && !lifecycle.getState().isAvailable()) {
                    lifecycle.start();
                }
            } catch (Exception ignored) {
                // Best effort; the failure is already logged.
            }
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", className, rootMessage(e)));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", "sessionIdGenerator", className));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", className));
    }


    /**
     * Add one JNDI entry to a {@code NamingResourcesImpl}. The entry takes effect in the live JNDI environment of the
     * server (the global context) or of the context ({@code java:comp/env}) immediately: the add fires the property
     * change event the {@code NamingContextListener} reacts to.
     * <p>
     * The request body carries the entry fields: {@code name} (the JNDI name), {@code jndiType} (the type of the
     * object) and the type specific fields ({@code auth}, {@code factory}, ...). A nested {@code params} object is
     * applied as the free form string parameters of the entry; for the first party JNDI factories with a closed set of
     * parameters the values are validated against the type the factory parses them as.
     */
    private void addNamingEntry(HttpServletResponse response, NodeRef parent, Map<String, Object> body, String type)
            throws Exception {

        if (!(parent.component instanceof NamingResourcesImpl namingResources)) {
            throw badParent(type);
        }
        // Resource links are only part of a context JNDI environment;
        // they are not parsed from <GlobalNamingResources>.
        if ("resourceLink".equals(type) && namingResources.getContainer() instanceof Server) {
            throw badParent(type);
        }
        String name = string(body.get("name"));
        if (name == null || name.isEmpty()) {
            // The name is what is missing, not the id of a component
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", ""));
        }
        if (findNamingEntry(namingResources, type, name) != null) {
            throw duplicate(name);
        }
        if (namingNameInUse(namingResources, name)) {
            throw new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE",
                    Strings.sm().getString("manager2.configJndiNameTaken", name));
        }
        String jndiType = string(body.get("jndiType"));
        if (jndiType == null || jndiType.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                    Strings.sm().getString("manager2.configJndiTypeRequired", type));
        }

        ResourceBase entry;
        switch (type) {
            case "resource" -> {
                ContextResource resource = new ContextResource();
                resource.setName(name);
                resource.setType(jndiType);
                String auth = string(body.get("auth"));
                if (auth != null) {
                    resource.setAuth(auth);
                }
                resource.setSingleton(bool(body.get("singleton"), true));
                String closeMethod = string(body.get("closeMethod"));
                if (closeMethod != null) {
                    resource.setCloseMethod(closeMethod);
                }
                String lookupName = string(body.get("lookupName"));
                if (lookupName != null) {
                    resource.setLookupName(lookupName);
                }
                String description = string(body.get("description"));
                if (description != null) {
                    resource.setDescription(description);
                }
                entry = resource;
            }
            case "resourceLink" -> {
                ContextResourceLink link = new ContextResourceLink();
                link.setName(name);
                link.setType(jndiType);
                String global = string(body.get("global"));
                if (global == null || global.isEmpty()) {
                    throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                            Strings.sm().getString("manager2.configJndiGlobalRequired"));
                }
                link.setGlobal(global);
                String description = string(body.get("description"));
                if (description != null) {
                    link.setDescription(description);
                }
                entry = link;
            }
            case "resourceEnvRef" -> {
                ContextResourceEnvRef resourceEnvRef = new ContextResourceEnvRef();
                resourceEnvRef.setName(name);
                resourceEnvRef.setType(jndiType);
                resourceEnvRef.setOverride(bool(body.get("override"), true));
                String description = string(body.get("description"));
                if (description != null) {
                    resourceEnvRef.setDescription(description);
                }
                entry = resourceEnvRef;
            }
            case "environment" -> {
                ContextEnvironment environment = new ContextEnvironment();
                environment.setName(name);
                environment.setType(jndiType);
                String value = string(body.get("value"));
                validateEnvironmentValue(name, jndiType, value);
                if (value != null) {
                    environment.setValue(value);
                }
                environment.setOverride(bool(body.get("override"), true));
                String description = string(body.get("description"));
                if (description != null) {
                    environment.setDescription(description);
                }
                entry = environment;
            }
            case "ejb" -> {
                ContextEjb ejb = new ContextEjb();
                ejb.setName(name);
                ejb.setType(jndiType);
                String home = string(body.get("home"));
                if (home != null) {
                    ejb.setHome(home);
                }
                String link = string(body.get("link"));
                if (link != null) {
                    ejb.setLink(link);
                }
                String remote = string(body.get("remote"));
                if (remote != null) {
                    ejb.setRemote(remote);
                }
                String description = string(body.get("description"));
                if (description != null) {
                    ejb.setDescription(description);
                }
                entry = ejb;
            }
            case "localEjb" -> {
                ContextLocalEjb localEjb = new ContextLocalEjb();
                localEjb.setName(name);
                localEjb.setType(jndiType);
                String local = string(body.get("local"));
                if (local != null) {
                    localEjb.setLocal(local);
                }
                String home = string(body.get("home"));
                if (home != null) {
                    localEjb.setHome(home);
                }
                String link = string(body.get("link"));
                if (link != null) {
                    localEjb.setLink(link);
                }
                String description = string(body.get("description"));
                if (description != null) {
                    localEjb.setDescription(description);
                }
                entry = localEjb;
            }
            default -> {
                ContextService service = new ContextService();
                service.setName(name);
                service.setType(jndiType);
                String serviceInterface = string(body.get("interface"));
                if (serviceInterface != null) {
                    service.setInterface(serviceInterface);
                }
                String displayname = string(body.get("displayname"));
                if (displayname != null) {
                    service.setDisplayname(displayname);
                }
                String wsdlfile = string(body.get("wsdlfile"));
                if (wsdlfile != null) {
                    service.setWsdlfile(wsdlfile);
                }
                String description = string(body.get("description"));
                if (description != null) {
                    service.setDescription(description);
                }
                entry = service;
            }
        }

        // The factory: a string parameter of a resource, a first class
        // attribute of a resource link.
        String factory = string(body.get("factory"));
        if (factory != null && !factory.isEmpty()) {
            checkFactoryLoadable(factory);
            if (entry instanceof ContextResourceLink link) {
                link.setFactory(factory);
            } else if (entry instanceof ContextResource) {
                entry.setProperty("factory", factory);
            }
        }
        // The generic string parameters of the entry (the ResourceBase
        // property map). For the types whose factory is one of the first
        // party factories with a closed set of options the values are
        // validated against that set; for the others (and for open set
        // factories) they are stored as-is.
        // The factory that will be used, which for a data source is the one of Tomcat when the request names none:
        // its options were then stored unchecked, to fail when the resource is first asked for.
        applyNamingParams(entry, entry instanceof ContextResource resource ? effectiveFactory(resource) : factory,
                body.get("params"));

        try {
            addNamingEntryTo(namingResources, type, entry);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", name, rootMessage(e)));
        }
        // Tomcat leaves out an entry it does not take without an error, as it does for a name that came into use
        // since the check above.
        if (findNamingEntry(namingResources, type, name) != entry) {
            throw new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE",
                    Strings.sm().getString("manager2.configJndiNameTaken", name));
        }
        log(Strings.sm().getString("manager2.configAuditAdd", type, name));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", name));
    }


    /**
     * Apply the free form string parameters of a new JNDI entry, validating the values against the closed parameter set
     * of the first party factory (the factories parse them at JNDI lookup time, which is too late for a useful error
     * message).
     */
    private void applyNamingParams(ResourceBase entry, String factory, Object params) throws ConfigException {
        if (!(params instanceof Map<?, ?> map) || map.isEmpty()) {
            return;
        }
        List<ExplicitAttribute> options = factoryOptions(factory);
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            String value = string(e.getValue());
            if (value == null) {
                continue;
            }
            if (options != null) {
                for (ExplicitAttribute option : options) {
                    if (option.getName().equals(key)) {
                        validateParamValue(key, value, option.getType());
                        break;
                    }
                }
            }
            entry.setProperty(key, value);
        }
    }


    private static void validateParamValue(String name, String value, String type) throws ConfigException {
        try {
            String trimmed = value.strip();
            switch (type) {
                case "int" -> Integer.parseInt(trimmed);
                case "long" -> Long.parseLong(trimmed);
                case "boolean" -> {
                    String v = trimmed.toLowerCase(Locale.ROOT);
                    if (!"true".equals(v) && !"false".equals(v)) {
                        throw new NumberFormatException(trimmed);
                    }
                }
                default -> {
                    // A string.
                }
            }
        } catch (NumberFormatException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SET_FAILED",
                    Strings.sm().getString("manager2.configSetFailed", name, Strings.sm().getString("manager2.configInvalidType", type)));
        }
    }


    private void checkFactoryLoadable(String factory) throws ConfigException {
        try {
            // The factory is instantiated with the container class
            // loader at JNDI lookup time.
            Class.forName(factory, false, server.getClass().getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configFactoryInvalid", factory));
        }
    }


    private void addConnector(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof StandardService service)) {
            throw badParent("connector");
        }
        String protocol = string(body.get("protocol"));
        if (protocol == null || protocol.isEmpty()) {
            protocol = "HTTP/1.1";
        }
        Integer port = intValue(body.get("port"), -1);
        if (port < 1 || port > 65535) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configInvalidValue", "port"));
        }
        Connector connector = new Connector(protocol);
        connector.setPort(port);
        if (connector.getProtocolHandler() instanceof AbstractAjpProtocol<?> ajp) {
            // Whoever can connect to an AJP connector is believed what it says about the client, its user included.
            // Tomcat does not start one without a secret.
            String secret = string(body.get("secret"));
            if (secret == null || secret.isEmpty()) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                        Strings.sm().getString("manager2.configAjpSecret"));
            }
            ajp.setSecret(secret);
        }
        addChecked(StatusSnapshot.connectorLabel(connector), connector, service, () -> service.addConnector(connector),
                () -> removeConnector(service, connector));
        log(Strings.sm().getString("manager2.configAuditAdd", "connector", protocol + " (port " + port + ")"));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", protocol + " (port " + port + ")"));
    }


    /**
     * Remove a connector from its service for good. The service only stops the connector, and a stopped connector keeps
     * the port it bound when it was initialized: nothing answers there any more, but connections to the port are still
     * accepted and no other connector can use it. The port is released when the connector is destroyed.
     */
    private static void removeConnector(StandardService service, Connector connector) {
        service.removeConnector(connector);
        try {
            connector.destroy();
        } catch (LifecycleException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }


    private void addExecutor(HttpServletResponse response, NodeRef parent, Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof StandardService service)) {
            throw badParent("executor");
        }
        String name = requiredName(body.get("name"));
        for (Executor executor : service.findExecutors()) {
            if (executor.getName().equals(name)) {
                throw duplicate(name);
            }
        }
        StandardThreadExecutor executor = new StandardThreadExecutor();
        executor.setName(name);
        Integer maxThreads = intValue(body.get("maxThreads"), -1);
        if (maxThreads > 0) {
            executor.setMaxThreads(maxThreads);
        }
        Integer minSpare = intValue(body.get("minSpareThreads"), -1);
        if (minSpare >= 0) {
            executor.setMinSpareThreads(minSpare);
        }
        // The thread pool refuses to start when the minimum number of
        // threads exceeds the maximum (the defaults are 25 and 200, so an
        // explicit maxThreads below the default minimum must be rejected).
        if (executor.getMinSpareThreads() > executor.getMaxThreads()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configExecutorInvalid"));
        }
        addChecked(name, executor, service, () -> service.addExecutor(executor),
                () -> service.removeExecutor(executor));
        log(Strings.sm().getString("manager2.configAuditAdd", "executor", name));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", name));
    }


    /**
     * Whether what is changed about the TLS configuration of a connector has to be loaded at once, because nothing
     * loads it later. A connector loads its TLS configuration (the keystores) when it opens its port. It keeps the
     * port while it is stopped, and starting it again loads nothing. A change to a stopped connector would never be
     * used, and a connector that is given its first TLS configuration while it is stopped would start as a TLS
     * connector that has loaded no certificate. So a stopped connector that still has its port is handled like a
     * running one: the change is loaded, and refused when it cannot be.
     */
    private static boolean holdsItsPort(Connector connector) {
        return connector.getState().isAvailable() || connector.getLocalPort() > 0;
    }


    /**
     * Add an SSL host configuration (one TLS virtual host) to a connector. Adding the first SSL host configuration
     * enables TLS on the connector. A running connector is restarted so that the TLS configuration takes effect; when
     * the restart fails (typically because no valid certificate is configured) the change is rolled back and the
     * connector is left running as it was.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private void addSslHostConfig(HttpServletRequest request, HttpServletResponse response, NodeRef parent,
            Map<String, Object> body) throws Exception {

        if (!(parent.component instanceof Connector connector)) {
            throw badParent("sslHostConfig");
        }
        AbstractHttp11Protocol http11 = sslProtocolHandler(connector);
        if (http11 == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "BAD_PARENT",
                    Strings.sm().getString("manager2.configSslUnsupported", connector.getProtocolHandlerClassName()));
        }
        if (isSelfConnector(connector, request)) {
            throw self();
        }
        String hostName = string(body.get("hostName"));
        if (hostName == null || hostName.isEmpty()) {
            // The default host configuration name ("_default_") is not
            // exposed by a public constant.
            hostName = "_default_";
        }
        if (!TLS_HOST_NAME.matcher(hostName).matches()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", hostName));
        }
        String hostNameLower = hostName.toLowerCase(Locale.ENGLISH);
        SSLHostConfig[] existing = connector.findSslHostConfigs();
        if (existing != null) {
            for (SSLHostConfig hostConfig : existing) {
                if (hostConfig.getHostName().equals(hostNameLower)) {
                    throw duplicate(hostNameLower);
                }
            }
        }

        boolean wasSslEnabled = http11.isSSLEnabled();
        boolean wasRunning = holdsItsPort(connector);

        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setHostName(hostNameLower);
        // An optional initial certificate. On a running connector that
        // is not TLS enabled yet it is required: a connector without
        // any certificate cannot complete a single TLS handshake.
        boolean certificateProvided = body.get("certificate") instanceof Map;
        if (wasRunning && !wasSslEnabled && !certificateProvided) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configSslCertificateRequired"));
        }
        if (certificateProvided) {
            SSLHostConfigCertificate certificate = buildCertificate(sslHostConfig,
                    (Map<String, Object>) body.get("certificate"));
            try {
                sslHostConfig.addCertificate(certificate);
            } catch (IllegalArgumentException e) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                        Strings.sm().getString("manager2.configInvalidValue", "certificate"));
            }
        }

        try {
            TlsConnectors.checkKeys(connector, sslHostConfig);
            connector.addSslHostConfig(sslHostConfig);
        } catch (IllegalArgumentException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", hostNameLower, rootMessage(e)));
        }

        if (wasRunning && !wasSslEnabled) {
            // The endpoint is already bound, so its TLS configuration
            // (SSL implementation and the SSL contexts, which is where
            // the keystores are loaded) is initialized here instead of
            // at bind time. This validates the new TLS configuration
            // without interrupting the connector: from this point on,
            // new connections are served over TLS.
            try {
                endpointOf(connector).initialiseSsl();
            } catch (Exception e) {
                // TLS is switched off first: the endpoint refuses to
                // remove its default host configuration while it is
                // still serving TLS.
                http11.setSSLEnabled(false);
                try {
                    endpointOf(connector).removeSslHostConfig(hostNameLower);
                } catch (Exception e2) {
                    log(Strings.sm().getString("manager2.configRollbackFailed", hostNameLower, rootMessage(e2)), e2);
                }
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                        Strings.sm().getString("manager2.configAddFailed", hostNameLower, rootMessage(e)));
            }
        }

        log(Strings.sm().getString("manager2.configAuditAdd", "sslHostConfig", hostNameLower));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", hostNameLower));
    }


    /**
     * Add an upgrade protocol (e.g. the HTTP/2 one) to a connector through {@code AbstractHttp11Protocol
     * .addUpgradeProtocol}. A connector reads its upgrade protocols once, when it is initialised, which is when Tomcat
     * starts: the new instance is used from the next start of Tomcat. Stopping and starting the connector does not
     * initialise it again, and no live activation is attempted. The answer says so.
     */
    private void addUpgradeProtocol(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {

        if (!(parent.component instanceof Connector connector)) {
            throw badParent("upgradeProtocol");
        }
        if (http11ProtocolHandler(connector) == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "BAD_PARENT",
                    Strings.sm().getString("manager2.configUpgradeUnsupported", connector.getProtocolHandlerClassName()));
        }
        String className = string(body.get("className"));
        if (className == null || className.isEmpty()) {
            // The only UpgradeProtocol shipped with Tomcat is the HTTP/2 one.
            className = "org.apache.coyote.http2.Http2Protocol";
        }
        UpgradeProtocol upgradeProtocol;
        try {
            // Upgrade protocols are server level classes: never use the webapp
            // class loader.
            upgradeProtocol = create(className, UpgradeProtocol.class);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CLASS",
                    Strings.sm().getString("manager2.configInvalidClass", className));
        }
        // The protocol handler keeps the protocols in a plain list without
        // checking for duplicates; a second protocol with the same name would
        // be silently shadowed when the connector is next initialised, so
        // reject it here.
        String label = upgradeProtocolLabel(upgradeProtocol);
        for (UpgradeProtocol existing : connector.findUpgradeProtocols()) {
            if (label.equals(upgradeProtocolLabel(existing))) {
                throw duplicate(label);
            }
        }
        connector.addUpgradeProtocol(upgradeProtocol);
        log(Strings.sm().getString("manager2.configAuditAdd", "upgradeProtocol", label));
        Api.ok(response, Strings.sm().getString("manager2.configUpgradeProtocolAdded", label));
    }


    /**
     * Add a certificate configuration to an SSL host configuration. On a running, TLS enabled connector the new
     * certificate is applied at once (the SSL context of the virtual host is re-created, which also validates the
     * keystore); when that fails the certificate is rolled back.
     */
    @SuppressWarnings("rawtypes")
    private void addCertificate(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {

        if (!(parent.component instanceof SSLHostConfig sslHostConfig)) {
            throw badParent("certificate");
        }
        // Here the "type" of the request is the type of the certificate (RSA, EC, ...). A request that says
        // "certificate" there, as one says "preSharedKey" for the other kind of child, names no such type: it asks
        // for a certificate of the default type. It was read as a type of certificate, which it is not, and the
        // page sends exactly this when the type is left as it is.
        Map<String, Object> fields = body;
        if ("certificate".equals(string(body.get("type")))) {
            fields = new LinkedHashMap<>(body);
            fields.remove("type");
        }
        SSLHostConfigCertificate certificate = buildCertificate(sslHostConfig, fields);
        try {
            sslHostConfig.addCertificate(certificate);
        } catch (IllegalArgumentException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                    Strings.sm().getString("manager2.configAddFailed", certificateLabel(certificate), rootMessage(e)));
        }

        Connector connector = connectorOfSsl(sslHostConfig);
        AbstractHttp11Protocol http11 = (connector != null) ? sslProtocolHandler(connector) : null;
        if (connector != null && holdsItsPort(connector) && http11 != null && http11.isSSLEnabled()) {
            try {
                TlsConnectors.checkKeys(connector, sslHostConfig);
                endpointOf(connector).reloadSslHostConfig(sslHostConfig.getHostName());
            } catch (Exception e) {
                sslHostConfig.getCertificates().remove(certificate);
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                        Strings.sm().getString("manager2.configAddFailed", certificateLabel(certificate), rootMessage(e)));
            }
        }

        log(Strings.sm().getString("manager2.configAuditAdd", "certificate", certificateLabel(certificate)));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", certificateLabel(certificate)));
    }


    /**
     * Build a (not yet registered) certificate configuration from a JSON object. The same builder is used for the
     * certificate of a new SSL host configuration and for standalone certificates.
     */
    private static SSLHostConfigCertificate buildCertificate(SSLHostConfig sslHostConfig, Map<String, Object> body)
            throws ConfigException {
        String typeName = string(body.get("type"));
        SSLHostConfigCertificate.Type type;
        if (typeName == null || typeName.isEmpty()) {
            type = SSLHostConfigCertificate.Type.UNDEFINED;
        } else {
            try {
                type = SSLHostConfigCertificate.Type.valueOf(typeName.strip().toUpperCase(Locale.ENGLISH));
            } catch (IllegalArgumentException e) {
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                        Strings.sm().getString("manager2.configInvalidName", typeName));
            }
        }
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, type);
        setIfPresent(certificate, "certificateKeystoreFile", body);
        setIfPresent(certificate, "certificateKeystorePassword", body);
        setIfPresent(certificate, "certificateKeystorePasswordFile", body);
        setIfPresent(certificate, "certificateKeystoreType", body);
        setIfPresent(certificate, "certificateKeystoreProvider", body);
        setIfPresent(certificate, "certificateKeyAlias", body);
        setIfPresent(certificate, "certificateKeyPassword", body);
        setIfPresent(certificate, "certificateKeyPasswordFile", body);
        setIfPresent(certificate, "certificateFile", body);
        setIfPresent(certificate, "certificateChainFile", body);
        setIfPresent(certificate, "certificateKeyFile", body);
        return certificate;
    }


    /**
     * Add a pre-shared key configuration to an SSL host configuration. On a running, TLS enabled connector the new key
     * is applied at once (the SSL context of the virtual host is re-created, which with an OpenSSL based connector also
     * validates the key set); when that fails the key is rolled back.
     */
    private void addPreSharedKey(HttpServletResponse response, NodeRef parent, Map<String, Object> body)
            throws Exception {

        if (!(parent.component instanceof SSLHostConfig sslHostConfig)) {
            throw badParent("preSharedKey");
        }
        SSLHostConfigPreSharedKey preSharedKey = buildPreSharedKey(sslHostConfig, body);
        String label = preSharedKeyLabel(preSharedKey);
        // The pre-shared keys are selected by identity; a second key with
        // the same identity would be silently shadowed (and, with an
        // OpenSSL based connector, make the SSL context creation fail), so
        // reject it here.
        for (SSLHostConfigPreSharedKey existing : sslHostConfig.getPreSharedKeys()) {
            if (label.equals(preSharedKeyLabel(existing))) {
                throw duplicate(label);
            }
        }
        sslHostConfig.addPreSharedKey(preSharedKey);

        Connector connector = connectorOfSsl(sslHostConfig);
        AbstractHttp11Protocol<?> http11 = (connector != null) ? sslProtocolHandler(connector) : null;
        if (connector != null && holdsItsPort(connector) && http11 != null && http11.isSSLEnabled()) {
            try {
                endpointOf(connector).reloadSslHostConfig(sslHostConfig.getHostName());
            } catch (Exception e) {
                sslHostConfig.getPreSharedKeys().remove(preSharedKey);
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "ADD_FAILED",
                        Strings.sm().getString("manager2.configAddFailed", label, rootMessage(e)));
            }
        }

        log(Strings.sm().getString("manager2.configAuditAdd", "preSharedKey", label));
        Api.ok(response, Strings.sm().getString("manager2.configAdded", label));
    }


    /**
     * Build a (not yet registered) pre-shared key configuration from a JSON object. The identity (the name a client
     * presents to select the key) and the hexadecimal key are required; the message digest is optional (SHA256, the
     * default of the configuration class, or SHA384).
     */
    private static SSLHostConfigPreSharedKey buildPreSharedKey(SSLHostConfig sslHostConfig, Map<String, Object> body)
            throws ConfigException {

        String identity = string(body.get("identity"));
        if (identity == null || identity.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                    Strings.sm().getString("manager2.configPskIdentityRequired"));
        }
        String key = string(body.get("key"));
        if (key == null || key.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                    Strings.sm().getString("manager2.configPskKeyRequired"));
        }
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(sslHostConfig);
        preSharedKey.setIdentity(identity);
        setIfPresent(preSharedKey, "key", body);
        setIfPresent(preSharedKey, "digest", body);
        return preSharedKey;
    }


    /**
     * Call one string setter on the target when the body carries a non-empty value for the property.
     */
    private static void setIfPresent(Object target, String name, Map<String, Object> body) throws ConfigException {
        Object value = body.get(name);
        if (value == null) {
            return;
        }
        String s = String.valueOf(value);
        if (s.isEmpty()) {
            return;
        }
        try {
            target.getClass().getMethod("set" + capitalize(name), String.class).invoke(target, s);
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                    Strings.sm().getString("manager2.configInvalidValue", name));
        }
    }


    /**
     * The protocol handler of the connector when it is the HTTP/1.1 variant, otherwise {@code null} (for example an AJP
     * connector).
     */
    @SuppressWarnings("rawtypes")
    private static AbstractHttp11Protocol http11ProtocolHandler(Connector connector) {
        if (connector.getProtocolHandler() instanceof AbstractHttp11Protocol http11) {
            return http11;
        }
        return null;
    }


    /**
     * The protocol handler of the connector when it is the HTTP/1.1 variant that supports TLS, otherwise {@code null}
     * (for example an AJP connector).
     */
    @SuppressWarnings("rawtypes")
    private static AbstractHttp11Protocol sslProtocolHandler(Connector connector) {
        return http11ProtocolHandler(connector);
    }


    /**
     * Whether the connector's protocol handler has TLS enabled.
     */
    @SuppressWarnings("rawtypes")
    private static boolean isSslEnabled(Connector connector) {
        AbstractHttp11Protocol http11 = sslProtocolHandler(connector);
        return http11 != null && http11.isSSLEnabled();
    }


    /**
     * The connector that owns the given SSL host configuration, or {@code null} when it is not attached to any
     * connector.
     */
    private Connector connectorOfSsl(SSLHostConfig sslHostConfig) {
        for (Service service : server.findServices()) {
            for (Connector connector : service.findConnectors()) {
                SSLHostConfig[] hostConfigs = connector.findSslHostConfigs();
                if (hostConfigs == null) {
                    continue;
                }
                for (SSLHostConfig candidate : hostConfigs) {
                    if (candidate == sslHostConfig) {
                        return connector;
                    }
                }
            }
        }
        return null;
    }


    /**
     * The endpoint of the connector's protocol handler. The endpoint (and with it the SSL host configuration operations
     * that are not on the {@code ProtocolHandler} interface, such as {@code removeSslHostConfig} and
     * {@code reloadSslHostConfig}) is only reachable through the protected accessor of {@code AbstractProtocol}, so it
     * is invoked reflectively.
     */
    private AbstractEndpoint<?, ?> endpointOf(Connector connector) throws ConfigException {
        try {
            Method m = AbstractProtocol.class.getDeclaredMethod("getEndpoint");
            m.setAccessible(true);
            return (AbstractEndpoint<?, ?>) m.invoke(connector.getProtocolHandler());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SERVER_UNAVAILABLE",
                    Strings.sm().getString("manager2.configServerUnavailable"));
        }
    }


    /**
     * Whether the connector is the one the request arrived on: stopping it, or changing its TLS configuration, cuts
     * the connection the answer has to travel back on. The other connectors of the service are not in the way of this
     * request. When the connector of the request cannot be told, every connector of the service that leads to this web
     * application counts.
     */
    private boolean isSelfConnector(Connector connector, HttpServletRequest request) {
        Service service = connector.getService();
        if (service == null || service.getContainer() == null || selfHost.getParent() != service.getContainer()) {
            return false;
        }
        Connector serving = servingConnector(request);
        return serving == null || serving == connector;
    }


    /**
     * The connector the request arrived on, or {@code null} when it cannot be told. It is one of the connectors of the
     * service that leads to this web application, and it listens on the port, and on the address, that the request
     * was received on.
     */
    private Connector servingConnector(HttpServletRequest request) {
        if (!(selfHost.getParent() instanceof Engine engine) || engine.getService() == null) {
            return null;
        }
        Connector serving = null;
        for (Connector connector : engine.getService().findConnectors()) {
            if (listensOn(connector, request)) {
                if (serving != null) {
                    return null;
                }
                serving = connector;
            }
        }
        return serving;
    }


    private static boolean listensOn(Connector connector, HttpServletRequest request) {
        if (!connector.getState().isAvailable() || connector.getLocalPort() != request.getLocalPort()) {
            return false;
        }
        // Two connectors can share a port when each is bound to an address of its own.
        if (!(connector.getProperty("address") instanceof InetAddress bound) || bound.isAnyLocalAddress()) {
            return true;
        }
        try {
            return bound.equals(InetAddress.getByName(request.getLocalAddr()));
        } catch (UnknownHostException e) {
            return true;
        }
    }


    @SuppressWarnings("rawtypes")
    private void removeChild(HttpServletRequest request, HttpServletResponse response, Map<String, Object> body)
            throws Exception {

        String id = string(body.get("id"));
        Audit.detail("id", id);
        if (id == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }
        NodeRef ref = resolve(id);
        requireSame(ref, body.get("ref"));

        // Guards against removing the components that host this web
        // application (the session would be destroyed mid-request). An
        // alias is excluded: it is not a container, so removing one cannot
        // change where this web application is deployed, even on the
        // manager's own host.
        if (!"alias".equals(ref.type) && ref.component == selfContext) {
            throw self();
        }
        if (!"alias".equals(ref.type) && ref.component == selfHost) {
            throw self();
        }
        // The last service cannot be removed. Checked before the service
        // self-host check: with a single service both apply and the
        // structural invariant is the more informative answer.
        if (ref.type.equals("service") && server.findServices().length <= 1) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "LAST_SERVICE",
                    Strings.sm().getString("manager2.configLastService"));
        }
        if (ref.type.equals("service") && containsSelf((StandardService) ref.component)) {
            throw self();
        }
        if (ref.type.equals("engine") && ref.component == selfHost.getParent()) {
            throw self();
        }
        // A removal stops the component first, so what a stop is refused for is refused here as well: the connector
        // the request arrived on, a thread pool that connector shares, and the servlets of this web application.
        if (Set.of("connector", "executor", "wrapper").contains(ref.type) && affectsSelf(ref, request)) {
            throw self();
        }
        // The listeners that Tomcat installs itself are part of how their component works: the one that configures
        // a web application, the one that deploys the applications of a host, the one that keeps the request
        // mapping up to date. Without them the component fails, or goes unnoticed, at its next start.
        if (ref.type.equals("listener") && isInternalListener(ref.parent, (LifecycleListener) ref.component)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REQUIRED_COMPONENT",
                    Strings.sm().getString("manager2.configInternalListener",
                            displayName(ref.component, ref.type)));
        }

        if (ref.type.equals("valve") && isBasicValve(ref)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "BASIC_COMPONENT",
                    Strings.sm().getString("manager2.configBasicValve"));
        }
        // The authenticator of a context is installed by the container from the login configuration of the web
        // application and is the only component that enforces its security constraints. Without it every
        // protected resource of the application is open to anyone: for this web application, the whole API.
        if (ref.type.equals("valve") && ref.component instanceof Authenticator) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REQUIRED_COMPONENT",
                    Strings.sm().getString("manager2.configAuthenticatorValve"));
        }
        // The sub components a context holds exactly one of (and the
        // manager's session id generator) are required: they cannot be
        // removed, only replaced.
        if (Set.of("manager", "resources", "loader", "cookieProcessor", "sessionIdGenerator").contains(ref.type)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REQUIRED_COMPONENT",
                    Strings.sm().getString("manager2.configRequiredComponent", ref.type));
        }
        // The JNDI naming resources of the server and of a context are
        // always present and required: they cannot be removed.
        if (ref.type.equals("namingResources")) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REQUIRED_COMPONENT",
                    Strings.sm().getString("manager2.configRequiredNamingResources"));
        }
        // Cluster valves and channel interceptors are repeatable sub
        // components that have no removal API on a running cluster; only
        // the cluster itself and its single-valued sub components can be
        // detached.
        if (ref.type.equals("clusterValve") || ref.type.equals("interceptor")) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REMOVE_NOT_SUPPORTED",
                    Strings.sm().getString("manager2.configRemoveNotSupported", ref.type));
        }
        // The single-valued parts of a cluster are taken out by a setter, which leaves a running cluster with
        // nothing where it expects one.
        requireStoppedCluster(id, ref.type);
        // A service has one engine and does not work without it: its connectors fail at every request, it is saved
        // without an Engine element, and there is nothing that gives it an engine again. (An engine without hosts
        // could be taken out.) What can be removed is the service.
        if (ref.type.equals("engine")) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REQUIRED_COMPONENT",
                    Strings.sm().getString("manager2.configRequiredEngine"));
        }
        // A directly attached realm can only be removed when the container
        // falls back to a parent realm afterwards; otherwise the container
        // (and everything below it) would have no realm at all.
        if (ref.type.equals("realm") && ref.parent instanceof Container container && fallbackRealm(container) == null) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "LAST_REALM",
                    Strings.sm().getString("manager2.configLastRealm"));
        }
        // A combined realm knows no user itself: it asks its sub realms. Without one it authenticates nobody and
        // grants no role, so everything it protects is closed from the next request on, also to the user who
        // removed the sub realm. A replacement is added first.
        if (ref.type.equals("realm") && ref.parent instanceof CombinedRealm combined &&
                combined.getNestedRealms().length <= 1) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "LAST_REALM",
                    Strings.sm().getString("manager2.configLastSubRealm"));
        }

        // What is removed is named, at every removal: the request repeats the name that the tree shows for the node,
        // or its type where it has none (a listener of a class without a name). Many parts are found by their
        // position, and a position is another part after one before it has gone. (An alias, a listener, a
        // certificate, a pre-shared key and the parts of a cluster were removed without the name.)
        String label = ref.aliasValue != null ? ref.aliasValue : displayName(ref.component, ref.type);
        String expected = label.isEmpty() ? ref.type : label;
        if (!expected.equals(string(body.get("confirm")))) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "CONFIRM_REQUIRED",
                    Strings.sm().getString("manager2.configConfirmRequired", expected));
        }

        if ("sslHostConfig".equals(ref.type)) {
            removeSslHostConfig(request, response, ref, label);
            return;
        }
        if ("certificate".equals(ref.type)) {
            removeCertificate(response, ref);
            return;
        }
        if ("preSharedKey".equals(ref.type)) {
            removePreSharedKey(response, ref);
            return;
        }

        try {
            switch (ref.type) {
                case "host" -> ((Container) ref.parent).removeChild((Host) ref.component);
                case "context" -> ((Container) ref.parent).removeChild((Context) ref.component);
                case "wrapper" -> removeWrapper((Context) ref.parent, (Wrapper) ref.component);
                case "valve" -> ((Container) ref.parent).getPipeline().removeValve((Valve) ref.component);
                case "connector" -> removeConnector((StandardService) ref.parent, (Connector) ref.component);
                case "executor" -> ((StandardService) ref.parent).removeExecutor((Executor) ref.component);
                case "alias" -> removeAlias((Host) ref.parent, ref.aliasValue);
                case "listener" ->
                        ((LifecycleBase) ref.parent).removeLifecycleListener((LifecycleListener) ref.component);
                case "upgradeProtocol" -> {
                    AbstractHttp11Protocol http11 = http11ProtocolHandler((Connector) ref.parent);
                    if (http11 == null) {
                        throw notFound();
                    }
                    http11.removeUpgradeProtocol((UpgradeProtocol) ref.component);
                }
                case "realm" -> removeRealm((Realm) ref.component, ref.parent);
                case "service" -> {
                    // The server only stops the service. Its connectors keep their ports until they are destroyed,
                    // which happens when the service is.
                    Service service = (Service) ref.component;
                    server.removeService(service);
                    service.destroy();
                }
                case "resource" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "resource",
                        ((ResourceBase) ref.component).getName());
                case "resourceLink" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "resourceLink",
                        ((ResourceBase) ref.component).getName());
                case "resourceEnvRef" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "resourceEnvRef",
                        ((ResourceBase) ref.component).getName());
                case "environment" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "environment",
                        ((ResourceBase) ref.component).getName());
                case "ejb" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "ejb",
                        ((ResourceBase) ref.component).getName());
                case "localEjb" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "localEjb",
                        ((ResourceBase) ref.component).getName());
                case "serviceRef" -> removeNamingEntry((NamingResourcesImpl) ref.parent, "serviceRef",
                        ((ResourceBase) ref.component).getName());
                case "cluster" -> ((Container) ref.parent).setCluster(null);
                case "channel" -> ((CatalinaCluster) ref.parent).setChannel(null);
                case "membership" -> ((ManagedChannel) ref.parent).setMembershipService(null);
                case "sender" -> ((ManagedChannel) ref.parent).setChannelSender(null);
                case "receiver" -> ((ManagedChannel) ref.parent).setChannelReceiver(null);
                case "deployer" -> ((CatalinaCluster) ref.parent).setClusterDeployer(null);
                case "clusterManager" -> ((SimpleTcpCluster) ref.parent).setManagerTemplate(null);
                case "transport" -> ((ReplicationTransmitter) ref.parent).setTransport(null);
                case "clusterListener" ->
                        ((CatalinaCluster) ref.parent).removeClusterListener((ClusterListener) ref.component);
                case "member" -> removeClusterMember(ref);
                default -> throw notFound();
            }
        } catch (ConfigException e) {
            throw e;
        } catch (Exception e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REMOVE_FAILED",
                    Strings.sm().getString("manager2.configRemoveFailed",
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }

        log(Strings.sm().getString("manager2.configAuditRemove", ref.type, label));
        // A connector reads its upgrade protocols when Tomcat starts and goes on using what it read.
        Api.ok(response, Strings.sm().getString(
                "upgradeProtocol".equals(ref.type) ? "manager2.configUpgradeProtocolRemoved" : "manager2.configRemoved",
                label));
    }


    /**
     * Remove a static member (the local member or a static member) from a static membership service or interceptor.
     */
    private void removeClusterMember(NodeRef ref) {
        Member member = (Member) ref.component;
        if (ref.parent instanceof StaticMembershipService sms) {
            if (sms.getLocalMember(false) == member) {
                sms.setLocalMember(null);
            } else {
                sms.removeStaticMember((StaticMember) member);
            }
        } else if (ref.parent instanceof StaticMembershipInterceptor smi) {
            if (smi.getLocalMember(false) == member) {
                smi.setLocalMember(null);
            } else {
                smi.removeStaticMember(member);
            }
        }
    }


    /**
     * Remove a realm. A directly attached realm is detached from its container (the container then falls back to the
     * parent realm) and a sub realm is removed from its combined realm and stopped. The caller has checked that a
     * realm is left afterwards: for the container, and inside the combined realm.
     */
    private static void removeRealm(Realm realm, Object parent) throws Exception {
        if (parent instanceof CombinedRealm combined) {
            if (!combined.removeRealm(realm)) {
                throw notFound();
            }
            if (realm instanceof Lifecycle lifecycle && lifecycle.getState().isAvailable()) {
                lifecycle.stop();
            }
        } else if (parent instanceof Container container) {
            // Detach: the container falls back to the parent realm.
            container.setRealm(null);
        } else {
            throw notFound();
        }
    }


    /**
     * Remove an SSL host configuration from its connector. When this disables TLS on the connector (no configurations
     * left) and the connector is running, it is restarted so that it serves plain HTTP again, with a rollback that
     * restores the configuration.
     */
    @SuppressWarnings("rawtypes")
    private void removeSslHostConfig(HttpServletRequest request, HttpServletResponse response, NodeRef ref,
            String label) throws Exception {

        if (!(ref.component instanceof SSLHostConfig sslHostConfig) || !(ref.parent instanceof Connector connector)) {
            throw notFound();
        }
        if (isSelfConnector(connector, request)) {
            throw self();
        }
        AbstractHttp11Protocol http11 = sslProtocolHandler(connector);
        boolean sslEnabled = isSslEnabled(connector);
        boolean running = holdsItsPort(connector);
        int remaining = (connector.findSslHostConfigs() == null) ? 0 : connector.findSslHostConfigs().length - 1;
        if (sslEnabled && running && remaining > 0 &&
                sslHostConfig.getHostName().equalsIgnoreCase(endpointOf(connector).getDefaultSSLHostConfigName())) {
            // The default host configuration is the fallback for
            // handshakes without a matching SNI name; it cannot be
            // removed from a running, TLS enabled connector while other
            // configurations remain.
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SSL_DEFAULT",
                    Strings.sm().getString("manager2.configSslDefault"));
        }

        boolean disablesSsl = sslEnabled && remaining == 0;
        if (disablesSsl) {
            // TLS is disabled for this connector from now on. The flag
            // is switched off before the removal because the endpoint
            // refuses to remove its default host configuration while it
            // is still serving TLS.
            http11.setSSLEnabled(false);
        }
        try {
            endpointOf(connector).removeSslHostConfig(sslHostConfig.getHostName());
        } catch (IllegalArgumentException e) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REMOVE_FAILED",
                    Strings.sm().getString("manager2.configRemoveFailed", rootMessage(e)));
        }
        // When the removal disabled TLS no further action is needed: the
        // endpoint decides per accepted connection whether it is TLS, so
        // new connections are served over plain HTTP from this point on
        // (in-flight TLS connections complete normally).

        log(Strings.sm().getString("manager2.configAuditRemove", ref.type, label));
        Api.ok(response, Strings.sm().getString("manager2.configRemoved", label));
    }


    /**
     * Remove a certificate configuration from its SSL host configuration. On a running, TLS enabled connector the
     * change is applied at once (the SSL context of the virtual host is re-created) and rolled back when the remaining
     * configuration does not validate. The last certificate of such a connector cannot be removed: the connector would
     * no longer be able to start.
     */
    private void removeCertificate(HttpServletResponse response, NodeRef ref) throws Exception {

        if (!(ref.component instanceof SSLHostConfigCertificate certificate) ||
                !(ref.parent instanceof SSLHostConfig sslHostConfig)) {
            throw notFound();
        }
        Connector connector = connectorOfSsl(sslHostConfig);
        boolean live = connector != null && holdsItsPort(connector) && isSslEnabled(connector);
        if (live && sslHostConfig.getCertificates().size() <= 1) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SSL_LAST_CERTIFICATE",
                    Strings.sm().getString("manager2.configSslLastCertificate",
                            StatusSnapshot.connectorLabel(connector)));
        }

        Set<SSLHostConfigCertificate> certificates = sslHostConfig.getCertificates();
        certificates.remove(certificate);
        if (live) {
            try {
                endpointOf(connector).reloadSslHostConfig(sslHostConfig.getHostName());
            } catch (Exception e) {
                certificates.add(certificate);
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REMOVE_FAILED",
                        Strings.sm().getString("manager2.configRemoveFailed", rootMessage(e)));
            }
        }

        String label = displayName(certificate, "certificate");
        log(Strings.sm().getString("manager2.configAuditRemove", "certificate", label));
        Api.ok(response, Strings.sm().getString("manager2.configRemoved", label));
    }


    /**
     * Remove a pre-shared key configuration from its SSL host configuration. Unlike a certificate a pre-shared key is
     * never required (a key-less host configuration is a valid, if unusual, TLS configuration), so removing the last
     * one is allowed. On a running, TLS enabled connector the change is applied at once (the SSL context of the virtual
     * host is re-created) and rolled back when the remaining configuration does not validate.
     */
    private void removePreSharedKey(HttpServletResponse response, NodeRef ref) throws Exception {

        if (!(ref.component instanceof SSLHostConfigPreSharedKey preSharedKey) ||
                !(ref.parent instanceof SSLHostConfig sslHostConfig)) {
            throw notFound();
        }
        Connector connector = connectorOfSsl(sslHostConfig);
        boolean live = connector != null && holdsItsPort(connector) && isSslEnabled(connector);

        Set<SSLHostConfigPreSharedKey> preSharedKeys = sslHostConfig.getPreSharedKeys();
        preSharedKeys.remove(preSharedKey);
        if (live) {
            try {
                endpointOf(connector).reloadSslHostConfig(sslHostConfig.getHostName());
            } catch (Exception e) {
                preSharedKeys.add(preSharedKey);
                throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "REMOVE_FAILED",
                        Strings.sm().getString("manager2.configRemoveFailed", rootMessage(e)));
            }
        }

        String label = displayName(preSharedKey, "preSharedKey");
        log(Strings.sm().getString("manager2.configAuditRemove", "preSharedKey", label));
        Api.ok(response, Strings.sm().getString("manager2.configRemoved", label));
    }


    /**
     * Whether the service is the one that leads to this web application: its engine is the engine of the host that
     * deploys it. Another service whose engine has a host of the same name is not.
     */
    private boolean containsSelf(StandardService service) {
        return service.getContainer() != null && service.getContainer() == selfHost.getParent();
    }


    /**
     * Whether the executor is the thread pool of the connector the request arrived on. A connector without a shared
     * executor has a pool of its own, which is not a component of the tree.
     */
    private boolean runsSelfConnector(Executor executor, HttpServletRequest request) {
        if (!(selfHost.getParent() instanceof Engine engine) || engine.getService() == null) {
            return false;
        }
        for (Connector connector : engine.getService().findConnectors()) {
            if (isSelfConnector(connector, request) && connector.getProtocolHandler() != null &&
                    connector.getProtocolHandler().getExecutor() == executor) {
                return true;
            }
        }
        return false;
    }


    /**
     * Whether a lifecycle listener was installed by Tomcat itself and not by the configuration. The writer of the
     * configuration files knows these listeners: it never writes them, because Tomcat installs them again at the next
     * start. The listener that guards against thread local leaks is one of them below the server, where it is
     * configured: it adds itself to every context.
     */
    private boolean isInternalListener(Object parent, LifecycleListener listener) {
        if (parent instanceof Context && listener instanceof ThreadLocalLeakPreventionListener) {
            return true;
        }
        StoreDescription description = listenersOfStoreConfig;
        if (description == null) {
            try {
                StoreLoader loader = new StoreLoader();
                loader.load(null);
                description = loader.getRegistry().findDescription(LifecycleListener.class);
            } catch (Exception e) {
                log(Strings.sm().getString("manager2.error.config"), e);
            }
            if (description == null) {
                return false;
            }
            listenersOfStoreConfig = description;
        }
        return description.isTransientChild(listener.getClass().getName());
    }


    /**
     * What the writer of the configuration files knows about listeners. It is read from a file, and asked for every
     * listener of the tree.
     */
    private volatile StoreDescription listenersOfStoreConfig;


    private boolean isBasicValve(NodeRef ref) {
        // The basic valve of a container does the work of the container (a host passes the request on to the
        // context with it) and cannot be removed. The pipeline runs it last, after the valves that were added to
        // the container, so it is not found by position: the pipeline is asked.
        return ref.parent instanceof Container container && container.getPipeline().getBasic() == ref.component;
    }


    private static ConfigException self() {
        return new ConfigException(HttpServletResponse.SC_FORBIDDEN, "SELF_COMPONENT",
                Strings.sm().getString("manager2.configSelfComponent"));
    }


    private static ConfigException duplicate(String name) {
        return new ConfigException(HttpServletResponse.SC_CONFLICT, "DUPLICATE",
                Strings.sm().getString("manager2.configDuplicate", name));
    }


    private static ConfigException badParent(String type) {
        return new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "BAD_PARENT",
                Strings.sm().getString("manager2.configParentInvalid", type));
    }


    // -------------------------------------------------------- Lifecycle ops


    /**
     * Start, stop or restart one component of the server tree.
     * <p>
     * A {@code start} or {@code stop} of a component that would interrupt access to this web application itself (see
     * {@link #affectsSelf(NodeRef)}) is refused (403 {@code SELF_COMPONENT}): the request would lose its way back. A
     * {@code restart} (a stop, when the component is running, followed by a start) remains possible for those
     * components: the client's connection may be interrupted during the operation, but the component is running again
     * at the end and the client reconnects (re-logging in when the admin session was reset by the restart).
     * <p>
     * A part that is started and stopped by the component it belongs to offers none of the three operations (400
     * {@code DEPENDENT_COMPONENT}, see {@link #DEPENDENT_LIFECYCLE_TYPES}): that component is restarted instead.
     * <p>
     * The server itself offers none of the three operations (400 {@code SERVER_COMPONENT}). It cannot be restarted from
     * inside: stopping the server is what the thread that keeps a standalone Tomcat alive waits for. That thread then
     * removes the shutdown hook and returns, and the process ends instead of coming back. If something else keeps the
     * process alive, Tomcat comes back without its shutdown hook and without the listener on its shutdown port.
     */
    private void lifecycle(HttpServletRequest request, HttpServletResponse response, Map<String, Object> body)
            throws Exception {

        String id = string(body.get("id"));
        String op = string(body.get("op"));
        Audit.detail("id", id);
        Audit.detail("op", op);
        if (id == null || op == null || op.isEmpty()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_ID",
                    Strings.sm().getString("manager2.configInvalidId"));
        }
        boolean start = "start".equals(op);
        boolean stop = "stop".equals(op);
        boolean restart = "restart".equals(op);
        if (!start && !stop && !restart) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_OP",
                    Strings.sm().getString("manager2.configInvalidOp", op));
        }

        NodeRef ref = resolve(id);
        requireSame(ref, body.get("ref"));
        if ("server".equals(ref.type)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "SERVER_COMPONENT",
                    Strings.sm().getString("manager2.configServerComponent"));
        }
        String label = ref.aliasValue != null ? ref.aliasValue : displayName(ref.component, ref.type);
        if (!(ref.component instanceof Lifecycle lifecycle)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "NOT_A_LIFECYCLE",
                    Strings.sm().getString("manager2.configNotALifecycle", label));
        }
        if (DEPENDENT_LIFECYCLE_TYPES.contains(ref.type)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "DEPENDENT_COMPONENT",
                    Strings.sm().getString("manager2.configDependentComponent", label));
        }
        if (isPlaceholder(ref.component)) {
            throw notDeployed(ref.component);
        }
        if (!restart && affectsSelf(ref, request)) {
            throw self();
        }

        if (stop) {
            if (!lifecycle.getState().isAvailable()) {
                Api.ok(response, Strings.sm().getString("manager2.configAlreadyStopped", label));
                return;
            }
            stopChecked(lifecycle, label);
            log(Strings.sm().getString("manager2.configAuditLifecycle", "stopped", label));
            Api.ok(response, Strings.sm().getString("manager2.configStopped", label));
            return;
        }

        if (restart && lifecycle.getState().isAvailable()) {
            stopChecked(lifecycle, label);
        }
        if (start && lifecycle.getState().isAvailable()) {
            Api.ok(response, Strings.sm().getString("manager2.configAlreadyRunning", label));
            return;
        }
        startChecked(lifecycle, label);
        log(Strings.sm().getString("manager2.configAuditLifecycle", restart ? "restarted" : "started", label));
        Api.ok(response, Strings.sm().getString(restart ? "manager2.configRestarted" : "manager2.configStarted", label));
    }


    /**
     * Stop the component, raising a controlled error when it cannot be stopped or does not stop.
     */
    private void stopChecked(Lifecycle lifecycle, String label) throws ConfigException {
        try {
            lifecycle.stop();
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "STOP_FAILED",
                    Strings.sm().getString("manager2.configStopFailed", label, rootMessage(e)));
        }
        if (lifecycle.getState().isAvailable()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "STOP_FAILED",
                    Strings.sm().getString("manager2.configStopFailed", label, Strings.sm().getString("manager2.configNotStopped")));
        }
    }


    /**
     * Start the component, raising a controlled error when it cannot be started or does not start.
     */
    private void startChecked(Lifecycle lifecycle, String label) throws ConfigException {
        try {
            lifecycle.start();
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.config"), e);
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "START_FAILED",
                    Strings.sm().getString("manager2.configStartFailed", label, rootMessage(e)));
        }
        if (!lifecycle.getState().isAvailable()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "START_FAILED",
                    Strings.sm().getString("manager2.configStartFailed", label, Strings.sm().getString("manager2.configNotStarted")));
        }
    }


    /**
     * Whether stopping or starting this component would interrupt access to this web application: the component is the
     * server itself, or one that the request passes through, which are the connector it arrived on, the service,
     * engine, host and context that lead to this web application, and the servlets of this web application. They are
     * told by what they are, not by their names. Two more components do not carry the request but are needed for it:
     * a thread pool that is shared by the connector the request arrived on (stopped, the connector accepts
     * connections and answers none), and the session manager of this web application (stopped, it ends every session
     * and takes no new one, so nobody can sign in). A {@code restart} of such a component remains possible (the client
     * reconnects at the end of the operation), except for the server, which offers no lifecycle operation at all.
     */
    private boolean affectsSelf(NodeRef ref, HttpServletRequest request) {
        Object component = ref.component;
        return switch (ref.type) {
            case "server" -> true;
            case "service" -> component instanceof StandardService service && containsSelf(service);
            case "engine" -> component == selfHost.getParent();
            case "host" -> component == selfHost;
            case "context" -> component == selfContext;
            case "connector" -> component instanceof Connector connector && isSelfConnector(connector, request);
            case "executor" -> component instanceof Executor executor && runsSelfConnector(executor, request);
            case "manager" -> ref.parent == selfContext;
            case "wrapper" -> component instanceof Wrapper wrapper && wrapper.getParent() == selfContext;
            default -> false;
        };
    }


    // ------------------------------------------------------------- Store


    /**
     * The system property that remembers which web applications were changed through this API and not saved yet.
     * <p>
     * A save writes {@code server.xml}. A web application that is not defined in {@code server.xml} is written to a
     * file of its own, and that is only done for an application that was changed here: Tomcat watches these files and
     * deploys an application again when its file changes, and an application that had no file gets one, which then
     * overrides the one in its archive (see {@link #leftAlone}).
     * <p>
     * What was changed has to be remembered for as long as the change is in memory only, which can be longer than
     * this servlet lives: a restart of the host, the engine or the service restarts this web application too, with a
     * new class loader, and a restart is what makes many changes take effect before they are saved. A field, even a
     * static one, would be gone with it. A system property lasts as long as the JVM, which is exactly as long as an
     * unsaved change does.
     * <p>
     * An application is remembered by the identity of its context object, not by its name: an application that is
     * deployed again is a new object that was read from its file and has no unsaved change, and one that was renamed
     * here still has.
     */
    private static final String MODIFIED_CONTEXTS = "org.apache.tomcat.manager2.modifiedContexts";


    private static void markChanged(Context context) {
        if (context != null) {
            Unsaved.add(MODIFIED_CONTEXTS, context);
        }
    }


    /**
     * The settings with a text that cannot be a secret, whose values are therefore remembered with a change (see
     * {@link Unsaved}). Of any other text only the name of the setting is: a password is nothing for a system property,
     * and nothing tells one from other text. What is not here on purpose: passwords and keys, the shutdown command, the
     * value of an environment entry, and an address of a database or a directory, which can have a password in it.
     */
    private static final Set<String> HARMLESS_TEXTS = Set.of(
            "abandonedUsageTracking", "address", "aliases", "allow", "allowedRequestAttributesPattern", "allRolesMode",
            "altDDName", "appBase", "archiveIndexStrategy", "auth", "authentication", "bindAddress",
            "caCertificateFile", "caCertificatePath", "certificateChainFile", "certificateFile", "certificateKeyAlias",
            "certificateKeyFile", "certificateKeyPasswordFile", "certificateKeystoreFile",
            "certificateKeystorePasswordFile", "certificateKeystoreProvider", "certificateKeystoreType",
            "certificateRevocationListPath", "certificateVerification", "characterEncoding", "ciphers", "cipherSuites",
            "closeMethod", "clusterName", "commonRole", "condition", "conditionIf", "conditionUnless", "configClass",
            "connectionFactoryClassName", "connectionName", "contextClass", "contextFactory", "cookieDomain",
            "cookiesWithoutEquals", "crawlerUserAgents", "dataSourceName", "defaultCatalog", "defaultContextXml",
            "defaultHost", "defaultSchema", "defaultSSLHostConfigName", "defaultTransactionIsolation", "defaultWebXml",
            "deny", "deployDir", "deployIgnore", "description", "digest", "directory", "disconnectionIgnoreSqlCodes",
            "disconnectionSqlCodes", "displayName", "displayname", "docBase", "domain", "driverClassName", "encoding",
            "evictionPolicyClassName", "factory", "fileDateFormat", "filter", "global", "groupNameCol",
            "groupRoleTable", "groups", "groupTable", "home", "hostHeader", "hostName", "httpServerPort",
            "httpsServerPort", "identity", "instanceKey", "interface", "internalProxies", "jakartaConverter",
            "jmxDomain", "jmxName", "jmxPrefix", "jvmRoute", "keyManagerAlgorithm", "landingPage", "legacyAppBase",
            "link", "loaderClass", "local", "locale", "lookupName", "name", "namePrefix", "path", "pathname",
            "pattern", "portHeader", "prefix", "primaryIndicatorName", "protocol", "protocolHeader",
            "protocolHeaderHttpsValue", "protocols", "proxiesHeader", "proxyName", "referrals", "remote",
            "remoteIpHeader", "resourceName", "roleAndGroupDescriptionCol", "roleBase", "roleName", "roleNameCol",
            "roleSearch", "roleTable", "runAs", "sameSiteCookies", "scheme", "scope", "secureRandomAlgorithm",
            "secureRandomClass", "secureRandomProvider", "server", "sessionAttributeNameFilter",
            "sessionAttributeValueClassNameFilter", "sessionCookieDomain", "sessionCookieName", "sessionCookiePath",
            "sessionIdAttribute", "sslImplementationName", "sslProtocol", "sslProtocols", "suffix", "tempDir",
            "trustedProxies", "trustManagerClassName", "truststoreAlgorithm", "truststoreFile", "truststoreProvider",
            "truststoreType", "type", "URIEncoding", "userBase", "userCredCol", "userFullNameCol", "userGroupTable",
            "username", "userNameCol", "userPattern", "userRoleName", "userRoleTable", "userSearch", "userTable",
            "validationQuery", "watchDir", "workDir", "wsdlfile", "xmlBase");


    /**
     * A setting that a component does not have.
     */
    private static final Setting NOT_THERE = new Setting("", null);


    /**
     * A setting as a node has it. The options of a JNDI entry are kept as text, whatever their type is.
     */
    private record Setting(String type, Object value) {

        /**
         * Whether the value cannot be a secret, whatever the name of the setting is.
         */
        boolean isPlain() {
            return value == null || value instanceof Number || value instanceof Boolean ||
                    AUDITED_VALUE_TYPES.contains(type) || isYesOrNo();
        }


        /**
         * The value as the list of changes has it: yes or no is the same thing, however the component keeps it.
         */
        Object told() {
            return "boolean".equals(type) && isYesOrNo() ? Boolean.valueOf(String.valueOf(value)) : value;
        }


        private boolean isYesOrNo() {
            return "true".equals(value) || "false".equals(value);
        }
    }


    /**
     * A change that is about to be made to a component: what is known of the component before it is compared with what
     * is there afterwards, and the difference is remembered until it is saved (see {@link Unsaved}). A servlet is not
     * part of what a save writes, so a change to one is not remembered.
     */
    private final class Change {

        private final HttpServletRequest request;
        private final boolean saved;
        private final NodeRef ref;
        // The marks of the components from the server down to this one, and the name and type of the last two
        private final List<String> path = new ArrayList<>();
        private Map<String, Object> self = null;
        private Map<String, Object> parent = null;
        private final Map<String, Setting> settings;
        private final Map<String, Map<String, Object>> children;


        Change(HttpServletRequest request, String id) {
            this.request = request;
            saved = id != null && !id.contains("/wrapper/");
            NodeRef found = null;
            Map<String, Setting> values = Map.of();
            Map<String, Map<String, Object>> parts = Map.of();
            try {
                // An id is "server", followed by pairs of a type and a name.
                String[] segments = saved ? id.split("/", -1) : new String[0];
                for (int i = 0; i < segments.length; i += 2) {
                    found = resolve(String.join("/", Arrays.copyOf(segments, i + 1)));
                    path.add(markOf(found));
                    parent = self;
                    self = Unsaved.component(found.type,
                            found.aliasValue != null ? found.aliasValue : displayName(found.component, found.type));
                }
                if (found != null) {
                    values = valuesOf(found);
                    parts = partsOf(found);
                }
            } catch (ConfigException e) {
                // The request will be refused for the same reason.
                found = null;
            }
            ref = found;
            settings = values;
            children = parts;
        }


        private Map<String, Setting> valuesOf(NodeRef of) throws ConfigException {
            Map<String, Setting> values = new HashMap<>();
            if (node(request, of).get("properties") instanceof List<?> properties) {
                for (Object property : properties) {
                    if (property instanceof Map<?, ?> entry) {
                        values.put(String.valueOf(entry.get("name")),
                                new Setting(String.valueOf(entry.get("type")), entry.get("value")));
                    }
                }
            }
            return values;
        }


        /**
         * The parts of a component, by their marks.
         */
        private Map<String, Map<String, Object>> partsOf(NodeRef of) {
            Map<String, Map<String, Object>> parts = new LinkedHashMap<>();
            if (of.aliasValue == null && build(of.component, of.id, of.type).get("children") instanceof List<?> nodes) {
                for (Object part : nodes) {
                    if (part instanceof Map<?, ?> entry) {
                        parts.put(String.valueOf(entry.get("ref")),
                                Unsaved.component(entry.get("type"), entry.get("name")));
                    }
                }
            }
            return parts;
        }


        /**
         * The change was made. That there is one is remembered in any case, also when it cannot be said what it was.
         *
         * @return whether it can be said
         */
        private boolean isMade() {
            if (saved) {
                Unsaved.mark(server);
            }
            return ref != null;
        }


        void settings(Set<?> names) throws ConfigException {
            if (!isMade()) {
                return;
            }
            Map<String, Setting> now = valuesOf(ref);
            for (Object asked : names) {
                String name = String.valueOf(asked);
                // An option of a JNDI entry that was not set before, or is not set any more, may not be there at all.
                Setting from = settings.getOrDefault(name, NOT_THERE);
                Setting to = now.getOrDefault(name, NOT_THERE);
                boolean secret = !HARMLESS_TEXTS.contains(name) && !(from.isPlain() && to.isPlain());
                Unsaved.changed(server, path, name, from.told(), to.told(), secret,
                        Unsaved.facts(self, parent, request.getRemoteUser()));
            }
        }


        /**
         * @param type the type of what was added to the component. Some take the place of the part that was there.
         */
        void children(String type) {
            if ("wrapper".equals(type) || !isMade()) {
                return;
            }
            // What is added to the TLS settings of a host is a certificate, and says of which kind it is instead.
            String wanted = "sslHostConfig".equals(ref.type) && !"preSharedKey".equals(type) ? "certificate" : type;
            Map<String, Map<String, Object>> now = partsOf(ref);
            children.forEach((mark, part) -> {
                if (wanted.equals(part.get("type")) && !now.containsKey(mark)) {
                    Unsaved.removed(server, pathTo(mark), Unsaved.facts(part, self, request.getRemoteUser()));
                }
            });
            now.forEach((mark, part) -> {
                if (wanted.equals(part.get("type")) && !children.containsKey(mark)) {
                    Unsaved.added(server, pathTo(mark), Unsaved.facts(part, self, request.getRemoteUser()));
                }
            });
        }


        void removal() {
            if (isMade()) {
                Unsaved.removed(server, path, Unsaved.facts(self, parent, request.getRemoteUser()));
            }
        }


        private List<String> pathTo(String part) {
            List<String> all = new ArrayList<>(path);
            all.add(part);
            return all;
        }
    }


    /**
     * What was changed in the running server and not saved yet. The components have the names that they have now. A
     * change to a component that is not there any more, although it was not removed here, is gone with it: an
     * application that was deployed again was read from its file.
     */
    private List<Map<String, Object>> changes() {
        Map<String, Map<String, Object>> there = new HashMap<>();
        index(build(server, "server", "server"), there);
        List<Map<String, Object>> changes = new ArrayList<>();
        for (Map<String, Object> change : Unsaved.changes(server)) {
            List<String> path = Unsaved.pathOf(change);
            Map<String, Object> component = there.get(path.get(path.size() - 1));
            Map<String, Object> parent = path.size() > 1 ? there.get(path.get(path.size() - 2)) : null;
            if (component == null && !Unsaved.REMOVED.equals(change.get(Unsaved.ACTION))) {
                continue;
            }
            Map<String, Object> shown = new LinkedHashMap<>(change);
            shown.remove(Unsaved.PATH);
            if (component != null) {
                shown.put("name", component.get("name"));
                shown.put("id", component.get("id"));
            }
            if (parent != null) {
                shown.put("parent", Unsaved.component(parent.get("type"), parent.get("name")));
            }
            changes.add(shown);
        }
        return changes;
    }


    private static void index(Map<?, ?> node, Map<String, Map<String, Object>> there) {
        Map<String, Object> component = Unsaved.component(node.get("type"), node.get("name"));
        component.put("id", node.get("id"));
        there.put(String.valueOf(node.get("ref")), component);
        if (node.get("children") instanceof List<?> children) {
            for (Object child : children) {
                if (child instanceof Map<?, ?> entry) {
                    index(entry, there);
                }
            }
        }
    }


    private static boolean isModified(Context context) {
        return Unsaved.isListed(MODIFIED_CONTEXTS, context);
    }


    /**
     * Forget the contexts that have just been saved, and with them the ones that no longer exist.
     */
    private void forgetModified(List<Context> saved) {
        Set<String> remaining = new HashSet<>();
        for (Service service : server.findServices()) {
            if (service.getContainer() == null) {
                continue;
            }
            for (Container host : service.getContainer().findChildren()) {
                for (Container context : host.findChildren()) {
                    if (context instanceof Context existing && !saved.contains(existing)) {
                        remaining.add(Unsaved.key(existing));
                    }
                }
            }
        }
        System.getProperties().computeIfPresent(MODIFIED_CONTEXTS, (name, current) -> {
            List<String> keys = new ArrayList<>(Arrays.asList(String.valueOf(current).split(",")));
            keys.retainAll(remaining);
            return keys.isEmpty() ? null : String.join(",", keys);
        });
    }


    /**
     * Refuse a change to the wiring of a cluster that runs (see {@link #CLUSTER_WIRING_TYPES}).
     *
     * @param id   the id of the part, or of the component it is added to
     * @param type the type of the part
     */
    private void requireStoppedCluster(String id, String type) throws ConfigException {
        if (!CLUSTER_WIRING_TYPES.contains(type) || id == null) {
            return;
        }
        // An id is "server", followed by pairs of a type and a name.
        String[] segments = id.split("/");
        for (int i = 1; i + 1 < segments.length; i += 2) {
            if ("cluster".equals(segments[i])) {
                Object cluster = resolve(String.join("/", Arrays.copyOf(segments, i + 2))).component;
                if (cluster instanceof Lifecycle lifecycle && lifecycle.getState().isAvailable()) {
                    throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "CLUSTER_RUNNING", Strings.sm()
                            .getString("manager2.configClusterRunning", type, displayName(cluster, "cluster")));
                }
                return;
            }
        }
    }


    /**
     * The web application that the node of the given id belongs to: the context itself, or the one above it.
     * {@code null} for a node that is in no context, and for an id that does not resolve.
     */
    private Context enclosingContext(String id) {
        if (id == null) {
            return null;
        }
        // An id is "server", followed by pairs of a type and a name.
        String[] segments = id.split("/");
        for (int i = 1; i + 1 < segments.length; i += 2) {
            if ("context".equals(segments[i])) {
                try {
                    return resolve(String.join("/", Arrays.copyOf(segments, i + 2))).component instanceof Context context
                            ? context
                            : null;
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }


    /**
     * Whether a save leaves the context alone: it is not part of {@code server.xml} (it has a file of its own, or was
     * deployed without one), and it was not changed through this API.
     */
    private static boolean leftAlone(StandardContext context) {
        boolean inServerXml = context.getConfigFile() == null && context.getDeployedFromServerXml();
        return !inServerXml && !isModified(context);
    }


    /**
     * Build a ready to use {@link StoreConfig} that writes the live state of this server. The storeconfig MBean is not
     * required (and is not registered unless the {@code StoreConfigLifecycleListener} is configured in server.xml), so
     * the instance is created on demand from the default classpath registry.
     */
    private StoreConfig buildStoreConfig() throws Exception {
        StoreLoader loader = new StoreLoader();
        loader.load(null);
        StoreConfig storeConfig = new StoreConfig();
        storeConfig.setRegistry(loader.getRegistry());
        storeConfig.setServer(server);
        loader.getRegistry().findDescription(Connector.class).getStoreFactory()
                .setStoreAppender(new AjpSecretStoreAppender());
        return storeConfig;
    }


    /**
     * Writes the secret of an AJP connector as well. Tomcat's own writer leaves out what has no public getter, and with
     * a file that was saved without it the connector does not start any more.
     */
    private static class AjpSecretStoreAppender extends ConnectorStoreAppender {

        @Override
        public void printAttributes(PrintWriter writer, int indent, boolean include, Object bean, StoreDescription desc)
                throws Exception {
            super.printAttributes(writer, indent, include, bean, desc);
            if (((Connector) bean).getProtocolHandler() instanceof AbstractAjpProtocol<?> ajp) {
                Method getter = AbstractAjpProtocol.class.getDeclaredMethod("getSecret");
                getter.setAccessible(true);
                Object secret = getter.invoke(ajp);
                if (secret != null) {
                    printValue(writer, indent, "secret", secret);
                }
            }
        }
    }


    private void store(HttpServletResponse response) throws Exception {

        File confDir = new File(storeBase(), "conf");
        StoreConfig storeConfig = buildStoreConfig();
        ChangedContextSF contexts = new ChangedContextSF();
        String backup;
        // One save at a time in this JVM, whichever copy of this web application is asked. Two saves at the same
        // time would write the same temporary file and choose the same name for the backup: one of them fails, and
        // what is put in place as server.xml can be the output of both, or of neither. The class of the
        // configuration writer is loaded once per server, which makes it the lock for writing the configuration.
        synchronized (StoreConfig.class) {
            Set<String> before = serverXmlBackups(confDir);
            boolean marked = Unsaved.isMarked(server);
            // Before the configuration is read, and not after it was written: a change that is made in between is
            // not in the file.
            List<Map<String, Object>> unsaved = Unsaved.clear(server);
            try {
                // Same sequence as StoreConfig.store(Server), but keeping each context in its current storage
                // location (see storeServer). The whole of server.xml is generated before its temporary file is
                // opened, so that a failure on the way leaves no half-written file behind.
                StringWriter generated = new StringWriter();
                PrintWriter generatedWriter = new PrintWriter(generated);
                storeServer(storeConfig, generatedWriter, contexts);
                generatedWriter.flush();
                // The names of the temporary file and of the backup are chosen here, inside the lock.
                writeAndMove(new StoreFileMover(storeBase(), storeConfig.getServerFilename(),
                        storeConfig.getRegistry().getEncoding()), generated.toString());
            } catch (Exception e) {
                if (marked) {
                    Unsaved.restore(server, unsaved);
                }
                log(Strings.sm().getString("manager2.error.config"), e);
                throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "STORE_FAILED",
                        Strings.sm().getString("manager2.configStoreFailed"));
            }
            forgetModified(contexts.getStored());
            ServerXml.isInUse(server, serverXml());

            Set<String> after = serverXmlBackups(confDir);
            after.removeAll(before);
            backup = after.isEmpty() ? null : after.iterator().next();
        }

        log(Strings.sm().getString("manager2.configAuditStore", backup));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message",
                Strings.sm().getString("manager2.configStored", SERVER_XML, backup == null ? "-" : backup));
        payload.put("file", SERVER_XML);
        payload.put("backup", backup);
        Api.json(response, payload);
    }


    // ------------------------------------------------- The text of server.xml


    /**
     * The file that Tomcat reads when it starts, and that a save writes.
     */
    private static final String SERVER_XML = "conf/server.xml";


    private File serverXml() {
        return new File(storeBase(), SERVER_XML);
    }


    private void file(HttpServletResponse response) throws Exception {
        File file = serverXml();
        requireFile(file);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("path", SERVER_XML);
        // Before the text: a file that is written in between has another time than the one that is sent here.
        payload.put("modified", Long.valueOf(file.lastModified()));
        payload.put("text", ServerXml.text(Files.readAllBytes(file.toPath())));
        Api.json(response, payload);
    }


    /**
     * Write a text to {@code server.xml}, with a backup of the file as it was. The running server does not change:
     * Tomcat reads the file when it starts. A text it could not start with is refused, because the next start would
     * find out, and then there is no manager to put it right with.
     */
    private void saveFile(HttpServletResponse response, Map<String, Object> body) throws Exception {
        Audit.detail("file", SERVER_XML);
        if (!(body.get("text") instanceof String text)) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_BODY",
                    Strings.sm().getString("manager2.serverXmlNoText"));
        }
        File file = serverXml();
        String message;
        String backup = null;
        // The same lock as for a save of the configuration that is in use (see store)
        synchronized (StoreConfig.class) {
            requireFile(file);
            if (body.get("modified") instanceof Number loaded && loaded.longValue() != file.lastModified()) {
                throw new ConfigException(HttpServletResponse.SC_CONFLICT, "FILE_CHANGED",
                        Strings.sm().getString("manager2.fileChanged"));
            }
            byte[] current = Files.readAllBytes(file.toPath());
            String content;
            byte[] bytes;
            try {
                content = ServerXml.forFile(text, current);
                bytes = content.getBytes(ServerXml.encodingOf(content));
                ServerXml.check(bytes, this::isServerClass);
            } catch (ServerXml.Problem e) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_XML", Strings.sm().getString(
                        "manager2.serverXmlInvalid", Integer.toString(e.getLine()), e.getMessage()),
                        Map.of("line", Integer.valueOf(e.getLine())));
                return;
            }
            if (Arrays.equals(current, bytes)) {
                message = Strings.sm().getString("manager2.fileUnchanged", SERVER_XML);
            } else {
                // What is in use has to be known before it is not in the file any more.
                ServerXml.isEdited(server, file);
                StoreFileMover mover =
                        new StoreFileMover(storeBase(), SERVER_XML, ServerXml.encodingOf(content).name());
                try {
                    writeAndMove(mover, content);
                } catch (IOException e) {
                    log(Strings.sm().getString("manager2.error.config"), e);
                    throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SAVE_FAILED",
                            Strings.sm().getString("manager2.serverXmlFailed"));
                }
                backup = mover.getConfigSave().getName();
                message = Strings.sm().getString("manager2.serverXmlSaved", SERVER_XML, backup);
                log(Strings.sm().getString("manager2.configAuditFile", backup));
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message", message);
        payload.put("backup", backup);
        payload.put("modified", Long.valueOf(file.lastModified()));
        Api.json(response, payload);
    }


    private static void requireFile(File file) throws ConfigException {
        if (!file.isFile()) {
            throw new ConfigException(HttpServletResponse.SC_NOT_FOUND, "FILE_MISSING",
                    Strings.sm().getString("manager2.serverXmlMissing", SERVER_XML));
        }
    }


    /**
     * Whether Tomcat finds a class when it reads {@code server.xml}. The class is not made ready.
     */
    private boolean isServerClass(String name) {
        try {
            Class.forName(name, false, server.getClass().getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }


    /**
     * Write a configuration file in the way that cannot leave a damaged one behind: the content goes to a new file
     * next to it, which is put in its place by one move, after a copy of the file that is replaced has been made (the
     * mover does the last two). On the way:
     * <ul>
     * <li>the writer is asked whether it met an error. It is a {@code PrintWriter}, which keeps its errors to itself:
     * with a full disk the new file would be cut short and still be put in place;</li>
     * <li>the new file takes the permissions of the file it replaces. It is created with the default permissions of
     * the process, so a file that an administrator has closed to everybody else (it holds passwords) would be opened
     * up by a save;</li>
     * <li>when anything fails, the new file is removed and the file that was there stays.</li>
     * </ul>
     */
    private static void writeAndMove(StoreFileMover mover, String content) throws IOException {
        File unfinished = mover.getConfigNew();
        boolean created = false;
        try {
            try (PrintWriter writer = mover.getWriter()) {
                created = true;
                writer.write(content);
                if (writer.checkError()) {
                    throw new IOException(Strings.sm().getString("manager2.configWriteFailed", unfinished.getPath()));
                }
            }
            File replaced = mover.getConfigOld();
            if (replaced.isFile()) {
                try {
                    Files.setPosixFilePermissions(unfinished.toPath(), Files.getPosixFilePermissions(replaced.toPath()));
                } catch (UnsupportedOperationException e) {
                    // Not a file system with permissions of this kind.
                }
            }
            mover.move();
        } catch (IOException | RuntimeException e) {
            if (created) {
                Files.deleteIfExists(unfinished.toPath());
            }
            throw e;
        }
    }


    /**
     * The Catalina base directory that the store writes to: the one of the server that this web application runs
     * in. (It was the directory that the start-up class of Tomcat has worked out for the JVM, which is another one
     * for a server that is embedded in a program, and a system property that only the tests set could name a third.)
     */
    private String storeBase() {
        return server.getCatalinaBase().getPath();
    }


    /**
     * The names of the storeconfig backup files ({@code server.xml.*}) in the conf directory.
     */
    private static Set<String> serverXmlBackups(File confDir) {
        Set<String> result = new HashSet<>();
        File[] files = confDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile() && file.getName().startsWith("server.xml.")) {
                    result.add(file.getName());
                }
            }
        }
        return result;
    }


    private void preview(HttpServletResponse response) throws Exception {
        StoreConfig storeConfig = buildStoreConfig();
        StringWriter writer = new StringWriter();
        CapturingContextSF capturing = new CapturingContextSF();
        storeServer(storeConfig, new PrintWriter(writer), capturing);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("changes", changes());
        payload.put("fileEdited", Boolean.valueOf(ServerXml.isEdited(server, serverXml())));
        payload.put("xml", writer.toString());
        payload.put("files", new ArrayList<String>(capturing.getCaptured().keySet()));
        // The save restarts the manager (and resets the admin session) only
        // when the file of the context this manager runs in is written,
        // which it is when that context was changed here.
        payload.put("restartsManager", Boolean.valueOf(capturing.getStored().contains(selfContext)));
        Api.json(response, payload);
    }


    /**
     * Store the live server state to the given writer, keeping each context in the location it currently lives in, as
     * regular StoreConfig does: a context backed by its own configuration file is written back to that file, a context
     * defined inline stays inline in {@code server.xml}. Unlike regular StoreConfig, a context outside of
     * {@code server.xml} is only written when it was changed through this API (see {@link #leftAlone}).
     * <p>
     * The flags are set so that external contexts are written to their file ({@code storeSeparate=true},
     * {@code externalAllowed=true}) while inline contexts are not turned into new external files
     * ({@code externalOnly=false}). The previous flag values and the store factory are restored afterwards. The given
     * factory decides what happens to an external context: it is written to its file (the save), or captured in
     * memory (the read-only preview, see {@link CapturingContextSF}).
     */
    private void storeServer(StoreConfig storeConfig, PrintWriter writer, ChangedContextSF contexts)
            throws Exception {
        StoreFileMover mover =
                new StoreFileMover(storeBase(), storeConfig.getServerFilename(), storeConfig.getRegistry().getEncoding());

        StoreDescription desc = storeConfig.getRegistry().findDescription(StandardContext.class);
        boolean oldSeparate = desc.isStoreSeparate();
        boolean oldAllowed = desc.isExternalAllowed();
        boolean oldOnly = desc.isExternalOnly();
        IStoreFactory oldFactory = desc.getStoreFactory();
        try {
            desc.setStoreSeparate(true);
            desc.setExternalAllowed(true);
            desc.setExternalOnly(false);
            contexts.setRegistry(storeConfig.getRegistry());
            if (oldFactory != null) {
                contexts.setStoreAppender(oldFactory.getStoreAppender());
            }
            desc.setStoreFactory(contexts);
            StringWriter buffer = new StringWriter();
            storeConfig.store(new PrintWriter(buffer), -2, server);
            writer.write(XMLFormatPreserver.preserve(mover.getConfigOld(), buffer.toString(),
                    storeConfig.getRegistry().getEncoding()));
        } finally {
            desc.setStoreSeparate(oldSeparate);
            desc.setExternalAllowed(oldAllowed);
            desc.setExternalOnly(oldOnly);
            desc.setStoreFactory(oldFactory);
        }
    }


    /**
     * A {@link StandardContextSF} that decides itself what happens to a context that is not part of
     * {@code server.xml}, instead of leaving it to the flags of the store description: the context is left alone when
     * it was not changed through this API (see {@link #leftAlone}), and written to a file otherwise. It remembers the
     * contexts it wrote.
     * <p>
     * The file is the configuration file of the context, when that is a file. A context that was deployed without
     * one gets one in the configuration directory of its host, and so does a context whose configuration file is
     * inside the archive it was deployed from, where nothing can be written: Tomcat reads the file in the
     * configuration directory first when it deploys the application.
     */
    private static class ChangedContextSF extends StandardContextSF {

        private final List<Context> stored = new ArrayList<>();

        public List<Context> getStored() {
            return stored;
        }

        @Override
        public void store(PrintWriter aWriter, int indent, Object aContext) throws Exception {
            if (!(aContext instanceof StandardContext context) ||
                    (context.getConfigFile() == null && context.getDeployedFromServerXml())) {
                // A context that is defined in server.xml is written there, with the rest of the server.
                super.store(aWriter, indent, aContext);
                return;
            }
            if (leftAlone(context)) {
                return;
            }
            stored.add(context);
            write(context, fileFor(context));
        }

        /**
         * The file a context that is not part of {@code server.xml} is written to.
         */
        private static File fileFor(StandardContext context) throws Exception {
            URL configFile = context.getConfigFile();
            if (configFile != null && "file".equals(configFile.getProtocol())) {
                File file = new File(configFile.toURI());
                return file.isAbsolute() ? file : new File(Bootstrap.getCatalinaBase(), file.getPath());
            }
            Host host = (Host) context.getParent();
            return new File(host.getConfigBaseFile(), new ContextName(context.getName(), false).getBaseName() + ".xml");
        }

        /**
         * The content of the file of a context: the element as it would stand in {@code server.xml}, as a document
         * of its own. The store description is switched to "not separate" for the moment, so that the superclass
         * writes the element to the given writer.
         */
        String generate(StandardContext context) throws Exception {
            StoreDescription desc = getRegistry().findDescription(context.getClass());
            StringWriter buffer = new StringWriter();
            PrintWriter writer = new PrintWriter(buffer);
            storeXMLHead(writer);
            boolean separate = desc.isStoreSeparate();
            desc.setStoreSeparate(false);
            try {
                super.store(writer, -2, context);
            } finally {
                desc.setStoreSeparate(separate);
            }
            writer.flush();
            return buffer.toString();
        }

        /**
         * Write the context to its file, keeping the layout of the file that is there and a backup of it. From then
         * on that file is the configuration file of the context.
         */
        void write(StandardContext context, File file) throws Exception {
            context.setConfigFile(file.toURI().toURL());
            StoreFileMover mover = new StoreFileMover("", file.getCanonicalPath(), getRegistry().getEncoding());
            writeAndMove(mover, XMLFormatPreserver.preserve(mover.getConfigOld(), generate(context),
                    getRegistry().getEncoding()));
        }
    }


    /**
     * A {@link ChangedContextSF} that stores external context files into in-memory buffers instead of on disk, for the
     * read-only store preview. Writing the (watched) context files would restart the running contexts, so during a
     * preview they are only captured, and the contexts keep the configuration files they have.
     */
    private static final class CapturingContextSF extends ChangedContextSF {

        private final Map<String, String> captured = new LinkedHashMap<>();

        public Map<String, String> getCaptured() {
            return captured;
        }

        @Override
        void write(StandardContext context, File file) throws Exception {
            captured.put(displayPath(file.toURI().toURL()), generate(context));
        }
    }


    /**
     * A context configuration file path for display: relative to the Catalina base where possible, otherwise the
     * absolute path.
     */
    private static String displayPath(URL configFile) {
        try {
            File file = new File(configFile.toURI());
            String base = Bootstrap.getCatalinaBase();
            if (base != null && !base.isEmpty()) {
                String rel = new File(base).toPath().relativize(file.toPath()).toString();
                if (!rel.startsWith("..")) {
                    return rel.replace(File.separatorChar, '/');
                }
            }
            return file.getPath().replace(File.separatorChar, '/');
        } catch (Exception e) {
            return String.valueOf(configFile);
        }
    }


    // ------------------------------------------------------------ Helpers


    private void requireServer() throws ConfigException {
        if (server == null) {
            throw new ConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SERVER_UNAVAILABLE",
                    Strings.sm().getString("manager2.configServerUnavailable"));
        }
    }


    private static String path(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }
        if (path == null || path.isEmpty()) {
            path = "/api/config";
        }
        return path;
    }


    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }


    private static boolean bool(Object value, boolean defaultValue) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s);
        }
        return defaultValue;
    }


    private static Integer intValue(Object value, int defaultValue) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isEmpty()) {
            try {
                return Integer.parseInt(s.strip());
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
        return defaultValue;
    }


    private static List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String s = String.valueOf(item).strip();
                if (!s.isEmpty()) {
                    result.add(s);
                }
            }
        } else if (value instanceof String s && !s.isEmpty()) {
            for (String part : s.split(",")) {
                String trimmed = part.strip();
                if (!trimmed.isEmpty()) {
                    result.add(trimmed);
                }
            }
        }
        return result;
    }


    private static String requiredName(Object value) throws ConfigException {
        String name = string(value);
        if (name == null || name.isEmpty() || !SAFE_NAME.matcher(name).matches()) {
            throw new ConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.configInvalidName", name));
        }
        return name;
    }


    private static String capitalize(String name) {
        return name.substring(0, 1).toUpperCase() + name.substring(1);
    }


    /**
     * Encode a value for use as a node id segment. The value is URL encoded and the {@code %2F} sequences (originating
     * from {@code /} characters, e.g. in context paths) are replaced with a bare {@code +}, since Tomcat rejects
     * {@code %2F} in the request URI. A literal {@code +} in the value is percent encoded, and so is a space, which
     * the encoder writes as a {@code +} of its own: left like that it would be read back as a slash, and a servlet
     * named "Faces Servlet" would be looked for as "Faces/Servlet". So the replacement is unambiguous.
     */
    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "+");
    }


    /**
     * Encode the name of a context for use as a node id segment. The root context (whose name is the empty string) is
     * encoded as a bare {@code +}, the same segment that a name of {@code /} would produce: {@link #resolve(String)}
     * turns a bare {@code +} back into the empty name.
     */
    private static String encContextName(String name) {
        if (name.isEmpty()) {
            return "+";
        }
        return enc(name);
    }


    /**
     * The inverse of {@link #enc(String)}. A segment that is not something {@code enc} writes (a percent sign that
     * no two hexadecimal digits follow) is the id of nothing.
     */
    private static String dec(String value) throws ConfigException {
        try {
            return URLDecoder.decode(value.replace("+", "%2F"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw notFound();
        }
    }


    /**
     * A controlled failure of one API operation, carrying the HTTP status, the machine readable code and the (already
     * localized) message.
     */
    private static final class ConfigException extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int status;

        private final String code;


        ConfigException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }
}
