---
trigger: model_decision
description: "Apply when editing Gradle build scripts, build-logic conventions, ProGuard/R8 rules, APK splits, AAB bundling, signing, or GitHub Actions CI/release workflows."
---

# Release, Packaging & Gradle Rules

- **Shared build conventions:** Keep shared Android, Compose, and host-test configuration inside `build-logic/` (`litebox.android.common`, `litebox.android.compose`, `litebox.rust.hostTests`). Pin all dependency and plugin versions in `gradle/libs.versions.toml` and keep `MissingKeepAnnotation` enforced as a fatal lint error.
- **APK splits vs AAB invocation:** `app/build.gradle.kts` enables per-ABI splits (`arm64-v8a`, `armeabi-v7a`, `x86_64`) plus a `universal` APK, and automatically disables APK splits when any task name starts with `bundle`. Always run `./gradlew :app:bundleRelease` as a **separate** Gradle invocation from `:app:assembleDebug` / `:app:assembleRelease`.
- **Reproducibility & R8 hygiene:** Keep `dependenciesInfo { includeInApk = false; includeInBundle = false }` and `packaging.jniLibs.useLegacyPackaging = false`. Verify release builds produce no `app/build/outputs/mapping/release/missing_rules.txt`, pass 16 KB alignment (`zipalign -c -P 16 -v 4`), keep `applicationId = com.galaane.litebox`, and introduce zero `BILLING`/`gms`/`firebase` permissions.
- **Release tagging checklist** (automated by `.github/workflows/release.yml`):
  1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
  2. Update `CHANGELOG.md` and pass full Rust + Android verification gates.
  3. Push tag `vX.Y.Z` to trigger signed APK/AAB build, checksums, and GitHub Release publication. Never commit `keystore.properties` or signing keystores.
