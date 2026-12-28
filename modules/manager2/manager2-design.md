# manager2 — Design of a modern Tomcat manager web application

Status: implemented as the experimental module `modules/manager2`. This
document began as the proposal and is kept in step with the code: it
describes the module as it is, and says so where something is planned and
not implemented.
Date: 2026-09-11 (proposal), last revised 2026-12-27

## 1. Overview

`manager2` is a new web application, deployed at `/manager2`, that replaces the
human-facing parts of the three existing management web applications:

| Existing webapp | Servlet | What manager2 inherits |
|---|---|---|
| `webapps/manager` | `HTMLManagerServlet` (`/html/*`) | web application lifecycle, deployment, session management, SSL & leak diagnostics |
| `webapps/host-manager` | `HTMLHostManagerServlet` (`/html/*`) | virtual host lifecycle and configuration persistence |
| `webapps/manager` | `StatusManagerServlet` (`/status/*`) | JVM, connector and per-application runtime statistics |

Goals:

1. **One webapp** for webapp management, host management and monitoring,
   instead of two webapps with three different dated UIs.
2. **Clean, modern, responsive UI** — a single page application with no build
   toolchain, no third-party JS dependencies, that works on desktop, tablet
   and phone.
3. **Live-updating runtime statistics** — graphs and tables that refresh
   automatically while the page is open.
4. **Fully secured** — HTTP FORM authentication, CSRF protection on every
   state-changing operation, hardened security headers, role-based
   authorization, audit logging.

Non-goals (staying with the existing webapps):

- The scriptable *text* API (`/text/*`, `ManagerServlet`) and the JMX proxy
  (`/jmxproxy/*`) are untouched. `manager2`'s JSON API becomes the modern
  scriptable interface, but the legacy endpoints keep working for existing
  automation.
- No multi-node/cluster management; scope is the same as today: the `Host`
  the webapp is installed in (for webapps) and the `Engine` it belongs to
  (for hosts).

## 2. Feature parity

Everything a user can do today in the three HTML interfaces must be possible
in manager2, mapped as follows:

**From HTMLManagerServlet**

| Feature | manager2 page / API |
|---|---|
| List contexts (path, version, display name, state, sessions, docBase) | Applications page / `GET /api/apps` |
| Start / stop / reload / undeploy a context | row actions, confirm modal |
| Deploy from WAR/config on the server (path, version, config, war, replace) | Deploy wizard, "From file on server" tab |
| Deploy by WAR upload (multipart, 50 MiB cap) | Deploy wizard, "Upload" tab with progress bar |
| Session list (sorted on the server by any of the ten keys of the classic manager, of which the page offers five), session detail, attributes | Applications detail, Sessions tab |
| Invalidate selected sessions / expire idle sessions | Sessions tab |
| Remove a single session attribute | session detail drawer |
| SSL connector ciphers / certs / trusted certs | Diagnostics page |
| Reload SSL host config (all or one `tlsHostName`) | Diagnostics page |
| Find reloaded-context memory leaks (`findleaks`) | Diagnostics page |
| JNDI global resources (`/resources?type=`) | Diagnostics page |
| VM info, thread dump | Diagnostics page |
| Server info panel (version, JVM, OS, host, IP) | persistent header strip |
| `showProxySessions` behaviour (backup/StoreManager proxy sessions) | servlet init-param, kept |

**From HTMLHostManagerServlet**

| Feature | manager2 page / API |
|---|---|
| List virtual hosts (name, aliases) | Hosts page / `GET /api/hosts` |
| Add host (name, aliases, appBase, manager, autoDeploy, deployOnStartup, deployXML, unpackWARs, copyXML) | "Add host" modal |
| Start / stop / remove a host | row actions (own host protected, as today) |
| Persist configuration to `server.xml` (StoreConfigLifecycleListener) | Hosts page button |

**From StatusManagerServlet**

| Feature | manager2 page / API |
|---|---|
| JVM memory (free/total/max) + per memory-pool table (type, init, committed, max, used) | Dashboard (live) / `GET /api/status` |
| Per-connector thread pool (max, current, busy, keep-alive) | Dashboard (live) |
| Per-connector aggregates (request count, error count, bytes in/out, avg & max processing time) | Dashboard (live) |
| Per-socket (RequestProcessor) live table (stage, time, bytes, remote addr, vhost, method + URI + query + protocol) | Monitoring page (live) |
 | Per-application detail (state, start time, startup time, TLD scan time, session manager stats, JSP monitor stats, per-servlet wrapper stats) | Applications detail, Metrics tab / `GET /api/status/apps/{path}` |
 | `?XML=true` / `?JSON=true` machine output | replaced by the JSON API (it has no version yet and is not stable while the module is experimental) |

**New (no legacy equivalent)**

