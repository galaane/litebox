# Security Policy

## Supported Versions

| Version | Supported |
|---|---|
| `1.x` | Yes |

## Reporting a Vulnerability

Because LiteBox isolates WebView sessions across multiple Android processes, evaluates TLS certificate overrides by `(host, spkiSha256)`, injects sandboxed `@grant none` UserScripts, and handles encrypted `.litebox` backup containers, please **do not disclose security vulnerabilities in public GitHub issues or pull requests**.

Report security issues privately via one of these channels:

1. **GitHub Security Advisories** (preferred):
   <https://github.com/galaane/litebox/security/advisories/new>
2. **Email**: `galan.frediyanto@galaane.com`

When reporting, please include:

- Android version, device/emulator ABI, and WebView implementation version (if applicable)
- Exact reproduction steps or proof of concept
- Affected module (`:app`, `:core:*`, `:feature:*`, or `rust/litebox-core`)
- Any suggested fix or mitigation

You can expect an acknowledgment within 72 hours and a coordinated fix and release timeline once reproduced.

## Security Boundaries & Out-of-Scope Notes

- Architectural details of process isolation, TLS pinning, WebView navigation policies, and `.litebox` archive cryptography are documented in [`docs/security-model.md`](docs/security-model.md).
- Bugs in upstream Android System WebView itself should also be reported upstream to Chromium/Android Security when appropriate.
