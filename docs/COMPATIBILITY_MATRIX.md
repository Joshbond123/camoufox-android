# Camoufox feature → Android port compatibility matrix

Source of truth: [daijro/camoufox](https://github.com/daijro/camoufox)
README feature tables + `browser/patches/` + `browser/settings/camoucfg`.
Engine: Firefox **159.0** (Camoufox 159.0-beta.35) ↔ GeckoView
`159.0.20261021090508`.

Legend: ✅ ported & verifiable · 🔶 ported partially (JS layer / prefs) ·
❌ not portable without native Gecko patches (documented, not claimed).

| Camoufox feature | Upstream mechanism | Android status | Notes |
|---|---|---|---|
| Full 557-pref camoucfg | `browser/settings/camoucfg` | ✅ | `fingerprint/EnginePrefs.kt`, applied pre-start via `configFilePath` |
| Config verified at runtime | — | ✅ | marker pref read back through `GeckoPreferenceController` → dashboard |
| UA spoofing (desktop/mobile per preset) | pref + patches | ✅ | `general.useragent.override.*` applied by identity preset |
| Locale spoofing | pref | ✅ | `general.useragent.locale` per preset |
| Screen/spoof dims | pref + JS | 🔶 | native `layout.css.*` prefs + JS `screen` layer (native patch pending) |
| Timezone consistency | pref + JS | 🔶 | `privacy.resistFingerprinting.timezone`-style prefs + JS `Intl`/`Date` layer; per-launch restart required (same as upstream) |
| WebGL vendor/renderer spoof | patch | 🔶 | JS layer overrides `getParameter(VENDOR/RENDERER/UNMASKED_*)`; native patch pending (see FEATURE_REPORT) |
| Canvas noise | patch | ❌→🔶 | ETP fingerprinting protection toggle (stock noise) + stealth JS hooks; native `canvas` patch pending |
| AudioContext fingerprint noise | patch | 🔶 | sampleRate/baseLatency overridden by preset; waveform noise pending |
| WebRTC hardening | prefs+patches | ✅ | `block_webrtc` → `media.peerconnection.enabled=false`; proxy-only ICE + obfuscated host candidates + `allow_loopback=false` |
| Block local-network WebRTC | patch/pref | ✅ | `blockLocalNetworkWebrtc` → `allow_loopback=false` + pref set |
| GPC / DNT | prefs | ✅ | `privacy.globalprivacycontrol.enabled` + `privacy.donottrackheader.enabled` |
| Tracking protection (ETP) | — | ✅ | runtime `useTrackingProtection` + ETP pref |
| Navigator/screen/timezone JS layer | patches | ✅ | bundled `camoufox-stealth` extension at `document_start` (UA-selected preset) |
| Desktop/mobile identity presets | — | ✅ | `IdentityPresets.kt` (Windows/macOS/Linux + device) |
| VPN-exit-consistent identity | — | ✅ | `followVpnLocation` → timezone/locale from `vpn/v1/location` country |
| Debloat prefs | camoucfg | ✅ | full list in EnginePrefs |
| Cookie/header isolation | patches | 🔶 | per-tab `usePrivateMode` + tracking protection; header-level isolation patch pending |
| Fonts spoofing | patch | ❌ | requires native font-list patch — not claimed |
| CPU/RAM spoof | patch | ❌ | requires native patch — not claimed |
| navigator.plugins (desktop) | JS | ✅ | PDF viewer plugin set in desktop presets |
| Per-context UA | patch | ❌ | not portable via prefs — documented |
| Camoufox patches (~65) | `browser/patches/` | see rows | GeckoView consumes the *release build* of those patches for upstream features that ship as engine behavior; app-level equivalents listed above |

## Not yet ported (explicit list)

1. Native canvas/WebGL/audio noise patches (need a custom Gecko build —
   GeckoView publishes stock Firefox builds).
2. Font-list, CPU vendor and RAM spoofing (native patches).
3. Per-context UA switching.
4. Cookie-store header isolation (partial: private-mode per tab).

These are tracked in `docs/FEATURE_REPORT.md` under “Pending native patches”
and are **not** reported as active in the privacy dashboard.
