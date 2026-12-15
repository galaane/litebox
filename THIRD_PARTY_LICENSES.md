# Third-Party Licenses & Attributions

LiteBox is licensed under the [MIT License](LICENSE). It incorporates or links against open-source software and public data listed below.

## Bundled Data & Remote Asset References

| Component / Asset | Source | License |
|---|---|---|
| Public Suffix List (`app/src/main/assets/public_suffix_list.dat`) | [publicsuffix.org](https://publicsuffix.org/) | Mozilla Public License 2.0 (MPL-2.0) |
| HaGeZi's Multi PRO (remote runtime URL in `app/src/main/assets/content-blockers.json`; not bundled in APK) | [github.com/hagezi/dns-blocklists](https://github.com/hagezi/dns-blocklists) | GNU General Public License v3.0 (GPL-3.0) |
| HaGeZi's Threat Intelligence Feeds (Mini) (remote runtime URL in `app/src/main/assets/content-blockers.json`; not bundled in APK) | [github.com/hagezi/dns-blocklists](https://github.com/hagezi/dns-blocklists) | GNU General Public License v3.0 (GPL-3.0) |
| Inter v4.0 (optional on-demand runtime download in `app/src/main/assets/fonts/v1/index.json`; not bundled in APK) | [github.com/rsms/inter](https://github.com/rsms/inter) | SIL Open Font License 1.1 (OFL-1.1) |
| Liberation Serif 2.1.5 (optional on-demand runtime download in `app/src/main/assets/fonts/v1/index.json`; not bundled in APK) | [github.com/liberationfonts/liberation-fonts](https://github.com/liberationfonts/liberation-fonts) | SIL Open Font License 1.1 (OFL-1.1) |

## Android & JVM Dependencies

Versions are pinned in [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

| Library | License |
|---|---|
| AndroidX (`core-ktx`, `core-splashscreen`, `activity-compose`, `constraintlayout`, `drawerlayout`, `sqlite-framework`, `swiperefreshlayout`, `lifecycle-*`, `navigation-compose`, `work-runtime-ktx`, `startup-runtime`, `profileinstaller`, `webkit`, `window`) | Apache License 2.0 |
| Jetpack Compose & Material 3 | Apache License 2.0 |
| Kotlin Standard Library, `kotlinx-coroutines`, `kotlinx-serialization-json` | Apache License 2.0 |
| SQLDelight (`android-driver`, `sqlite-driver`, `coroutines-extensions`) | Apache License 2.0 |
| OkHttp & Okio | Apache License 2.0 |
| Coil 3 (`coil-compose`, `coil-network-okhttp`) | Apache License 2.0 |
| AndroidSVG | Apache License 2.0 |
| Java Native Access (JNA) | Apache License 2.0 OR LGPL-2.1-or-later |
| JUnit 4 (test-only) | Eclipse Public License 1.0 |

## Rust Core Dependencies

Versions are pinned in [`rust/Cargo.lock`](rust/Cargo.lock).

| Crate | Version | License |
|---|---|---|
| `uniffi` / `uniffi_bindgen` | 0.33.0 | Mozilla Public License 2.0 (MPL-2.0) |
| `scraper` | 0.29.0 | ISC |
| `feed-rs` | 3.1.0 | MIT |
| `zip` | 9.9.0 | MIT |
| `aes-gcm` | 0.11.1 | MIT OR Apache-2.0 |
| `argon2` | 0.6.0 | MIT OR Apache-2.0 |
| `libc` | 0.2.191 | MIT OR Apache-2.0 |
| `md-5` | 0.11.0 | MIT OR Apache-2.0 |
| `rand` | 0.10.5 | MIT OR Apache-2.0 |
| `regex` | 1.13.2 | MIT OR Apache-2.0 |
| `serde` | 1.0.230 | MIT OR Apache-2.0 |
| `serde_json` | 1.0.157 | MIT OR Apache-2.0 |
| `sha2` | 0.11.3 | MIT OR Apache-2.0 |
| `thiserror` | 2.0.21 | MIT OR Apache-2.0 |
| `url` | 2.5.9 | MIT OR Apache-2.0 |
