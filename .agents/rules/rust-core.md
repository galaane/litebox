---
trigger: glob
globs: "rust/**/*.rs, rust/**/Cargo.toml, core/rustbridge/**/*.kt"
description: "Rust litebox-core, UniFFI FFI boundary, 16 KB ELF alignment, and resource-bound invariants."
---

# Rust Core & UniFFI Bridge Rules

- **Panic-free FFI boundary:** `[profile.release]` uses `panic = "abort"`. Return `Result<..., LiteBoxCoreError>` across UniFFI for all fallible operations. Never use `.unwrap()` or `.expect()` on untrusted or external input in production code.
- **16 KB ELF page-size alignment:** Preserve `-C link-arg=-Wl,-z,max-page-size=16384` in `rust/.cargo/config.toml` for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, and verify with `./gradlew :core:rustbridge:verify16KbAlignment`.
- **Security & resource bounds (never weaken):**
  - Content Blocker (`blocker.rs`): atomic memory-mapped `LBBLK1\0\0` snapshots capped at `64 MiB` with SHA-256 verification.
  - Backups (`backup.rs`): `.litebox` ZIP capped at `64` entries / `16 MiB` uncompressed with path-traversal rejection; `LBENC1\0\0` encrypted containers use Argon2id (`m = 19,456 KiB`, `t = 2`, `p = 1`) + AES-256-GCM with AAD and key zeroization.
  - UserScripts (`userscript.rs`): reject any `@require` directive and any `@grant` other than `@grant none`.
  - Tracking stripper (`tracking.rs`): enforce `MAX_UNWRAP_HOPS = 16`.
- **`:phoenix` process guard:** Keep all native library loads and engine entrypoints in `:core:rustbridge` (`RustCoreBridge.kt`, `BlockerEngineHolder.kt`) gated behind `ProcessGuard.requireNonPhoenix`.
- **Pinned toolchain & verification:** Respect `rust/rust-toolchain.toml` (`1.100.1`, `rustfmt`, `clippy`, 3 Android targets). Run `(cd rust && cargo fmt --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)` before completion.