| Feature | manager2 page / API |
|---|---|
  | Browse and edit the whole live server configuration (services, engines, hosts, contexts, wrappers, valves, connectors, executors, aliases, lifecycle listeners, realms with sub realms, the context sub components — manager with its session id generator, resources, loader, cookie processor — the cluster and its full channel (membership, sender + transport, receiver, interceptors, deployer, manager template, cluster valves and listeners) on any container, the JNDI naming resources of the server and of each context, TLS: SSL host configurations with their certificates, and the upgrade protocols of a connector): property editing, structural add/remove, start/stop/restart of any component with a lifecycle, persistence to `server.xml` | Configuration page / `GET /api/config/*` (the legacy manager required hand-editing `server.xml` and a restart for anything beyond the host manager's "persist" button; TLS, realms and JNDI entries apply live, without a restart) |
  | Cluster membership and session replication overview: the members of every cluster of this node (local member first, name/address/ports, ready/suspect/failing flags, membership echo count), the membership service summary (multicast address and port when applicable) and the aggregate replication activity (replication valve request and timing counters, DeltaManager message counters, received queue, rejected sessions, replaced duplicate sessions) — read-only, polled every 10 s, empty state when the node is not clustered | Cluster page / `GET /api/status/cluster` |

## 3. Architecture

```
                +----------------------------------------------------------+
                |  webapps/manager2 (the WAR from modules/manager2)        |
  Browser  <--> |  index.html (SPA shell)   /login (LoginServlet)          |
  (same-origin  |  css/  js/  (static, no build step, no 3rd-party JS)     |
   fetch)       +------------------------+---------------------------------+
                                        | session cookie + X-CSRF-Token
                     +------------------+-------------------------+
                     |  ServletContainer (filters)                |
                     |  Audit -> CSRF -> security header filters  |
                     |  security-constraints on /api/* (FORM auth) |
                     +------------------+-------------------------+
                                        |
        +------------------------------+---------------------------------+
        |  org.apache.tomcat.manager2  (WEB-INF/lib/manager2.jar)        |
        |                                                                      |
        |  HomeServlet       /  + SPA deep links: login gate + shell          |
        |  LoginServlet      /login  +  /logout (LogoutServlet) + /error      |
        |  AppsApiServlet    extends HTMLManagerServlet                      |
        |    /api/apps/*        reuses deploy/start/stop/reload/undeploy/     |
        |                         expire/sessions/ssl/leaks logic             |
        |  HostsApiServlet   extends HostManagerServlet                      |
        |    /api/hosts/*       reuses add/remove/start/stop/persist          |
         |  StatusApiServlet  standalone                                     |
         |    /api/*            StatusSnapshot: same MBean queries as          |
         |                         StatusManagerServlet/StatusTransformer     |
         |                         but serializes typed JSON                  |
         |  ConfigApiServlet    standalone (direct container API)              |
         |    /api/config/*       live component tree, attribute updates,      |
         |                         structural add/remove, storeconfig         |
         +---------------------------------------------------------------------+
                                        |
                              JMX MBeanServer (ThreadPool,
                              GlobalRequestProcessor, RequestProcessor,
                              WebModule, Manager, JspMonitor, Wrapper)
```

Key decisions:

1. **Reuse, do not fork.** The new API servlets extend the existing
   `ManagerServlet` / `HostManagerServlet` (the same pattern
   `HTMLManagerServlet` already uses) and call the same protected methods.
   Container wiring (`ContainerServlet.setWrapper`) is inherited, so all of
   the existing safety logic — context name validation, `pathCheck`
   canonical-path containment, `tryAddServiced` races guard, "cannot
   undeploy the context running this servlet", "cannot stop/remove the host
   running this servlet" — is inherited for free. The one exception is
   `ConfigApiServlet`: it works on the whole `Server` tree (services,
   engines, connectors, executors, valves) which those servlets do not
   expose, so it is a standalone `HttpServlet` on the direct container
   APIs with its own guards (same "cannot touch the component hosting this
   webapp" rules, plus `LAST_SERVICE` / `BASIC_COMPONENT`).
2. **JSON built from typed objects, not parsed text.** Read-only endpoints
   build their JSON from the container/MBean API directly (as
   `StatusManagerServlet` already does). Mutating endpoints invoke the
   inherited protected methods with a `StringWriter` and wrap the result in
   a stable JSON envelope; the text is carried in `message` for display.
   That text is the only indication of the outcome, and it is read the way
   the Ant tasks of the legacy manager read it: the operation succeeded if
   the text starts with `OK -`, anything else is a 400 `OPERATION_FAILED`.
   The translations cannot be relied on for this (they translate the prefix
   of a failure, each in its own way), so the result text of these
   operations is always produced from the English bundle, whatever language
   the client asks for.
3. **No JSP.** The webapp contains static HTML/CSS/JS plus servlets. This
   removes a whole class of rendering surface and keeps the bundle small.
4. **No new Java dependencies** (JDK + existing Tomcat/Jakarta APIs only)
   and **no JS dependencies** (hand-written ES modules), so the Ant build
   stays self-contained and the attack surface stays minimal.
   The browser modules are separated into transport (`api.js`), shared
   configuration (`config.js`), localization (`i18n.js`), formatting
   (`format.js`), page lifecycle (`page.js`), accessible components (`ui.js`),
   routing (`router.js`) and shell boot (`main.js`). Pages own only their
   feature-specific state and rendering; see `FRONTEND.md`.
 5. **i18n** — every user-visible string lives in the
    `org.apache.tomcat.manager2` `LocalStrings` bundle. A request-scoped
    `LocaleFilter` resolves the browser's `Accept-Language` to the messages
    of one language (exact match, then language-only, then English), so API
    responses and the `#{key}` placeholders of the login / error / SPA
    templates — substituted server-side by `Html.render`, which also fills
    `{{lang}}` for the `lang` attribute — are localized per request. The
    browser loads the `manager2.ui.*` keys (and only those) from the public
    `GET /i18n` endpoint and renders its strings through `js/i18n.js`.
    The web application reads its messages from its own jar and keeps
    them itself (`Messages`, `Strings`). It does not take them from the
    `StringManager` of the server, which keeps the messages of a package
    for the whole JVM, first come first kept: a copy that was deployed
    again while the server ran was handed the messages of the copy before
    it, so that changed texts were the old ones, new texts were missing
    (in the API, `"message": null`; on the pages, the names of the texts)
    until the server was restarted. A language of a request that has no
    translation costs a look for its file and nothing else.
    Only text inherited from `HTMLManagerServlet` / `HostManagerServlet`
    operations still comes from the existing `org.apache.catalina.manager`
    bundles (already translated to 10 locales; the result text of a
    mutating operation is always English, see 2). The descriptions of the
    configuration editor are not stored in the code either: they are looked
    up dynamically by attribute name (`manager2.attr.<scope>.<name>` for
    component and JNDI entry attributes, `manager2.param.<name>` —
    optionally scoped as `manager2.param.<factoryKey>.<name>` — for the
    factory options of a JNDI resource); for the standard attributes these
    bundle messages override the English text of the MBean descriptors
    shipped with the container, and `TestManager2Descriptions` fails when a
    seeded copy drifts from the descriptor it was taken from.

## 4. JSON API

Base path: `/manager2/api`. All responses are `application/json;
charset=UTF-8`, `Cache-Control: no-store`. Mutations return an envelope:

```json
{ "ok": true, "message": "Deployed web application: /docs" }
```

Errors use `{"ok": false, "message": "...", "error": "DEPLOY_FAILED"}` with a
machine-readable `error` code and non-2xx status. A request body that is not valid JSON is answered with 400
`INVALID_JSON` and a message that quotes nothing of the body: the
message of the JSON parser repeats the text it has read, and the
bodies of this API hold passwords (of users, keystores, databases).
All servlets read the body through one helper (`Api.readJson`), which
also catches the `Error` that the parser throws for part of what it
rejects (an unknown escape, a raw tab, a body that ends inside a
string).

Every answer of the API is JSON, also for what no servlet of the API
answers: an account without the role that an address asks for (403
`FORBIDDEN`), an address below `/api/` that is nothing (404
`NOT_FOUND`), a method that an address does not take (405
`METHOD_NOT_ALLOWED`), any other error that a servlet hands to the
server (`REQUEST_REFUSED`) and an exception that nothing caught (500
`INTERNAL_ERROR`, with the exception in the log of the server and not in
the answer). `ApiErrorFilter` does this for what happens behind it, and
`ErrorServlet` for what the server refuses before a filter runs. They
were the HTML error pages of the server, the last one with a stack
trace. One answer is still not JSON: a request without a session gets
the login page with the status 200, because that is how FORM
authentication asks for a login; a client can tell by the content type.
The exception to that is a request without a session whose body the
server cannot keep until after the login (more than 4 KiB by default):
the server refuses it with 403, as it does for a missing role, and the
API answers 401 `UNAUTHENTICATED` in its place, which sends the page to
the login. It used to tell the administrator that the account lacks the
role.

The configuration and the cluster part use classes of three jars that a
Tomcat can be without (`catalina-ha.jar`, `catalina-tribes.jar`,
`catalina-storeconfig.jar`; the classic manager works without them). On
such a server `/api/config/*` and `/api/status/cluster` answer 501
`LIBRARY_MISSING`, naming the jars, and the log names them when the web
application starts; everything else works. The servlet of the
configuration cannot be loaded there, so it is loaded when the web
application starts (`load-on-startup`): the server then answers "not
found" for its addresses from the first request on, and `ErrorServlet`
puts the answer above in its place. These requests used to be answered
with an error page of the server at first and with "not found"
afterwards, and the cluster with 500.

In the addresses below `/api/apps/`, `{path}` names the application by
the name that its files have in the application directory (its base
name): `ROOT` for the application at the root of the host, `docs` for
`/docs`, `shop#admin` for `/shop/admin` (written `shop%23admin`) and
`shop##2` for version 2 of `/shop`. A request can name the application by
the `path` and `version` parameters as well, as the pages do; named
twice, it has to be the same application, or the request is refused with
400 `INVALID_PATH` and does nothing (the parameters used to win without
a word, so that `DELETE /api/apps/docs?path=/examples` removed
`/examples`). The server decodes an address and its parameters once and
the API does not decode them again: a second decoding made a space of a
plus sign, so that a deployment to `/a+b` created `/a b`. `root` in the
address is the application `/root`; for the root of the host it is only
understood together with an empty `path` parameter, which the pages of
earlier versions send. A request for an application that the host does
not have is answered 404 `APP_NOT_FOUND`, whatever it asks for; one that
names no application, or two, 400 `INVALID_PATH`; one whose body is not
JSON, 400 `INVALID_JSON`. (The errors used to be told apart by where in
the code they turned up, so that a body that was not JSON could be
called an invalid path, and an application that was not there was a 400
like every failure of the classic manager.)

| Method | Path | Role(s) | Purpose |
|---|---|---|---|
| GET | `/api/info` | any authenticated | server version, JVM, OS, host name/IP, uptime |
| GET | `/api/csrf` | any authenticated | current CSRF token |
| GET | `/api/hosts` | manager-gui | hosts: name, aliases, appBase, state, started (true while the host is accepting applications - the same `getState().isAvailable()` test the classic host manager uses) |
| POST | `/api/hosts` | manager-gui | add host: name, aliases[], appBase, manager, autoDeploy, deployOnStartup, deployXML, unpackWARs, copyXML; 409 `DUPLICATE` when the name of the new host is an alias of a host, or one of its aliases is the name or an alias of a host (a name leads to one host; the inherited operation only asks whether a host has the name). With `manager`, this web application is deployed to the new host as well, at the path it has here: a context file for it is written to the configuration directory of the host (the settings of `META-INF/context.xml` with the place of the files), and the deployer of the host is asked to look at it. The answer names the path; 400 `MANAGER_UNAVAILABLE` (nothing is added) when the files or the settings of this web application are not found, 500 `MANAGER_NOT_DEPLOYED` when the host was added and the manager could not be deployed to it. The inherited operation takes the manager from `WEB-INF/manager.xml` of the host manager, which names the classic manager and which this web application does not have: with the option, a host was never added |
| POST | `/api/hosts/{name}/start` | manager-gui | start host |
| POST | `/api/hosts/{name}/stop` | manager-gui | stop host |
| DELETE | `/api/hosts/{name}` | manager-gui | remove host |
| POST | `/api/hosts/persist` | manager-gui | write the configuration to `server.xml`: the save of `/api/config/store`, with its answer. (It was the operation of the host manager, which needs the `StoreConfigLifecycleListener` in `server.xml`; the default one has none, and there it answered "please enable StoreConfig") |
| GET | `/api/apps` | manager-gui | list the contexts of the host that this web application is deployed in: path, version, displayName, state, sessions, docBase, self |
| POST | `/api/apps/{path}/start` | manager-gui | start context (`?version=`) |
| POST | `/api/apps/{path}/stop` | manager-gui | stop context |
| POST | `/api/apps/{path}/reload` | manager-gui | reload context; 400 `NOT_RUNNING` for an application that is not running (the inherited operation would answer with the exception it ran into) |
| DELETE | `/api/apps/{path}` | manager-gui | undeploy context: the application is stopped, and its WAR file, its directory in the application directory of the host and its context file are deleted, as Undeploy of the classic manager does (what an application keeps outside that directory stays); the only `DELETE` below `/api/apps/` and only for this exact path (any other path is a 404, never an undeploy) |
| POST | `/api/apps/{path}/expire` | manager-gui | expire idle sessions: `{"idle": 30}`, in minutes; 400 `INVALID_VALUE` for anything but a whole number an `int` can hold (a fraction or a number that is too large would be cut down to zero, which ends every session) |
| POST | `/api/apps/deploy` | manager-gui | deploy from server: `{path, version, config, war, replace}` |
| POST | `/api/apps/upload` | manager-gui | multipart WAR upload: `war`, `path`, `version`, `replace`; 200 only when the application runs: 400 `NOT_STARTED` when it was deployed and did not start (it stays listed, stopped, to be looked at and undeployed), 400 `DEPLOY_FAILED` when it was not deployed; 415 `UNSUPPORTED_MEDIA_TYPE` for a request that is not a multipart form; 413 `UPLOAD_TOO_LARGE` for a file over the limit of the servlet (50 MiB as shipped; the message names the limit); 403 `SELF_COMPONENT` for the path of the manager itself, as for `/api/apps/deploy`: the manager does not stop, reload or undeploy itself, and is not replaced through itself either (the archive would be written over the application that handles the request, and with one that does not start the manager is gone) |
| GET | `/api/apps/{path}/sessions?sort=&order=` | manager-gui | session list, sorted on the server; the whole list is returned (there is no paging yet); a session that ended after the list was taken (it is still listed by its session manager and no longer answers when it was created or used) is left out, as the classic manager does |
| GET | `/api/apps/{path}/sessions/{id}` | manager-gui | session detail incl. attributes (name, class, and the text the value gives of itself, cut at 500 characters); a value that fails to give its text is listed with `unreadable: true` and a note in the place of the value, so that the other attributes are shown and this one can be removed; 404 `SESSION_NOT_FOUND` also for a session that ended since it was looked up |
| POST | `/api/apps/{path}/sessions/invalidate` | manager-gui | `{"ids": [...]}` |
| POST | `/api/apps/{path}/sessions/attributes/remove` | manager-gui | remove one session attribute: `{"id": "...", "name": "..."}`; the session id and the attribute name are free text (an attribute can be named `..` or `a/b`) and are sent in the body, never in the path (400 `MISSING_FIELD` when either is absent, 404 `ATTRIBUTE_NOT_FOUND`) |
| GET | `/api/status` | manager-gui, manager-status | compact live snapshot (see below); the request counters of a connector are those of its HTTP/1.1 or AJP requests and of its HTTP/2 requests together (Tomcat counts the latter in a group of their own, `Upgrade=h2`, which the status page of the classic manager leaves out, and so did this one: the rates of the Dashboard stayed near zero on a connector that browsers use with HTTP/2) |
| GET | `/api/status/workers` | manager-gui, manager-status | live per-socket (RequestProcessor) table. The servlet learns of processors and connectors that come and go from JMX, on the threads that register them, so each request works on a copy of the list of names taken under its lock, and a processor (or a connector, for `/api/status`) that goes away while it is read is left out instead of failing the request. A stream of HTTP/2 is no such processor (Tomcat registers none for it), so the table lists the requests of HTTP/1.1 and AJP only |
| GET | `/api/status/system` | manager-gui, manager-status | instant CPU and memory snapshot (cores, CPU loads, load average, thread counts; physical memory — total and free from the MXBean, plus the kernel's `MemAvailable` figure where exposed — swap, heap, non-heap, memory pools) |
| GET | `/api/status/cluster` | manager-gui, manager-status | cluster view: `{"clustered", "clusters": [...]}` — per cluster the members, the membership summary and (when a clustered context exists) the replication aggregate |
| GET | `/api/status/apps/{path}?path=&version=` | manager-gui, manager-status | detailed per-app: state, times, sessions, JSPs, servlets. The application is looked up among those of the host by its name (`path`, the empty path for the root application, and `version` for one of several versions of an application) and everything is read from the application itself: its own MBean, the one of its session manager, its servlets. Nothing of the request goes into a search for MBeans by pattern; 404 for a path that names no application |
| GET | `/api/status/history?since=` | manager-gui, manager-status | the status history that drives the Dashboard charts (with `since`, the time of the last sample that the client has, only the samples after it: the Dashboard asks for the window once and then for what is new, where it was sent the whole window, some sixty kilobytes, every two seconds; the history keeps at most 3600 samples, and the window is shortened to that): `{"tickMs", "windowMs", "samples": [...]}` with the samples of the last window that the server has collected in the background (every 2 s for 10 minutes unless the `tickMs` and `windowMs` init parameters of the `StatusApi` servlet say otherwise). A sample has `ts`, `heapUsed`, `heapCommitted`, `heapMax`, `threadsBusy`, `threadsMax`, `sessions` and the rates per second `rps`, `eps`, `bpsSent`, `bpsRecv`, which the server derives from the counters of two consecutive samples |
| GET | `/api/ssl/ciphers` | manager-gui | SSL ciphers per connector |
| GET | `/api/ssl/certs` | manager-gui | SSL certs per connector |
| GET | `/api/ssl/trusted` | manager-gui | SSL trusted certs per connector |
| POST | `/api/ssl/reload` | manager-gui | `{"tlsHostName": ...}` (omit = all) |
| POST | `/api/leaks` | manager-gui | reloaded-context memory leak candidates. A `POST`, as in the classic manager, because the check runs a full garbage collection: it needs the token of the session and cannot be started by a link |
| GET | `/api/resources?type={fqcn}` | manager-gui | global JNDI resources as `name:class` lines (the human readable status header the classic manager renders first is stripped) |
| GET | `/api/diagnostics/vminfo` | manager-gui | VM info text |
| GET | `/api/diagnostics/threaddump` | manager-gui | thread dump text |
| GET | `/api/logs` | manager-gui | server log files (JULI): name, size, modified, detected format (text/JSON) |
| GET | `/api/logs/file?name=&lines=&level=&search=` | manager-gui | parsed + filtered tail of one server log file: the most recent `lines` (default 500) matching records, ordered most recent first (time, level, thread, source, message, throwable), level counts. A line that is no record belongs to the record before it (a stack trace, console output); such lines are collected and joined once, and one record keeps at most 32 KiB of them at its beginning and 32 KiB at its end (8 KiB of one line), with the number of lines left out between the two, because a long run of them is common (console output) and can be written by a client that is not signed in (a login name with line breaks). Of a file, the last 16 MiB are read (`truncated` says when that is not all of it, `readBytes` and `totalBytes` how much it is). That part is held once, as its bytes, and gone through line by line; of the records only those that are sent are kept, so a request needs little more memory than the part it reads, whatever the filters are. The same holds for `/api/access-log/file` |
| GET | `/api/logs/download?name=` | manager-gui | the full, unfiltered raw server log file (`Content-Disposition: attachment`). A file can be read and downloaded when the list of its kind shows it: a file of the logs directory that is no log of the server (a heap dump, the log of an application, an archive), an access log asked for as a server log or the other way round, and a link that leads out of the directory are 404 |
| GET | `/api/logs/config` | manager-gui | the logging configuration: `file` (the file the log manager was started with, which the system property `java.util.logging.config.file` names and which is `conf/logging.properties` unless another one was chosen with `CATALINA_LOGGING_CONFIG`: its `path`, whether it exists, when it was modified, its text), `liveApply` (whether the log manager of this server can read it again without a restart, with a `note` when it cannot) and `contexts` (the loggers and their levels as the server has them now) |
| POST | `/api/logs/config/file` | manager-gui | `{"text", "modified"?}`: checks the text and writes it to `conf/logging.properties`, keeping the previous file as a backup; nothing is applied. The file is read and written the way the log manager reads it, every byte a character (ISO-8859-1), and a character that this encoding does not have is written as its `\u` escape; the file keeps the line ends it has, a symbolic link stays one (the file it leads to is written), a text that the file already has is not written and no backup is kept for it, and one save runs at a time. With `modified` (the time of the file as the client loaded it, which the page sends) a file that was changed since is not written over: 409 `FILE_CHANGED`. The answer has the new `modified`. 400 `INVALID_PROPERTIES` with every problem of the text when it would break logging (see §5.2, Logs) |
| POST | `/api/logs/config/apply` | manager-gui | makes the log manager read the saved file again |
| POST | `/api/logs/config/level` | manager-gui | `{"context", "name", "level"}`: sets the level of one logger of the running server; the file is not changed, so the level lasts until the configuration is applied or the server restarts. Answers the `level` and the `effectiveLevel` |
| GET | `/api/access-log` | manager-gui | access log files: name, size, modified, format, configured pattern, available fields. A file is a JSON log when its first line is JSON, and whatever the file is, each line is read as what it is: a line that is JSON as JSON, any other line with the pattern. (The first character of the file used to decide for all of it, and the first field of an access log line can be something that the client sent: one request with a brace there made the log of that day unreadable.) A line that begins like JSON and is none is passed over as text, in the server logs as well |
 | GET | `/api/access-log/file?name=&lines=&method=&status=&user=&session=&search=` | manager-gui | parsed + filtered tail of one access log file: records, status-class counts, method counts. The pattern of the valve becomes one regular expression per file; a line that would take the matcher too long (two values without quotes next to each other can be split in many ways, and a line that does not match in the end makes the matcher try them all, for seconds to minutes) is given up after a number of reads in proportion to its length and treated like a line that does not match; a `status` filter is a status (`404`) or its hundred (`4xx`), and anything else is 400 `INVALID_FILTER` (it used to match nothing, which looked like a log without such requests) |
 | GET | `/api/access-log/download?name=` | manager-gui | the full, unfiltered raw access log file (`Content-Disposition: attachment`) |
 | GET | `/api/users?name=` | manager-gui | configured `UserDatabase` JNDI resources (name, id, type, readonly, available, writable; `readonly` is what the file based and the database backed implementation are configured as, which for both is read-only unless `readonly="false"` is set; `available` is false while a database backed implementation cannot reach its database; `writable` says whether a change could be saved now) plus users (username, fullName, hasPassword, roles, groups, effectiveRoles), groups (groupname, description, roles, members) and roles of the selected database; the lists are made from one reading of the users and one of the groups (the members of a group are the users that name it), where every group was asked for its users and every user and group of the lists was looked up again, one at a time |
 | POST | `/api/users` | manager-gui | `{"username", "password", "fullName"?, "roles"?, "name"?}` create a user (409 when it exists); new roles are created on the fly; 400 `INVALID_VALUE` when the password or the full name contains a control character, a tab or a line break: the XML file of the database cannot hold them unchanged, and a single control character makes it unreadable at the next start; also when the password is empty or blank, here and when it is changed: an account with an empty password is open to anyone who knows its name |
 | DELETE | `/api/users/{username}?name=` | manager-gui | remove a user (404 when absent; 400 `SELF_REMOVAL` for the signed-in account) |
 | POST | `/api/users/{username}/password` | manager-gui | `{"password", "name"?}` change a user's password (stored as provided, same semantics as `tomcat-users.xml`; 400 `INVALID_VALUE` for a control character, as when creating a user) |
 | POST | `/api/users/{username}/roles` | manager-gui | `{"roles", "name"?}` replace the roles of a user (400 `SELF_LOCKOUT` when the user is the signed-in account and the new list would take away its access to this web application) |
 | POST | `/api/groups` | manager-gui | `{"groupname", "description"?, "roles"?, "name"?}` create a group (409 when it exists; 400 `INVALID_VALUE` for a control character in the description, as for a user) |
 | DELETE | `/api/groups/{groupname}?name=` | manager-gui | remove a group and detach it from all users (400 `SELF_LOCKOUT` when the signed-in account has its access to this web application through the group only) |
 | POST | `/api/groups/{groupname}/members` | manager-gui | `{"members", "name"?}` replace the members of a group (400 `UNKNOWN_GROUP_MEMBER` when a listed user does not exist; 400 `SELF_LOCKOUT` when the signed-in account would leave a group that is its only source of access) |
 | POST | `/api/groups/{groupname}/roles` | manager-gui | `{"roles", "name"?}` replace the roles of a group (400 `SELF_LOCKOUT` as for the members) |
  | POST | `/api/roles` | manager-gui | `{"rolename", "description"?, "name"?}` create a role (409 when it exists; 400 `INVALID_VALUE` for a control character in the description, as for a user) |
  | DELETE | `/api/roles/{rolename}?name=` | manager-gui | remove a role and detach it from all users and groups (404 when absent; 400 `SELF_ROLE_REMOVAL` when the signed-in account holds the role, directly or through a group) |
  | GET | `/api/config/tree` | manager-gui | the live component tree below `Server`: `{"tree": {id, type, className, name, state?, self?, basic?, children[]}}`; `self: true` on the context hosting this webapp; `basic` on every valve of an engine, host or context, `true` for its basic valve (the valve that does the work of the container: the pipeline runs it last, after the valves that were added, and it cannot be removed); a context carries its `manager` (with the manager's `sessionIdGenerator`), `resources`, `loader` and `cookieProcessor` as children (a running context always has all of them); the `Server` and each context carry a single `namingResources` node (the `NamingResourcesImpl`) whose children are the JNDI entries, keyed by JNDI name — `resource`, `resourceLink` (context only), `resourceEnvRef`, `environment`, `ejb`, `localEjb`, `serviceRef`; an engine, host or context that owns a cluster carries a single `cluster` child (an inherited parent cluster is not a child) whose children are the `channel` (holding `membership`, `sender` — with a `transport` child for a replication transmitter —, `receiver` and the repeatable `interceptor` nodes), the repeatable `clusterValve`, the `clusterManager` (with its `sessionIdGenerator`), the repeatable `clusterListener` and the repeatable `listener` |
| GET | `/api/config/node/{id}` | manager-gui | one node: `id`, `type`, `name`, `className`, `state`, `self`, `lifecycle` (whether the component supports the start/stop/restart operations: it implements `Lifecycle`, it is not the server, and it is not a part that the component it belongs to starts and stops, which a `loader`, `resources`, `namingResources` and `listener` node is), `affectsSelf` (whether a start or stop of the component would interrupt access to this web application itself — the service/engine/host/context that route it, the connector that serves it, a thread pool (`executor`) shared by that connector, the wrappers of its context and the session `manager` of its context; only a restart is allowed for it), `acceptsListener` (whether a lifecycle listener can be added), `acceptsSubRealm` (realm nodes only: whether the realm is a `CombinedRealm` and can hold sub realms), `sslEnabled` (connector nodes) / `isDefault` (SSL host config nodes), `global` (naming resources nodes: `true` for the server, `false` for a context), the bean's attributes as `properties[]` (`name`, `type`, `description` — localized from the message bundle by attribute name, see the i18n note in section 3, `writable`, `value`, and `param` for the free-form JNDI entry parameters). An attribute is `writable` when its descriptor says so, its type can be edited and the component has a method to set it; the descriptors list about a hundred attributes as writable that have none, and a change to one of those is refused like any other read-only attribute (400 `READ_ONLY`). A connector is different: it hands most of its attributes on to its protocol handler (`maxThreads`, `acceptCount`, the timeouts) and has no methods of its own for them, so its attributes are read and written by name, on the connector and through it on the handler, as the connector's MBean does; the attributes that the protocol of the connector does not have (the AJP ones on an HTTP connector) are not listed and a `children[]` summary: the nodes directly below this one, each as the tree has it and without what is below it (the whole part of the tree below the node used to be sent, so that the detail of the server was the tree once more). Every JNDI entry type lists the string parameters it has set (the `ResourceBase` property map, the RefAddr keys the JNDI factories consume) as `param` properties; a JNDI `resource` additionally lists the closed option set (RefAddr keys) of its effective first-party factory (the explicit `factory` parameter, or the factory `ResourceFactory` dispatches the type to, e.g. `javax.sql.DataSource` → `BasicDataSourceFactory`) as `param` properties |
| POST | `/api/config/attribute` | manager-gui | `{"id", "name", "value", "confirm"?}` — set one writable property on the live component (the change takes effect immediately); the `name` of an engine, a host, an application and a servlet and the `path` of an application are read-only (400 `READ_ONLY`): the parent, the mapper and JMX know such a component by the name it was added with, and the setter only stores a new one, so nothing would find the component under the name it then shows; the other names (`name` of a service, an executor, a JNDI entry) and `defaultHost` additionally require `confirm` to equal the name of the component as the tree shows it, as a removal does; a change of where a listening connector listens (`port`, `portOffset`, `address`) is stored and answered with the note that the connector stays where it is until Tomcat is started again (it opens its port then, and a restart of the connector keeps it open), and the tree goes on showing the connector under the port it listens on; 403 `SELF_COMPONENT` for the attributes this web application needs as they are (`name`, `path`, `privileged` and `docBase` of its own context, `available` of its own servlets); a change that is refused changes nothing: a new value for a valve is first tried on a fresh instance of its class, and when the component itself refuses a value (400 `SET_FAILED`) the previous value is put back; a component that does not take a value does not always say so (a connector given a queue length of zero, the generator of session ids given a length of one, the thread limit of a connector that uses a shared thread pool), so the value is read again after the change, and when it is what it was and not what was asked for the answer is 400 `VALUE_NOT_TAKEN` (it used to be "updated"); a change that would make an address filter valve (`RemoteCIDRValve`, `RemoteHostValve`) on the way to this web application deny the address the request comes from is undone and refused (403 `SELF_LOCKOUT`); a TLS attribute of a running, TLS enabled connector is re-validated by reloading the affected host configuration and the previous value is restored (400 `UPDATE_FAILED`) when the new value does not validate. For a JNDI entry, editing an attribute (or a `param` — an empty value removes it) is applied by removing and re-adding the entry (the `NamingContextListener` reacts to the property-change events to rebind the live JNDI environment); the previous state is restored (400 `UPDATE_FAILED`) when the re-add fails (e.g. the new JNDI name is already in use) |
 | POST | `/api/config/child` | manager-gui | `{"parent", "type", ...}` — add a `service` (created together with an engine of the same name), `host` (the name is taken in lower case, as Tomcat stores it; 409 `DUPLICATE` when the engine has a host of that name, whatever the case, and when the name or one of the `aliases` already leads to a host, as its name or as one of its aliases), `context` (the `path` is taken the way Tomcat names an application: without slashes at the end, and `/` or `/ROOT` for the root application; 409 `DUPLICATE` when the host has an application of that name, however the path was written; 400 `INVALID_PATH` for a path that does not start with `/` or contains `..`, a space, `//` or `#`, the character that stands for a slash in a folder name and marks a version; the docBase is auto-created, by default the folder the automatic deployment would deploy the application from, `ROOT` for the root application and `api#v1` for `/api/v1`), `wrapper` (a servlet: `name`, `servletClass`, `loadOnStartup`, `urlPatterns[]`; 409 `DUPLICATE` when a pattern already leads to a servlet of the application, 400 `INVALID_VALUE` when the context refuses a pattern, and then nothing is added; the answer says that an added servlet is not part of the application's `web.xml`, is gone when the application is restarted or reloaded and is not written by a save), `valve` (instantiated from `className`; an optional `attributes` object, keyed by the property names of the node detail, is applied before the valve is added, because a valve works from the moment it is in the pipeline; an address filter valve is refused on the way to this web application when it would deny the address the request comes from, which an unconfigured one always does: 403 `SELF_LOCKOUT`), `connector` (destroyed again when it does not start, so that it does not keep the port it bound), `executor`, `alias`, `realm` (any container, or a `CombinedRealm` for a sub realm; instantiated from `className`), a context sub component — `manager`, `resources`, `loader` or `cookieProcessor` (parent: a context) or `sessionIdGenerator` (parent: a manager; all instantiated from `className` and **replacing** the current instance, since a context/manager holds exactly one of each) — or `listener` (any parent whose component implements `Lifecycle`; instantiated from `className` and registered, not started); a `cluster` (parent: an engine, host or context) is instantiated from `className` (default `SimpleTcpCluster`) and attached via `setCluster`, which starts the channel and applies the cluster defaults (the addition is rolled back + 400 `START_FAILED` when it cannot start), and its sub components are added by `className` with a sensible default — `channel` (default `GroupChannel`, replacing the current one), `membership` (default `McastService`, parent: the channel), `sender` (default `ReplicationTransmitter`, parent: the channel), `receiver` (default `NioReceiver`, parent: the channel), `interceptor` (parent: the channel, repeatable), `clusterValve` (a `Valve` that is a `ClusterValve`, parent: the cluster, repeatable; 400 `INVALID_CLASS` otherwise), `deployer` (default `FarmWarDeployer`, parent: the cluster), `clusterManager` (default `DeltaManager`, parent: the cluster), `transport` (default `PooledParallelSender`, parent: the sender) and `clusterListener` (parent: the cluster, repeatable); the single-valued slots replace the current instance; structural components are started immediately and the addition rolled back when the start fails (the roll back removes the added component only: a component that holds the same name, added in the meantime, stays). Replacing the `manager`, the `loader` or the `resources` of a running context is refused (400 `CONTEXT_RUNNING` — stop the context first; they are started with the context); replacing the `manager` or `loader` of this webapp's own context is refused (403 `SELF_COMPONENT` — it would destroy the admin session / the running classes). A `sslHostConfig` (parent: a connector) optionally carries an initial `certificate` object; its `hostName` is a host name or one for the hosts of a domain (`*.example.com`, which is how Tomcat finds the configuration for a host that has none of its own); on a running connector the TLS configuration is validated and applied without a restart (400 `ADD_FAILED` + rollback otherwise); the first certificate is required for a running connector (400 `INVALID_VALUE`). A further `certificate` is added with the crypto type in the `type` field (`RSA`, `DSA`, ...); a request that says `certificate` there names no type and asks for the default one, which Tomcat only takes for the first certificate of a configuration (400 `ADD_FAILED` with its reason otherwise). A `preSharedKey` (parent: a `sslHostConfig`; the `type` field carries the child component type, since a pre-shared key has no crypto type) requires `identity` and a hexadecimal `key` (400 `MISSING_FIELD` when either is missing) and accepts an optional `digest` (`SHA256` — the default — or `SHA384`); a second key with the same identity is 409 `DUPLICATE`; on a running, TLS enabled connector the key is applied at once (400 `ADD_FAILED` + rollback when the SSL context rejects it). An `upgradeProtocol` (parent: a connector) is instantiated from `className` (default `org.apache.coyote.http2.Http2Protocol`, the only `UpgradeProtocol` shipped with Tomcat) and registered through `AbstractHttp11Protocol.addUpgradeProtocol`; a connector whose protocol handler is not the HTTP/1.1 variant does not accept one (400 `BAD_PARENT`), a class that is not an `UpgradeProtocol` is 400 `INVALID_CLASS`, a second protocol with the same name (e.g. a second `h2`) is 409 `DUPLICATE`; an upgrade protocol is only referenced when the connector is initialised, which is when Tomcat starts, so no live activation is attempted: the protocol is used once the configuration has been saved and Tomcat is started again (a restart of the connector does not read it, and the note of the add dialog says the same). A JNDI entry (`parent`: a `namingResources` node) — `resource`, `resourceLink` (refused at the server level, 400 `BAD_PARENT`), `resourceEnvRef`, `environment`, `ejb`, `localEjb` or `serviceRef` — requires `name` (400 `INVALID_NAME`) and `jndiType` (400 `MISSING_FIELD`); a `resourceLink` additionally requires `global`; a `factory` (a `resource` parameter / `resourceLink` attribute) must be loadable (400 `INVALID_CLASS`); a `params` object carries the entry's generic string parameters (the `ResourceBase` property map) for any entry type — validated against the closed option set of a first-party factory for a `resource` (the factory that is named, or the one Tomcat uses for a `javax.sql.DataSource` when none is), free-form otherwise; a JNDI name already in use is 409 `DUPLICATE`, a missing `jndiType` 400 `MISSING_FIELD`; the entry is registered and bound in the live JNDI environment at once |
 | DELETE | `/api/config/child` | manager-gui | `{"id", "confirm"}` — remove a component (containers are stopped recursively; a removed connector is also destroyed, which is what releases its port, and so is a removed service, with its connectors; the JNDI name of a removed JNDI entry is unbound from the live JNDI environment); `confirm` must equal the name the tree shows for the component, or its type where it has none (a listener of a class without a name), at every removal: 400 `CONFIRM_REQUIRED` otherwise; 400 `LAST_SERVICE`, 403 `SELF_COMPONENT` (what a stop is refused for, since a removal stops the component first: the service, engine, host and context that lead to this web application, the connector the request arrived on, a thread pool shared by that connector and the servlets of this web application), 400 `BASIC_COMPONENT` (the valve the tree marks as `basic`), 400 `LAST_REALM` (the container would be left without a realm, or a combined realm without a sub realm), 400 `REQUIRED_COMPONENT` (the context's `manager`/`resources`/`loader`/`cookieProcessor`, a manager's `sessionIdGenerator` and the `namingResources` node itself are required and cannot be removed; neither can the engine of a service, with or without hosts: the service does not work without it, and it is the service that is removed; and neither can the authenticator valve of a context: it is the only component that enforces the security constraints of the web application, so without it every protected resource is open to anyone; nor a lifecycle listener that Tomcat installed itself, such as `ContextConfig`, `HostConfig` or `MapperListener`: these are the listeners the configuration writer never writes, because Tomcat installs them again at the next start, and their component does not work without them), 400 `SSL_DEFAULT` and 400 `SSL_LAST_CERTIFICATE` guards apply; removing the last SSL host configuration of a running, TLS enabled connector switches it back to plain HTTP; a `cluster` (which stops the cluster and its channel) and its single-valued children (`channel`, `membership`, `sender`, `receiver`, `deployer`, `clusterManager`, `transport`, `clusterListener` and the static `member`) can be detached from their parent, but a `clusterValve` or `interceptor` has no removal API on a running cluster and is refused (400 `REMOVE_NOT_SUPPORTED`) |
  | POST | `/api/config/lifecycle` | manager-gui | `{"id", "op"}` — `start`, `stop` or `restart` one component (a restart is a stop, when the component is running, followed by a start); not every change takes effect until the affected component is restarted, so the operation makes the restart explicit; 400 `NOT_A_LIFECYCLE` when the component does not implement `Lifecycle`, 400 `INVALID_OP` for an unknown operation, 400 `START_FAILED` / `STOP_FAILED` when the component does not start (stop), 400 `SERVER_COMPONENT` for any of the three operations on the server itself (it cannot be restarted from inside: stopping it ends a standalone Tomcat, which then does not come back), 400 `DEPENDENT_COMPONENT` for any of the three on a `loader`, `resources`, `namingResources` or `listener` node (a part that is started and stopped by the component it belongs to; stopped alone it leaves a running application without its classes or its files, closes the shared resources of the server and leaves them bound, or lets the request mapping go stale), 403 `SELF_COMPONENT` for a `start` or `stop` of a component that would interrupt access to this web application itself (the service/engine/host/context that route it, the connector that serves it and the wrappers of its context) — a `restart` of such a component remains allowed: the client's connection may be interrupted during the operation, but the component is running again at the end and the client reconnects (re-logging in when the admin session was reset by the restart) |
  | GET | `/api/config/store/preview` | manager-gui | `{"xml", "files", "restartsManager"}` — the resulting `server.xml`, the external context files that would be written (those of the web applications that were changed through this API and not saved yet; none when nothing was changed), and whether the save restarts the manager (the file of its own context is among them); read-only, the external files are captured in memory and nothing is written |
 | POST | `/api/config/store` | manager-gui | persist the live state (`{ok, file, backup}`) to `conf/server.xml` of the server that this web application runs in (its base directory, also for a server that is embedded in a program; the same holds for `conf/logging.properties`): a timestamped backup of the previous `conf/server.xml` is kept and each context stays in its current location — inline in `server.xml` if defined inline, its own file otherwise. Unlike regular StoreConfig, a context that is not part of `server.xml` is only written when it was changed through this API since it was last saved: its own file is rewritten (with a backup), or, for an application that was deployed without one or whose file is inside the archive it was deployed from (where nothing can be written), a file for it is created in the configuration directory of its host, which is the one Tomcat reads first when it deploys the application. Every other application is left exactly as it is |

Node ids are path-based: `server/service/Catalina/engine/Catalina/host/localhost/context/+manager2`.
Each segment is the component's name, URL encoded, with a `/` written as
`+` (the server refuses `%2F` in an address). A space is written as `%20`
and a `+` of the name as `%2B`, so that a `+` in an id always is a slash:
the servlet `Faces Servlet` is the segment `Faces%20Servlet`, and the
applications `/my app` and `/my/app` are `+my%20app` and `+my+app`. The name of a
context is the name its host holds it under: the context path, followed
by `##` and the version for a versioned web application (`/app##2`, the
segment `+app%23%232`), so that the versions of an application deployed
side by side have separate ids; the root context is a bare `+`. The tree
displays a context as its path and version (`/app##2`, the root context
as `/`), which is also the text a removal asks to confirm. Clients
percent-encode each segment when building a URL so the container's single
path decode yields the (id) segments the server expects.

A node has one id, the one the tree gives it: a `service` is only found
directly below the server and an engine under its name, nothing follows
the name of an alias, and a position is written as the tree writes it
(`0`, not `00`). Anything else is the id of nothing (404 `NOT_FOUND`).

Parts that have no name (valves, listeners, connectors, certificates,
pre-shared keys, upgrade protocols, sub realms, interceptors and the
valves, listeners and members of a cluster) are addressed by their
position, and a position is another part after one before it was removed
or added, by a second administrator, in another tab or by the server
itself. A page that still shows the old tree would stop, change or remove
something else than the row it shows. The detail of a node therefore
carries a mark of the component it stands for (`ref`, which says nothing
about the component: it tells two objects apart), and a change that sends
the mark back (`ref` for the node of an attribute change, a lifecycle
operation and a removal, `parentRef` for the parent of a new child) is
only made when the id still leads to that component: 409 `STALE_ID`
otherwise, and nothing is changed. The page sends the mark with every
change and loads the tree again when it is told that it is out of date. A
request without a mark is made as before.

An `alias` node (`.../host/{h}/alias/{alias}`) is one more name of its
host, not a component of its own, and its id is not a second id of the
host. Its detail is the name alone: no `className` (in the tree
neither), no `state`, no `lifecycle`, no properties and no children. What is addressed to it does not reach the
host: an attribute update answers 404 `ATTRIBUTE_NOT_FOUND`, a child for
it 400 `BAD_PARENT` and a lifecycle operation 400 `NOT_A_LIFECYCLE` (so
that a stop the host refuses for itself cannot be had through one of its
aliases). Removing the node removes the name from the host.

A name leads to one host. Tomcat keeps the names of hosts and their
aliases in lower case and maps each of them once: a name that is taken is
skipped without an error when it is given to a second host, and an alias
is removed from the mapping by its name, whichever host it leads to. So
an alias is refused (409 `DUPLICATE`, naming the host that has it) when
it is the name or an alias of any host of the engine, in any case, and
the answer to an add names the alias as it is stored. Two hosts can still
list the same alias when a configuration file says so; when it is removed
from one of them, the other one is given it again, so that the name leads
where the configuration says it does.

A `context` node may stand in for an application that could not be
deployed. When the context file of an application cannot be read, the
deployer of the host keeps a placeholder for it (`FailedContext`, state
`FAILED`), so that the application is listed and can be removed or
deployed again. The placeholder has a name, a path, a version and the
place of its files, and none of the parts of an application (no
pipeline, no JNDI resources, no manager, loader or resources), so it is
handled as what it is: the tree lists it without children, its detail
shows `path`, `webappVersion`, `docBase` and `configFile` (read-only)
and reports neither `lifecycle` nor `acceptsListener`, ids below it
answer 404, and a lifecycle operation or a child for it answers 400
`NOT_DEPLOYED` with the advice to correct the files of the application
or to remove the entry. It can be removed, and a save leaves it out
(it is not part of `server.xml`, and it has nothing to write).


`GET /api/status` (the poll endpoint, kept small — typically 1–2 KB):

```json
{
  "ts": 1726012345678,
  "jvm": {
    "heapUsed": 201326592, "heapCommitted": 402653184, "heapMax": 805306368,
    "nonHeapUsed": 117440512,
    "pools": [ { "name": "G1 Eden Space", "type": "GENERATION",
                 "init": 0, "committed": 285212672, "max": -1, "used": 184549376 } ]
  },
  "connectors": [
    { "name": "http-nio-8080",
      "threads": { "max": 200, "current": 10, "busy": 3, "keepAlive": 2 },
      "requests": { "count": 1520, "errors": 4,
                    "bytesReceived": 912345, "bytesSent": 8923456,
                    "processingTime": 1450, "maxTime": 480 } }
  ],
  "apps": [ { "path": "/docs", "host": "localhost", "state": "RUNNABLE",
              "activeSessions": 7 } ]
}
```

A rate needs two samples that are about one collection period apart. A
sample that follows the one before it by less than a quarter of the
period (the collection catching up after the JVM stood still) gets no
rate, and the next one is measured from the last regular sample; samples
further apart than three periods (or 30 seconds, whichever is more) give
no rate either. The collection runs with a fixed delay, so a pause is not
followed by all the collections it has missed.

`/api/status` exposes monotonic counters and the server-side timestamp. The
rates that the Dashboard charts show (requests/s, errors/s, bytes/s) are not
computed by the page: the server derives them from the counters of two
consecutive samples of its status history (`/api/status/history`), and a
counter that went backwards (a connector that was restarted) gives a rate
of 0, not a negative one.

The thread figures of a connector (`threads.max`, `current`, `busy`) are
`null` where the connector cannot give them: an endpoint answers -1 for
what it cannot tell (its maximum, when its pool is an `<Executor>` of the
service, in which case the maximum of that pool is reported; the counts,
when its executor is no pool, as with virtual threads) and -2 when it has
no executor (a stopped connector), and those are not numbers of threads.
`threads.pool` names the pool the threads are of: connectors that share a
pool report the same threads, and the history counts them once
(`threadsBusy`, `threadsMax`; `null` when no connector can count). The
pages print a dash for a figure that is not there.

## 5. User interface

### 5.1 Shell

- Top bar: Tomcat logo (the `tomcat.svg` mascot from the root webapp, also
  used as `favicon.ico` and on the login page) + product name, server
  identity (version, host, uptime), a logout button and the theme toggle.
  The uptime goes on while the page stays open (it showed the figure of
  the moment the page was loaded). There is no search.
- Left navigation (collapses to bottom tab bar under 900 px — slightly
  above the old 768 px breakpoint so iPad portrait and small tablets get
  the phone layout): Dashboard,
  Applications, Hosts, Configuration, Users, Monitoring, Cluster,
  Diagnostics,
  Logs, Access log. Each item has a multi-shape 24×24 icon built from
  small shapes (charts, app tiles, server units with LEDs/slots, a toothed
  gear, people, an activity pulse, connected nodes, a beetle, log lines
  and an access-log document with an arrow). Every icon uses one accent
  hue — the associated tab colour (dashboard blue, apps violet, hosts
  teal, configuration slate, users
  pink, monitoring green, cluster olive, diagnostics amber, logs cyan,
  access log indigo,
  with lighter values in the dark theme), with a softer tint of the same
  hue for overlapping background shapes; the active item uses that hue on
  its label and soft background as well. The navigation is always an
  icons-only 60 px rail (the
  labels are kept as `aria-label`): a 220 px rail of text is too costly at
  every width, and ten labels are not legible at phone widths. In
  landscape viewports, hovering the rail — or landing keyboard focus in
  it — pops the sidenav out at full width (220 px) and label over the
  content as a `position: fixed` flyout; the content is pinned to the
  second grid column, so the grid and the view are never resized. Portrait
  viewports keep the rail collapsed, and the bottom tab bar is icons-only
  as well.
- History-API routing (deep links work), one `index.html`, no full page
  reloads. `login.html` is the FORM-login page (see §7); it POSTs to
  `j_security_check` and redirects back to the original URL.
- A page handler receives a `PageLifecycle` as its fourth argument. The
  lifecycle owns the page's listeners, timers, polling and in-flight request
  signal. The router disposes the previous lifecycle before starting the next
  page and aborts its requests. Every navigation has a number and a view
  element of its own: a handler that finishes after a later navigation has
  started is disposed immediately, cannot move the navigation highlight or
  focus, and can only write to its detached view. An address inside the
  application that is no page starts a navigation in the same way. The
  feature inventory and the page/module contract are in `FRONTEND.md`.

### 5.2 Pages

**Dashboard** (default view)
- KPI cards: heap used (gauge vs max), busy threads (gauge vs max) per
  connector, total active sessions, request rate, error rate.
- Live line charts (2 s cadence, the last 10 minutes; both are the
  defaults of the status history, see §6): heap used /
  committed, busy threads per connector, request rate, error rate,
  bytes in/out per connector. The rate / bytes series are derived from
  counter deltas, so the first sample (no baseline yet) is not plotted -
  those charts start with the first measurable rate instead of an
  inaccurate 0.
- Context state strip: one dot per application (green running / red stopped
  / grey), click-through to Applications.

**Applications**
- Table: context path (link), display name, version, state, active
  sessions, docBase, in the order the server gives (by path, then by
  version). There is no filter box, and the columns cannot be sorted.
- Row actions: start / stop / reload / undeploy (confirm modal, undeploy
  says that the files of the application are deleted and asks for typing
  the context path), sessions.
- Deploy wizard (modal, two tabs): *Upload* (file picker, progress
  bar, optional version + replace; no drag-and-drop) and *From server* (path,
  version, WAR file/dir, context config file, replace).
- The list is asked for again every ten seconds while the tab is visible,
  and drawn again only when it has changed, so that an application that
  was stopped or deployed somewhere else shows up, and a list that has not
  changed is left alone with whatever is open on it. After an action that
  failed the list is loaded again, since the failure may come from a row
  that was out of date.
- Detail view (route `/apps/{host}/{path}`) with tabs. The `{path}` part of
  the address is the name the application has as a WAR file or folder in
  the application directory of its host: `ROOT` for the root application,
  `docs` for `/docs`, `shop#admin` for `/shop/admin` (written `shop%23admin`
  in the address), and `shop##2` for version 2 of `/shop`: the versions of
  an application share its context path, so the version is part of the
  address of the page, of its title (`/shop##2`), of what a confirmation
  asks to type, and of every request the page makes (`version`). The
  context path itself cannot be used: with a slash in
  it, it would have to be written with `%2F`, and Tomcat refuses an
  address with an encoded slash before any page or API is asked. The same
  name stands in the addresses of the API requests of the page, which
  carry the context path as the `path` parameter. The tabs:
  - *Overview*: state, paths, version, links.
  - *Sessions*: table that can be sorted by id, user, creation time, last
    accessed and max inactive interval (the server also sorts by new,
    locale, used time, inactive time and TTL, which the page does not
    offer; a header is sorted by with the keyboard as well, Enter or the
    space bar on it, and says its order to a screen reader),
    row click opens a drawer with attributes (remove attribute, invalidate
    session; the id of the row is the way of the keyboard to it), bulk
    invalidate, "expire idle ≥ N minutes".
  - *Metrics*: per-servlet table (request count, processing time, max time,
    error count, load time, class-load time), JSP stats, session manager
    stats, startup/TLD-scan times.

**Hosts**
- Table: name, aliases, appBase, state.
- "Add host" modal with all parameters from the legacy add form
  (name, aliases, appBase, manager, autoDeploy, deployOnStartup,
  deployXML, unpackWARs, copyXML). With *manager* the new host gets this
  web application, at the path it has here: an instance manages the
  applications of its own host, as the classic manager does, and the
  classic host manager gives a new host the classic manager in the same
  way.
- Row actions: start/stop/remove (own host shown as protected, as today).
- "Persist configuration to server.xml" button with confirmation.

**Configuration**
- Two-pane layout (component tree card + detail card, stacked below
  1100 px). Header: *Reload* and *Save to server.xml*.
- Tree: the live component tree below `Server` (services, engines,
  hosts, contexts, wrappers, valves, connectors, executors, aliases,
  listeners, realms, the context sub components (manager, resources,
  loader, cookie processor; the manager's session id generator under
   the manager), the TLS branch of a connector (SSL host
   configurations with their certificates and pre-shared keys), and the
   upgrade protocols of a connector). Each row: a type badge, the name, a state badge
   for lifecycle components, and a "this app" badge on the context
   hosting this webapp. Nodes expand/collapse, from the tree as it
  was loaded last (the server is not asked again for a branch); the
  `Server` node starts expanded. The tree is used with the keyboard as
  well as with the mouse: it is one stop of the Tab key, the arrow keys
  move along the rows (up, down, Home, End), right opens a branch or
  goes into it, left closes it or goes to the row it belongs to, and
  Enter or the space bar shows the settings of the row. To a screen
  reader it is a tree (`role="tree"`, a `treeitem` for every row with
  its level, whether it is open, and whether it is the row whose
  settings are shown); the arrows next to the rows are for the mouse
  and are neither a stop of the Tab key nor read out. After a removal
  the keyboard is on the row that the removed part belonged to. The row
  whose settings are shown is not marked for the eye yet. A container only shows the realm it
  owns; an inherited parent realm is not a child (the same
   comparison storeconfig uses to decide whether to write a `<Realm>`
   element). A `realm` node shows its sub realms when it is a
   `CombinedRealm` (e.g. a `LockOutRealm` wrapping a
   `UserDatabaseRealm`). A running context always shows its four sub
   components (the defaults — `StandardManager`, `StandardRoot`,
   `WebappLoader`, `Rfc6265CookieProcessor` — are created at context
   start). The `Server` and each context also show a `namingResources`
   node (the JNDI environment, `NamingResourcesImpl`) whose children are
   the JNDI entries, shown under their JNDI names. An engine, host or
   context that owns a cluster shows a `cluster` node (an inherited
   parent cluster is not a child); the cluster shows its `channel` (with
   the `membership`, `sender` + `transport`, `receiver` and the
   repeatable `interceptor` nodes), the repeatable `clusterValve`, the
   `clusterManager`, and the repeatable `clusterListener` and `listener`
   nodes. The channel's sub components (`GroupChannel`, the
   `McastService` membership, the `NioReceiver`, the `PooledParallelSender`
   transport and the interceptors) have no modeler descriptor, so their
   common knobs are exposed through an explicit attribute list (the same
   mechanism as the TLS components).
- Detail: the class name, the component's attributes rendered as an
  editable property list (boolean → checkbox, numeric → numeric input,
  `String` → text input, `String[]` → comma separated input; non
  writable attributes shown read-only) with a per-property *Apply*,
  and a children chip row for drilling down. Changes are applied
  immediately to the running server; writing back the current value is
  suppressed client-side ("No changes to apply."), and so is applying
  the empty field of an attribute that has no value (it was sent as an
  empty text, which gave the attribute a value). The detail that is
  shown is the one of the component that the tree marks: an answer for a
  component that was chosen before it and that arrives later is dropped
  (it used to replace the detail, buttons included). The attributes
  `name`, `path` and `defaultHost` are treated as risky and require a
  type-to-confirm. What is typed is the name of the component as the
  tree shows it (the name of the engine for its `defaultHost`), which is
  also what a removal asks for; the page sends it as `confirm`, and the
  server checks it.
- *Lifecycle*: components that implement `Lifecycle` (the node detail
  reports this as `lifecycle`) show **Start** / **Stop** / **Restart**
  buttons in the detail card header, since not every change takes
  effect until the affected component is restarted. The `Server` node
  is the exception and shows none of them: the server cannot be
  restarted from inside, since stopping it ends a standalone Tomcat
  (its node detail reports no `lifecycle`). An `alias` node shows none
  of them either, and no class, no state and no properties: it is a
  name of its host, not a component, and its detail says so and offers
  *Remove* only. Neither
  does a `loader`, `resources`, `namingResources` or `listener` node:
  the component it belongs to starts and stops it, so that component
  is restarted instead. Start is
  disabled
  while the component is running; Stop while it is stopped. Start and
  Stop are additionally disabled (Restart stays enabled) for the
  components that would interrupt access to this page (the node detail
  reports this as `affectsSelf`: the service/engine/host/
  context that route it, the connector that serves it and the wrappers
  of its context, and two components the request needs without
  passing through them: a thread pool shared by that connector and
  the session manager of this web application). The first are the components the request passes
  through, told by what they are and not by their names: the
  connector is the one the request arrived on (it listens on the port
  and the address the request was received on; every connector of the
  service counts when that cannot be told), and the service and the
  engine are the ones above the host of this web application. A
  second connector of the same service, or another service whose
  engine has a host of the same name, can be stopped, started,
  removed and given a TLS configuration like any other. Restarting such a component interrupts the
  connection mid-operation; the page then polls the server back,
  reconnects, and re-logs in when the restart reset the admin session
  (service, engine, host or the context itself). Stop asks for
  a plain confirmation; Restart for typing the component's display
  name.
- *+ Add* (shown for nodes that can have children) opens a modal with
    the child types valid for the selected node (server → service;
    service → connector, executor; engine → host, realm, valve, cluster;
    host → context, alias, realm, valve, cluster; context → wrapper,
    realm, manager, resources, loader, cookieProcessor, valve, cluster;
    manager → sessionIdGenerator; connector → sslHostConfig,
    upgradeProtocol; sslHostConfig → certificate, preSharedKey;
    cluster → channel,
    deployer, clusterValve, clusterManager,
    clusterListener; channel → membership, sender, receiver, interceptor;
    sender → transport; clusterManager → sessionIdGenerator;
    namingResources → resource, resourceLink (context only),
    resourceEnvRef, environment, ejb, localEjb, serviceRef; and a
    `CombinedRealm` node → realm for a sub realm) and
  the type's fields. In addition, a `listener` type is offered for
  every node whose component implements `Lifecycle` (all structural
   types except `alias`, and except the cluster's sub components — only
   the `cluster` node itself, not its `channel`/`clusterManager`/...,
   offers a `listener`; for a `listener` node the server reports this
  as `acceptsListener`, since a listener's class may or may not be a
  `Lifecycle`; likewise a realm node offers the `realm` child only when
  it reports `acceptsSubRealm`, since only a `CombinedRealm` holds sub
  realms). A `valve`, `listener` or `realm` is instantiated from the
  class name (public no-arg constructor, server class loader) and
  registered with the parent; unlike the structural types a `listener`
  is not started. A realm added to a container is started by the
  container (which wires it up and drives its lifecycle); a sub realm
  is given the combined realm's container and a distinct realm path
  (for JMX naming) and started while the combined realm is running.
  Nesting is capped at 3 realm levels, the same bound the XML parser
  applies (and the system property that changes it there changes it
  here). The levels are counted from the realm of the container down to
  the realm that gets the new one. Structural components are started immediately; when the
  start fails the addition is rolled back server-side and a controlled
  error is returned. Below a component that is stopped a new one is
  added and left as it is: it starts when that component is started. A servlet (`wrapper`) is added with its URL
  patterns or not at all: a pattern leads to one servlet (Tomcat would
  hand a pattern that is in use to the newcomer without a word, the
  rule that lets a `web.xml` replace a default), and when the context
  refuses a pattern the servlet and the patterns given before it are
  taken out again. Removing a servlet removes its patterns: a context
  keeps the patterns of a removed servlet and stumbles over them when
  one is given to another servlet, so a pattern that is still listed
  for a servlet that is gone counts as free.
- *Cluster*: a container has one cluster, so a second one is refused
  (409 `DUPLICATE`) and not put in the place of the first. The parts a
  cluster is wired with when it starts (`channel`, `membership`,
  `sender`, `receiver`, `transport`, `interceptor`, `deployer`,
  `clusterValve`) are put in place and taken out by plain setters: the
  cluster and its channel keep the reference and start what they hold
  when they are started. On a running cluster a replaced part would go
  on running (the old channel stays a member of the group) while the
  new one is never started, and a removed part would leave the cluster
  with nothing where it expects one: replication would stop without an
  error. Such a change is refused while the cluster runs (400
  `CLUSTER_RUNNING`); the cluster is stopped, changed and started
  again. The template of the session managers and the cluster
  listeners are read when they are needed and can be changed at any
  time.
- *TLS*: adding an `sslHostConfig` to a running connector switches it
  to TLS without a restart: the endpoint's SSL implementation is
  initialised from the configuration (validating the certificates) and
  new connections handshake immediately (`createChannel` decides per
  connection). The certificate's keystore is validated before the
  change is applied; an invalid keystore is rejected and nothing is
  changed. Editing a TLS attribute on a running, TLS enabled connector
  reloads the affected host configuration at once and reverts the
  value when the new one does not validate. "Running" includes a
  connector that is stopped and still has its port: a connector loads
  its TLS configuration when it opens the port, keeps the port while it
  is stopped, and loads nothing when it is started again. A change to a
  stopped connector would otherwise never be used, and a connector
  given its first TLS configuration while stopped would start as a TLS
  connector that has loaded no certificate. A connector that asks
  every client for a certificate turns away who has none: on the
  connector the request arrived on, `certificateVerification` is not
  set to `required` by a request that comes without a client
  certificate (403 `SELF_LOCKOUT`), since no later request would get
  through, also not the one that takes the setting back; `optional`,
  and the same change through another connector, are taken. Removing the last SSL host
  configuration switches the connector back to plain HTTP; because
  NIO channels are pooled, the pool is emptied when the SSL flag
  changes so no stale (in)secure channel is handed out. A pre-shared
  key (`preSharedKey`, edited as `identity` / hexadecimal `key` /
  `digest`) is a child of an SSL host configuration alongside the
  certificates; adding, editing or removing one re-validates a running,
  TLS enabled connector and rolls back on failure, and unlike a
  certificate a pre-shared key is never required, so the last one can be
  removed freely. Pre-shared keys are only consumed by the OpenSSL
  (native and FFM) TLS implementation.
 - *Upgrade protocols*: adding an `upgradeProtocol` to a connector
   registers it through `AbstractHttp11Protocol.addUpgradeProtocol`.
   The default class is `org.apache.coyote.http2.Http2Protocol` (the
   only `UpgradeProtocol` shipped with Tomcat); the form field carries
   the class name, a connector whose protocol handler is not the
   HTTP/1.1 variant does not accept one (400 `BAD_PARENT`), and a
   second protocol with the same name is refused (409 `DUPLICATE`).
   A connector reads its upgrade protocols once, when it is
   initialised, which is when Tomcat starts: the addition does not
   change the connector, stopping and starting it does not initialise
   it again, and no live activation is attempted. The protocol is used
   once the configuration has been saved and Tomcat is started again,
   and a removed protocol stays in use until then; the answers to the
   add and to the removal say so. The HTTP/2 protocol
   exposes its settings as editable properties (the timeouts,
   `maxConcurrentStreams`, `maxConcurrentStreamExecution`,
   `initialWindowSize`, the header/trailer limits, the overhead frame
   tracking factors and thresholds, `useSendfile`,
   `allowSchemeMismatch`, `initiatePingDisabled`,
   `discardRequestsAndResponses` and `drainTimeout`; the list is
   explicit, the class has no modeler descriptor — the same mechanism
   as the TLS components); setting changes take effect when the
   connector is (re)started, like the protocol itself.
   `maxHeaderSize` and `maxTrailerSize` are shown read-only (they are
   set on the HTTP/1.1 protocol handler).
 - *Realms*: a container holds at most one realm of its own (adding a
   second is 409 `DUPLICATE`). A realm that does not start on a
   running container is taken out again (400 `START_FAILED`), and the
   container goes back to having none of its own: it uses the realm of
   the container above it, without becoming its holder. Removing a directly attached realm is
   only allowed when the container falls back to a parent realm
   (400 `LAST_REALM` otherwise — an engine always keeps a realm). A sub
   realm is removed from its combined realm and stopped, unless it is
   the last one (400 `LAST_REALM` as well): a combined realm knows no
   user itself, so without a sub realm nobody can sign in to what it
   protects, and the session of the user who removed it is refused
   from the next request on. With the default `server.xml` that is
   every application, this one included. To replace the sub realm, add
   the new one first. Realm
   attributes (e.g. `allRolesMode` of a `MemoryRealm`) are edited
   through the same property list; invalid values are rejected by the
   realm's own setter (400 `SET_FAILED`).
 - *Refused changes and address filters*: an attribute change that is
   refused leaves the component as it was. This needs care, because a
   setter may change its component before it notices that the value is
   not valid: `RemoteCIDRValve` empties its list first (it then denies
   every request) and remembers the failure (it does not start again),
   and an executor takes a new `maxThreads` before its pool refuses
   it. So a new value for a valve is first tried on a fresh instance
   of the valve's class, which is what the parser of `server.xml`
   would set it on, and never reaches the valve in use when that
   instance refuses it; and for every component the previous value is
   put back when its setter fails. This includes the components whose
   attributes are listed by hand, as those of TLS are: the setting
   that says whether a client is asked for a certificate
   (`certificateVerification`) takes a value it does not know as
   `required` and then refuses it, so a typo would make every new TLS
   connection to that host present a certificate. There the value goes
   back only when the refusal changed it, and in the form it is shown
   in (a getter may return an enum where the setter takes its name).
   The address filter valves deny
   every request they are not told to allow. On the way to this web
   application (its context, its host and engine, its servlets) such
   a valve is only changed or added when it still lets in the address
   the request comes from (403 `SELF_LOCKOUT` otherwise, with the
   previous value put back): the next request would be denied,
   including the one that corrects the valve. The check asks the
   valve itself; it is skipped for `usePeerAddress`, which looks at an
   address a servlet cannot see. Since an unconfigured filter denies
   everyone, the request that adds a valve can carry its settings
   (`attributes`). The add dialog of the page does not send them yet,
   so there the page cannot add an address filter; elsewhere a filter
   added without settings denies the requests to its container until
   its `allow` is set, as before.
 - *Context sub components*: a context always holds exactly one
   `manager`, one `resources` root, one `loader` and one
   `cookieProcessor` (the defaults are created at context start), and a
   manager holds its `sessionIdGenerator`. "Add" for these types is
   therefore a **replace**: a new instance of the chosen class is
   wired in in place of the current one. The `cookieProcessor` and the
   `sessionIdGenerator` are replaced at any time. The `manager`, the
   `loader` and the `resources` are what a running application runs
   on, and a context has no way back from replacing them: it destroys
   the manager it gives up, so when the new one does not start (a
   cluster manager on an application that is in no cluster) there is
   nothing to return to, and a new class loader does not hold the
   classes of the servlets that are already loaded. They are therefore
   replaced only while the context is stopped (400 `CONTEXT_RUNNING`
   otherwise) and started with it; a manager that does not start then
   fails the start of the context (400 `START_FAILED` on the start),
   and it is replaced again. Replacing the `manager` or `loader`
   of this webapp's own context is refused (403 `SELF_COMPONENT`).
   These components are required and cannot be removed (400
   `REQUIRED_COMPONENT`) — only replaced. Their attributes are edited
   through the same property list: the `manager` (`StandardManager`)
   and the `resources` (`StandardRoot`) through their modeler
   descriptor; the `loader` (`WebappLoader`), the `cookieProcessor`
   (`Rfc6265CookieProcessor`) and the `sessionIdGenerator`
    (`StandardSessionIdGenerator`) have no modeler descriptor, so their
    attribute list is defined explicitly by the servlet (the same
    mechanism as the TLS components).
  - *JNDI naming resources*: the `namingResources` node of the `Server`
    (global, `<GlobalNamingResources>`) and of a context (the context's
    JNDI environment) exposes its JNDI entries — `resource`,
    `resourceLink` (context only; not part of the global environment),
    `resourceEnvRef`, `environment`, `ejb`, `localEjb` and `serviceRef` —
    each keyed by its JNDI name. The `namingResources` node itself is
    required and cannot be removed (400 `REQUIRED_COMPONENT`); the
    entries are added/removed and the node's `global` flag drives the
    client (a server node offers no `resourceLink`). Adding an entry
    registers and binds it in the live JNDI environment at once (the
    `NamingContextListener` reacts to the add); removing one unbinds it.
    An entry's attributes are edited through the property list. Every
    entry type extends `ResourceBase`, which carries a generic map of
    string parameters (the RefAddr keys the JNDI factories consume at
    lookup time); those parameters are shown in the entry detail for
    **all** the entry types and can be added (an "Add parameter" form),
    edited, or removed (cleared) from the property list. For a
    `resource` the closed option set (RefAddr keys) of its effective
    first-party factory is additionally rendered as typed fields — the
    four shipped factories (`BasicDataSourceFactory`,
    `MemoryUserDatabaseFactory`, `DataSourceUserDatabaseFactory`, and the
    `PerUserPool`/`SharedPool` data sources) render their options as
    typed fields, while any other factory (or an extra key) is a
    free-form parameter. Editing an attribute or a `param` re-binds the
    entry by removing and re-adding it (so the change is visible to the
    live JNDI environment without a restart); renaming a JNDI name is a
    risky change (type-to-confirm). The entries of all types share
    their names, and Tomcat leaves out an entry whose name is in use
    without an error, so an add is refused (409 `DUPLICATE`) when an
    entry of any type has the name, and it is checked afterwards that
    the entry is there. The value of an `environment` entry has to fit
    its type: the listener that binds the entries converts the text
    (`NamingContextListener`), and a value that does not convert is
    only logged there, which leaves an entry that is listed and that
    no application can look up. The same conversions are tried first
    for the types of the specification (400 `INVALID_VALUE`), when an
    entry is added and when its `value` or its `type` is changed; an
    entry without a value is taken (the listener binds the default of
    the type for it, and nothing for text).
  - *Remove* asks for typing the component's display name and is
   disabled for the self component. Server-side guards additionally
   reject: the last service (`LAST_SERVICE`), the service/engine/host/
   context hosting this webapp, the connector the request arrived on,
   a thread pool shared by it and the servlets of this webapp
   (`SELF_COMPONENT`), a lifecycle listener that Tomcat installed
   itself (`REQUIRED_COMPONENT`), the basic valve of
   a pipeline, which does the work of the container and is the last
   valve of the pipeline (`BASIC_COMPONENT`), the engine of a service
   (`REQUIRED_COMPONENT`: a service does not work without it and
   cannot be given another one, so the service is what is removed), a
   directly attached realm whose
   container would be left without a realm and the last sub realm of
   a combined realm (`LAST_REALM`), a context's
   `manager`/`resources`/`loader`/`cookieProcessor` or a manager's
   `sessionIdGenerator` (`REQUIRED_COMPONENT` — required, replace
   instead), the default
   SSL host configuration of a running, TLS enabled connector while
   other configurations remain (`SSL_DEFAULT`) and the last
   certificate of a running, TLS enabled connector (`SSL_LAST_CERTIFICATE`).
 - *Save to server.xml* fetches the preview (the resulting `server.xml`
   plus the external context files that would be rewritten, shown in a
   wide modal) and, on confirmation (typing `server.xml`), persists the
   live state: a timestamped backup of the previous `server.xml` is
   kept. Contexts keep their current storage location — a context
   backed by its own file (`META-INF/context.xml` or
   `conf/Catalina/.../context.xml`) is written back to that file, a
   context defined inline stays inline in `server.xml`. A context that
   is not part of `server.xml` is only written when it was changed
   through this API since it was last saved. Regular StoreConfig writes
   all of them at every save, which is not harmless: Tomcat watches
   these files and deploys an application again when its file changes
   (its sessions end, and so does the session of the administrator when
   it is the manager's own), an application that was deployed without a
   file gets one, which from then on takes precedence over the one in
   its archive, and whatever StoreConfig cannot write (the SameSite
   setting of a cookie processor, for one) is lost from a file nobody
   meant to touch. Which applications were changed is remembered in a
   system property, by the identity of the context objects, because it
   has to outlive this webapp: a restart of the host, the engine or the
   service restarts it too, with a new class loader, and that restart
   is what makes many changes take effect before they are saved. Saves
   take turns (two at the same time would write the same temporary file
   and choose the same backup name), and `server.xml` is generated
   completely before its temporary file is opened. Each file is written
   to a new file next to it, which is put in its place by one move after
   a copy of the old file was kept: the writer is asked whether it met
   an error (a `PrintWriter` does not say by itself, and a file cut
   short by a full disk would be put in place), the new file takes the
   permissions of the file it replaces (a file closed to everybody but
   its owner would otherwise be opened up by a save), and when anything
   fails the new file is removed and the old one stays (500
   `STORE_FAILED`; files of applications written before the failure
   stay written). The
   preview is read-only (external files are captured in
   memory, never written). A context restarts when its own file is
   written, so a save that writes this webapp's own file restarts the
   manager and resets the admin session; the dialog warns about this when
   it applies (`restartsManager` in the preview response), which is when
   this webapp's own context was changed.

**Users**
- Manages the users, groups and roles of the `UserDatabase` JNDI resources
  configured for the server (the default `server.xml` configures the file
  based `MemoryUserDatabase` that backs `conf/tomcat-users.xml`). Databases
  are discovered through the server's global JNDI naming context; when more
  than one is configured a selector in the header chooses which to operate
  on (all API calls accept a `name`
  field/parameter, and the page sends the name of the database it shows
  with every change; with several databases a change that names none is
  refused, 400 `USER_DATABASE_NAME_REQUIRED`, because the database that
  is taken for a request without a name is the one of the server itself).
- Header card: database type, `read-only` / `not writable` / `writable`
  badge, and the JNDI name (plus id).
- When the database is read-only a warning banner explains that
  `readonly="false"` must be set on its `Resource` in `server.xml`, and all
  mutation controls are disabled.
- Users table: user name (+ full name), roles (badges; roles inherited
  through groups shown dimmed with a `+`), groups, row actions *Roles* /
  *Password* / *Remove* (remove asks for typing the user name). "Add user"
  modal: user name, password, full name, roles (comma separated with
  suggestions).
- Groups table: group name, roles, members, row actions *Members* / *Roles* /
  *Remove*. "Add group" modal: group name, description, roles.
- Roles table: role name, description, the users and groups that hold the
  role, row action *Remove* (removal asks for typing the role name and
  detaches the role from all users and groups). "Add role" modal: role name,
  description. Roles can also still be created implicitly when assigned to a
  user or group; removing the last user or group that uses a role leaves the
  (now unused) role defined, matching `UserDatabase` semantics.
- The lists are asked for again after every change, and after a change
  that failed as well: it may have failed because the page was out of
  date (a user that somebody else removed). One request for them runs at
  a time, and one that is asked for meanwhile is made when it is done.
- Security notes: passwords are stored exactly as provided (same semantics as
  the `password` attribute of `tomcat-users.xml`) and are never returned by
  the API; the signed-in account cannot remove itself, nor a role it holds
  (directly or through a group), nor give up its own access to this web
  application: a new list of its roles, a change to the roles or the
  members of one of its groups, or the removal of such a group is
  refused (400 `SELF_LOCKOUT`, nothing is changed) when the account
  would be left without a role that the security constraint of the
  request asks for. Such a change takes effect at once, so the request
  that would correct it would already be refused, and it is how the
  last administrator is lost. The roles are read from the security
  constraints of the web application, not from their names; group members must
  exist; name values are restricted to a safe character set because they are
  persisted in comma separated lists and used as URL path segments. The
  restriction is on the names that the API creates: a role that the
  database already has is accepted in a list of roles under whatever name
  it has (the file may hold names with a space or an accented letter, and
  a list is replaced as a whole, so refusing them would make the list
  impossible to change), and a list with a role that would have to be
  created under such a name is refused with 400 `INVALID_NAME`, naming
  the role. Every
  mutation is followed by `save()` so the change is persisted to the storage
  of the database. A change whose save fails (500
  `USER_DATABASE_SAVE_FAILED`) is undone: the file based database is
  read again from its file, which still holds the state before the
  change, and the unfinished new file of the failed save, which holds
  every password, is removed. Without this the server would run on a
  state that the file does not have, a removed user would be back after
  a restart, and the next save that works would write a change that was
  reported as failed. Another implementation of `UserDatabase` cannot be
  read again; its change stays in memory, and the answer says so.
  Before a change the database is asked whether it is read-only (both
  implementations of Tomcat are, unless configured otherwise; a
  read-only one takes the change in memory and its `save()` returns
  without an error) and whether it can be reached (400
  `USER_DATABASE_READONLY`, 503 `USER_DATABASE_UNAVAILABLE`); a save
  after which the database reports that it cannot be reached counts as
  failed, because such a save returns without having saved.

**Monitoring**
- CPU and memory status cards (5 s cadence): an instant snapshot from
  `GET /api/status/system`, not a chart. The CPU card shows the system and
  JVM process CPU load as percentage bars, plus cores, 1-minute load
  average and live/daemon/peak thread counts; the memory card shows
  physical memory and swap usage, the JVM heap (used / max bar, committed)
  and non-heap usage as bars and facts, and a per-memory-pool table
  (used, committed, max). The physical memory bar counts
  `total - MemAvailable` as used where the kernel exposes `MemAvailable`
  in `/proc/meminfo` (Linux since 3.14), so reclaimable caches are not
  painted as used; elsewhere it falls back to `total - free`, and the
  available and free figures are shown as facts under the card. The two
  sources do not always speak of the same memory: under a memory limit (a
  container, a systemd unit) the MBean reports the limit as the total and
  the limit minus the usage as free, while `/proc/meminfo` still shows the
  machine unless it is virtualised. `MemAvailable` is therefore only
  reported when `MemTotal` of the same file agrees with the total of the
  MBean; under a limit the bar uses `total - free`, which are both figures
  of the limit. Values the
  platform does not expose (CPU loads
  before the first monitoring interval, the load average on Windows,
  physical/swap memory on a JVM without the HotSpot management MBean)
  render as "-".
- Live workers table (5 s cadence): stage, processing time, bytes
  sent/received, remote address (forwarded + actual), virtual host,
  request line. Only *active* workers are listed — stages P (parsing,
  blue), S (service, green) and F (finishing, amber), each with its own
  bullet colour; R (ready), K (keep-alive) and unknown stages are idle
  one way or another and are left out so the table stays short; the
  header badge reports "N active · X idle".
- Connectors table with the figures of every connector. There is no
  history chart on this page.

**Cluster**
- Read-only cluster overview (10 s cadence, `GET /api/status/cluster`).
  Always in the navigation; an unclustered node shows an empty state.
- Per cluster: name, class, owning container, lifecycle state and channel
  send mode; the member table lists the local member first (marked), then
  the remote members with name, address, cleartext/secure/UDP ports and the
  ready/suspect/failing status badge; the membership-echo ping count column
  appears only when some member has a non-zero count (it is always 0 under
  static membership).
- Membership summary: the membership service class and, for a multicast
  service, the multicast address and port.
- Replication activity (shown when at least one clustered context exists):
  the `ReplicationValve` aggregates over the owner's pipeline (requests,
  send requests, filtered, cross-context sends, total/average send time,
  last send) and the `DeltaManager` aggregates over the clustered contexts
  (session messages sent/received, received queue size, rejected sessions,
  replaced duplicate sessions); rejected sessions and duplicates are
  highlighted when non-zero. Byte-level channel traffic is not instrumented
  anywhere in Tribes, so these counters are the replication metric. Each
  of the two sources can be silent, and the answer says so, so that a zero
  can be told from "not counted": the replication valve only counts when
  it is told to (`statistics="true"`; the valve a cluster creates by
  itself is not), which is `valveStatistics`, and only the applications
  with a `DeltaManager` have message counters, which is `deltaManagers`
  next to `contexts` (the applications with any cluster manager, so that a
  cluster of applications with a `BackupManager` has its replication block
  as well). The page shows a dash, not a zero, for the figures of a source
  that does not count; it does not say why yet.

**Diagnostics**
- SSL: ciphers / certs / trusted certs tables per connector; "reload SSL
  host configs" (all, or single `tlsHostName`).
- Memory leaks: "check now" button, list of suspect contexts.
- JNDI resources: type filter, tree.
- VM: VM info, thread dump (monospace viewer; it cannot be downloaded).

**Logs**
- File selector over the JULI server log files (`catalina`, `localhost`,
  `manager`, `host-manager`, `catalina.out`), max-lines selector (500-5000),
  refresh and download buttons (the download saves the full, unfiltered raw
  file of the current selection).
- Filters: severity (the levels actually present in the file) and free-text
  search. The filter controls are built once for a file and left alone
  while what they depend on stays the same (the fields, levels, methods
  and status counts of the file), so that a box that is being typed into
  keeps the focus; when they have to be built anew the focus goes to the
  control that had it. A file or a filter that is chosen while an answer
  is on its way is asked for at once, and the answer to the older request
  is not shown (this goes for the access log page as well).
- Table: time, level (coloured badge), thread, source, message. Row click
  opens a drawer with the full record, including the stack trace.
- Both the plain one-line format and the JSON log format
  (`org.apache.juli.JsonFormatter`) are handled; the format is detected per
  file from the first line, and a line that is not of that format is tried
  as the other one, because the formatter can be changed while a file is
  written (a JSON object that an application printed is no record: it needs
  the time and the level the formatter writes). A line that is not read as
  a record belongs to the record before it, so the plain format is read
  with care: the level is everything up to the first bracket (the name is
  in the language of the JVM and can be two words), and the thread name can
  have brackets of its own (`Tomcat JDBC Pool Cleaner[1:2]`). A line that
  begins like a record and is still not read as one is shown as a line of
  its own, with its text.
- The logging configuration panel of the page edits `conf/logging.properties`
  (`/api/logs/config/*`: read, save with a backup, apply, and a quick level
  change for one logger). *Save* checks the text before it writes it,
  because almost any text is a properties file and the log manager only
  finds out what it cannot use when it reads the file: at an apply, after
  the handlers in use were closed, and at the next start of Tomcat. Refused
  (400 `INVALID_PROPERTIES`, naming every problem of the text) are a
  `*.level` that `java.util.logging.Level` does not parse (it stops the
  next start: the first logger that is asked for fails), a handler of
  `handlers` whose class the server cannot load as a log handler (it would
  be dropped with a line on the console), a `*.handlers` that names a
  handler which is not in `handlers` (its logger would get none), and a
  text that defines no handler at all. The lists and the handler prefixes
  are read the way the log manager reads them, and the file that Tomcat
  ships with passes. *Apply* makes the saved file take effect without
  a restart: the class loader that owns the configuration is reconfigured,
  which closes its handlers and creates new ones, and then every other
  class loader with loggers of its own, the one of the container classes
  and the one of each running web application, is rewired to the new
  handlers: its loggers below the root by the log manager
  (`refreshLoggers`), and its root logger by the servlet, which replaces
  the handlers of the owner that the root logger holds by the handlers the
  owner has now. The log manager leaves the root loggers as they are, and
  with the configuration of a server (`.handlers` names the handlers of the
  root logger) they hold the handler objects of the owner. A closed handler
  drops what it is given without an error, so without the second step an
  *Apply*, even of an unchanged file, ends all logging to files until the
  server is restarted. The loggers are listed by name, and a click on the
  header of the names turns the order round (the header looked like one
  that does and did nothing).

**Access log**
- File selector over the access log files, max-lines selector, refresh and
  download buttons (the download saves the full, unfiltered raw file of the
  current selection).
- Filters that are shown depend on the fields the configured format
  provides: method, status (class `1xx`-`5xx` or exact code), user, session
  ID and free-text search. A filter is only offered when its field is part
  of the configured format (e.g. no session-ID filter when the pattern has
  no `%S`).
- The lines are read with one regular expression made from the pattern of
  the valve, and the values are read the way the valve writes them: a
  quote in a value is written as `\"`, a backslash as `\\` and what is not
  a printable ASCII character as `\uXXXX`, so a value ends at the first
  quote that is not escaped, and the escapes are taken back before the
  value is shown, searched or filtered (a request with a quote in its
  `User-Agent` would otherwise be in no count and behind no filter). A user
  name (`%u`) can have spaces, as the subject of a client certificate
  does, and `%F` can be the dash of an answer that was never begun. A line
  that the pattern does not read is kept with its text (`raw`); it is in no
  count and behind no filter but the search, and the answer says how many
  such lines there are (`unparsed`).
- A file is read with the pattern of the access log valve of the host (or
  of its engine) and with the `combined` and `common` patterns: a file can
  be of another valve, of a valve whose pattern was changed since, or of a
  valve whose pattern is no such pattern (`ExtendedAccessLogValve`). The
  pattern that reads the newest line of the file is the pattern of the
  file, and gives the columns; a line that it does not read is tried with
  the others, so that a file that was begun with one pattern and goes on
  with another is read from end to end. When nothing reads the file, or
  the pattern has a directive that is not supported, the answer says so
  in `patternProblem` and has the lines with their text. The time taken
  in a unit of choice (`%{ms}T` and its siblings) is the field
  `elapsedTime-<unit>`.
- The pattern based format is parsed with the pattern of the configured
  `AccessLogValve` (falling back to the common and combined patterns when no
  valve is configured), and the JSON format
  (`org.apache.catalina.valves.JsonAccessLogValve`) as one JSON object per
  line. Both formats expose the same field names, and the method / path /
  query / protocol are derived from the request line when only `%r` is
  logged. The JSON format keeps the request headers, the cookies, the
  response headers and the request and session attributes in objects of
  their own; they are given the names the same values have in a text log
  (`header-User-Agent`, `cookie-...`), where they were one cell that the
  page could not show and the search did not look into. A value of a
  JSON log is decoded once, by reading the JSON (it was decoded a second
  time, as if it came from a text log). A path ends where a query begins
  (`%U%q`), and a query has no question mark, wherever it was read from.
- Table: host, user, time, the method / path / query / protocol columns
  (derived from `%r` when the format logs only the request line), status
  (coloured badge), size, session ID (when logged). The raw request line
  is not a column — it repeats the derived columns and is by far the
  widest; it stays available in the record drawer, which a row click
  opens with the full record.

### 5.3 Design system

- Plain CSS with custom properties (no framework); light + dark themes
  (system preference default, manual toggle, persisted in
  `localStorage`).
- System font stack; 12-column grid; 8 px spacing scale; single accent
  colour; states (success/warning/danger) with colour + icon (never colour
  alone). The accent is otherwise neutral: per-tab hues are reserved for
  the active navigation item (see §5.1) so the current section is
  recognisable at a glance, and are never used for content.
- Responsive. Phone mode below 900 px (bottom tab bar, management tables
  (applications,
  hosts, users, sessions, connectors, servlets, …) convert to stacked
  cards, each cell labelled with its column header; kebab menus, full-width
  forms and modals) — 900 px rather than the classic 768 px so iPad
  portrait and small tablets get it too. Independently, high-volume tables
  (server logs, access log, active workers) get the scrollable treatment —
  size to content so columns are never squeezed or wrapped, first column
  pinned while the table scrolls horizontally — up to 1150 px, because
  below that even the thirteen access-log columns do not fit without
  squeezing and a horizontal scroll is the better trade; above it the
  ordinary desktop tables take over (which also keeps ordinary desktop
  windows, however short, on the desktop treatment). The log pages never
  pin their first column at any width in that range — the pinned Time
  column would dominate the viewport and leave a sliver for the scrolling
  content, so the whole log table scrolls.
   The log pages' long text columns (messages) are given most of
  the viewport (90vw portrait, 100vw landscape) because with
  `table-layout:auto` any extra table width flows into the only wrapping
  column, keeping rows to one or two lines for information density.
   Charts re-flow to a single column; row actions move into an overflow
   (kebab) menu; form fields and modals go full width.
- The side navigation is an icons-only 60 px rail at all widths where it
  is shown; in landscape viewports it pops out at full width and label on
  hover/focus as a fixed flyout that never resizes the view (see §5.1).
- Accessibility (the aim is WCAG 2.1 AA, which is not reached everywhere
  yet): semantic landmarks, a browser title for every page (what the
  page's heading calls it, then the name of the application, as the
  login and error pages have it: "Virtual hosts · Tomcat Manager"),
  visible focus states, a configuration tree
  that the keyboard and a screen reader can use, tables whose sorting
  and whose rows (where a click on a row opens something: a session, a
  line of a log) work with the keyboard, with the order of a sorted
  column said by its header (`aria-sort`), form controls that are all
  named for a screen reader (the label of a field is tied to it with
  `for`, a field whose only description is the hint inside it or the
  heading above it is named with `aria-label` or `aria-labelledby`, and
  the hint or the description of a field is read with it through
  `aria-describedby`),
  keyboard-operable modals/drawers: while one is open, the page behind
  it and every layer below it are out of reach of the keyboard and of a
  screen reader (`inert`), it is named after its title, `Esc` closes the
  layer on top and only that one, and the focus goes back to what
  opened it; a confirmation that asks for a name marks the field as
  wrong (`aria-invalid`) when another text was typed; when a page or a
  part of it is drawn again after an action (a list after a removal, the
  settings of a component after *Apply*), the keyboard is put back where
  it was: on the same control of the same row (a table row is known by
  what it is about, `data-row`), on the row that takes the place of a
  removed one, or on the page as a whole when nothing there can take the
  focus any more; a button that cannot be used while its request runs
  gets the focus back afterwards; a click on something that is still at
  work for the click before does nothing (the two clicks of a double
  click on *Start* of a host sent the request twice, and the page showed
  the error of the second one after the success of the first); tabs
  that are tabs to a screen reader
  (a tab list, the tab that is shown, its panel) and to the keyboard
  (one stop of the Tab key, the arrow keys, Home and End along the tabs,
  Enter or the space bar to show one); a menu of row actions with the
  arrow keys, whose button says whether it is open; the bar of an
  upload that says how far it is; the message of a failed sign-in read
  with the user name field, which has the focus when the login page
  comes back (`aria-describedby`); the line that says how many lines of
  a log are shown read out when a filter changes it (`role="status"`),
  `aria-live="polite"` toasts, a text in place of each chart of the
  Dashboard for who cannot see it (the chart is a picture named with the
  newest, the lowest and the highest value of each of its series in the
  window; the text is kept up to date and is not read out as it
  changes), contrast ≥ 4.5:1.

## 6. Live updating

- **Default transport: HTTP polling.** Dashboard 2 s (it follows the
  period of the status history), Monitoring 5 s, Applications list 10 s,
  Cluster 10 s; all polling pauses when `document.hidden` and resumes when
  the page is visible again. The intervals are constants of the page
  modules. What can be configured is the status history, with the `tickMs`
  and `windowMs` init parameters of the `StatusApi` servlet (2000 ms and
  600000 ms unless set).
- **Why not WebSockets/SSE first:** polling is proxy/LoadBalancer-safe,
  stateless, and the payload is tiny; the MBean attribute reads done per
  poll are the same ones the legacy status page did per full page load.
  A `GET /api/stream` (Server-Sent Events) endpoint is a possible
  extension; it is not implemented.
- **Charting:** hand-written canvas module (`js/charts.js`): rolling line
  charts with several series and an auto-scaling y-axis, and gauges. The
  charts cannot be operated: there is no window switcher, no readout under
  the pointer and no log scale. No external chart library.
- **Data integrity:** every sample carries `ts`. The server collects the
  samples and retains the whole window. The Dashboard requests that window
  once and then uses `since=` for new samples, so a poll that the page misses
  leaves no gap in a chart. A counter that goes backwards (a connector that
  was restarted) gives a rate of 0 instead of a negative rate.

## 7. Security

### 7.1 Authentication — HTTP FORM

`WEB-INF/web.xml` (replacing the legacy `BASIC` login-config):

```xml
<login-config>
  <auth-method>FORM</auth-method>
  <realm-name>Tomcat Manager2 Application</realm-name>
  <form-login-config>
    <form-login-page>/login</form-login-page>
    <form-error-page>/login?error=1</form-error-page>
  </form-login-config>
</login-config>
```

- Works with any configured Realm (default file realm, JDBC, LDAP, …);
  credentials are sent once over the session, not in every request header.
- The login page is rendered by `LoginServlet` (not served as a static
  resource) for three reasons:
  - it injects a `<base>` element (the `<!-- MANAGER2_BASE -->`
    placeholder of `login.html`), because the page can be displayed at
    arbitrary URLs (the browser keeps the URL of the request that triggered
    the forward) and the relative CSS link would otherwise break: on the
    page of one application, `/apps/{host}/{path}`, the browser would ask
    for the style sheet and the images two levels down, get the login
    page in their place, and submit the form there as well;
    - it normalizes the FORM-authentication *saved request* so the
      post-login redirect lands inside the application instead of at the
      last unauthenticated request, which for a single-page application is
      frequently a CSS or JS file or a JSON API call. Concretely: when the
      login page is being rendered for an SPA route (the deep-link gate in
      `HomeServlet` forwards with the route URI still on the request), the
      saved request is pointed at that route, so the user returns to exactly
      the page they were on; any other saved request (an API call, an asset,
      ...) is replaced with a GET of the context root (`/`). A route is one
      of the pages of the router or the page of one application, exactly
      `/apps/{host}/{path}`: `HomeServlet` answers everything below
      `/apps/`, and a request there that is not such a page (an image that
      a page asked for by a relative address) must not become the page to
      return to. The saved request that replaces the one of the
      authenticator carries over the lifetime of the session that the
      authenticator remembered there: for a request without a session
      (an API request of a page whose session has ended) the
      authenticator starts a session that lives two minutes and puts the
      regular lifetime back from the saved request once the login is
      followed; a replacement without it would leave the new session at
      two minutes for good. It also carries the languages of the browser
      and its name, from the request for the login page: the request that
      the authenticator makes of it after the login has the headers that
      were saved and no others, so the first page after a login was
      written in the language of the server and had no user agent in the
      access log. The root URL
      (not `/index.html`) keeps the SPA router on its dashboard route;
      `HomeServlet` serves the shell there.
  - it creates the session (and records its ID, mirroring what the
    authenticator does when it changes the session ID) so the login form
    submission is tied to a session even when the browser arrived at the
    login page without one.
- `LoginServlet` also sets the `FormAuthenticator` landing page to the
  context root (`/`) as a safety net for logins without a saved request.
- The session cookie (`JSESSIONID`) is `HttpOnly`; deployments are
  expected to serve manager2 over TLS so the cookie is `Secure`. The
  context uses the RFC 6265 cookie processor with `sameSiteCookies="strict"`
  (in `META-INF/context.xml`).

### 7.2 Authorization — per-endpoint roles

Same role names as the legacy webapps (no new roles; whether the module
should have roles of its own, and more than two of them, is an open
question):

```xml
<security-constraint>
  <web-resource-collection>
    <web-resource-name>Read-only status</web-resource-name>
    <url-pattern>/api/status</url-pattern>
    <url-pattern>/api/status/*</url-pattern>
    <url-pattern>/api/info</url-pattern>
    <url-pattern>/api/csrf</url-pattern>
  </web-resource-collection>
  <auth-constraint>
    <role-name>manager-gui</role-name>
    <role-name>manager-status</role-name>
  </auth-constraint>
</security-constraint>

<security-constraint>
  <web-resource-collection>
    <web-resource-name>Manager API</web-resource-name>
    <url-pattern>/api/*</url-pattern>
  </web-resource-collection>
  <auth-constraint>
    <role-name>manager-gui</role-name>
  </auth-constraint>
</security-constraint>
```

`manager-status` users get read-only monitoring; `manager-gui` users get
everything. That is more than `manager-gui` gives on the classic manager:
besides applications and sessions it covers the virtual hosts (for which
the host manager asks `admin-gui`) and what no classic application offers,
namely the configuration of the running server including `conf/server.xml`,
the users of a writable user database, the log files of the server and its
logging configuration. The role is for people who may administer the server
as a whole.

The SPA shell and its static assets (`/`, `/index.html`, `/css/*`, `/js/*`,
`/images/*`, the login and error pages) are **not** protected with a security
constraint. A constraint with the URL pattern `/` matches *every* request in
the context (not just the context root), so protecting the shell with `/`
would also catch the login page's own CSS and JS: they would be sent through
FORM authentication (leaving the login page unstyled) and would poison the
saved request (sending the browser to a CSS file after login). Instead:

- `HomeServlet` gates the SPA entry point (`/`) and the SPA deep-link routes
  (`/apps`, `/hosts`, `/configuration`, `/users`, `/monitoring`,
  `/cluster`, `/diagnostics`, `/logs`, `/access-log`, `/apps/*`): it forwards
  unauthenticated visitors to the login page and authenticated users get the
  shell rendered from `index.html` as a template, preserving the requested
  URL so deep links survive a reload. An authenticated user whose account
  has no role that the API asks for gets the "access denied" page instead
  (403): the login checks the name and the password only, so such an
  account signs in, and the shell would show it nothing, because the shell
  stays hidden until its first request (`/api/info`) is answered and that
  request is refused. Whether the account has such a role is read from the
  security constraints of the web application, by the rule of the Servlet
  specification that only the constraints of the best matching URL pattern
  apply, so the read-only role gets the shell. The template rendering (rather than a
  plain forward to the static file) injects a `<base>` element (the
  `<!-- MANAGER2_BASE -->` placeholder, see `Html`): a *multi-segment* deep
  link such as `/apps/localhost/myapp` would otherwise make the browser
  resolve the shell's relative asset URLs (`js/main.js`, `css/manager2.css`)
  against the deep path (`/apps/localhost/js/main.js`), which the server
  answers with the shell HTML and the browser then refuses as a script.
- The context root *without* a trailing slash (e.g. `/manager2`) is
  redirected (302) to the trailing-slash form by `HomeServlet`. Without the
  redirect the browser would resolve the page's relative URLs (`css/*`,
  `js/*`, `images/*`) against the server root instead of the context,
  breaking the page. The mapper's own context-root redirect
  (`Context#setMapperContextRootRedirectEnabled`, on by default) cannot do
  this here: it only applies when *no* servlet is mapped to the context
  root, but `HomeServlet` is (via the empty URL pattern, which the mapper
  registers as the exact match `/`), so the mapper always finds a wrapper
  before that redirect branch is reached.
- The JSON API is the only place where data lives and the only place that is
  constraint-protected. The SPA itself reacts to an unauthenticated API
  response (the container forwards the XHR to the login page) by performing a
  full navigation to the *current* URL (not the application root): the server
  then gates that page to the login page at the same URL, and a successful
  login returns the user to the page they were on. A short guard suppresses a
  second bounce within a few seconds (falling back to the root) so a bad
  credential cannot spin a reload loop. Note that error responses (4xx/5xx,
  including the container's HTML error page) are surfaced to the page and are
  *not* treated as an unauthenticated condition. A request that finds nobody
  signed in is not answered to the code that made it, neither with a result
  nor with an error: the page is on its way to the login, and an error at
  that point was shown as a failed request with the message
  "unauthenticated". The download of a log does not go through that code:
  the browser follows its link by itself and saves whatever comes back
  under the name of the log, which was the login page once the session had
  ended. The page therefore asks for the list of files first, and follows
  the link when that was answered. The upload of a WAR is sent in a way of
  its own as well (to show how far it is), and its answer is read like any
  other: a 401, or the login page, leads to the login. The login page that
  came back for a small file used to be shown as the message of a
  successful upload.

  This matters when the session is lost while the user is mid-application
  (e.g. the webapp is redeployed, which destroys all in-memory sessions): the
  user is re-prompted for credentials at the page they were on rather than
  being dropped at the root.

### 7.3 CSRF protection

Synchronizer-token pattern, implemented in a small `CsrfFilter`
(`org.apache.tomcat.manager2.CsrfFilter`) mapped to `/api/*`:

1. On first API access (or after login) the filter generates a 128-bit
   `SecureRandom` token (32-char hex) and stores it in the `HttpSession`.
2. The token is delivered to the SPA in the **`X-CSRF-Token` response
   header of every API response** (so it is always fresh after a session
   change) and also via `GET /api/csrf`. It is never placed in URLs or
   query strings.
3. Every non-safe request (`POST`, `PUT`, `DELETE`, `PATCH`) must carry the
   token in an `X-CSRF-Token` request header. The SPA's `api.js` wrapper
   reads the header from the last response and attaches it automatically;
   missing or mismatched token → `403` with `error: "CSRF"` and an audit
   log entry.
4. What else stands in the way of a cross-site request: the session cookie
   is `SameSite=Strict` (§7.1), so a request that another site makes the
   browser send comes without the session and ends at the login; and the
   webapp sets no `Access-Control-Allow-Origin` header, so a page of
   another origin can neither read an answer nor send the `X-CSRF-Token`
   header (a request with a header of its own needs a preflight, which
   gets no permission). And a request that changes something is refused
   with 415 `UNSUPPORTED_MEDIA_TYPE` when it sends anything else than what
   the API reads: no body, JSON (`Content-Type: application/json`), or the
   parts of an upload. A form body and plain text, which are all that a
   page of another site can make a browser send without a preflight, are
   not taken for JSON. The check is as much for the clients of the API: a
   tool that sends a form unless it is told otherwise had its body read
   by the server as the parameters of the request, and the servlet, which
   found no JSON, did nothing or the wrong thing without a word.
5. The filter does not check the login. The security constraints of the
   web application do, before the filter runs, so a request that reaches
   the filter is authenticated.

This is functionally equivalent to the `CsrfPreventionFilter` the legacy
webapp already applies to `/html/*`, but adapted to a header-based JSON
client instead of a hidden form field.

### 7.4 Security headers

Both header filters are mapped to `/*` for requests, forwards and error
pages. The last two matter because the server answers some requests
without a filter having seen them: the authenticator forwards a request
for a protected address to the login page, shows the login page again
after a failed login, and sends an account without the role to the error
page. Mapped for requests only, the filters left exactly those answers
without any of the headers.

`HeadersFilter` also sets `Cache-Control: no-cache` on everything that
does not say otherwise itself: the files of the pages, the pages, and the
texts of the pages (`/i18n`, which has an `ETag` and answers 304 when the
browser has them). A browser may keep these and has to ask whether they
have changed. Without a policy it kept the modules for a time of its own
choosing, and the texts for an hour: after an upgrade a page was made of
the modules of two versions (and stayed blank when a new module imported
a name that an old one did not have), or showed the names of new texts.
The answers of the API are not kept at all (`no-store`).

`HttpHeaderSecurityFilter` mapped to `/*` (`X-Frame-Options: DENY`,
`X-Content-Type-Options: nosniff`), with `hstsEnabled=false` as in the
legacy apps: with HSTS enabled the filter sends
`Strict-Transport-Security` with its default `max-age=0` on secure
requests, which tells the browser to drop the HTTPS-only policy of the
host, including one that was set elsewhere; a policy for the host
belongs to the host or to the proxy in front of it. Plus an explicit
CSP:

```
Content-Security-Policy: default-src 'self'; script-src 'self';
  style-src 'self'; img-src 'self'; connect-src 'self'; object-src 'none';
  frame-ancestors 'none'; base-uri 'self'; form-action 'self'
X-Frame-Options: DENY
X-Content-Type-Options: nosniff
```

No inline scripts/styles exist, so no `'unsafe-inline'` is needed.
Note: `style-src 'self'` also makes the browser **drop style attributes
set through `setAttribute('style', ...)`** (they count as inline style
and are blocked, with a console violation) — while the CSS object model
(`el.style.cssText = ...`) is unaffected. The `el()` helper therefore
applies a `style` attribute through `node.style.cssText`; any new code
must keep doing so or the style is silently ignored.

### 7.5 Request-safety invariants (inherited from the legacy servlets)

- WAR upload: 50 MiB `multipart-config` cap (a larger file is answered
  413 `UPLOAD_TOO_LARGE`), `.war` suffix validation,
  submitted file name reduced to its base name, destination confined to
  the host's `appBase` via canonical-path containment check, update path
  writes `*.war.tmp` first to avoid auto-deploy races, per-context
  `tryAddServiced` guard against concurrent deployments.
- Server-side deploy: WAR/config paths are confined to `appBase` /
  `conf` via the same containment checks.
- Context name validation (leading `/`, no `..`, version syntax) as in
  `ManagerServlet.validateContextName`. A deployment or an upload for
  something that is not a path is refused with 400 `INVALID_PATH` before
  anything is written.
- The inherited operations answer in the text of the classic manager, which
  is made for an HTML page: where it names the path of the request it
  escapes it, the solidus included (`[&#47;shop]`). The API hands out that
  text as plain text (`[/shop]`), since its clients show a message as it
  is.
  The same goes for the user and the locale of a session, which are
  guessed as the classic manager guesses them and taken before its helper
  for HTML pages escapes them (`O'Brien`, not `O&#39;Brien`).
- The servlet refuses to undeploy/reload the context it runs in; the host
  it runs in cannot be stopped or removed. manager2 must therefore be
  deployed in its own context (default: `/manager2`).
- All output is JSON produced by the API layer; there is no HTML
  rendering of user/server data, so no escaping surface. The thread-dump
  and VM-info endpoints return plain text in a JSON string, rendered in a
  read-only `<pre>` (never `innerHTML`-ed from data).

### 7.6 Audit logging

Every mutation is logged at INFO by the API layer, including: timestamp,
authenticated principal, remote address, action, target (host/context),
parameters that are not secrets, and outcome (ok/error code).

This is done in one place, the `AuditFilter`
(`org.apache.tomcat.manager2.AuditFilter`), mapped to `/api/*` in front
of the CSRF filter. For every request that is not a GET, HEAD, OPTIONS
or TRACE it writes one line to the logger of its class, after the
request was answered:

```
Audit: user [admin] from [192.0.2.7]: POST /api/users (user [bob], roles [manager-status]) -> 200
Audit: user [admin] from [192.0.2.7]: POST /api/users (user [bob], roles []) -> 409 USER_EXISTS
Audit: user [admin] from [192.0.2.7]: POST /api/users/bob/password -> 403 CSRF
Audit: user [admin] from [192.0.2.7]: DELETE /api/users/bob -> 200
```

The action and the target are the method and the address of the request
with its query, as they were sent (encoded). What a request is about
when that is in its body (the user, the roles and members, the database,
the node, the attribute and the operation of the configuration API, the
host and its aliases, the application, the logger and its level) is
added by the servlet as a named detail (`Audit.detail`), and the outcome
is the status, followed by the error code when the answer is an error
envelope. A request that is refused is written like one that is made,
also one that the CSRF filter turns away. No detail is a value that can
be a secret: no password, no value of an attribute, no session id (the
number of sessions instead). Names are cleaned of control characters, so
that a name cannot start a line of its own, and the text is in the
language of the server, not of the client. The lines of the
configuration and logging servlets that say what was changed
(`Config: ...`, `Log config: ...`) are written as before, by the same
thread just before the audit line. For the
attribute changes of the configuration API "not a secret" is decided by
the type of the attribute, not by its name: the new value is logged
when it is a number or a boolean, and left out when it is text, because
text may be a password, a shared key or a connection URL with
credentials in it, and nothing tells such a value from other text.
This is
strictly more auditable than the legacy `debug`-level logging and is the
single place to hook external audit sinks later.

### 7.7 Session fixation and the session cookie

The authenticator changes the session id at a successful login
(`changeSessionIdOnAuthentication`, which is on unless it is switched off),
so a session id that was planted before the login is of no use after it.
The session cookie is `HttpOnly` and `SameSite=Strict` (§7.1), and `Secure`
when the web application is reached over TLS, which is how it is meant to
be served.

A session is named by its cookie only (`<tracking-mode>COOKIE</tracking-mode>`):
the id of a session in an address (`;jsessionid=`) opens nothing, and the
server does not write one into an address. A session that has nobody
signed in yet lives the two minutes that the authenticator gives a login,
whether the authenticator or the login page started it, and gets the
lifetime of the application's sessions when the login succeeds.

## 8. Packaging and build

**Design decision (implemented):** everything lives in a standalone module
at `modules/manager2` with its own Ant build and packaging, instead of being
merged into the main tree's `catalina.jar` + `webapps/` copy. The module is
fully decoupled: it compiles against the main build's jars, produces its own
`manager2.jar` + `manager2.war`, and its `deploy` target drops the WAR into
the main build's `webapps/` directory.

Module layout:

```
modules/manager2/
  build.xml                 standalone Ant build (jar, war, deploy, test,
                            validate)
  build.properties.default  where the main source tree and its build are
  LICENSE, NOTICE           shipped in the jar and in the WAR
  resources/MANIFEST.MF     jar manifest
  src/main/java/org/apache/tomcat/manager2/
    AppsApiServlet.java       extends HTMLManagerServlet: applications,
                              sessions, TLS, leaks, resources, diagnostics
    HostsApiServlet.java      extends HostManagerServlet
    StatusApiServlet.java     status endpoints
    StatusSnapshot.java       MBean collection -> JSON model
    StatusHistory.java        the samples behind the Dashboard charts,
                              collected in the background
                              (/api/status/history)
    ClusterSnapshot.java      cluster discovery, membership + replication
                              counters -> JSON model (/api/status/cluster)
    ConfigApiServlet.java     /api/config/*: the configuration editor (the
                              component tree, attributes, adding and
                              removing components, start and stop, TLS,
                              saving)
    LogsApiServlet.java       /api/logs + /api/access-log (list, tail,
                              filters, raw download)
    LogParser.java            JULI text/JSON log lines, access log
                              pattern -> regex
    AccessLogSupport.java     access log field names, normalization
    LogConfigApiServlet.java  /api/logs/config*: logger levels and
                              conf/logging.properties
    UsersApiServlet.java      /api/users + /api/groups + /api/roles
                              (UserDatabase JNDI discovery,
                              user/group/role management, save)
    ApiErrorFilter.java       the errors that no servlet answers, as JSON
    AuditFilter.java          the audit log: one line per change (7.6)
    Audit.java                what a request adds to its audit line
    CsrfFilter.java           CSRF token issue/verify
    HeadersFilter.java        CSP / Referrer-Policy
    Messages.java             the messages in one language, read from the
                              jar of the web application and kept by the
                              copy that is deployed (not by the server)
    Strings.java              the messages for the language of a request;
                              binds the request locale (LocaleFilter) to the
                              current thread
    LocaleFilter.java         maps Accept-Language to the StringManager
                              locale for the duration of the request
    I18nServlet.java          GET /i18n: serves the manager2.ui.* bundle
                              keys as JSON for the client
    HomeServlet.java          / and the SPA deep links: the login gate and
                              the SPA shell
    LoginServlet.java         /login: the login page, and where a login
                              leads
    LogoutServlet.java        /logout: ends the session (POST only)
    ErrorServlet.java         /error: the 403 and 404 pages
    Html.java                 rendering of the page templates
    Api.java, Json.java, Constants.java
    LocalStrings.properties
  src/test/java/org/apache/tomcat/manager2/
    TestManager2Webapp*.java  the deployed web application over HTTP:
                              Auth, Rbac, Shell, Apps, Status, Logs,
                              LogConfig, Users, Messages
    TestManager2Config*.java  the configuration editor over HTTP: Access,
                              Tree, Attributes, Children, Lifecycle, Ssl,
                              Cluster, Store
    Manager2WebappTestBase.java, Manager2ConfigTestBase.java
                              what those two groups share
    TestJson.java             the JSON that the API writes
    TestLogParser.java        the log line parser
    TestUserRoles.java        the role that the users API gives out
    TestLogWindow.java        how a log file is gone through: line by line,
                              keeping the records that are shown
    TestStatusSnapshot.java   the status snapshot while processors and
                              pools come and go
    TestClusterSnapshot.java  ClusterSnapshot unit tests
    TestManager2Cluster.java  live two-node static-membership cluster
    TestManager2Descriptions.java
                              the attribute descriptions against the
                              descriptors of the server
    TestManager2WebappWithoutOptionalJars.java
                              a server without the jars of clustering
                              and of the configuration writer
  webapp/                   SPA shell, login and error pages, css, images,
                            js (one module per page in js/pages),
                            WEB-INF/web.xml, META-INF/context.xml
                            (privileged context)
```

Notes:

1. The package is `org.apache.tomcat.manager2`, not
   `org.apache.catalina.manager2`: `DefaultInstanceManager` always loads
   `org.apache.catalina*` classes with the container class loader, which
   would make the web app's own jar unreachable.
2. The WAR is self-contained (`WEB-INF/lib/manager2.jar`).
3. No main-tree build changes at all; no new Ant dependencies, no new jars,
   no license/NOTICE changes (zero third-party code).

`conf/` changes: none required to *use* the webapp; existing role names
(`manager-gui`, `manager-status`) are reused. To make the Users page
*persist* changes, the `UserDatabase` resource must be writable: the file
based database defaults to read-only, so `readonly="false"` has to be added
to its `<Resource>` definition in `server.xml` (and the server restarted).
Until then the page still shows the current users, groups and roles, the
mutation controls are disabled, and a banner explains what to configure.

What `readonly="false"` brings with it comes from Tomcat
(`MemoryUserDatabaseFactory`, `MemoryUserDatabase.save()`), and the README
says it next to the instruction: the file is written anew at every start
and at every change, from what is in memory, so its comments, order and
layout are lost; it is a new file each time, with the owner and the
permissions of a new file, and in the place of a symbolic link; and it is
put into place with two renames, between which there is no file. A change
through the Users page is such a save, so what used to happen at a start
and at the rare JMX operation now happens at a click. The page also goes
past the MBeans that Tomcat keeps for users, groups and roles
(`Users:type=User,...`): one that was there for a removed user stays
registered, and what the page creates has none.

## 9. Testing

The tests are in `modules/manager2/src/test/java/org/apache/tomcat/manager2/`
and are run by the module's `ant test`. There are two groups, which the
build runs with different class paths:

- The tests of the deployed web application (`TestManager2Webapp*` and
  `TestManager2Config*`; `TomcatBaseTest`s modelled on the existing
  `TestManagerWebapp`) deploy what the build has made, in the output of
  the module, into a throw-away server and talk to it over HTTP. (`ant
  test` used to run `ant deploy` first, which puts the web application
  into the `webapps` directory of the main build: over the copy that a
  Tomcat running from that build is serving.) They run **without** the classes of the
  module on their class path, so that the web application runs the copy in
  its own `WEB-INF/lib`, as it does on a server. With `manager2.jar` on the
  class path the server would take the classes from there (a web
  application asks its parent class loader first for `org.apache.tomcat`
  classes, and `DefaultInstanceManager` keeps the container's copy of a
  container servlet): a stale jar in the deployed copy would go unnoticed,
  and the way the web application finds its messages in its own jar
  (`Strings`) would not be tested. `TestManager2WebappShell` has a test
  that fails where the web application does not run its own classes, which
  is the case when these tests are run with the classes of the module on
  the class path (from an IDE, for example).
- The other tests use classes of the module directly (`TestJson`,
  `TestLogParser`, `TestLogWindow`, `TestUserRoles`,
  `TestStatusSnapshot`, `TestClusterSnapshot`, `TestManager2Cluster`,
  `TestManager2Descriptions`) and run with `manager2.jar` on the class
  path.

The build tells the two apart by the name: a new test class of the first
group has a name that starts with `TestManager2Webapp` or
`TestManager2Config`.

The flows that the tests exercise:

1. **FORM auth flow** with `SimpleHttpClient`: unauthenticated `GET
   /manager2/api/apps` → the login page (200, by a forward); `POST
   j_security_check` with the session cookie → 303 back; authenticated
   call → 200. A logout is a `POST`; a `GET` of `/logout` leads to the
   first page and ends nothing (a browser makes a `GET` for a link on
   another page or a page it loads ahead). A logout ends the session: the pages and the API show the
   login again, and a change that is sent with the cookie and the token of
   the ended session is not made. The context root without a trailing slash (`/manager2`)
   is a 302 redirect to `/manager2/` (see §7.2), and the address of a
   page with a solidus at its end (`/manager2/configuration/`) is one to
   the page. The templates that the pages are made from are not pages:
   `/index.html` is the shell as `HomeServlet` makes it (or the login),
   and `/login.html`, the two error templates and `/error` itself are
   404, where the templates used to be sent as files, with the names of
   the texts in them, and `/error` answered 200. The login page that is
   shown for the page of one application (`/apps/localhost/testapp`)
   carries the `<base>` element before its first relative address;
   requests for a style sheet and two images below that page are
   answered with the login page without becoming the page to return
   to; and the login returns to the page of the application. An address
   with an encoded character and a query (`/apps/localhost/my%20app?tab=sessions`)
   is returned to as it was asked for, and the request that was kept for
   the login is not left with the session. An
   account without a role of this web application gets the "access
   denied" page (403) at the start page and at every page route; the
   read-only account gets the shell. After a login that started with
   an API request the session has its regular lifetime, not the two
   minutes of the login.
2. **CSRF flow**: a change with a body that is sent as plain text, as a
   form or without naming its kind is refused (415) and changes nothing;
   JSON, also with its character set named, and a change without a body
   are taken. A change without a token, with a token that is made up,
   with the token of another session and with the token of the session
   before a logout and a new login is refused with 403 `CSRF` and changes
   nothing, for `POST`, `DELETE`, `PUT` and the multipart upload; with the
   token of its session it is made. `GET /api/csrf` hands out the token
   that the header carries.
3. **Authorization**: a user with only `manager-status` reads the status
   endpoints (`/api/info`, `/api/csrf`, `/api/status` and what is below
   it) and gets 403 on the applications and their sessions, the hosts,
   the TLS settings, the leaks, the resources, the diagnostics, the roles
   and groups, the logs, the logging configuration, the users, the
   configuration, and on every change. A user without a role of this web
   application gets the "access denied" page (403). The errors of the
   API that no servlet answers are JSON in the form of the API, with a
   code and without anything of the inside of the server: an account
   without the role (reading and changing), an address that is nothing,
   a method that is not taken, an error that a servlet hands to the
   server, and an exception that nothing catches (a servlet that the test
   adds); a page that is not there is still an HTML page.
4. **Functional parity** (same test WARs as `TestManagerWebapp`): list,
   deploy (server-side + upload), start/stop/reload/undeploy, session
   list/sort/detail/invalidate/attribute-removal, expire idle, global JNDI
   resources (asserts the classic manager's human readable status header is
   stripped from the `name:class` lines). A session that ended while it is
   still listed by its session manager is left out of the list, sorted or
   not, and answers 404 `SESSION_NOT_FOUND` for its detail and for the
   removal of an attribute. An attribute whose `toString()` throws is
   listed as unreadable next to the other attributes of its session, and
   can be removed. "Expire idle" refuses a fraction, a number that is too
   large and text, ends nothing for them, and takes whole minutes. An
   uploaded WAR is answered with 200 when the application runs, and with
   400 `NOT_STARTED` when its `web.xml` cannot be read or the file is no
   archive. An upload is refused, and nothing is written, when the file
   is missing (`UPLOAD_NO_FILE`), is not a `.war` (`UPLOAD_NOT_WAR`), is
   for a path that is not one (`INVALID_PATH`) or for an application that
   is there already (`ALREADY_DEPLOYED`), and when it is over the limit
   (413 `UPLOAD_TOO_LARGE`; the test checks that the limit is 50 MiB and
   sets a small one for one request). A file name with directories in it
   is used without them. An upload and a deployment for the path of the manager
   itself are refused (403 `SELF_COMPONENT`), with and without
   `replace`, and write nothing into the application directory. A `PUT`
   to the applications API, which the classic manager takes as a
   deployment, answers 405 and deploys nothing. The operations that fail
   have the status of a failure and leave what was there: start, stop,
   reload, expire, undeploy and the session operations of an application
   that is not there (404 `APP_NOT_FOUND`), a body that is not JSON for
   each operation that reads one (`INVALID_JSON`), a
   deployment to the path of an application that is there, of a file that
   is not there, without a path, with a path that is not one
   (`INVALID_PATH`) and with a body that is not JSON (`INVALID_JSON`).
   The application of a request is the one it names: a path with a plus
   sign in it is deployed, uploaded, stopped and removed as that path; a
   request whose address names one application and whose `path`
   parameter names another is refused and does nothing; `ROOT` in the
   address is the application at the root of the host and `root` is not,
   unless the empty `path` parameter says so.
5. **Hosts**: add, list (asserts the running default host
   is reported `started: true`, not matched on the raw state name), stop,
   start and remove, each also where it cannot be done (400
   `OPERATION_FAILED`, where the host manager answers 200 and a line that
   begins with FAIL): a host that is stopped or started already, a host
   that is not there, and the host of this web application. A host that
   is called `start` or `stop` is added, stopped, started and removed
   like any other. The save of the Hosts page writes `server.xml` and its
   backup as the save of the Configuration page does, with the host that
   was added in it. A new host whose name is an alias of a host, or
   with an alias that is the name or an alias of a host (in a list or in
   text separated by commas, in any spelling), is refused with 409
   `DUPLICATE` and not created; a host that is there is refused as
   before; free names are given to the new host.
6. **Status**: `GET /api/status`, `/api/status/workers`,
   `/api/status/apps/{path}` — assert the JSON contract (key presence,
   types, connector names) rather than exact values; the request and byte
   counters of a connector go up from one reading to the next. The root application has
   its session figures; a version of an application is found with its
   version and only with it, and `/api/status` lists its version; a
   path with a star, a comma or a quote in it finds nothing (404).
 7. **Headers**: on the login page, a static file, the shell, an answer of
    the API and an error of the API: the CSP (own origin only, nothing
    inline, `frame-ancestors 'none'`), `X-Frame-Options: DENY`,
    `X-Content-Type-Options: nosniff` and `Referrer-Policy: no-referrer`;
    `Cache-Control: no-store` on what the API answers and `no-cache` on
    the files of the pages, the shell and `/i18n`, which answers 304 to a
    request that names the `ETag` it was given; the session cookie
    is `HttpOnly`, `SameSite=Strict` and bound to the path of the web
    application; over a secure connection no `Strict-Transport-Security`
    header is sent (§7.4). The same headers are on what the server
    answers before a filter runs: the login page for a request of the API
    without a session, the page after a wrong password, and a page that
    is not there.
    **TLS and diagnostics**: `/api/ssl/ciphers`, `/certs` and `/trusted`
    for a connector without TLS, `/api/ssl/reload` when there is no TLS
    configuration to read again (400 `OPERATION_FAILED`), `/api/leaks`,
    and the two texts of `/api/diagnostics`.
 8. **Users**: with no `UserDatabase` JNDI resource configured, `GET
    /api/users` and mutations return 404 `USER_DATABASE_MISSING`. With a
    file based `MemoryUserDatabase` registered on the global naming context
    (via `Tomcat.enableNaming()` + `ContextResource`): list (users, groups,
     roles, `readonly`/`writable` flags), create user with roles, change
     password, replace roles, create group, set members, replace group
     roles, create role with description, remove role (detaching it from
     the users that hold it), remove group/user — each verified against the
     persisted XML file; duplicate names → 409, unknown members → 400
     `UNKNOWN_GROUP_MEMBER`, unknown user/group/role → 404, self removal →
     400 `SELF_REMOVAL`; the databases are found next to a resource
     that cannot be made ready and under a name with a solidus in it,
     and no other resource of the server is made ready by the search;
     a request that replaces a list without saying
     what the list is changes nothing (400 `MISSING_FIELD`; an empty list
     is how to remove all); a name of dots only or of more than 255
     characters is refused (`INVALID_NAME`); a file based database that
     the server could not read again, and that is empty in memory while
     its file is not, takes no change (409 `USER_DATABASE_NOT_LOADED`)
     and its file stays as it is; the audit log has one line for a change that
     is made, for one that is refused (with the error code), for one
     that the CSRF filter turns away, for a removal and for a change
     of another page, each with the administrator, the address and
     what it was about, none for a read, and no password in any line
     that was logged; a save that fails (the new file cannot be
     written, or cannot be put in place) answers 500 and leaves the
     running database and the list as the file has them, for each kind
     of change, without the unfinished file, and the next change is
     saved alone; self role removal (a role held by the signed-in
     account) → 400 `SELF_ROLE_REMOVAL`; giving up the own access → 400
     `SELF_LOCKOUT` with nothing changed (an own role list without the
     role, emptied, missing or with the role misspelt; and, once the
     role comes from a group only, other roles for that group, leaving
     it, and removing it), while a list that keeps the role, another
     user's roles and a change that leaves the access alone are taken;
     with two databases a change that names none is refused (400
     `USER_DATABASE_NAME_REQUIRED`) and a change for the second one
     reaches the second one only; a read-only database
     (`readonly` attribute not set) rejects all mutations with 400
     `USER_DATABASE_READONLY`, and so does a database backed one, which
     is read-only by default as well and would otherwise take the
     change in memory and save nothing; a writable one whose database
     cannot be reached is listed as not available and rejects mutations
     with 503 `USER_DATABASE_UNAVAILABLE`; `manager-status` gets 403 on the users API.
 9. **Logs**: list (JULI + access log files, detected format), tail with
    level / method / status / user / session / free-text filters (text and
    JSON formats, pattern driven access log fields), the raw download
    (`/api/logs/download`, `/api/access-log/download`) returns the full
    unfiltered file and rejects path traversal, and the returned
    records are asserted to be the most recent matching lines ordered from
    most recent to least recent. A server log with 80,000 lines that are
    no records after a record is answered in well under ten seconds
    (joining the lines one by one took minutes), with the three records,
    the beginning and the end of the run and the number of lines left
    out; a short stack trace is returned whole. `manager-status` gets 403.
    The access log parser on its own (`TestLogParser`): ordinary lines
    of a pattern with three unquoted headers and of one with `%U%q`
    are read, also when a header holds 400 words; a line of that shape
    that does not match (a quote in the last header) is given up in
    well under a second where it took seconds to minutes. Applying a
    logging configuration that names the handlers of the root logger:
    the web application logs through the new handlers of the server
    afterwards, and a line it logs is in the file that the applied
    configuration names.
10. **Deploy wizard** (checked by hand in a browser; the module has no
    browser test): the modal opens with only the
    *Upload* pane visible; *From server* shows only its pane; switching
    back to *Upload* shows the complete upload form again (regression for
    the "truncated form" report, which had two causes: the server pane
    lacked an initial `display:none`, and the CSP blocked `style`
    attributes set via `setAttribute` — see §7.4).
11. **Configuration** (the `TestManager2Config*` classes): tree shape (the service,
    engine and host are resolved from the returned tree by type — their
    names depend on how the test instance was created); node details
    (id/type/className/properties, the `self` flag on the self context,
    404 for unknown nodes); attribute round-trip (read, update, read
    back, restore) plus guards (non-writable attribute → 400 `READ_ONLY`,
    unknown attribute → 404 `ATTRIBUTE_NOT_FOUND`, value that does not
    convert to the attribute type → 400 `INVALID_VALUE`, the self
    context's `path` → 403 `SELF_COMPONENT` with or without a confirm);
    the log of a change names the attribute and, for a number or a
    boolean, its new value, and leaves out a value that is text;
    the settings a connector keeps in its protocol handler
    (`maxThreads`, `acceptCount`, the timeouts, `tcpNoDelay`) are shown
    with their values and as editable, a number and a boolean are
    changed and read back, the AJP settings are not listed on an HTTP
    connector, and an attribute without a setter (`aliases` of a host)
    is not writable and answers 400 `READ_ONLY`;
    refused changes (`TestManager2ConfigAttributes`): a network with
    an impossible mask and a pattern that does not compile leave the
    two address filter valves as they were, still valid and still
    letting the same addresses in; a `maxThreads` below the minimum of
    a running executor is put back; the name of the engine, of a host,
    of an application and of a servlet and the path of an application
    are shown as not editable and refused (400 `READ_ONLY`), everything
    stays where the tree shows it, and `defaultHost` is still changed
    with a confirm; a new port for a listening connector is stored and
    answered with the note, the connector is shown under the port it
    listens on, also after its restart, and a connection is accepted
    there and not on the new port; a `certificateVerification` that
    does not exist leaves the mode of a TLS host configuration as it
    was (`NONE`, and `OPTIONAL` after it was set); the address filter that this web
    application ships with refuses an `allow` without the caller and a
    `deny` with him (403 `SELF_LOCKOUT`) and takes a list that keeps
    him; an address filter is not added to the manager's host or
    context without settings, with settings that leave out the caller,
    with a value it refuses or a setting it does not have, is added
    with settings that let the caller in, and is added without
    settings to an application elsewhere;
     add + remove of all eight structural child types (service,
     connector, executor, host, alias, context, wrapper, valve) with the
     whole branch visible in the tree in between, and the guards
     (unsupported type → 400 `UNSUPPORTED_TYPE`, wrong parent → 400
     `BAD_PARENT`, duplicate service name → 409 `DUPLICATE`, a host
     name that only differs by case from an existing one → 409
     `DUPLICATE` and the existing host stays, invalid
     connector port → 400 `INVALID_VALUE`, executor
     `minSpareThreads > maxThreads` → 400 `INVALID_VALUE`, last service →
     400 `LAST_SERVICE`, self service/host/context → 403
     `SELF_COMPONENT`, basic valve → 400 `BASIC_COMPONENT`); the
     connector of the request, a thread pool shared by it and a servlet
     of this webapp are not removed (403 `SELF_COMPONENT`), the
     `ContextConfig` and `MapperListener` listeners of this webapp are
     not removed (400 `REQUIRED_COMPONENT`), and `privileged`,
     `docBase` and a servlet's `available` are not changed on this
     webapp (403 `SELF_COMPONENT`); a host
     added with a mixed case name is known by its lower case name; an
     application is known by the name Tomcat derives from its path
     (`/shop/` is refused next to `/shop`, `/` adds the root application
     and `/ROOT` names the same one, `/api/v1` gets the folder
     `api#v1`, a `#` in the path is refused); an
     addition overtaken by another addition of the same name fails and
     leaves the other component in place; a servlet with a pattern that
     is none is not added, also not for the patterns before it, and is
     added once the pattern is right; a pattern that leads to a servlet
     is not taken away by another one (409 `DUPLICATE`); the patterns of
     a removed servlet go with it, and a pattern still listed for a
     servlet that was removed in another way is free; the port of a removed
     connector, of a connector of a removed service and of a connector
     that failed to start when added no longer accepts connections, and
     a connector can be added on the port again; add +
     remove of a `listener` on a `Lifecycle` parent (visible in the tree,
     node detail resolves, non-listener or unknown class → 400
     `INVALID_CLASS`, alias parent → 400 `BAD_PARENT`); `store/preview`
     returns the XML without writing
    anything; `store` writes `conf/server.xml` containing the live state
    (including a just-added alias) and keeps a timestamped backup.
     Unauthenticated tree request → the login page; `manager-status` →
     403; a mutation without a CSRF token → 403. The root context (empty
     path) is addressed by a bare `+` segment and displayed as `/`: its
     node detail and its child components (a wrapper added through the API)
     both resolve. Versioned web applications (two versions of one
     application side by side, a versioned application without an
     unversioned one, a version of the root context): each context has its
     own id and name (`/app##2`), the id leads to its own application, and
     an attribute update, a stop and a removal reach the selected version
     only. The alias of a host: its node detail is the name alone (the
     class the tree shows, no state, no `lifecycle`, no properties, no
     children); a lifecycle operation, an attribute update and a child
     addressed to an alias are refused (400 `NOT_A_LIFECYCLE`, 404
     `ATTRIBUTE_NOT_FOUND`, 400 `BAD_PARENT`) and leave the host as it
     was; an alias of this webapp's own host is no way around the
     refused stop of that host; and removing an alias removes the name
     only. A name leads to one host: an alias is stored and answered
     in lower case; the same name again, in any spelling, on the same
     or on another host, and the name of a host, are refused (409
     `DUPLICATE`), also as the name or an alias of a new host; an alias
     that was removed from one host can be given to another and then
     leads there (asked of the mapper); an alias that two hosts list
     keeps leading to the host that has it when it is removed from the
     other one. An application that could not be deployed (the
     placeholder the deployer keeps for it): the tree answers and lists
     it with the state `FAILED` and without children, next to the
     running applications; its detail has the four read-only properties
     and no `lifecycle`; ids below it answer 404; start, stop, restart
     and a child answer 400 `NOT_DEPLOYED`, an attribute 400
     `READ_ONLY`; the preview and the save work and leave it out; it
     can be removed. Names with a space: an application at `/my app`
     with the servlets `Faces Servlet` and `a+b`, next to an application
     at `/my/app`, have ids of their own that lead to their own nodes, in
     the address of a request and in the body of one; a change and a
     removal of the one leave the other. Three valves on the engine,
     of which the first is removed: a removal, an attribute change, a
     stop and a new child that are sent for the second valve with the
     mark of what it was are refused (409 `STALE_ID`) and change
     nothing; with the mark of what the node is now, and without a
     mark, the change is made. TLS on a dedicated service (so it never is the connector
     of this webapp): guards (wrong parent → 400 `BAD_PARENT`, no
     certificate → 400 `INVALID_VALUE`, unloadable keystore → 400
     `ADD_FAILED` + rollback, unknown certificate type → 400
     `INVALID_NAME`, certificate outside an SSL host configuration →
     400 `BAD_PARENT`); a stopped connector is given its first TLS
     configuration (refused without a certificate, as on a running
     one), then another keystore, and serves each certificate when it
     is started (the serial number of the certificate it presents is
     compared), and a keystore that cannot be loaded is refused while
     it is stopped; through a second, TLS connector of the manager's
     own service a request without a client certificate cannot make
     the certificate a requirement there (403 `SELF_LOCKOUT`) but can
     make it optional, and the plain connector can set the requirement;
     add an SSL host configuration with its
     certificate (the connector serves real TLS, verified with a TLS
     handshake, and reports `sslEnabled`), node details of the host
     configuration and the certificate (including the `protocols`
     property, compared order-independently), attribute update
     (`protocols`) and read-only protection (`type`, `hostName`),
     adding and removing a second certificate, the
     `SSL_LAST_CERTIFICATE` guard, the TLS branch in the stored
     `server.xml` (including the keystore path), the duplicate host
     name guard (409 `DUPLICATE`), and removal (the connector serves
     plain HTTP again, verified with a plain request). Pre-shared keys
     (on the same TLS connector): add a `preSharedKey` (guards: missing
     identity/key → 400 `MISSING_FIELD`, non-hexadecimal key → 400
     `INVALID_VALUE`, duplicate identity → 409 `DUPLICATE`), its node
     detail (`identity`, hexadecimal `key`, `digest`), editing the
     digest/key, and removal (the last key can be removed); the
     `<PreSharedKey>` element appears in the stored `server.xml` and
     round-trips through the digester. Realms: the
     engine realm is shown and an inherited realm is not; node detail
     (modeler properties, `acceptsSubRealm` false for a plain realm);
     add a realm to a host (unknown class → 400 `INVALID_CLASS`, a
     second one → 409 `DUPLICATE`), attribute update (`allRolesMode`,
     invalid value → 400 `SET_FAILED`), a `LockOutRealm` on a context
     with sub realms (`acceptsSubRealm` true, adding two, both shown,
     node detail of a sub realm, the combined realm and its sub realms
      in the stored `server.xml`), removing a sub realm and the
      combined realm, the `LAST_REALM` guard on the engine realm, and
      removing the host realm (falling back to the engine realm). A
      realm that does not start when it is added to the host (400
      `START_FAILED`) leaves the host on the realm of the engine, which
      still belongs to the engine. With
      the realm layout of the default `server.xml` (a lock out realm
      around the realm of the users): the only sub realm is not
      removed (400 `LAST_REALM`), the session that asked and a new
      login still work, and it can be replaced by adding the new realm
      first.
      Context sub components on a dedicated context: the manager (with
      its session id generator), resources, loader and cookie processor
      are shown; node detail (the manager and resources through their
      modeler descriptor, the loader, cookie processor and session id
      generator through the explicit attribute list); attribute updates
      (`maxActive`, `allowLinking`, `delegate`, `sameSiteCookies`,
      `sessionIdLength`, invalid value → 400 `SET_FAILED`); replace via
      add (a fresh cookie processor and session id generator with the
      defaults are in place), wrong class → 400 `INVALID_CLASS`,
      wrong parent → 400 `BAD_PARENT`, replacing the self context's
      manager or loader → 403 `SELF_COMPONENT`, replacing the
      manager, the loader or the resources of a running context → 400
      `CONTEXT_RUNNING` (the context keeps the instances it has) and
      on a stopped context → 200 (fresh instances with the defaults,
      started with the context); a cluster manager on an application
      that is in no cluster is taken while the context is stopped,
      fails the start of the context (400 `START_FAILED`) and is
      replaced again, after which the context starts; and the
       `REQUIRED_COMPONENT` guard on removal of all five types.
       JNDI naming resources (with naming enabled via `Tomcat.enableNaming()`):
       the server's global `namingResources` node (`global: true`) and a
       context's (`global: false`); add a global `UserDatabase` with a
       first-party factory (the closed factory options are shown as `param`
       properties with their values, a not-set option is listed with a null
        value) and verify it is bound in the live global naming context (and
        loaded its users); add an `environment`, `ejb`, `localEjb` and
        `serviceRef` (all shown in the tree); the generic string parameters
        of the `environment`, `ejb` and `serviceRef` entries (the
        `ResourceBase` property map) are shown as `param` properties and can
        be added, edited and removed (cleared); the guards (duplicate JNDI name
       → 409 `DUPLICATE`, also when an entry of another type has the name,
       and the entry that has it stays bound; an `environment` value that
       does not fit its type → 400 `INVALID_VALUE` for an add, for a new
       value of a bound entry and for a new type, and the entry keeps what
       it had; a number in another base and an entry without a value are
       taken and bound; missing `jndiType` → 400 `MISSING_FIELD`,
       `resourceLink` at the server level → 400 `BAD_PARENT`, unloadable
       factory → 400 `INVALID_CLASS`, removing the node → 400
       `REQUIRED_COMPONENT`); a parameter update re-binds the entry (the new
       value is reported and the live lookup still resolves); renaming a JNDI
       name requires a confirm and re-binds it (the old name is unbound, the
       new name is bound); a free-form parameter is added and then cleared
       (empty value removes it); the global entries round-trip to
       `<GlobalNamingResources>` in the store preview (including the
       `<ServiceRef>`); and a context-level `resourceLink` (shown with its
       `global`) and a `resource` whose type dispatches to the default
       data-source factory (bound in the context's live environment, its
       factory options editable as parameters, the pool size update re-binds
       it, duplicate → 409, removal unbinds it). Lifecycle operations: the
       `lifecycle` and `affectsSelf` flags of the node detail; stop, start
       and restart of a throw-away context; the guards (a start or stop of
       a component that routes this webapp → 403 `SELF_COMPONENT`, while
       a second connector of its service and a second service with a
       host of the same name are not taken for such a component, unknown
       operation → 400 `INVALID_OP`, a component without a lifecycle → 400
       `NOT_A_LIFECYCLE`); the class loader, the resources and the naming
       resources of an application, the naming resources of the server and
       the mapper listener, which report neither flag, answer 400
       `DEPENDENT_COMPONENT` to a start, a stop and a restart and stay
       started; the session manager of this webapp and a thread pool
       shared by the connector of the request, which are reported as
       affecting it and refuse a start and a stop, while the session
       manager of another application and an unused thread pool are
       stopped and started; and the server, which reports neither flag and
       answers 400 `SERVER_COMPONENT` to a start, a stop and a restart
       without going through any of them. Save: the preview writes
       nothing; with nothing changed it lists no context file and no
       restart of the manager, and the save writes `server.xml` (with a
       backup) and leaves alone the file of the manager, the file of an
       application that has one and an application that has none; after
       a valve was added to two applications the preview lists the two
       files, the save writes them (one rewritten with a backup, one
       created) and no other, and a second save has nothing left to
       write; and an application that was changed is still listed after
       the manager itself was restarted. Three clients that save at the
       same time, twelve times each, all succeed, each save leaves one
       whole document in place and keeps the file it replaced. A changed
       application whose configuration file is inside its archive is
       listed and saved as a file in the configuration directory of its
       host. `server.xml` and the file of a changed application keep
       permissions that close them to everybody but the owner. A save
       that cannot write the file of an application fails, leaves
       `server.xml` as it was and no unfinished file, and works once
       the obstacle is gone.

     A value of nothing (`null`) for a text takes the value away and is
     not the text "null"; a switch takes `true` or `false`, as a JSON
     value or as text, and anything else is refused (`INVALID_VALUE`)
     and changes nothing.

     A class that a request names for a new component is looked at
     before anything of it runs: a class of the server that is not of the
     kind that is asked for (a valve, a listener, a realm, a cookie
     processor) is refused with `INVALID_CLASS` without having been made
     ready or constructed (the test has a class that leaves a mark when
     either happens).

     Three refusals of the editor that had no test have one: the TLS
     configuration for clients that name no host is not taken out of a
     running connector while another one is left (`SSL_DEFAULT`; the
     connector goes on serving TLS), a component that fails at stopping
     is answered `STOP_FAILED` with its reason while the server goes on,
     and the engine of a service is not removed while it has hosts
     (`NOT_EMPTY`; since then an engine is not removed at all,
     `REQUIRED_COMPONENT`: the service is).

     This page was also checked in a browser (login, tree, property edit,
     add/remove with confirm, save preview, no console errors). Those
     checks are not part of the module, which has no browser test.
12. **Cluster**: `GET /api/status/cluster` in the webapp suite —
    unauthenticated redirect to the login page, the unclustered shape
    (`{"clustered": false, "clusters": []}`) for `manager-gui` and the
    read-only `manager-status`, and the deep-link route `/cluster` serving
    the SPA shell. `TestClusterSnapshot` asserts the snapshot builder
    directly (unclustered and empty-cluster shapes, the member field
    mapping including the local member prepended to the Tribes list and
    the `MemberImpl` extras, the membership summary, deduplication of a
    cluster set on both engine and host, the replication block and its
    omission when no clustered context exists). `TestManager2Cluster`
    builds a live two-node cluster (loopback, static membership, no
    multicast, so it is CI safe): a `SimpleTcpCluster` with a
    `DeltaManager` template and a distributable context on the test
    instance's host, and a bare `GroupChannel` peer — and asserts the
    peer shows up in the members, the local member is flagged, the
    membership summary has no multicast address for static membership
    and the replication block of the clustered context is complete.


Test-environment notes (discovered while implementing):

- The programmatic test instance has no global `conf/web.xml` and
  `setAddDefaultWebXmlToWebapp(false)` is set, so the test webapps must
  declare their own `default`/`jsp` servlets and welcome files in
  `web.xml`; `StandardContext.stop()` resets all wrappers and only
  re-creates them from `web.xml` on start, which is what makes
  stop/start/undeploy testable at all.
- The test instance's default host has no `HostConfig`, so the
  `Catalina:type=Deployer,host=...` MBean (the `Deployer` the deploy API
  uses) is absent; the test attaches one as a host lifecycle listener.
- `SimpleHttpClient` request parts must keep their CRLF terminators and the
  client must re-`connect()` before every request (`Connection: Close`).
- JNDI naming is disabled by default in the programmatic `Tomcat`, so the
  users tests call `Tomcat.enableNaming()` before start; the test then
  registers a `MemoryUserDatabase` on the server's global naming resources
  exactly like the `<Resource>` of the default `server.xml` does.
- The `StringManager` cache is JVM-wide and the first creation for a
  package wins; a class initialized by a non-request thread (e.g. the
  filter initialization during context start) would otherwise cache a
  manager that cannot see the web app's `LocalStrings` bundle. `Strings`
  creates the manager with the web app's own class loader as the context
  class loader, so the first creation always finds the bundle.
- The programmatic `Tomcat` API installs a private internal realm
  (`Tomcat$SimpleRealm`) on the engine that `storeconfig` cannot
  serialise (`StoreAppender` instantiates the realm class via its public
  no-arg constructor), and names the default service *and* engine
  `Tomcat` rather than `Catalina`. `Manager2ConfigTestBase` therefore swaps
  in a `MemoryRealm` — the same type the production `server.xml` uses —
  loaded from a minimal `conf/tomcat-users.xml` written into the test's
  temporary `catalina.base` (a bare `MemoryRealm`, such as the one
  `addService` creates for new services, requires that file to exist to
  start), and resolves every node path from the returned tree instead of
  hard-coding service/engine names.
- `SimpleHttpClient` cannot read chunked responses: a response larger
  than the connector's 8 KB buffer that has no content length is
  committed mid-write and sent with `Transfer-Encoding: chunked`, which
  the client then reads as raw framing. The manager2 API therefore
  always sets the content length on its JSON responses (the body is
  already built in memory), which the node-details test exercises
  (the context node detail is well over 8 KB).
- `org.apache.tomcat.util.json.JSONParser` (the shared request-body
  parser) recognised the JSON escape sequences of a string token but
  never resolved them, so any parsed string kept its backslashes
  (`"a\"b"` parsed as `a\"b`). This was fixed in the parser (both the
  generated class and the `.jjt` grammar): the string body is now
   unescaped (`\"`, `\\`, `\/`, `\b`, `\f`, `\n`, `\r`, `\t`). The
   configuration store-preview test is the first assertion that parses
   a response whose value contains quotes (the stored `server.xml`),
   and it failed until the fix.
 - `storeconfig` parsed a `<ServiceRef>` (a JNDI `serviceRef` entry) but
   could not store it back: `NamingResourcesSF` did not write the services
   and the registry had no `<ServiceRef>` description. A two-line core
   change (a `ServiceRef` registry description for `ContextService`, and
   storing `findServices()` in `NamingResourcesSF.storeChildren`) closes
   the round-trip, so a `serviceRef` added through the Configuration page
   is written to `server.xml` like the other JNDI entries. The other six
    entry types already round-tripped.
 - Cluster tests: `StaticMembershipService` needs its local member set
   explicitly (`setLocalMember`), and a static member only joins the
   membership once it answers the start RPC, so the live test runs a real
   second channel as the peer. `SimpleTcpCluster` renames its channel to
   `<clusterName>-Channel` on start and the channel name seeds the
   membership id, so the peer must adopt the cluster channel's name after
   the node has started. Tribes' member lists exclude the local member,
   which `ClusterSnapshot` prepends; a member received over the wire has
   no hostname string and reports its address in byte notation
   (`{127, 0, 0, 1}`), which the member name/host reflect.
   `TomcatBaseTest`'s `Tomcat` pre-creates a `StandardManager` for every
   context at start, which prevents `StandardContext` from picking up the
   cluster's manager template, so the test assigns the manager from
   `cluster.createManager()` explicitly.

Frontend: the pages have no automated check: no JavaScript test, no lint
step and no browser test are part of the module. They are checked by hand
in a browser (login, each page, deploy upload, live chart behaviour,
mobile widths).

Mobile checklist (portrait 360/390/414/820 px and landscape 667/812/932 px,
both themes, plus mid-width windows at 901/1024 px): no page-level
horizontal overflow; below 900 px management tables render
as labelled stacked cards and row actions collapse into the kebab menu
(kebab opens, closes on outside tap and `Esc`, disabled actions stay
disabled); high-volume tables (logs, access log, workers) scroll
horizontally with the first column pinned (log pages: never pinned, the
whole table scrolls) and single-line rows below 1150 px, not squeezed; tabs scroll when crowded; page-head, log and diagnostics
controls go full width; modals show stacked full-width buttons; toasts
appear above the bottom nav; the bottom nav keeps all ten items as icons
only (labels as `aria-label`, active item in its per-tab hue); inputs are
16 px at ≤480 px (no iOS
focus zoom); the Configuration detail scrolls into view after a tree
selection; a multi-segment deep link (e.g. an application detail) reloads
to the correct page (the base-element fix above).
