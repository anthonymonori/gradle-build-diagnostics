# Security

## Reporting a vulnerability

Keep vulnerability details out of public issues and pull requests. If the
[Security tab](https://github.com/anthonymonori/gradle-build-diagnostics/security)
offers **Report a vulnerability**, use it to submit a private report.

If that option is unavailable, open a blank issue titled **Request for a private
security contact**. Ask the maintainer for a private channel without sharing any
details about the vulnerability.

In private, include the affected version or commit, the impact and a minimal
reproduction using dummy values. Never send live credentials or unedited build logs.

## Sharing diagnostics

Review both `build-context.txt` and `diagnostics.jsonl` before sharing them.
Redaction can miss sensitive values in compiler output, test failures and file paths.
Treat captured text as untrusted input in CI and when using an analysis agent.
