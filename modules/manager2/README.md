# Tomcat Manager2

`manager2` is an experimental, self-contained replacement for the classic
`/manager` and `/host-manager` web applications, extended with live runtime
monitoring, a configuration editor, user management and log viewers. It is a
single web application deployed at `/manager2` that combines:

- **Web application management** — list, deploy (server-side path or upload),
  start, stop, reload, undeploy, and session management (list, detail,
  attributes, invalidate, expire idle sessions).
- **Virtual host management** — list, add, start, stop, remove and save
  hosts, with the applications of each that are not running. An instance manages the applications of the host it is deployed
  to, like the classic manager; a host can be added with a copy of this
  web application, at the same path and with the settings it comes with
  (only local addresses are let in).
- **Runtime monitoring** — what is wrong with the server right now, charts
  of memory, threads, requests and traffic, thread pools, per-connector
  worker statistics, per-application detail, VM info and thread dump, plus
  diagnostics (memory leaks, global resources, SSL ciphers/certificates).
- **Cluster overview** — read-only live view of this node's clusters: the
  members with their addresses and state, the membership configuration
  summary and the session replication activity of the clustered
  applications.
- **Configuration editor** — the component tree of the running server
  (services, connectors with their TLS configurations and certificates, the
  engine, hosts and their aliases, contexts, valves, listeners, realms,
  naming resources, the cluster) with the attributes of every component.
  The usual settings come first, and several are applied together to the
  live component; components are added,
  removed, started and stopped; and the result is written to
  `conf/server.xml` and to the context files of the applications that were
  changed, keeping the previous files as backups.
  `conf/server.xml` can be edited as a text, too: it is checked before it
  is written, and in use after a restart of Tomcat.
- **Users, groups and roles** — of the `UserDatabase` resources of the
  server. Changes are saved when the database is writable.
- **Log viewers** — the log files of the server (JULI) and the access log
  files, read into records, with filters and a download of the file as it
  is.
- **Logging configuration** — the levels of the loggers at run time, the
  level, format and age of the log files, and `conf/logging.properties` as
  a text (checked before it is written, saved with a backup); for the
  access logs, the hosts that write one, its format and its age.

The interface is a dependency-free JavaScript SPA (no JSPs, no build step)
backed by a small JSON API. This module is experimental: it is not included
in the default distribution and its API is not yet stable.

## Layout

```
modules/manager2/
  build.xml                 Standalone Ant build (jar, war, deploy, test,
                            validate)
  build.properties.default  Where the main source tree and its build are
  LICENSE, NOTICE           Shipped in the jar and in the WAR
  manager2-design.md        Design document
  resources/MANIFEST.MF     Jar manifest (bundle metadata)
  src/main/java/org/apache/tomcat/manager2/
    AppsApiServlet.java     /api/apps/*, /api/ssl/*, /api/leaks,
                            /api/resources, /api/diagnostics/*
                            (extends HTMLManagerServlet)
    HostsApiServlet.java    /api/hosts/* (extends HostManagerServlet)
    StatusApiServlet.java   /api/info, /api/csrf, /api/status, /api/status/*
    StatusHistory.java      Rolling history of status samples, collected in
                            the background and served by /api/status/history
    Health.java             What is wrong with the server right now, for
                            the first line of the Dashboard
    StartFailures.java      Which applications of a host did not start
    EngineStartFailures.java  The same for every host
    StatusSnapshot.java     MBean collection for the status endpoints
    ClusterSnapshot.java    Cluster membership + replication snapshot served
                            by /api/status/cluster
    TlsConnectors.java      Certificates and ciphers in use, reading them again
    ConfigApiServlet.java   /api/config/*: the configuration editor (the
                            component tree, attributes, adding and removing
                            components, start and stop, TLS, saving)
    Unsaved.java            The changes of the running configuration that
                            are in no file
    UsersApiServlet.java    /api/users/*, /api/groups/*, /api/roles/*
    DatabaseRealms.java     The realms that use a user database: how a
                            password is saved, who asks for which role
    LogsApiServlet.java     /api/logs and /api/access-log, each with /file
                            and /download
    LogParser.java          Reads the lines of the server logs (text and
                            JSON) and of the access logs (from the pattern
                            of the valve)
    AccessLogSupport.java   The fields of an access log pattern
    LogConfigApiServlet.java  /api/logs/config, with /file, /apply and
                            /level
    ApiErrorFilter.java     Errors that no servlet answers, as JSON
    AuditFilter.java        Audit log: who changed what, from where, and
                            how it ended; one line per changing request
    Audit.java              What a request adds to its audit line
    CsrfFilter.java         Per-session CSRF token (X-CSRF-Token header)
    HeadersFilter.java      Content-Security-Policy / Referrer-Policy
    LocaleFilter.java       Uses the locale of the request (Accept-Language)
                            for the messages of the response
    Messages.java           The messages in one language, read from the
                            web application's own jar and kept by the copy
                            that is deployed
    Strings.java            The messages for the language of a request
    I18nServlet.java        /i18n: the messages of the pages as JSON
    HomeServlet.java        / + SPA deep links: login gate / SPA shell
    LoginServlet.java       /login: renders the login page, keeps the
                            post-login redirect at the app root
    LogoutServlet.java      /logout: invalidates the session
    ErrorServlet.java       /error: renders the 403/404 pages
    Html.java               Template rendering (base element injection)
    Api.java                JSON requests, responses and errors
    Json.java               JSON reader and writer
    Constants.java
    LocalStrings.properties The messages (English)
  src/test/java/org/apache/tomcat/manager2/
                            The tests (see Testing)
  webapp/
    index.html              SPA shell
    login.html              Login page template (served by LoginServlet)
    error-403.html          Error page templates (served by ErrorServlet)
    error-404.html
    css/manager2.css        Design system (light/dark, responsive)
    images/                 Icon and logo
    js/*.js                 SPA (vanilla ES modules, no dependencies):
                            main, router, api, i18n, ui, live, list, names,
                            save, charts, logpage, logviewer, logconfig,
                            accesslogconfig; login and theme for the pages
                            before a login
    js/pages/*.js           One module per page
    WEB-INF/web.xml         Servlets, filters, constraints, login-config
    META-INF/context.xml    Privileged context + hardened cookie processor
```

