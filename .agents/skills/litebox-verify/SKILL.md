---
name: litebox-verify
description: >-
  Use when running pre-PR, post-refactor, or release verification across LiteBox's Rust workspace and 12 Android Gradle modules (fmt, clippy, cargo test, 16 KB ELF alignment, JVM unit tests, lintDebug, R8 missing rules, split APKs, zipalign, and AAB). Do not use for single-file unit test loops during active editing.
---

# LiteBox Full Verification Runbook

## Prerequisites

Confirm the local workspace has:
- `local.properties` containing `sdk.dir=$ANDROID_HOME` (default `/opt/android-sdk`).
- Android SDK Platform `37.2`, Build-Tools `36.0.0`, and NDK `28.2.13676358` (`ANDROID_NDK_HOME`).
- Rust `1.100.1` (`rustfmt`, `clippy`, Android targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`) and `cargo-ndk`.

## Gate Selection

| Change Scope | Required Gates |
|---|---|
| Pure Kotlin UI / domain / feature changes | Rust gate + Android Step 2 + Step 3 (`missing_rules.txt`) |
| Rust (`rust/litebox-core`) or `:core:rustbridge` | Rust gate + Android Step 2 + Step 3 |
| Packaging, resources, manifest, Gradle, or dependencies | Rust gate + Android Step 2 + Step 3 + Step 4 (`:app:bundleRelease`) |

## Ordered Verification Steps

### 1. Rust Core Gate

```bash
cd rust
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd ..
```

Expected: exit code `0`, zero formatting diffs, zero Clippy warnings, zero failing tests.

### 2. Android 16 KB ELF, Unit Tests, Lint & APKs

```bash
./gradlew :core:rustbridge:verify16KbAlignment testDebugUnitTest lintDebug :app:assembleDebug :app:assembleRelease --console=plain
```

Expected: exit code `0`, 16 KB ELF alignment passes across `arm64-v8a`, `armeabi-v7a`, and `x86_64`, zero unit test failures across all 12 modules, zero lint errors (`MissingKeepAnnotation` is fatal), and 4 debug + 4 release APKs under `app/build/outputs/apk/{debug,release}/`.

### 3. Release Artifact & Manifest Checks

```bash
# 1. Fail if R8 emitted unexpected missing keep rules
test ! -f app/build/outputs/mapping/release/missing_rules.txt

# 2. Verify 16 KB zipalign on all split and universal APKs
ZIPALIGN="$ANDROID_HOME/build-tools/36.0.0/zipalign"
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  "$ZIPALIGN" -c -P 16 -v 4 "app/build/outputs/apk/debug/app-${abi}-debug.apk" >/dev/null
  "$ZIPALIGN" -c -P 16 -v 4 "app/build/outputs/apk/release/app-${abi}-release-unsigned.apk" >/dev/null
done

# 3. Verify applicationId and ensure zero commercial/telemetry permissions
APKANALYZER="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
test "$("$APKANALYZER" manifest application-id app/build/outputs/apk/release/app-universal-release-unsigned.apk)" = "com.galaane.litebox"
! "$APKANALYZER" manifest permissions app/build/outputs/apk/release/app-universal-release-unsigned.apk | grep -iE "BILLING|gms|firebase"
```

*(Swap `-release-unsigned.apk` for `-release.apk` when signing credentials are configured.)*

### 4. Release Android App Bundle (Separate Invocation)

Run only when packaging, resources, manifest, Gradle, or dependencies changed:

```bash
./gradlew :app:bundleRelease --console=plain
test ! -f app/build/outputs/mapping/release/missing_rules.txt
test -s app/build/outputs/bundle/release/app-release.aab
```

## Common Pitfalls

- **Never combine `:app:bundleRelease` with `:app:assemble*` in one command:** `app/build.gradle.kts` disables APK ABI splits whenever any task name starts with `bundle`.
- **Cold `cargo-ndk` build time:** The first Android build compiles `litebox-core` for all 3 ABIs; allow sufficient timeout and do not cancel mid-build.
- **Maven Central HTTP 429 in shared cloud environments:** If `repo.maven.apache.org` returns HTTP `429`, pass a temporary `-I /tmp/maven_central_mirror.init.gradle.kts` redirecting `https://repo.maven.apache.org/maven2` to `https://maven-central.storage-download.googleapis.com/maven2/` without modifying tracked repository files, and delete the temporary file afterward.
