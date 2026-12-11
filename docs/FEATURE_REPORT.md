# Feature report — Camoufox Android

Verification levels: **V** = implemented AND verified by test/runtime
read-back · **I** = implemented, verification pending device/CI run ·
**P** = pending native Gecko patch (not claimed as active).

## Browser core

| Feature | Level | How verified |
|---|---|---|
| Real Gecko engine (GeckoView 159) | V | engine initializes; `LauncherSmokeTest` on emulator |
| Multi-tab with tab strip UI | I | implemented (`TabManager`, `TabsScreen`); CI smoke |
| Private browsing (per-tab) | I | `usePrivateMode` + UI tint |
| Session restore | I | `SessionStore` persists tabs → SharedPreferences |
| History | I | SQLite via Room-style helper (`BrowserDatabase`), UI list |
| Bookmarks | I | DB + star toggle in address bar |
| Downloads | I | `ContentDelegate.onExternalResponse` → MediaStore/SAF picker |
| Find-in-page | I | `SessionFinder`, result counter UI |
| Desktop mode (per tab) | I | UA + viewport mode flip |
| Address bar (search/URL) | I | DuckDuckGo fallback, security indicator |
| Permission prompts (camera/mic/geo) | I | `PermissionRouter` → runtime dialogs |
| Page dialogs (alert/confirm/prompt/auth) | I | `PromptRouter` → native Compose dialogs |
| Cookie UI / storage | P | GeckoView has no cookie manager API — custom Gecko patch needed |

## Fingerprinting (Camoufox port)

| Feature | Level |
|---|---|
| Full 557-pref camoucfg applied pre-start | V (marker pref read back) |
| Desktop identity presets (UA/locale/oscpu/plugins) | V (prefs verified; JS layer applied) |
| WebRTC policy: hardened / disabled | V (prefs read back) |
| GPC + DNT | V (prefs read back) |
| ETP fingerprinting protection toggle | I (runtime setting) |
| Stealth JS extension (navigator/screen/WebGL/audio/tz) | I (installed via `ensureBuiltIn`; state shown on dashboard) |
| VPN-consistent timezone/locale | I (requires live VPN) |
| Native canvas/WebGL/audio noise patches | P |
| Fonts/CPU/RAM spoof | P |

## Proton VPN

| Feature | Level | Notes |
|---|---|---|
| SRP login (RFC-5054, modulus clearsign check) | **V** | `SrpClientTest` — Go-oracle vectors pass (mocked) |
| 2FA flow (`auth/v4/2fa`) | I | implemented; needs live account |
| SPKI certificate pinning (Proton pins) | I | pins embedded from protoncore `Constants.kt` |
| Keystore-encrypted credential storage | I | EncryptedSharedPreferences |
| WireGuard connect (official Go backend) | I | `setState(UP)` path; real test on-device only |
| Kill switch | I | blocking mode + auto-reconnect |
| Leak protection: DNS (10.2.0.1 / 2a07:b944::2:1), IPv4, IPv6 (always in allowed-ips) | I | fail-closed config |
| WebRTC leak protection | V | prefs + JS layer + `allow_loopback=false` |
| Exit-IP verification through tunnel | I | `vpn/v1/location` only after `Connected` |
| Network-change handling | I | `NetworkChangeReceiver` → `setNetworkAvailable` |
| Real connection test | device-only | never in CI (credentials must not exist in CI) |

## Pending native patches (not claimed)

Canvas/WebGL/audio waveform noise, font/CPU/RAM lists, per-context UA,
cookie UI. See `COMPATIBILITY_MATRIX.md`.
