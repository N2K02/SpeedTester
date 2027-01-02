# SpeedTester

A lightweight Android network diagnostics toolkit (minSdk 26) built with Kotlin and Jetpack Compose.

## Features
- Download/upload throughput tests with separate live download and upload chart series
- Average and peak throughput estimates during each test
- TCP latency and jitter before transfer, plus loaded-latency and connection-failure probes afterward
- Wi-Fi/network status (RSSI, frequency, link speed where Android exposes them)
- Local history with shareable individual results, expanded CSV export, and configurable custom LibreSpeed-compatible endpoint
- Live connection diagnostics, server host/protocol details, and Wi-Fi signal quality information
- GitHub Releases update check and APK download/install handoff
- Dedicated Network Quality page with a bounded, manual-only TCP/HTTPS responsiveness test, estimated score, network-path indicators, service website endpoint checks, findings, and capped local history
- Quick, Standard, and Detailed diagnostic profiles with timeouts and low-data HEAD requests
- Network Quality CPU time, elapsed duration, and approximate app-level network traffic readings; no periodic monitoring
- Network Quality service endpoint reachability does not guarantee gaming, streaming, or messaging quality, and TCP failures are not packet loss
- **What this means:** each result is compared with your earlier ones on the same network, with the most likely cause when it is slower (signal, band, server, busy hours, delay under load). It learns from the history on the phone and sends nothing.
- **Automation (Settings):** picks the server that gave the best results on this network, shortens tests on mobile data, asks before using it, and can start a test when the app opens on Wi-Fi
- **Quick Settings tile:** opens the app and starts a test in one tap. Add it in Settings → Quick Settings tile, or with the pencil in Quick Settings. It still asks before using mobile data.
- A running test can be stopped, keeps the screen on, and the data it used is saved with the result
- Tests run only while the app is open; no continuous background polling

## Build
Requires JDK 17+, Android SDK platform 35+, and Gradle 8.13+.

```sh
gradle testDebugUnitTest assembleDebug
```

Release builds are published by GitHub Actions. Configure `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS`, and `SIGNING_KEY_PASSWORD` repository secrets for a signed release APK. Keep the keystore stable between releases so Android can update existing installations.

## Test servers
The default mode uses LibreSpeed-compatible endpoints configured in the app. Public third-party speed-test services do not all provide a stable public API; add a provider only when its endpoint and terms permit automated testing. Speed measurements depend on server capacity and routing.


## Official download and project links

Android network diagnostics app for download and upload speed tests, latency, jitter, Wi-Fi signal details, and test history.

- **Latest Android APK:** [Download the latest release](https://github.com/N2K02/SpeedTester/releases/latest)
- **All releases and version history:** [GitHub Releases](https://github.com/N2K02/SpeedTester/releases)
- **Source code and issue reporting:** [SpeedTester repository](https://github.com/N2K02/SpeedTester)

The APK is distributed through GitHub Releases. If no release is available, check the repository's Releases page for future published builds. Google indexing is not guaranteed; this section provides clear crawlable links for visitors and search engines.

### Rust throughput summary

The frozen post-warmup payload/time series is summarized with a small Rust
allocation-free, no-std library (sustained peak, stability and diagnostic trimmed rate), using one JNI
call per finished transfer phase. The live gauge, HTTPS transfers, acknowledged
upload accounting, permission handling, full-interval measured headline and
server-selection logic remain Kotlin/Android. If the native library cannot
load, or the trace is outside its bounded contract, the equivalent Kotlin
summary is used. Nothing is loaded on app startup.

Android builds require Rust 1.101.0 and NDK 28.2.13676358 (API 26 clang).
CI installs the exact toolchain, checks all four APK ABIs including 16 KB
ELF segment alignment, enforces a small per-ABI native payload budget and signed
APK alignment, builds and tests the JNI bridge on the host, compares
identical synthetic samples against Kotlin, and verifies actual download/upload
use the Rust summary on the shrunk Android release APK.

For a local Linux/Android Studio build:

```sh
rustup toolchain install 1.101.0 --profile minimal
rustup target add --toolchain 1.101.0 aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
sdkmanager --install 'ndk;28.2.13676358'
gradle :app:assembleDebug
```

The emulator check also measures the current digest-verified stable APK and
candidate on the same emulator for cold startup time, PSS and APK bytes.
The host JNI benchmark reports median elapsed and thread CPU nanoseconds,
and JVM allocation bytes per summary when the host exposes those counters,
including conversion/JNI overhead. It is observational and does not prove higher
network throughput, improved battery life, or a physical-device performance win.
