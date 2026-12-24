---
trigger: glob
globs: "core/webview/**/*.kt, core/database/**/*, core/network/**/*.kt, app/src/main/AndroidManifest.xml, app/src/main/kotlin/**/*.kt"
description: "Multi-process WebView isolation, fail-closed sandbox security controls, and SQLDelight persistence rules."
---

# Sandbox, Security & Multi-Process Database Rules

- **Process & profile boundaries:** Preserve strict isolation across the 22 built-in OS processes (`:main` hosting default profile + up to 64 `profile.<slug>` WebView Multi-Profile containers via `ProfileStore`, `:incognito`, and 20 `:sandbox.<color>` processes using distinct `WebView.setDataDirectorySuffix`), and keep `:phoenix` blocked from native libs, SQLite, and `WorkManager` via `ProcessGuard` (`WorkManagerInitializer` disabled).
- **Fail-closed sandbox governance:**
  - Keep `:sandbox.*` and `:incognito` WebView and OkHttp startup gated behind the fail-closed proxy barrier (`SandboxProxyController`, `ProxyBarrierCoordinator`, `DynamicSandboxProxySelector`).
  - Keep `SandboxBiometricAuthenticator` failing closed (`NoCredentialEnrolled`) when no device lock exists, paired with the `FLAG_SECURE` lock shield overlay and `SandboxAuthSessionManager` timeouts.
  - Preserve outbound containment modes (`ALLOW_ALL`, `ROUTE_TO_INCOGNITO`, `ROUTE_EXTERNAL_BROWSER`, `BLOCK`) with `oauth-hosts.json`, ephemeral auto-wipe on teardown, and `SandboxIdleReaper`.
- **WebView & transport hardening:**
  - Keep `android:usesCleartextTraffic="false"` (loopback only in `network_security_config.xml`) and `WebView.MetricsOptOut = true`.
  - Key TLS certificate overrides strictly by normalized `(sandboxId, host, spkiSha256)` (`InMemorySslOverrideRepository` in `:incognito`); never add trust-all handlers.
  - Sanitize all outbound external intents through `ExternalIntentSanitizer` and do not expand the minimal `@JavascriptInterface` surface (`"blobdownloader"`, `"printing"`, `"pageSrc"`) without explicit security review.
- **SQLDelight multi-process consistency:** LiteBox uses 3 databases (`litebox.db`, `prefs.db`, `content-blocker.db`). SQLDelight `Query.asFlow()` only notifies the writing process — never assume cross-process reactivity from `Flow` alone; explicitly refresh state on lifecycle boundaries (e.g., `onStart`, process wake) and avoid N+1 loops or redundant indexes.
