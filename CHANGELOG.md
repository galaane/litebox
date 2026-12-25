# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.1.0] - 2026-12-25

### Added
- Inline tap-to-edit URL bar (`BrowserUrlBar` inside `BrowserToolbar`) in Lite App windows across all 22 built-in sandboxes and up to 64 `MULTI_PROFILE` custom containers, keeping manual navigation inside the active container without modifying `LiteApp.startUrl`, with back-button edit dismissal priority (`BrowserBackAction`) (#2).
- `OmniboxNavigationPolicy` in `:core:webview` for security-gated manual URL and search navigation (#2).

### Changed
- Replaced Startpage, Ecosia, and Kagi default search engine presets in Admin Settings with **Brave Search**, **Bing**, and **Yandex** alongside DuckDuckGo and Google; Google remains the default search query URL (#2).
- Bumped Rust `libc` dependency from `0.2.191` to `0.2.192` in `rust/Cargo.lock` (#1).
- Updated public contact email documentation to `galan.frediyanto@galaane.com`.

### Security
- Hardened omnibox navigation with scheme validation, tracking parameter stripping, block checks, fail-closed proxy handling, block overlay handling, and crash recovery (#2).

## [1.0.0] - 2026-12-15

### Added
- 12-module Android architecture (`:app`, 8 `:core:*` modules including `:core:domain`, and 3 `:feature:*` modules) with `build-logic/` convention plugins (`litebox.android.common`, `litebox.android.compose`, `litebox.rust.hostTests`) and shared `compose_compiler_config.conf`, targeting `minSdk = 32` / `targetSdk = 36` (`com.galaane.litebox`), Jetpack Compose & Material 3 UI, checked `viewModelFactory`, and coordinator-decomposed Activities and ViewModels.
- 22 built-in process-isolated browser Activity modes (`:main`, `:incognito`, and 20 named `:sandbox.<color>` profiles) plus up to 64 WebView Multi-Profile custom containers (`profile.<slug>` via AndroidX `ProfileStore`), guarded by `ProcessGuard` against `:phoenix` initialization.
- Per-sandbox governance (`SandboxPolicyEditor`): fail-closed per-sandbox proxy startup barrier (`:sandbox.*` and `:incognito`), SDK 32+ platform `BiometricPrompt` / device-credential lock with `FLAG_SECURE` shield overlay, outbound containment (`ALLOW_ALL`, `ROUTE_TO_INCOGNITO`, `ROUTE_EXTERNAL_BROWSER`, `BLOCK`) with 18 bundled OAuth/SSO hosts (`oauth-hosts.json`), ephemeral sandbox auto-wipe, `SandboxIdleReaper`, and per-sandbox `(sandboxId, host, spkiSha256)` TLS overrides (`SslOverrideRepositoryStore` in `litebox.db` and `InMemorySslOverrideRepository` in `:incognito`).
- Rust `litebox-core` shared library (`0.1.0`, 9 modules) exposed via UniFFI + JNA with 16 KB ELF `LOAD` alignment (`arm64-v8a`, `armeabi-v7a`, `x86_64`):
  - Content Blocker engine backed by Mozilla's Public Suffix List (`public_suffix_list.dat`), exact host and parent-domain wildcard matching up to eTLD+1, atomic memory-mapped `LBBLK1\0\0` binary snapshots (64 MiB cap, SHA-256 verified), and HaGeZi Multi PRO & Threat Intelligence Feeds (Mini) defaults.
  - User-Agent & Client Hints engine (`ua`) resolving `Sec-CH-UA*` headers and JS `navigator` sync metadata, with 8 bundled presets (`user-agents.json`) and domain rules.
  - Tracking parameter stripper (88 parameters) and redirect URL unwrapper.
  - Reader Mode DOM extractor, readability scorer, reading-time estimator, and Web App Manifest parser.
  - RSS/Atom syndication feed parser and CSS-selector Web Monitor extractor with bounded Levenshtein deduplication.
  - UserScripts parser and `@match`/`@include`/`@exclude` matcher enforcing `@grant none` and zero `@require`, paired with `:core:domain`'s `UserScriptDiskStore` (`1 MiB` budget).
  - `.litebox` ZIP backup/restore codec with optional `LBENC1\0\0` Argon2id + AES-256-GCM encryption and entry/size bounds.
- Complete 17-route `AdminActivity` interface for managing Lite Apps, 40 curated library recipes, 6 bundled UserScripts, custom catalogs, tags, User-Agent presets/rules, sandbox policies, content blockers, privacy controls, and batch/single `.litebox` export and restore.
- Share-target router (`ShareActivity`), desktop shortcut & widget picker (`WidgetConfigActivity`), Quick Settings tile to close all Lite Apps, WorkManager background syncs, per-ABI APK splits (`arm64-v8a`, `armeabi-v7a`, `x86_64`) + universal APK + AAB packaging with `dependenciesInfo` disabled, and fatal `MissingKeepAnnotation` lint enforcement.
