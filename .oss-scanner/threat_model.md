# Threat model

The canonical model is <https://tomcat.apache.org/security-model.html>, summarised
for reporting in `SECURITY.md` at the root of this repository. This file restates
it for the scanner and adds the practical detail a reviewer needs. Where this file
and the canonical documents disagree, the canonical documents win.

## What this project does and where untrusted input enters

Apache Tomcat is a servlet container and HTTP server. It terminates connections,
parses requests, runs web applications and writes responses.

Everything received through a `Connector` is untrusted, regardless of protocol:

- request line, method, request target (including encoded, doubled-encoded,
  `..`, backslash and absolute-form targets), HTTP version and header fields
  (names, values, repeated fields, obs-fold, size limits);
- message framing: `Content-Length` and `Transfer-Encoding` interactions, chunked
  bodies and trailers, HTTP/2 frames and HPACK state, AJP message fields;
- request bodies: `application/x-www-form-urlencoded`, `multipart/form-data`
  (including boundary and part-header parsing), compressed bodies;
- cookies, session IDs, `Expect`, `Upgrade`, connection reuse and pipelining;
- the TLS handshake, client certificates and the negotiated protocol;
- WebSocket handshake and frames;
- the values that `RemoteIpValve`, `SSLValve`, `RemoteIpFilter` and equivalents
  deliberately take from headers.

Two exceptions are documented and not findings: the standard request attributes
(and attributes permitted by `allowedRequestAttributesPattern`) for AJP, and the
headers processed by `RemoteIpValve`/`SSLValve`/equivalents.

Adversaries in scope are an unauthenticated network client, and a user with a
limited-privilege account in a deployed application. An administrator who is
tricked into an action they did not intend (for example CSRF against the Manager)
is in scope. An attacker who already controls configuration, binaries, logs, the
temp or work directories, a persisted session store, the Manager/Host Manager,
JMX or a debugging interface is out of scope.

## Components that matter most and least

Most important:

- `java/org/apache/coyote` (HTTP/1.1, HTTP/2, AJP, upgrade, compression, TLS
  through JSSE, OpenSSL and the Panama FFM bindings);
- `java/org/apache/catalina` (request pipeline, valves, realms and the
  authentication mechanisms, session management, deployment, class loading);
- `java/org/apache/tomcat/util`: `buf` (byte and URI decoding), `http` (parsers,
  cookies, file upload, HTTP/2), `net` (endpoints and sockets), `security`
  (keystores), `scan` (JAR scanning);
- `java/org/apache/tomcat/websocket` and `java/jakarta/websocket`;
- `java/org/apache/jasper` and `java/org/apache/el`: JSP sources and tag files are
  trusted application code, but values that reach EL evaluation can be attacker
  controlled, so an EL path that reaches class loading or code execution is in
  scope;
- `java/org/apache/juli`: log message construction from untrusted values.

Lower priority but in scope: `modules/jdbc-pool` (only for issues reachable
without control of the datasource configuration), `modules/manager2`.

Out of scope: `test/`, `webapps/docs/`, `modules/stuffed`, `modules/owb`, `res/`,
the build scripts and the documentation. `webapps/manager` and
`webapps/host-manager` are in scope for authentication or authorization bypass
and for CSRF against an administrator; "the Manager works when you have the
password" is not a finding. `webapps/examples/` is demonstration code: a finding
there counts only if it would affect a default install of the full distribution
and is not the example doing exactly what it demonstrates. The `jakarta.*`
packages are API declarations; they are not scanned for behaviour.

## How to exercise it

The image is already built. Tests are JUnit 4 and live under `test/`, mirroring
the package of the code under test. Run one class with:

    ant -noinput test -Dtest.entry=org.apache.catalina.connector.TestCoyoteAdapter

`TestTomcat` and the `TomcatBaseTest` family start a real connector on a loopback
port, so no external service is needed. Running the whole suite (`ant test`) takes
a long time; prefer the smallest class that demonstrates the issue.

## How reports are rated

- Critical: remote code execution or authentication bypass reachable by an
  unauthenticated network client with the default configuration.
- High: the same impact with a documented, non-default but plausible
  configuration; disclosure of another user's data or of secrets; authorization
  bypass inside a deployed application; request smuggling that crosses a
  documented proxy configuration.
- Medium: denial of service from a single request where resource use is
  non-linear, or a memory-safety issue that is hard to reach.
- Low: hardening and defence in depth that does not violate a documented
  guarantee.

Volume-based denial of service ("send a lot of data") is not a vulnerability.
Tomcat supports several release lines: rate the finding by the worst affected
supported line and state the oldest affected version.

## Known non-findings

Do not report these; they are rejected by the security team and repeated reports
are treated as spam.

- Anything that requires control of the items listed as administrator-controlled
  in the security model, including configuration files, the temp and work
  directories, the persisted session store, the Manager or Host Manager, JMX and
  debugging interfaces.
- Vulnerabilities in a deployed web application, or in functionality that
  application enables (WebDAV, HTTP PUT, SSI directives it chooses to allow).
- Deserialisation in the clustering code (`org.apache.catalina.ha`,
  `org.apache.catalina.tribes`) when TLS is not configured, or anything that
  depends on an attacker controlling a cluster node.
- Modification of persisted session data that a non-administrative user cannot
  reach.
- Write access to an application's `docBase`.
- Invalid or bad behaviour of a web application that an attacker does not control.
- Tomcat version disclosure, stack traces and default error pages.
- Security-sensitive data in logs beyond the request URI: the default
  configuration does not log it, and a modified logging configuration is the
  operator's choice.
- Cluster traffic or multicast membership without TLS on an untrusted network.

## Deduplication

One report per root cause. Group variants that share a cause (the same parser bug
reachable over HTTP/1.1 and HTTP/2, or through several connectors) into a single
finding and name the affected entry points.
