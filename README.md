# Camoufox Android

[![Android build, tests and emulator matrix](https://github.com/Joshbond123/camoufox-android/actions/workflows/android-build.yml/badge.svg)](https://github.com/Joshbond123/camoufox-android/actions/workflows/android-build.yml)

A **real Gecko-engine Android browser** built from the [Camoufox](https://github.com/daijro/camoufox)
anti-fingerprinting project — not a WebView wrapper — with an optional
**Proton VPN** integration (official WireGuard backend, kill switch, leak
protection, SRP login, Keystore-encrypted credentials).

| Component | Version |
|---|---|
| Engine | `org.mozilla.geckoview:geckoview-beta:159.0.20261021090508` (Firefox 159, = Camoufox 159.0-beta.35) |
| minSdk / targetSdk / compileSdk | 26 / 37 / 37 |
| ABIs | arm64-v8a, armeabi-v7a, x86_64 |
| Kotlin / AGP / Gradle | 2.2.21 / 8.13.2 / 8.14.3 (wrapper) |
| VPN tunnel | `me.proton.vpn:wireguard-android:1.0.20230512.29` (official Proton Go backend) |

## What is in this repository

- `app/src/main/java/com/camoufox/browser/` — browser shell (tabs, history,
  bookmarks, downloads, find-in-page, desktop mode, settings, session
  restore, privacy dashboard).
- `fingerprint/` — the ported Camoufox configuration: `EnginePrefs.kt`
  (the complete 557-pref `camoucfg`/`camoufox.cfg` surface), identity
  presets, WebRTC/GPC/ETP switches.
- `app/src/main/assets/extensions/camoufox-stealth/` — the JS consistency
  layer (navigator/screen/WebGL/audio/timezone) injected at
  `document_start`, selected by the natively-applied User-Agent.
- `vpn/` — Proton API client with certificate pinning, RFC-5054 SRP (ported
  from Proton's MIT `go-srp`, validated against a Go oracle), WireGuard
  tunnel controller, kill switch, network-change handling.
- `vpn/srp/SrpClientTest.kt` — **oracle-verified** SRP unit tests (mocked,
  no network).
- `.github/workflows/android-build.yml` — mandatory CI: unit tests
  (mocked VPN) → release+debug APK → emulator matrix (API 26 + API 35)
  instrumentation → artifact upload. Real-VPN tests are on-device only and
  never run in CI.

## Quick start

```bash
git clone https://github.com/Joshbond123/camoufox-android.git
cd camoufox-android
./gradlew assembleDebug          # APK at app/build/outputs/apk/debug/
./gradlew testReleaseUnitTest    # mocked-VPN unit suite (SRP oracle)
./gradlew connectedDebugAndroidTest  # needs a device/emulator
```

See `docs/BUILD_INSTRUCTIONS.md` for the full matrix, `docs/COMPATIBILITY_MATRIX.md`
for the Camoufox feature port status, `docs/FEATURE_REPORT.md` for what is
verified vs pending, and `docs/SECURITY_AUDIT.md` for the audit notes.

## VPN

Sign in from **Settings → Proton VPN**. Credentials are exchanged with
`api.proton.me` over TLS with Proton's SPKI pins, stored only in
EncryptedSharedPreferences (Android Keystore). Quick connect picks a free
WireGuard server; the kill switch maps to WireGuard's blocking mode plus
auto-reconnect on network changes.

**No credentials are stored in this repository, in CI secrets you must add,
or in any artifact.**
