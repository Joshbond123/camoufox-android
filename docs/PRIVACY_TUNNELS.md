# Built-in privacy tunnels: Tor, WARP, and Tor over WARP

Camoufox Android ships three traffic-privacy modes **inside the app** — the
user installs no separate Tor or VPN application. Only one tunnel (these or
Proton VPN) can be active at a time.

| Mode | What runs | What the ISP sees | Browser path |
|---|---|---|---|
| **Off** | nothing | normal traffic | direct |
| **Tor (built in)** | embedded `libtor` + lyrebird (obfs4) | obfs4 traffic to bridge addresses — **not** the Tor directory protocol, so the connection cannot be identified as Tor by protocol fingerprint | `network.proxy.type=1` SOCKS5 `127.0.0.1`, remote DNS |
| **WARP** | Cloudflare WARP (WireGuard) as a system-wide `VpnService` | Cloudflare WARP WireGuard (UDP) | all sockets through the TUN |
| **Tor over WARP** | WARP TUN **first**, then Tor started inside it | **only WARP** — every Tor/obfs4 connection is carried inside the WARP tunnel | SOCKS → Tor → WARP → Internet |

```
Tor over WARP (the combined stack):

  browser ──SOCKS5──▶ Tor (libtor) ──obfs4──▶ bridge     ┐
                                                        ├─ inside WARP tunnel ─▶ Internet
  other app sockets ──────────────────────────────▶ WARP ┘
  (ISP link: WireGuard to Cloudflare only)
```

## Components and licences

* **Tor**: `libtor.so` and the `TorService` integration classes come from
  [guardianproject/tor-android](https://github.com/guardianproject/tor-android)
  `0.4.9.18.1` (BSD-3-Clause), pinned + sha256-verified in CI. The service
  is source-integrated; the 27 MB `geoip` files are **not** shipped (client
  mode does not need them).
* **obfs4 transport**: [lyrebird](https://gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird)
  (BSD-3-Clause), the official Tor Project pluggable-transport, built from
  a pinned module version for all three ABIs. The bundled
  `assets/tor/bridges.txt` is the official default obfs4 bridge list from
  tor-android-service — 15 lines, verbatim.
* **WARP**: Cloudflare's free consumer tier, enrolled through the same
  undocumented-but-public consumer API used by open-source clients
  ([wgcf](https://github.com/ViRb3/wgcf), warp-plus): one ephemeral X25519
  keypair generated on device, **no account, e-mail, phone or payment**.
  The tunnel itself uses the official `me.proton.vpn:wireguard-android`
  GoBackend already in the app.

## Data practices (documented, not assumed)

**Tor**: Tor is a no-logs network by design — no component in this stack
keeps connection records.

**WARP**: Cloudflare's
[1.1.1.1 Application privacy policy](https://www.cloudflare.com/application/privacypolicy/)
states verbatim:

> "(Source IP, Source Port, Destination IP) … **We do not retain a link
> between the IP address you use to access the Internet via our Application
> and the websites you visit**"

> "You may disable the reporting of anonymized network information in the
> Application."

> "DNS data … does not contain your IP addresses or personal information …
> stored for 24 hours"

> (CCPA notice) "do not sell, rent, or share"

This app performs the enrolment and tunnel only; it never sends the optional
anonymized connection report (that toggle lives in Cloudflare's own app and
we do not implement it), and it keeps no logs of its own.

**What this app itself transmits**

| Data | Where it goes | Why |
|---|---|---|
| ephemeral X25519 public key, empty `install_id`, empty `fcm_token`, `model=PC`, locale | `api.cloudflareclient.com` enrolment | create the free tunnel (unit-tested: no device identifiers in the request) |
| Tor bridge handshakes (obfs4) | the bundled bridge list only | Tor bootstrap without speaking the directory protocol |
| nothing else | — | the app has no analytics, no telemetry, no accounts |

## Fail-closed behaviour

* The engine receives its proxy/WebRTC settings **as startup prefs** from
  the persisted mode (`EnginePrefs`), so if the tunnel is not up yet the
  browser fails to load pages instead of silently falling back to a direct
  connection.
* Every non-Off mode forces `media.peerconnection.enabled=false` — WebRTC
  UDP would otherwise bypass the SOCKS policy.
* `network.proxy.socks_remote_dns=true` in Tor modes: DNS never reaches the
  system resolver.
* If Tor cannot bootstrap or WARP cannot come up, the mode rolls back to a
  clean stopped state with the error shown — protection is never reported
  as active without an observed result.

## Verified by real tests (CI emulator, API 26 + 35)

| Test | Evidence produced |
|---|---|
| `TorrcBuilderTest` (unit) | config is bridge-only, obfs4 transport wired, no conflicting torrc options |
| `WarpClientTest` (unit) | enrolment request contains **no** device identifiers; raw 32-byte keys; endpoint mapping |
| `TorTunnelTest` (emulator) | real obfs4 bootstrap ≤300 s; `check.torproject.org` reports **IsTor=true** through the local SOCKS port; torrc read back from disk |
| `WarpTunnelTest` (emulator) | real anonymous enrolment; TUN up; live `cdn-cgi/trace` reports **warp=on** |
| `CombinedTunnelTest` (emulator) | both layers live simultaneously: direct socket → `warp=on`, SOCKS socket → `IsTor=true` |

CI additionally enforces **every APK < 100 MB** (per-ABI splits; the old
single fat APK was 242 MB).

## Limitations (stated, not hidden)

* One tunnel at a time: Proton VPN and these modes are mutually exclusive
  (enforced in both controllers).
* WebRTC is disabled in every privacy mode (stronger than the fingerprint
  default, on purpose).
* WARP is Cloudflare's free tier: availability and exit policy are
  Cloudflare's, not ours; the policy above is theirs and quoted, not a
  "no-log" claim of ours.
* The consumer WARP API is undocumented; the version suffix is pinned and
  sha-checked in CI tests so breakage is caught, not guessed.
