---
trigger: glob
globs: "**/*.kt, **/*.kts, rust/**/*.rs"
description: "Anti-spaghetti architecture, formatting, modularity, type safety, and performance standards for Kotlin and Rust code in LiteBox."
---

# Coding Standards & Anti-Spaghetti Rules

## 1. Formatting & Visibility

- Follow `.editorconfig` strictly: UTF-8, `LF` line endings (except `gradlew.bat`), 4-space indent for `.kt`/`.kts`/`.rs`, trailing newline, and trimmed trailing whitespace.
- Follow official Kotlin style (`kotlin.code.style=official`) and `rustfmt` defaults. Keep zero Kotlin compiler warnings (`w:`) and zero Clippy warnings (`-D warnings`).
- Default declarations to the narrowest visibility (`private` or `internal`). Add concise KDoc/rustdoc to public APIs and preserve unrelated existing comments and docstrings.

## 2. Anti-Spaghetti Decomposition

- **Layered separation:** Keep Activities as thin lifecycle shells. Delegate UI state to ViewModels, platform-independent orchestration to pure-Kotlin coordinators behind port interfaces, and calculation/validation logic to pure `internal` policy helpers testable on the host JVM without emulators.
- **Single responsibility & size targets:** Keep new files focused on one cohesive responsibility (`< 400` LOC target) and functions/composables concise (`< 80` LOC target). When modifying an existing large file (e.g., `BrowserActivity.kt`, `BrowserDialogHost.kt`), extract cohesive helpers or sub-composables rather than appending nested branches.
- **Zero dead weight:** Remove unused imports, unreachable branches, and dead helpers in files you modify. Avoid speculative abstractions, generic wrappers, or single-use indirection (YAGNI).

## 3. Efficiency, Concurrency & I/O

- **Off-main execution:** Never perform disk I/O, SQLite queries, network calls, or Rust parsing/crypto on Android `Dispatchers.Main`. Use `Dispatchers.IO` or `Dispatchers.Default`.
- **Serialized writes:** Never issue uncoordinated fire-and-forget `launch` calls for persistence mutations; serialize concurrent writes through an explicit write queue or `Mutex` and surface failures explicitly.
- **SQLite & FFI hotspots:** Avoid SQLDelight N+1 query loops (prefer batched queries or joins in `.sq` files). Avoid redundant JNA/FFI crossings inside hot paths such as subresource interception or list item composition; batch or cache immutable results.
- **Cold-start & memory hygiene:** Keep multi-process startup lazy via `LiteBoxAppContainer`. Zero sensitive Kotlin `ByteArray` buffers (`.fill(0)` in `finally`) and Rust key material (`zeroize` / `.fill(0)`).

## 4. Type Safety & Testing

- Model UI state, events, and one-shot effects with immutable data classes and `sealed` hierarchies. Use the checked `viewModelFactory` (never `@Suppress("UNCHECKED_CAST")`).
- Propagate recoverable failures explicitly via `Result` or `LiteBoxCoreError`; never swallow exceptions silently.
- Pair every behavioral change, bug fix, or policy helper with deterministic host JVM (`JUnit 4`) or Rust unit tests covering nominal and edge-case inputs.
