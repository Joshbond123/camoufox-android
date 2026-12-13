# Camoufox Android

[![Android build, tests and emulator matrix](https://github.com/Joshbond123/camoufox-android/actions/workflows/android-build.yml/badge.svg)](https://github.com/Joshbond123/camoufox-android/actions/workflows/android-build.yml)

A **real Gecko-engine Android browser** built from the [Camoufox](https://github.com/daijro/camoufox)
anti-fingerprinting project — not a WebView wrapper — with an optional
**Proton VPN** integration (official WireGuard backend, kill switch, leak
protection, SRP login, Keystore-encrypted credentials) **and built-in
privacy tunnels**: embedded **Tor** (obfs4 bridges — the ISP cannot
identify the connection as Tor), Cloudflare's free account-less **WARP**,
and the combined **Tor over WARP** stack — no separate Tor or VPN app is
ever installed. See [`docs/PRIVACY_TUNNELS.md`](docs/PRIVACY_TUNNELS.md).

| Component | Version |
|---|---|
| Engine | `org.mozilla.geckoview:geckoview-beta:159.0.20261021090508` (Firefox 159, = Camoufox 159.0-beta.35) |
| minSdk / targetSdk / compileSdk | 26 / 37 / 37 |
| ABIs | arm64-v8a, armeabi-v7a, x86_64 (one APK each, all < 100 MB) |
| Kotlin / AGP / Gradle | 2.2.21 / 8.13.2 / 8.14.3 (wrapper) |
| VPN tunnel | `me.proton.vpn:wireguard-android:1.0.20230512.29` (official Proton Go backend) |
| Tor | guardianproject/tor-android `0.4.9.18.1` (`libtor.so` + TorService, sha256-pinned) |
| obfs4 transport | lyrebird (official Tor Project PT, pinned module, built per ABI in CI) |
| WARP | Cloudflare free tier via the public consumer enrolment API (no account) |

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
  tunnel controller, kill switch, network-change handling, plus
  `vpn/tor/` (embedded Tor + obfs4 torrc) and `vpn/warp/` (anonymous
  Cloudflare WARP enrolment).
- `privacy/` — the built-in tunnel orchestrator (`PrivacyTunnelController`),
  modes, live egress verification (SOCKS5 with remote DNS, cdn-cgi/trace).
- `vpn/srp/SrpClientTest.kt` — **oracle-verified** SRP unit tests (mocked,
  no network).
- `scripts/fetch-tor.sh`, `scripts/build-lyrebird.sh` — pinned native
  prep run by CI (and required before local builds).
- `.github/workflows/android-build.yml` — mandatory CI: native prep →
  unit tests → release+debug APK (**each < 100 MB, enforced**) → emulator
  matrix (API 26 + API 35) running **real Tor / WARP / Tor-over-WARP
  tunnel tests** → artifact upload. Real-Proton tests are on-device only
  and never run in CI (credentials).

## Quick start

```bash
git clone https://github.com/Joshbond123/camoufox-android.git
cd camoufox-android
bash scripts/fetch-tor.sh        # pinned libtor.so + TorService jar (CI does this)
bash scripts/build-lyrebird.sh   # pinned obfs4 transport per ABI (CI does this)
./gradlew assembleDebug          # one APK per ABI at app/build/outputs/apk/debug/
./gradlew testReleaseUnitTest    # SRP oracle + tunnel-logic unit suite
./gradlew connectedDebugAndroidTest  # needs a device/emulator (real Tor/WARP tests)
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

## Built-in privacy tunnels (no separate Tor or VPN app)

**Settings → Tor & WARP tunnels** offers four modes:

- **Tor (built in)** — embedded Tor with only obfs4 bridges: the browser
  gets a local SOCKS5 proxy with remote DNS; the ISP sees obfs4, never the
  Tor directory protocol.
- **WARP** — Cloudflare's free tier: anonymous on-device enrolment (no
  account, no e-mail), system-wide WireGuard tunnel, verified live with
  `cdn-cgi/trace` → `warp=on`.
- **Tor over WARP** — Tor started *inside* the WARP tunnel: the ISP sees
  only WARP; the browser still exits through Tor. Verified live with both
  `warp=on` (direct) and `IsTor=true` (SOCKS) in the same state.

Every mode is fail-closed (engine proxy prefs are startup prefs; WebRTC is
forced off; DNS stays in the tunnel), only one tunnel can be active at a
time, and data practices are documented with quoted policy text in
[`docs/PRIVACY_TUNNELS.md`](docs/PRIVACY_TUNNELS.md) — no unverified
"no-log" claims.

**No credentials are stored in this repository, in CI secrets you must add,
or in any artifact.**
