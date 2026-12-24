---
description: "LiteBox Android (12 Gradle modules, Kotlin/Compose) + Rust (UniFFI) isolated Lite-App browser architecture, invariants, and verification gates."
---

# LiteBox

LiteBox (`com.galaane.litebox`) is an isolated, privacy-focused Android Lite-App browser built with a hybrid Kotlin + Jetpack Compose + Rust (UniFFI) architecture.
**Stack:** JDK 21 (JVM 17 bytecode) · Kotlin `2.5.0` · Compose BOM `2026.12.00` / Material 3 · SQLDelight `2.4.1` · Rust `1.100.1` (`litebox-core`, UniFFI `0.33.0`, JNA `5.19.1`) · Android SDK `37.2` (`minSdk = 32`, `targetSdk = 36`) · NDK `28.2.13676358` · `cargo-ndk` · AGP `9.5.3` / Gradle `9.9.4`

## 1. Architecture & Key Paths

- **Gradle workspace** (`settings.gradle.kts`, 12 modules + included `build-logic/` convention plugins `litebox.android.common`, `litebox.android.compose`, `litebox.rust.hostTests`):
  - `:app` — Entrypoint Activities (`BrowserActivity`, `IncognitoActivity`, `BrowserActivityRed`..`Tangerine`, `AdminActivity`, `ShareActivity`, `WebActivity`, `WidgetConfigActivity`), manual DI (`LiteBoxAppContainer`), checked `viewModelFactory`, coordinators, and workers.
  - `:core:model` — Pure domain models, `SandboxId`, policy contracts, and validators.
  - `:core:ui` — Material 3 theme, design tokens, shared Compose components, and modals.
  - `:core:database` — SQLDelight schemas & repositories (`litebox.db`, `prefs.db`, `content-blocker.db`).
  - `:core:prefs` — Typed runtime preferences and migrations (`prefs.db`).
  - `:core:network` — OkHttp client, dynamic sandbox proxy selector, and cached text fetcher.
  - `:core:rustbridge` — UniFFI/JNA Kotlin facade (`RustCoreBridge.kt`, `BlockerEngineHolder.kt`, `ProcessGuard.kt`) and `cargo-ndk`/16 KB ELF tasks.
  - `:core:domain` — Shared domain coordinators and `UserScriptDiskStore`.
  - `:core:webview` — Hardened `CoreWebView`, navigation policy, JS bridges, and SPKI TLS policy.
  - `:feature:browser`, `:feature:admin`, `:feature:shortcuts` — Feature UI, ViewModels, and routes.
- **Rust workspace** (`rust/`):
  - `rust/litebox-core/src/` — 9 modules (`backup`, `blocker`, `error`, `feeds`, `readability`, `tracking`, `ua`, `userscript`, `utils`).
  - `rust/uniffi-bindgen/` — Host UniFFI Kotlin binding generator.
  - Toolchains & linker flags: `rust/rust-toolchain.toml`, `rust/.cargo/config.toml`.
- **Primary docs & configuration:** `docs/architecture.md`, `docs/building.md`, `docs/security-model.md`, `CONTRIBUTING.md`, `gradle/libs.versions.toml`, `compose_compiler_config.conf`, `.editorconfig`.

## 2. Hard Invariants

- **Zero telemetry & bloat:** Never add Play Billing, GMS, Firebase, analytics, crash reporting, or heavy JVM HTML/XML parsers (`jsoup`, `klaxon`, `rome`, `jdom2`). HTML, DOM readability, XML/RSS parsing, cryptography, and archive extraction belong in `rust/litebox-core`.
- **Module boundaries:** `:feature:admin` must not depend on `:core:webview`; `:core:model` stays free of Android UI and database dependencies.
- **`:phoenix` process guard:** Never load `liblitebox_core.so`, schedule `WorkManager`, or access SQLite inside `:phoenix` (`ProcessGuard.requireNonPhoenix`).
- **No check suppression:** Never silence errors or tests with `@Suppress("UNCHECKED_CAST")`, unjustified `@SuppressLint`, `@Ignore`, `#[allow(warnings)]`, `.unwrap()`/`.expect()` on untrusted input in Rust FFI code, or `--no-verify`.
- **Primary-source grounding:** Verify dependency versions, APIs, and build flags against `gradle/libs.versions.toml`, `rust/Cargo.lock`, and official live documentation instead of guessing from memory.

## 3. Verification Commands

Run the narrowest check during iteration and full gates before opening a PR:
- Narrow Rust test: `(cd rust && cargo test -p litebox-core <filter>)`
- Full Rust gate: `(cd rust && cargo fmt --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)`
- Narrow Android unit test: `./gradlew :<module>:testDebugUnitTest --tests "<fqcn>"`
- Full PR Android gate: `./gradlew :core:rustbridge:verify16KbAlignment testDebugUnitTest lintDebug :app:assembleDebug :app:assembleRelease`
- Release AAB (MUST be a **separate** Gradle invocation from `:app:assemble*` because AGP toggles APK ABI splits off when any task starts with `bundle`): `./gradlew :app:bundleRelease`

## 4. Git & Secrets Guardrails

- **Focused scope:** Touch only files needed for the requested task; avoid unrelated refactors or formatting churn.
- **Commits & formatting:** Use Conventional Commits (`feat(...)`, `fix(...)`, `refactor(...)`, `test(...)`, `chore(...)`, `docs(...)`), stage explicit file paths (never `git add .` / `-A`), preserve `LF` line endings (except `gradlew.bat`), and never `git push` unless explicitly asked.
- **Secrets & local files:** Never read, print, hardcode, or stage credentials or local-only files (`local.properties`, `keystore.properties`, `LITEBOX_KEYSTORE_*`, `*.jks`, `*.p12`, `*.pk8`, `docs/superpowers/`).
