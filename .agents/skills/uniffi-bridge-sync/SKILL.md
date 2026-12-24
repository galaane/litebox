---
name: uniffi-bridge-sync
description: >-
  Use when adding, modifying, or debugging Rust functions, structs, enums, or errors in rust/litebox-core exposed to Kotlin through UniFFI and :core:rustbridge, or when UniFFI bindings fail to compile or load in JVM tests or Android APKs. Do not use for pure Kotlin UI or pure Rust internal refactors with unchanged FFI signatures.
---

# UniFFI Bridge Sync Runbook

## Bridge Flow

```text
rust/litebox-core/src/*.rs
  -> rust/uniffi-bindgen/
  -> :core:rustbridge:buildRustHostForBindgen + :core:rustbridge:generateUniffiBindings
  -> core/rustbridge/build/generated/uniffi/kotlin
  -> core/rustbridge/src/main/kotlin/com/galaane/litebox/core/rustbridge/{RustCoreBridge,BlockerEngineHolder}.kt
  -> compose_compiler_config.conf (if a new UniFFI type reaches Compose UI)
```

## Steps

1. **Update Rust API (`rust/litebox-core/src/`):**
   - Return `Result<..., LiteBoxCoreError>` for all fallible operations (no `.unwrap()`/`.expect()` on external input; release builds use `panic = "abort"`).
   - Add deterministic Rust unit tests covering nominal and hostile/edge inputs.

2. **Verify Rust Workspace:**
   ```bash
   (cd rust && cargo fmt --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)
   ```

3. **Regenerate Host Library & Kotlin UniFFI Bindings:**
   ```bash
   ./gradlew :core:rustbridge:generateUniffiBindings --console=plain
   ```
   Check `core/rustbridge/build/generated/uniffi/kotlin` matches the new Rust types and signatures.

4. **Update Kotlin Facade & Compose Stability:**
   - Update `core/rustbridge/src/main/kotlin/com/galaane/litebox/core/rustbridge/RustCoreBridge.kt` (or `BlockerEngineHolder.kt`) and keep every native entrypoint gated by `ProcessGuard.requireNonPhoenix`.
   - If any new UniFFI record or enum is passed directly into Compose UI parameters, add its fully qualified name to `compose_compiler_config.conf`.
   - Add or update Kotlin unit tests in `:core:rustbridge` (and affected callers).

5. **Compile All 3 Android ABIs, Check 16 KB Alignment & Run Tests:**
   ```bash
   ./gradlew :core:rustbridge:verify16KbAlignment :core:rustbridge:testDebugUnitTest --console=plain
   ```
   Then run `testDebugUnitTest` on any downstream Gradle module consuming the updated facade, and finish with the full gate when preparing a PR.

## Common Pitfalls

- **`uniffi` version mismatch:** Keep `uniffi` in `rust/litebox-core/Cargo.toml` and `rust/uniffi-bindgen/Cargo.toml` aligned (`0.33.0`).
- **`:phoenix` crash or unwanted load:** Never bypass `ProcessGuard.requireNonPhoenix` in `:core:rustbridge`.
- **16 KB alignment regression:** Keep `-C link-arg=-Wl,-z,max-page-size=16384` in `rust/.cargo/config.toml` intact when editing linker or NDK flags (`ndkVersion = "28.2.13676358"`).
- **Stale host `.so` in JVM tests:** Downstream tests using `litebox.rust.hostTests` rely on `:core:rustbridge:buildRustHostForBindgen`; rerun Gradle tasks rather than copying `.so` files manually.
