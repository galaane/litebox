# LiteBox

[![CI](https://github.com/galaane/litebox/actions/workflows/ci.yml/badge.svg)](https://github.com/galaane/litebox/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
![Android API](https://img.shields.io/badge/Android-API%2032%20--%2036-green.svg)
![Rust](https://img.shields.io/badge/Rust-1.100.1-orange.svg)

**LiteBox** (`ai.id.vasperalabs.litebox`) is an isolated, privacy-focused Android Lite-App browser built with a **Hybrid Kotlin + Jetpack Compose + Rust (UniFFI)** architecture. It turns web apps into standalone sandboxed Lite Apps running across 22 built-in isolated WebView processes and up to 64 WebView Multi-Profile custom containers with zero telemetry, zero analytics, and zero proprietary services.

## Key Features

- **22 Isolated WebView Processes & Up to 64 Custom Profiles**: Main profile (`BrowserActivity`), ephemeral `:incognito` (`IncognitoActivity`), 20 color-named `:sandbox.<color>` processes with isolated WebView data directories, plus up to 64 `profile.<slug>` WebView Multi-Profile containers (`ProfileStore`) hosted in `:main`, guarded by `ProcessGuard` against accidental `:phoenix` initialization.
- **Per-Sandbox Governance & Access Controls**: Fail-closed per-sandbox proxy startup barrier (`:sandbox.*` and `:incognito`), SDK 32+ platform `BiometricPrompt` / device-credential lock with `FLAG_SECURE` shield overlay and idle timeouts, outbound containment rules (`ALLOW_ALL`, `ROUTE_TO_INCOGNITO`, `ROUTE_EXTERNAL_BROWSER`, `BLOCK`) with 18 bundled OAuth/SSO host entries, ephemeral sandbox auto-wipe, and `SandboxIdleReaper`.
- **Rust-Powered Core Engines (`litebox-core`)**:
  - **Content Blocker & PSL**: Exact host, parent-domain wildcard, and eTLD+1 matching backed by Mozilla's Public Suffix List, HaGeZi Multi PRO & Threat Intelligence Feeds Mini defaults, and atomic memory-mapped `LBBLK1\0\0` binary snapshots (64 MiB cap, SHA-256 verified).
  - **User-Agent & Client Hints Engine (`ua`)**: Resolves effective User-Agent strings, `Sec-CH-UA*` Client Hints headers, and JavaScript `navigator` sync metadata (8 bundled presets plus domain rules).
  - **Tracking & Redirect Stripper**: Strips 88 known tracking query parameters and unwraps redirect wrappers.
  - **Reader Mode & Web Manifest Parser**: DOM pre-cleaning, readability scoring, 275 WPM reading-time calculation, and themeable reader palettes.
  - **Syndication Feeds & Web Monitors**: RSS/Atom parsing and CSS-selector DOM extraction via `scraper` with bounded Levenshtein deduplication.
  - **UserScripts Engine**: Bundled library (6 `@grant none` scripts), custom catalog support, in-app editor with live Rust header/compatibility checks, local SAF import, and `ACTION_VIEW` `content://` intake.
  - **Encrypted `.litebox` Backup & Restore**: Portable ZIP bundles and optional `LBENC1\0\0` containers encrypted with Argon2id + AES-256-GCM, supporting batch backup/restore and interactive conflict resolution (`SKIP` / `OVERWRITE` / `IMPORT_AS_COPY`).
- **Curated Catalog & Material 3 UI**: 40 bundled popular global Lite Apps recipes, shared `:core:ui` modals, animated Compose navigation across 17 admin destinations, and a clean coordinator/ViewModel architecture.
- **Android 15/16 Ready & Reproducible Packaging**: 16 KB ELF page-size alignment (`-Wl,-z,max-page-size=16384`) across `arm64-v8a`, `armeabi-v7a`, and `x86_64`, per-ABI APK splits plus universal APK and AAB support, `dependenciesInfo` disabled for APK/AAB builds, and `EdgeToEdge` / predictive back support.
- **Independent & Zero-Telemetry**: WebView metrics opt-out, Safe Browsing toggle, HTTPS-by-default (`usesCleartextTraffic="false"` except `localhost`/`127.0.0.1`), and zero commercial billing or crash-reporting SDKs.

## Project Structure

```text
litebox/
├── app/                   # Android entrypoint, Activities, thin coordinators, DI, workers, assets
├── build-logic/           # Included Gradle build with 3 convention plugins
├── compose_compiler_config.conf # Shared Compose compiler stability configuration
├── core/
│   ├── model/             # Domain models, SandboxId/policy contracts, validators
│   ├── ui/                # Material 3 theme, shared Compose components, modals, icons
│   ├── database/          # SQLDelight schemas & repositories (litebox.db v2, prefs.db, content-blocker.db)
│   ├── prefs/             # Typed preferences & migration helpers (prefs.db)
│   ├── network/           # OkHttp client, dynamic sandbox proxy selector & cached text fetcher
│   ├── rustbridge/        # UniFFI/JNA Kotlin facade, ProcessGuard & cargo-ndk/16 KB tasks
│   ├── domain/            # Shared domain coordinators & UserScriptDiskStore
│   └── webview/           # Hardened CoreWebView, navigation policy, JS bridges, TLS policy
├── feature/
│   ├── admin/             # 17-route Admin Compose UI, Lite Apps, Settings, Sandboxes, User-Agent, UserScripts, Backup/Restore
│   ├── browser/           # WebView browser UI, per-app Settings & Reader Mode screen
│   └── shortcuts/         # Share target router & desktop shortcut/widget configurator
├── rust/
│   ├── litebox-core/      # Rust library exposed via UniFFI (backup, blocker, error, feeds, readability, tracking, ua, userscript, utils)
│   └── uniffi-bindgen/    # Host UniFFI Kotlin binding generator
└── docs/                  # Architecture, build, and security documentation
```

## Documentation

- [Architecture Overview](docs/architecture.md)
- [Building from Source](docs/building.md)
- [Security Model](docs/security-model.md)
- [Contributing Guide](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)

## Quick Build

Prerequisites: **JDK 21** (targeting JVM 17 bytecode), **Android SDK 37.2**, **NDK `28.2.13676358`**, **Rust `1.100.1`** (automatically selected by `rust/rust-toolchain.toml`), and **`cargo-ndk`**.

```bash
# 1. Verify Rust core & unit tests
cd rust
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd ..

# 2. Verify 16 KB ELF alignment, run unit tests & lint across all 12 modules, and assemble debug APKs
./gradlew :core:rustbridge:verify16KbAlignment testDebugUnitTest lintDebug :app:assembleDebug

# 3. Build an Android App Bundle separately (APK ABI splits are toggled off for bundle tasks)
./gradlew :app:bundleRelease
```

See [docs/building.md](docs/building.md) for full environment setup, per-ABI APK split outputs, release signing (`LITEBOX_KEYSTORE_*` or `keystore.properties`), and APK verification commands.

## License

LiteBox is distributed under the **MIT License** — see [LICENSE](LICENSE) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
