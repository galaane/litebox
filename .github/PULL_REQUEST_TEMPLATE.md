## Summary

- What does this PR change and why?

## Affected Modules

- [ ] `:app`
- [ ] `build-logic/`
- [ ] `:core:*`
- [ ] `:feature:*`
- [ ] `rust/litebox-core` / `uniffi-bindgen`
- [ ] Documentation / CI

## Verification Checklist

- [ ] `cd rust && cargo fmt --check`
- [ ] `cd rust && cargo clippy --workspace --all-targets -- -D warnings`
- [ ] `cd rust && cargo test --workspace`
- [ ] `./gradlew :core:rustbridge:verify16KbAlignment`
- [ ] `./gradlew testDebugUnitTest lintDebug`
- [ ] `./gradlew :app:assembleDebug :app:assembleRelease`
- [ ] `./gradlew :app:bundleRelease` (separate invocation when packaging, resources, or dependencies change)
- [ ] Zero telemetry, Play Billing, GMS, Firebase, or heavy JVM HTML/XML parser dependencies added
