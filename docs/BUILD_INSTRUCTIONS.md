# Build instructions

## Prerequisites

- JDK 17+ (Temurin recommended)
- Android SDK with platform `android-37` (compileSdk) — SDK 36/37 packages
- No local Gradle needed: the wrapper downloads Gradle 8.14.3

## Local build

Native prerequisites (Tor + obfs4 transport) are **not** committed; CI runs
these same two scripts before every Gradle invocation:

```bash
bash scripts/fetch-tor.sh        # pinned libtor.so (3 ABIs) + TorService jar
bash scripts/build-lyrebird.sh   # pinned lyrebird → liblyrebird.so (3 ABIs)
```

`fetch-tor.sh` needs `curl`/`unzip`; `build-lyrebird.sh` needs Go ≥ 1.24.4
and the Android NDK (for armeabi-v7a/x86_64 cgo builds).

```bash
./gradlew assembleDebug        # debug APKs (one per ABI, installable)
./gradlew assembleRelease      # release APKs (unsigned → sign before install)
./gradlew testReleaseUnitTest  # JVM unit tests — SRP oracle + tunnel logic
./gradlew connectedDebugAndroidTest  # instrumentation (device/emulator required)
```

Outputs (ABI splits — each APK must stay **under 100 MB**, CI enforces it):

- `app/build/outputs/apk/debug/app-<abi>-debug.apk`
- `app/build/outputs/apk/release/app-<abi>-release.apk`

Sign with your own keystore:

```bash
apksigner sign --ks my.keystore --out camoufox.apk app/build/outputs/apk/release/app-arm64-v8a-release.apk
adb install camoufox.apk
```

## CI (GitHub Actions)

Workflow: `.github/workflows/android-build.yml`

| Job | What it does | VPN / tunnel coverage |
|---|---|---|
| `unit-and-build` | native prep (Tor + lyrebird) → `testReleaseUnitTest` → assemble debug/release → **<100MB size gate** | **Mocked** Proton — SRP oracle + fixtures + tunnel-logic unit tests (torrc contract, WARP request privacy), no network |
| `instrumentation-emulator` | emulator matrix API **26** (minSdk) and API **35** (recent), x86_64, runs `connectedDebugAndroidTest` | **REAL Tor + WARP** — obfs4 bootstrap, `IsTor=true`, `warp=on`, Tor-over-WARP combined state; Proton needs credentials → not run |
| `release-artifacts` | re-verifies size gate, publishes APK artifacts on push to `main` | — |

ABIs: one APK per ABI — `arm64-v8a`, `armeabi-v7a`, `x86_64` (universal
disabled). The emulator job exercises `x86_64`; `arm64-v8a`/`armeabi-v7a`
are covered by the same code path (physical-device checklist below).

## VPN testing policy

- **Mocked (CI):** `vpn/srp/SrpClientTest.kt` — RFC-5054 SRP validated
  against a Go oracle (`go-srp` vectors), bcrypt relabeling, clearsign
  verification, byte-order tests. No network, no secrets.
- **Real (on-device only):** manual test plan:
  1. Install the signed APK on an ARM64 device (Android 8.0+).
  2. Settings → Proton VPN → sign in (SRP + optional 2FA).
  3. Quick connect → status must show `Connected` **and** an exit IP that
     was fetched through `GET vpn/v1/location`.
  4. Kill switch ON → toggle airplane mode → reconnect; verify no traffic
     outside the tunnel (e.g. `ifconfig`/webmcp leak sites on-device).
  5. WebRTC leak check with `blockLocalNetworkWebrtc` on.

Real tests are never executed in CI **for Proton**: they require live
Proton credentials, which must not exist in the repository, workflow
files, or logs.

- **Real (CI emulator):** the built-in tunnels need no credentials, so
  they run for real on API 26 + API 35:
  - `TorTunnelTest` — embedded Tor bootstraps over obfs4 and
    `check.torproject.org` answers `IsTor=true` through the local SOCKS
    port (remote DNS);
  - `WarpTunnelTest` — anonymous WARP enrolment + TUN up + live
    `cdn-cgi/trace` answers `warp=on`;
  - `CombinedTunnelTest` — Tor over WARP: `warp=on` on the direct path
    and `IsTor=true` on the SOCKS path in the same state.
  These tests fail if any layer is down — no protection is ever reported
  from assumptions.

## Physical device matrix (manual)

| Device class | ABI | Android | Status |
|---|---|---|---|
| Modern phone/tablet | arm64-v8a | 10 → 16 | primary target |
| Older device | armeabi-v7a | 8.0 → 9 | supported (minSdk 26) |
| Emulator | x86_64 | 8.0 (API 26), 15 (API 35) | CI-tested |
