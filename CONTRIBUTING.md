# Contributing to LiteBox

Thank you for your interest in contributing to **LiteBox**! Please read the guidelines below before opening an issue or pull request.

## Ground Rules & Project Non-Goals

LiteBox prioritizes user privacy, small memory footprint across multi-process WebViews, and zero proprietary bloat. Contributions that introduce any of the following will not be accepted:

- Commercial billing SDKs, analytics, crash telemetry, Firebase, or Google Play Services dependencies.
- Unbounded background services outside `WorkManager` constraints or cross-process database access from `:phoenix` / `:sandbox.*` processes.
- Heavy JVM HTML/XML parsers (`jsoup`, `klaxon`, `rome`, `jdom2`) — HTML, DOM readability, XML feed parsing, cryptography, and archive extraction belong in `rust/litebox-core`.
- UserScripts that execute remote `@require` dependencies or privileged `@grant` APIs outside `@grant none`.

## Getting Started

1. Set up the Rust + Android toolchain documented in [docs/building.md](docs/building.md).
2. Fork the repository and create a feature branch from `main`.
3. Keep formatting consistent using [`.editorconfig`](.editorconfig) and Rust/Kotlin conventions:
   - Kotlin: official style (`kotlin.code.style=official`), explicit visibility and KDoc on public APIs. Shared Gradle configuration lives in `build-logic/` convention plugins, and Compose compiler stability rules live in [`compose_compiler_config.conf`](compose_compiler_config.conf).
   - Rust: `rustfmt` defaults and zero `clippy` warnings (`-D warnings`), panic-free FFI boundaries returning `LiteBoxCoreError`.
4. Commit with clear [Conventional Commits](https://www.conventionalcommits.org/) messages (e.g., `feat(admin): ...`, `fix(webview): ...`, `chore(rust): ...`).

## Required Verification Before Opening a Pull Request

Every PR should pass the full Rust and Android test gates locally:

```bash
# Rust formatting, lints, and tests
cd rust
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd ..

# 16 KB ELF alignment, unit tests & lint across all 12 Gradle modules, and APK builds
./gradlew :core:rustbridge:verify16KbAlignment testDebugUnitTest lintDebug :app:assembleDebug :app:assembleRelease

# If packaging, resources, or dependencies changed, build the AAB separately (APK ABI splits toggle off for bundle tasks)
./gradlew :app:bundleRelease
```

Ensure all line endings remain LF (`\n`, except `gradlew.bat`) and no local build outputs, keystores, or `local.properties` files are staged.

## Community Standards

Participation in this project is governed by our [Code of Conduct](CODE_OF_CONDUCT.md). For security-sensitive bugs, follow [SECURITY.md](SECURITY.md) instead of opening a public issue.
