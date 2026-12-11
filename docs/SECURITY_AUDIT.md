# Security audit — Camoufox Android

Scope: application code in this repository (browser shell, fingerprint
configuration, Proton VPN integration, CI). Upstream GeckoView and
WireGuard library are consumed as pinned binaries.

## Credential & secret handling

- Proton credentials are **never** written to source, logs, build outputs,
  workflow files or artifacts. They live only in the user's
  EncryptedSharedPreferences (Android Keystore, AES-256-GCM).
- SRP proof computation never transmits the password; the exchange is
  RFC-5054 with the server's signed modulus verified against the embedded
  Proton OpenPGP key (fail-closed).
- GitHub PAT / any CI secrets: only via GitHub Actions secrets, never in
  the repo. `local.properties`, keystores and `secrets.properties` are
  git-ignored.

## Network security

- All Proton API calls: TLS with **SPKI pinning** — the 6 default + 4
  alternative pins from protoncore (`network/data/di/Constants.kt`)
  embedded in `vpn/ProtonApi.kt`; pin mismatch aborts the connection.
- Base URL `https://api.proton.me/` only; no cleartext endpoints.
- Timeouts enforced (connect 5s, read 20s, write 20s, call 30s).

## VPN / leak protection

- Kill switch = WireGuard **blocking mode** (library sets
  `setBlocking(true)` while the interface is up) + auto-reconnect on
  service death (when enabled) + network-change refresh.
- Allowed IPs always `0.0.0.0/0, ::/0` — IPv6 is fail-closed (no IPv6
  leak via bypass).
- DNS hard-wired to Proton resolvers (IPv4 + IPv6).
- App traffic enters the tunnel as soon as `setState(UP)` returns; the
  reported exit IP comes only from `vpn/v1/location` through the tunnel.
- WebRTC: engine-level ICE obfuscation + proxy-only + loopback blocked,
  plus optional hard `media.peerconnection.enabled=false`.

## Browser engine

- GeckoView pinned (`159.0.20261021090508`); dependency graph resolved
  from Maven Central + Maven Mozilla only.
- Engine config delivered through the official `configFilePath` API;
  the marker pref is read back at runtime (tamper detection on the
  dashboard).
- R8 rules keep SnakeYAML class names (Mozilla bug 2089508 requirement)
  and all JNI entry points.

## CI

- No secrets are required to build or test; VPN unit tests are mocked
  (oracle/fixture based); real VPN tests are device-only by policy.
- Artifacts: unsigned APKs only.

## Known limitations / follow-ups

1. Debug builds keep GeckoView debug logging enabled by the library's
   default — release builds rely on R8 (`minifyEnabled`).
2. No certificate pinning on the DuckDuckGo search fallback (standard
   public PKI only).
3. Native fingerprint patches (canvas/WebGL noise) are not present until
   a custom Gecko build is integrated — tracked in COMPATIBILITY_MATRIX.
