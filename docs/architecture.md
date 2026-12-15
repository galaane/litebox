# LiteBox Architecture

LiteBox separates UI, storage, and WebView lifecycle orchestration in **Kotlin** from CPU-intensive parsing, filtering, and cryptography in a shared **Rust** library (`litebox-core`) bridged through **UniFFI** + **JNA**.

## Gradle Module Graph

The workspace contains **12 Gradle modules** plus the included **`build-logic/`** convention-plugin build:

```text
:app
├── :feature:browser   ──▶ :core:webview, :core:domain, :core:ui, :core:database, :core:prefs, :core:network, :core:rustbridge, :core:model
├── :feature:admin     ──▶ :core:domain, :core:ui, :core:database, :core:prefs, :core:network, :core:rustbridge, :core:model
├── :feature:shortcuts ──▶ :core:ui, :core:rustbridge, :core:model
├── :core:webview      ──▶ :core:domain, :core:rustbridge, :core:model
├── :core:domain       ──▶ :core:database, :core:prefs, :core:network, :core:rustbridge, :core:model
├── :core:network      ──▶ :core:rustbridge, :core:model
├── :core:prefs        ──▶ :core:database, :core:model
├── :core:database     ──▶ :core:model
├── :core:ui           ──▶ :core:model
├── :core:rustbridge
└── :core:model
```

Note that `:feature:admin` intentionally has no direct dependency on `:core:webview`. Shared build logic lives in `build-logic/` with three convention plugins:

- `litebox.android.common` — Configures `compileSdk = 37.2`, `minSdk = 32`, JVM 17 target compatibility, and enforces `MissingKeepAnnotation` as a fatal lint error.
- `litebox.android.compose` — Enables Jetpack Compose and applies the shared root `compose_compiler_config.conf` stability configuration file.
- `litebox.rust.hostTests` — Wires `:core:rustbridge:buildRustHostForBindgen` and configures `jna.library.path`, `litebox.pslAssetPath`, and `litebox.assetsDir` for host JVM unit tests.

Key technology versions (pinned in `gradle/libs.versions.toml`):
- **Android**: `compileSdk = 37.2`, `targetSdk = 36`, `minSdk = 32`, AGP `9.5.3`, Gradle `9.9.4`, JDK 17 target bytecode
- **Kotlin & Compose**: Kotlin `2.5.0`, Coroutines `1.11.0`, `kotlinx-serialization-json` `1.13.0`, Jetpack Compose BOM `2026.12.00`, Material 3 (via Compose BOM), Navigation Compose `2.10.2`
- **Rust & FFI**: Rust `1.100.1`, UniFFI `0.33.0`, JNA `5.19.1`

## Multi-Process & Multi-Profile WebView Isolation

`AndroidManifest.xml` declares **22 built-in isolated browser Activity modes** managed by `SandboxActivityMapper`, plus support for up to **64 WebView Multi-Profile custom containers** (`SandboxId.CustomProfile`):

- **`BrowserActivity`** (`:main`): Default Lite-App profile and host for WebView Multi-Profile custom containers (`profile.<slug>`) backed by AndroidX `ProfileStore` (`WebViewFeature.MULTI_PROFILE`).
- **`IncognitoActivity`** (`:incognito`): Ephemeral session with in-memory TLS overrides (`InMemorySslOverrideRepository`) and cleanup on exit.
- **`BrowserActivityRed` .. `BrowserActivityTangerine`** (20 `:sandbox.<color>` processes): Each sandbox assigns a distinct `WebView.setDataDirectorySuffix(...)` so cookies, IndexedDB, LocalStorage, and caches remain isolated per OS process.
- **`WebActivity` / `ShareActivity` / `WidgetConfigActivity`**: Headless/translucent entrypoint Activities in `:main` that clean incoming URLs, resolve matching Lite Apps, and route into the assigned process task.
- **`AdminActivity`**: Single-instance Jetpack Compose admin shell hosting **17 `AdminRoute` destinations** (`Home`, `CreateLiteApp`, `LiteAppsLibrary`, `MainSettings`, `LiteAppsSettings`, `SandboxSettings`, `SandboxPolicyEditor`, `PrivacySettings`, `ContentBlockerSettings`, `UserAgentSettings`, `TagsSettings`, `UserScriptsSettings`, `TextFileEditor`, `UserScriptLibrary`, `AboutSettings`, `Debug`, `MaterialYouColors`).

Per-sandbox governance (`SandboxPolicy`) layers optional runtime controls on top of process/profile boundaries:

- **Fail-Closed Proxy Barrier**: `SandboxProxyController`, `ProxyBarrierCoordinator`, and `DynamicSandboxProxySelector` gate WebView and OkHttp startup on `:sandbox.<color>` and `:incognito`.
- **Biometric / Device-Credential Lock & `FLAG_SECURE`**: `SandboxBiometricAuthenticator` (SDK 32+ platform `BiometricPrompt`, failing closed when no device lock is enrolled), `BrowserBiometricCoordinator` (lock shield overlay), and `SandboxAuthSessionManager` (timeouts and 5-prompt exemptions).
- **Outbound Containment & Lifecycle**: `OutboundContainmentMode` (`ALLOW_ALL`, `ROUTE_TO_INCOGNITO`, `ROUTE_EXTERNAL_BROWSER`, `BLOCK`) with per-sandbox domain rules and 18 OAuth/SSO host entries (`oauth-hosts.json`), ephemeral sandbox auto-wipe, and `SandboxIdleReaper`.

