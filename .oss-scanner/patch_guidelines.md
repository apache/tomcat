# Patch guidelines

A patch is useful when it is small enough to review against the report and
complete enough to test.

- Base the patch on the revision named in the report.
- Keep it minimal: fix the root cause and nothing else. No reformatting, no
  renames, no drive-by cleanups, no dependency updates.
- Include the JUnit test from the report in the same patch, under `test/` in the
  package that mirrors the code under test. The test must fail without the fix
  and pass with it.
- Follow the surrounding code: four-space indent, no tabs, no wildcard imports,
  the Apache licence header on new files, and the existing 120-column style.
  `ant validate` runs Checkstyle and must pass.
- Do not change public or protected APIs, `serialVersionUID` values, default
  configuration or wire behaviour unless the fix requires it. When it does,
  describe the compatibility impact in the report.
- Do not edit `CHANGES.txt`, `webapps/docs/` or add a CVE identifier; the security
  team handles disclosure metadata.
- If the same defect exists on the stable branches, say so and, where the change
  is not main-only, note whether the patch applies unchanged.
