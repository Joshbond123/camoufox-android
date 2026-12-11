# Build instructions

## Prerequisites

- JDK 17+ (Temurin recommended)
- Android SDK with platform `android-37` (compileSdk) — SDK 36/37 packages
- No local Gradle needed: the wrapper downloads Gradle 8.14.3

## Local build

```bash
./gradlew assembleDebug        # debug APK (installable)
./gradlew assembleRelease      # release APK (unsigned → sign before install)
./gradlew testReleaseUnitTest  # JVM unit tests — MOCKED VPN (SRP oracle vectors)
./gradlew connectedDebugAndroidTest  # instrumentation (device/emulator required)
```

Outputs:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

Sign with your own keystore:

```bash
apksigner sign --ks my.keystore --out camoufox.apk app/build/outputs/apk/release/app-release.apk
adb install camoufox.apk
```

## CI (GitHub Actions)

Workflow: `.github/workflows/android-build.yml`

| Job | What it does | VPN coverage |
|---|---|---|
| `unit-and-build` | `testReleaseUnitTest` + assemble debug/release | **Mocked** — SRP oracle + fixture API tests, no network |
| `instrumentation-emulator` | emulator matrix API **26** (minSdk) and API **35** (recent), x86_64, runs `connectedDebugAndroidTest` | **Mocked/device smoke** — real engine launch; no credentials in CI |
| `release-artifacts` | publishes APK artifacts on push to `main` | — |

ABIs: APKs contain `arm64-v8a`, `armeabi-v7a`, `x86_64`.
The emulator job exercises `x86_64`; `arm64-v8a`/`armeabi-v7a` are covered
by the same code path and are validated by the ABI filter in
`build.gradle.kts` (physical-device checklist below).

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

Real tests are never executed in CI: they require live Proton credentials,
which must not exist in the repository, workflow files, or logs.

## Physical device matrix (manual)

| Device class | ABI | Android | Status |
|---|---|---|---|
| Modern phone/tablet | arm64-v8a | 10 → 16 | primary target |
| Older device | armeabi-v7a | 8.0 → 9 | supported (minSdk 26) |
| Emulator | x86_64 | 8.0 (API 26), 15 (API 35) | CI-tested |