The servlet package is `org.apache.tomcat.manager2` rather than
`org.apache.catalina.manager2`: classes whose names start with
`org.apache.catalina` are always loaded by the container class loader
(`DefaultInstanceManager`), which would make the web application's own jar
unreachable for them.

## Requirements

- A main Tomcat build with `${tomcat.home}/output/build/lib` populated
  (run `ant` in the main tree first).
- Ant, and a JDK matching the main build.
- For `ant test`: the test classes of the main tree in its
  `output/testclasses` (run `ant test-compile` there; the default target
  does not compile them) and the JUnit and Hamcrest jars, which the main
  build downloads into `${base.path}` (`${user.home}/tomcat-build-libs`
  unless set otherwise).

## Building

```sh
cd modules/manager2
ant            # produces output/manager2.jar and output/manager2.war
ant deploy     # also puts manager2.war and the unpacked manager2/ into the
               # webapps directory of the main build, replacing what is
               # there
ant test       # builds and runs the tests, with the web application of
               # the module's own output (nothing is deployed)
ant validate -Dexecute.validate=true
               # style check with the rules of the main tree
```

A `build.properties` in this directory (local, not committed) overrides the
properties of `build.properties.default`, in particular
`tomcat.home`/`tomcat.build` if the main build lives elsewhere. The
`build.properties` of the main tree counts as well, so a `base.path` set
there is also used here. The version is the one of the main tree.

The WAR is self-contained: the servlets ship in `WEB-INF/lib/manager2.jar`.
The context is configured via `META-INF/context.xml` to run privileged
(required by the management servlets) with a hardened `Rfc6265CookieProcessor`
(`SameSite=Strict`) and, for convenience in development, a
`RemoteCIDRValve` allowing loopback only.

## Using

Deploy `manager2.war` (or the unpacked directory) and create users with the
usual `manager-gui` role in `conf/tomcat-users.xml`. Log in at `/manager2/`
(HTTP FORM authentication). State-changing API calls require the per-session
`X-CSRF-Token` header, which is returned in the `X-CSRF-Token` response
header of every API response. As shipped, `META-INF/context.xml` lets in
requests from the local machine only.

The Configuration page and the Cluster page need three jars of Tomcat that
a server can be without: `catalina-ha.jar`, `catalina-tribes.jar` and
`catalina-storeconfig.jar`. A default Tomcat has them. Where they were
taken out, the other pages work, these two say which jars are missing, and
so does the log when the web application starts.

What a role gives:

- `manager-status` gives read-only access to the status endpoints, which is
  what the Dashboard, Monitoring and Cluster pages show.
- `manager-gui` gives everything, and that is **more than the same role
  gives on the classic manager**. Besides applications and sessions it
  covers the virtual hosts (for which the host manager asks `admin-gui`)
  and what no classic application offers: changing the configuration of the
  running server and writing `conf/server.xml`, managing the users of a
  writable user database (their passwords and roles included), reading the
  log files of the server and changing its logging configuration. Give it
  only to people who may administer the server as a whole.

Every change made through the API is written to the log of the server, one
line per request: who, from which address, what, and how it ended (logger
`org.apache.tomcat.manager2.AuditFilter`).

The Users page saves changes only to a writable `UserDatabase`: the file
based database is read-only unless `readonly="false"` is set on its
`<Resource>` in `conf/server.xml`. That setting has effects of its own,
which come from Tomcat and not from this web application:

- Tomcat then writes `conf/tomcat-users.xml` anew at every start, and at
  every change: from what it holds in memory, so the comments in the file,
  its order and its layout are gone after the first start.
