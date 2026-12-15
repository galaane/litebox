# LiteBox Security Model

## Transport & Network Security

- **HTTPS by Default**: `app/src/main/AndroidManifest.xml` sets `android:usesCleartextTraffic="false"`. `app/src/main/res/xml/network_security_config.xml` restricts trust anchors to system CAs and allows cleartext HTTP solely for loopback (`localhost` and `127.0.0.1`) local testing.
- **Zero Telemetry in WebView**: `android.webkit.WebView.MetricsOptOut` is `true` and `android.webkit.WebView.EnableSafeBrowsing` is `true`.
- **SPKI-Scoped TLS Overrides**: Certificate error bypasses are never wildcarded by trust-all handlers. `SslErrorPolicy` (`1s`–`7d` TTL, default `3h`) and per-sandbox `SslOverrideRepositoryStore` (persisted in `litebox.db` v2) key exceptions strictly by normalized `(sandboxId, host, spkiSha256)`. `IncognitoActivity` retains overrides only in memory (`InMemorySslOverrideRepository`) until exit.

## Sandbox Governance & Access Controls

- **Multi-Process & Multi-Profile Boundaries**: Lite Apps run across **22 built-in OS processes** (`:main`, `:incognito`, and `:sandbox.red`..`:sandbox.tangerine`) with isolated WebView data directories, plus up to **64** WebView Multi-Profile custom containers (`profile.<slug>`) hosted in `:main` via AndroidX `ProfileStore`.
- **Fail-Closed Per-Sandbox Proxy Barrier**: On `:sandbox.<color>` and `:incognito`, `SandboxProxyController`, `ProxyBarrierCoordinator`, and `DynamicSandboxProxySelector` hold WebView and OkHttp startup behind a fail-closed barrier until the sandbox proxy configuration is applied or cleared.
- **Biometric / Device-Credential Lock & `FLAG_SECURE`**: `SandboxBiometricAuthenticator` uses the SDK 32+ platform `BiometricPrompt` API (failing closed with `NoCredentialEnrolled` when no device lock is configured), paired with `BrowserBiometricCoordinator`'s `FLAG_SECURE` lock shield overlay and `SandboxAuthSessionManager` timeouts/5-prompt exemptions (`securitySettings`, `biometricPrompt`, `fileChooser`, `permissionPrompt`, `iconPicker`).
- **Outbound Containment**: `OutboundContainmentMode` (`ALLOW_ALL`, `ROUTE_TO_INCOGNITO`, `ROUTE_EXTERNAL_BROWSER`, `BLOCK`) works with per-sandbox domain rules and 18 bundled OAuth/SSO host entries (`oauth-hosts.json`) to prevent unintended cross-sandbox leakage.
- **Ephemeral Auto-Wipe & Idle Reaper**: Ephemeral sandboxes wipe WebView profile data, ephemeral downloads, and scoped TLS overrides on teardown, while `SandboxIdleReaper` reclaims idle sandbox processes on launch or memory pressure.

## WebView & Intent Hardening

- **Intent Sanitization (`ExternalIntentSanitizer`)**: External `intent://` or custom-scheme URIs are stripped of explicit `ComponentName`, selectors, `ClipData`, URI permission grant flags (`FLAG_GRANT_READ_URI_PERMISSION`, etc.), and internal package extras (`ai.id.vasperalabs.litebox.*`, `androidx.*`, `android.support.*`) before external launch; fallback redirects allow only validated `http://` / `https://` URLs.
- **Minimal `@JavascriptInterface` Surface**: Only three narrow interfaces are exposed on `CoreWebView`: `"blobdownloader"`, `"printing"`, and `"pageSrc"`.
- **Restricted UserScripts**: `rust/litebox-core/src/userscript.rs` validates all UserScripts, rejecting any `@require` external code fetches or privileged `@grant` permissions beyond `@grant none`, and `:core:domain`'s `UserScriptDiskStore` enforces a `1 MiB` UTF-8 size budget (`UserScriptDiskStore.MAX_USERSCRIPT_BYTES`).
- **Content Blocker Snapshot Bounds**: `rust/litebox-core/src/blocker.rs` writes atomic memory-mapped `LBBLK1\0\0` snapshots capped at `64 MiB` (`MAX_SNAPSHOT_BYTES`) with SHA-256 integrity checks.

## Android Auto Backup & Data Extraction

`app/src/main/res/xml/data_extraction_rules.xml` sets `disableIfNoEncryptionCapabilities="true"` for cloud backups, and both `backup_descriptor.xml` and `data_extraction_rules.xml` restrict backup/transfer scope strictly to `ai.id.vasperalabs.litebox_preferences.xml` and `userscripts`, excluding WebView sessions, caches, and SQLite databases.

## `.litebox` Backup & Encryption Format

`rust/litebox-core/src/backup.rs` enforces both cryptographic and parser-level limits:

- **Hard Resource Bounds**: Maximum **64 ZIP entries** (`HARD_MAX_ENTRIES = 64`), maximum **16 MiB uncompressed payload** (`HARD_MAX_UNCOMPRESSED_BYTES = 16 * 1024 * 1024`), and explicit rejection of path-traversal entry names (`..`, leading `/`, `\`, null bytes).
- **Encrypted Container (`LBENC1\0\0`)**:
  - **Header**: 8-byte magic `LBENC1\0\0` || 16-byte random CSPRNG salt (`SysRng`) || 12-byte random nonce (`36` bytes total, authenticated as AAD over magic + salt).
  - **Key Derivation**: **Argon2id** (`m = 19,456 KiB` / 19 MiB, `t = 2` iterations, `p = 1` lane, 32-byte key), zeroed after use in Rust (`key.fill(0)`).
  - **Authenticated Encryption**: **AES-256-GCM** with 16-byte authentication tag and `AAD = magic || salt`.
  - On the Kotlin side, `BackupRestoreViewModel` clears UI passphrase drafts immediately before launching SAF pickers, clears `pendingExportPassphrase` on consume/cancel, and zeroes sensitive archive, icon, and read `ByteArray` buffers (`.fill(0)`) in `finally` blocks.

## Panic-Free FFI Boundary

`rust/litebox-core` maps validation, crypto, and parsing errors cleanly into `LiteBoxCoreError` across UniFFI (`[profile.release]` uses `panic = "abort"` only for truly unrecoverable aborts) and blocks any initialization from `:phoenix` via `ProcessGuard.requireNonPhoenix`.