### `:phoenix` Process Guard

As a defensive isolation boundary against accidental startup inside a `:phoenix` helper process, `ProcessGuard.isCurrentProcessPhoenix()` / `ProcessGuard.requireNonPhoenix` and `WorkScheduler.shouldSchedulePeriodicWork` block native `liblitebox_core.so` loading, `WorkManager` job scheduling (`WorkManagerInitializer` is disabled via `androidx.startup` manifest merger rules), and SQLite database access in `:phoenix`.

## DI & Coordinator Structure

LiteBox uses manual dependency injection via `LiteBoxAppContainer` and a type-safe checked `viewModelFactory` (`app/src/main/kotlin/ai/id/vasperalabs/litebox/di/ViewModelFactory.kt`, zero `@Suppress("UNCHECKED_CAST")`) so ViewModel construction stays lazy behind the `:phoenix` guard.

Activities remain thin shells delegating platform-independent logic to pure-Kotlin coordinators and delegates behind port interfaces:
- **App-layer coordinators/delegates**: `BrowserWebViewCoordinator`, `BrowserBiometricCoordinator`, `ProxyBarrierCoordinator`, `BrowserActivityEffectsHandler`, and `AdminSafLauncherDelegate`.
- **Decomposed ViewModels**: `BrowserViewModel`, `GlobalSettingsViewModel`, `LiteAppSettingsViewModel`, `UserAgentAdminViewModel`, `CreateLiteAppViewModel`, `LiteAppsLibraryViewModel`, `UserScriptsSettingsViewModel`, `TextFileEditorViewModel`, and `UserScriptLibraryViewModel`, plus shared `:core:ui` modals and `AdminModalHost`.

## Data Persistence Layer (`:core:database` & `:core:prefs`)

LiteBox uses **SQLDelight 2.4.1** across three dedicated SQLite databases:

1. `LiteBoxDatabase` (`litebox.db` v2) — `LiteApp`, `Endpoint`, `Tag`, `LiteAppTag`, `LiteAppUserScript`, `Entry`, `PendingUrl`, `UserAgentPreset`, `DomainUserAgentRule`, `SandboxMetadata`, `CustomSandboxProfile`, `SandboxPolicy`, `SandboxDomainRule`, `SandboxActivity`, and per-sandbox `(sandboxId, host, spkiSha256)` TLS overrides (`SslOverride` via `SslOverrideRepositoryStore`).
2. `PrefsDatabase` (`prefs.db`) — Typed runtime settings in `Pref` (`PrefsRepository` / `AppPreferences`, `StorageV2Migrator`, and `LegacyPrefsFallback`).
3. `ContentBlockerDatabase` (`content-blocker.db`) — Content blocker host sources and rules (`BlockList`).

## Rust Core (`rust/litebox-core`)

`litebox-core` (`0.1.0`) contains **9 source modules** and is compiled for `arm64-v8a`, `armeabi-v7a`, and `x86_64` via `cargo-ndk` (Android API level 32) with `-C link-arg=-Wl,-z,max-page-size=16384` in `rust/.cargo/config.toml` so every ELF `LOAD` segment satisfies Android 15/16 **16 KB page-size alignment**:

| Module | Responsibility |
|---|---|
| `backup` | Builds/extracts `.litebox` ZIP bundles with optional `LBENC1\0\0` Argon2id + AES-256-GCM encryption |
| `blocker` | Parses Mozilla PSL and hosts/domain lists into `ContentBlockerEngine` with exact host, parent-domain wildcard (up to eTLD+1), and atomic memory-mapped `LBBLK1\0\0` binary snapshots (max `64 MiB`, SHA-256 verified) |
| `error` | Defines `LiteBoxCoreError` returned cleanly across the UniFFI boundary |
| `feeds` | Parses RSS/Atom feeds (`feed-rs`) and CSS-selector DOM monitors (`scraper`) with bounded Levenshtein deduplication |
| `readability` | DOM pre-cleaning, multi-pass readability scoring, 275 WPM estimation, Web App Manifest parsing |
| `tracking` | Removes 88 tracking query parameters and unwraps common redirect URLs (`MAX_UNWRAP_HOPS = 16`) |
| `ua` | `resolve_user_agent` / `resolve_user_agent_with_mode`, Client Hints (`Sec-CH-UA*`) headers, and JS `navigator` sync metadata |
| `userscript` | Parses UserScript headers, validates `@grant none` + zero `@require` compatibility, evaluates `@match`/`@include`/`@exclude` (disk storage lives in `:core:domain`'s `UserScriptDiskStore`) |
| `utils` | Omnibox normalization, first-URL extraction, Lite App key generation, filename sanitization, icon size parsing, and MD5 cache-key helpers |