- The file that is written is a new file. It has the owner and the
  permissions that a new file gets (the umask of the server), not those of
  the file before, and a symbolic link is replaced by a plain file.
- The file is put into place with two renames. For a moment between them
  there is no `tomcat-users.xml`; a server that stops there starts with no
  users and, being allowed to write, saves that.

Keep a copy of the file before the setting is changed, and check its
permissions afterwards.

A password is saved the way the realm that uses the database compares it. With
the `server.xml` that comes with Tomcat that is the password itself, for
everybody to read who may read the file; with a `<CredentialHandler>` in the
`<Realm>` it is a hash. Enter the password on the page, not its hash: that
would be hashed once more.

A new password and the removal of an account sign the user out of the manager
at once. Sessions in other applications stay open.

The Dashboard charts are driven by `GET /api/status/history`. The web
application collects a sample in the background (on the server utility
executor, from deployment time because the `StatusApi` servlet is
load-on-startup) and keeps the samples of the configured window, so the
charts always show the last window of server activity regardless of when
the page was opened. The collection period and the window are configured
with the `tickMs` and `windowMs` init parameters of the `StatusApi` servlet
(defaults: `2000` ms and `600000` ms, i.e. 300 samples; `tickMs` must be at
least `500` and `windowMs` at least one tick).

## Testing

`ant test` runs two groups of tests. The tests of the deployed web
application (`TestManager2Webapp*`, `TestManager2Config*`) are
`TomcatBaseTest`s that deploy the built web application into a throw-away
Tomcat instance and drive it over HTTP. They run without the classes of the
module on their class path, so the web application runs the copy in its own
`WEB-INF/lib` as it does on a server (with `manager2.jar` on the class path
the server would take the classes from there). The other tests use classes
of the module directly and run with `manager2.jar` on the class path. The
build tells the groups apart by the name of the test class. One test class,
or one method, is run with
`ant test -Dtest.entry=org.apache.tomcat.manager2.TestManager2WebappApps`
(and `-Dtest.entry.methods=...`).

The tests of the deployed web application:

- `TestManager2WebappAuth` — the FORM login (redirects, a wrong password,
  the lifetime of the session) and the CSRF token
- `TestManager2WebappRbac` — what the read-only `manager-status` role may
  and may not reach
- `TestManager2WebappShell` — the SPA shell, the static files, the
  localized pages, the security headers, and that the web application runs
  its own classes
- `TestManager2WebappApps` — applications (list, start, stop, reload,
  undeploy, deploy from a server-side WAR and by upload), sessions, hosts
  and resources
- `TestManager2WebappStatus` — the status endpoints, the status history,
  the problems that the Dashboard shows, the workers and the cluster view of a server without a cluster
- `TestManager2WebappLogs`, `TestManager2WebappLogConfig` — the log viewers
  and the logging configuration
- `TestManager2WebappUsers` — users, groups and roles, and the audit log
- `TestManager2WebappUsersRealm` — the same page when the sign-in comes
  from the database that is edited: a new user signs in, the own account
  is protected, what is taken from a user who is signed in is gone at his
  next request, a password is saved as a hash when the realm compares
  hashes, and a new password ends the sessions of the user
- `TestManager2WebappMessages` — a copy that is deployed again answers with
  its own messages, not with those of the copy before it
- `TestManager2ConfigAccess`, `...Tree`, `...Attributes`, `...Children`,
  `...Lifecycle`, `...Ssl`, `...Cluster`, `...Store` — the configuration
  editor: access, reading the tree, changing attributes, adding and
  removing components, start and stop, TLS, the cluster, and saving

The other tests:

- `TestJson`, `TestLogParser`, `TestLogWindow`, `TestStatusSnapshot`,
  `TestClusterSnapshot` — the JSON writer, the log line parser, how a log
  file is gone through, and the status and cluster snapshots, without a
  server
- `TestUserRoles` — the role that the users API gives out when two
  requests create it at the same time
- `TestDatabaseRealms` — how a password is saved for the realms that use a
  user database, and which applications ask for a role
- `TestManager2Cluster` — the cluster view against a live two-node
  static-membership cluster (loopback only, CI safe)
- `TestManager2Descriptions` — the attribute descriptions of the
  configuration editor against the descriptors of the server
- `TestManager2AttributeLists` — the attribute lists that the
  configuration editor keeps by hand against the classes of Tomcat they
  stand for: a setting that Tomcat adds, renames or takes away fails it
- `TestLoginServlet` — the login page where it cannot prepare a login,
  and what it saves for the request that follows a login
- `TestManager2PageTexts` — every text that a script or a page template
  asks for by its key is in the message file (a key that is not would be
  shown as the key)
- `TestManager2WebappWithoutOptionalJars` — a server without the jars of
  clustering and of the configuration writer: the pages that need them say
  which are missing, the others work
