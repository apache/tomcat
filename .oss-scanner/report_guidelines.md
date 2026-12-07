# Report guidelines

These are the reporter conventions of the Apache Tomcat security team, from
`SECURITY.md`, restated for automated reports.

## Every report must contain

1. Title: one line naming the component and the defect.
2. Severity, using the rubric in `.oss-scanner/threat_model.md`.
3. The exact revision tested: the full `git rev-parse HEAD` of the checkout.
4. The configuration: every change from the default `conf/server.xml` that the
   reproducer needs, and the JDK and OS used.
5. Summary: one or two sentences describing the defect and its root cause.
6. Impact: what an attacker gains, and the attacker model (unauthenticated
   network client, limited application user, or an administrator who is tricked).
7. Reproducer: a complete JUnit 4 test class that compiles against the checkout
   and fails on the reported revision. It should extend `TomcatBaseTest` (or the
   nearest existing base class) and must not need the network, external services
   or a pre-built distribution.
8. Suggested fix: optional, but if one is included it must follow
   `.oss-scanner/patch_guidelines.md`.

If a JUnit test genuinely cannot be written, say why, and include a minimal,
self-contained proof of concept instead. A report without either is not
actionable and will be rejected.

## Format

- Plain text in the email body. Attachments only `.txt` and `.java`.
- No PDFs, archives, screenshots, videos or formatted documents.
- One finding per report. Do not combine unrelated defects.

## What makes a report useless

- Claims without execution: "this looks exploitable" or "this pattern is unsafe".
- Reports that depend on a configuration an attacker cannot influence.
- Reports that restate a known non-finding from the security model.
- CVSS scores or CVE-style write-ups in place of a reproducer.
- Speculation about releases other than the one tested; if the defect is likely
  to affect several lines, say which revisions you checked.
