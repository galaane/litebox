# Building LiteBox from Source

## Prerequisites

1. **Java Development Kit**: JDK 21 (Gradle compiles Kotlin/Java targeting JVM 17 bytecode).
2. **Android SDK & NDK**:
   - Android SDK Platform 37.2 (`platforms;android-37.2`)
   - Android SDK Build-Tools 36.0.0 (`build-tools;36.0.0`)
   - Android NDK **`28.2.13676358`** (`ndk;28.2.13676358`)
3. **Rust Toolchain**:
   - Install `rustup`. The workspace [`rust/rust-toolchain.toml`](../rust/rust-toolchain.toml) automatically provisions Rust **`1.100.1`** with `rustfmt`, `clippy`, and the three Android targets (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`).
4. **`cargo-ndk`**:
   ```bash
   cargo install cargo-ndk
   ```

## Local Configuration

Create `local.properties` in the repository root (ignored by Git) pointing to your Android SDK:

```properties
sdk.dir=/path/to/android-sdk
```

If NDK `28.2.13676358` is installed outside `$ANDROID_HOME/ndk/28.2.13676358`, set `ANDROID_NDK_HOME` or add `ndk.dir=/path/to/ndk` to `local.properties`.

## Running Tests & Verification

### 1. Rust Core Verification

```bash
cd rust
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

### 2. Android Native Library, 16 KB ELF Alignment, JVM Unit Tests, and Lint

`:core:rustbridge` automatically compiles `litebox-core` for the host (for UniFFI metadata inspection + JVM unit tests) and for Android (`arm64-v8a`, `armeabi-v7a`, `x86_64`):

```bash
# Compile Android .so libraries and verify >= 16 KB (0x4000) ELF LOAD alignment
./gradlew :core:rustbridge:verify16KbAlignment

# Run all JVM unit tests across all 12 Gradle modules
./gradlew testDebugUnitTest

# Run Android lint across all 12 Gradle modules (MissingKeepAnnotation is fatal)
./gradlew lintDebug
```

### 3. Assembling Debug/Release APKs and Android App Bundles

`app/build.gradle.kts` enables per-ABI APK splits (`arm64-v8a`, `armeabi-v7a`, `x86_64`) plus a `universal` APK for APK assemble tasks, and sets `dependenciesInfo { includeInApk = false; includeInBundle = false }` for reproducible, F-Droid-friendly artifacts:

```bash
# Build Debug and Release split APKs + universal APKs
./gradlew :app:assembleDebug :app:assembleRelease
```

APK outputs follow ABI-split naming:
- Debug: `app/build/outputs/apk/debug/app-{arm64-v8a,armeabi-v7a,x86_64,universal}-debug.apk`
- Release (unsigned): `app/build/outputs/apk/release/app-{arm64-v8a,armeabi-v7a,x86_64,universal}-release-unsigned.apk` (or `app-{abi}-release.apk` when signing credentials are provided)

Verify R8 shrinking produces no unexpected `app/build/outputs/mapping/release/missing_rules.txt`.

> **Important (AGP):** Because `PerModuleBundleTask` requires a single shrunk proto resource artifact when `isShrinkResources = true`, `app/build.gradle.kts` automatically toggles APK ABI splits off when any task name starts with `bundle` (`isBuildingBundle`). Run `:app:bundleRelease` as a **separate** Gradle invocation from APK assemble tasks:

```bash
./gradlew :app:bundleRelease
# Output: app/build/outputs/bundle/release/app-release.aab
```

## Configuring Release Signing

Release builds optionally read signing credentials from **either** environment variables or a gitignored `keystore.properties` file in the repository root:

- Environment variables:
  - `LITEBOX_KEYSTORE_PATH`
  - `LITEBOX_KEYSTORE_PASSWORD`
  - `LITEBOX_KEY_ALIAS`
  - `LITEBOX_KEY_PASSWORD`
- Or `keystore.properties` (never commit this file):
  ```properties
  storeFile=/path/to/release.jks
  storePassword=your-store-password
  keyAlias=litebox
  keyPassword=your-key-password
  ```

You can verify alignment and permissions of built APKs (swap `app-universal-release.apk` for any per-ABI APK such as `app-arm64-v8a-release.apk`) with Android SDK tools:

```bash
$ANDROID_HOME/build-tools/36.0.0/zipalign -c -P 16 -v 4 app/build/outputs/apk/release/app-universal-release.apk
$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer manifest application-id app/build/outputs/apk/release/app-universal-release.apk
$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer manifest permissions app/build/outputs/apk/release/app-universal-release.apk
```
