<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="112" alt="AG-Guard icon">

# AG-Guard

**Free, open-source ad & tracker blocking for Android — no root, no account, no relay server.**

[![CI](https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/actions/workflows/release.yml/badge.svg)](https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/actions/workflows/release.yml)
[![Latest release](https://img.shields.io/github/v/release/ahmedgamalfawzyabdelaziz/AG-Guard)](https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases/latest)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Android 8+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)

**English** · [العربية](README.ar.md) · [Install guide](docs/INSTALL.md) · [Privacy](PRIVACY.md) · [Releases](https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases)

</div>

AG-Guard runs a **local VPN** (`VpnService`) on your phone and filters
traffic on the device itself: ad/tracker domains are blocked at DNS and
TLS SNI level in every app, and — with an optional locally generated
certificate — ads, popups, cookie banners and trackers are filtered
inside encrypted web pages too. Nothing about your browsing leaves the
phone; there is no server in the middle.

> **Independent project.** AG-Guard is not affiliated with or endorsed by
> any other company or product. Filter-list names are mentioned only to
> describe where lists are downloaded on-device; those lists remain under
> their owners' licenses (see [NOTICE](NOTICE)).

## Screenshots

Real app screens with demo data (no real domains or personal data).

<p align="center">
  <img src="docs/screenshots/en/01-home.png" width="19%" alt="Home — one-tap protection">
  <img src="docs/screenshots/en/02-dashboard.png" width="19%" alt="Dashboard — clear numbers, no guessing">
  <img src="docs/screenshots/en/03-filters.png" width="19%" alt="Filters from official sources">
  <img src="docs/screenshots/en/04-settings.png" width="19%" alt="Settings — ready-made modes">
  <img src="docs/screenshots/en/05-https.png" width="19%" alt="HTTPS inspection with your local CA">
</p>

Arabic screenshots are in the [Arabic README](README.ar.md); unframed
copies for stores live under
`fastlane/metadata/android/en-US/images/phoneScreenshots/` (Arabic in
`ar/`).

## Install

1. Download the latest `AG-Guard-<version>-arm64-v8a.apk` from
   [Releases](https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases/latest)
   (most modern phones; `universal` for armeabi-v7a and x86_64;
   32-bit x86 is not supported). A matching `.sha256` file is
   published for verification.
2. Install it (Android may ask once to allow installs from your browser
   or file manager). A Play Protect warning may appear when
   installing from outside the Play Store: before continuing,
   verify the published SHA-256 and that the package name is
   `io.github.ahmedgamalfawzyabdelaziz.agguard`, then continue
   from Android's dialog if it offers that. Do not disable
   Play Protect.
3. Open AG-Guard, tap **Start blocking**, approve Android's VPN prompt.
   DNS/SNI blocking is now active in all apps.
4. **Optional, recommended for browsers:** HTTPS inspection is off by
   default. To use it, open Settings → HTTPS inspection, read the
   explanation, agree, create the local certificate (generated on
   your phone only, valid up to two years), and install it manually
   in Android settings when asked. You can turn inspection off or
   delete the certificate at any time.
5. Future updates install from inside the app (Settings → App update),
   after SHA-256 and signing-certificate verification.

Requirements: **Android 8.0 (API 26)+**. No root, no account.
Non-technical walkthrough with troubleshooting: [docs/INSTALL.md](docs/INSTALL.md).

## Features

| Area | What you get |
|---|---|
| Network blocking | DNS (local NXDOMAIN), TLS SNI inspection, URL rules inside HTTPS inspection — IPv4-only local VPN |
| Filter lists | Real lists downloaded on-device from official sources, auto-updated every 24 h, grouped in a searchable Filters page; every toggle applies instantly; your allowlist always wins |
| Annoyances | Cookie notices, mobile banners, widgets, social widgets, popup/popunder networks |
| Popup guard | Injected guard stops popunder tabs before they open, while genuine links and buttons keep working; first tap still plays the video |
| HTTPS inspection | Off by default, explicit consent before any certificate is created; per-device local CA (key encrypted with Android Keystore, never leaves the phone), one-tap off, automatic bypass for certificate-pinning apps |
| Family protection | Optional adult-site blocking (off by default) with a calm blocked message; mixed-content sites are judged per page, not wholesale |
| Per-app exclusion | Split tunneling for banking apps or rewarded ads, with a lockdown-mode warning |
| Scheduling & stats | Daily scheduled blocking, 7-day statistics, estimated data saved, blocked-domain log |
| Backup | Export/import settings as JSON (never includes the certificate key or secrets) |
| Updates | In-app updater with mandatory SHA-256 + signing-fingerprint verification, no token embedded |
| Interface | Full Arabic/English with RTL/LTR, Material You, AMOLED true-black mode, large touch targets, screen-reader support |
| Lightweight | Always-on by design: no polling, no wake locks, bounded threads/buffers, ~3.6 MB APK |

## Architecture

```text
Apps
  │  IP packets (TCP + UDP, IPv4 only)
  ▼
TUN interface        AdBlockVpnService (specialUse foreground service)
  ▼
hev-socks5-tunnel    native tun2socks core (C, MIT), pinned + verified
  │  SOCKS5 on 127.0.0.1, random port + per-session password
  ▼
SocksServer (Kotlin) blocking decisions
  │                    • blocked domain      → refused / local NXDOMAIN
  │                    • TLS to an IP        → SNI inspected, blocked on match
  │                    • inspected HTTPS     → URL rules, scriptlets,
  │                                            cosmetic CSS, popup guard
  │                    • everything else     → relayed untouched
  ▼
Real internet        via VpnService.protect()ed sockets
```

Design rationale and component details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Built with

| Component | License | Why |
|---|---|---|
| [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) | MIT | Small, stable tun2socks core (TCP+UDP); far lighter than a full proxy stack |
| Kotlin + Jetpack Compose | Apache-2.0 | Modern declarative UI, no XML |
| AndroidX | Apache-2.0 | Official, stable platform libraries |
| Bouncy Castle | MIT-style | X.509 generation for the local CA; Android has no certificate-generation API |
| JUnit 4 | EPL-1.0 | Unit tests for the pure logic (DNS, SNI, SOCKS, CA, MITM, rules) |

AG-Guard's own code is **Apache-2.0**. Filter lists are **never bundled**
in the APK — they are downloaded on-device from their official sources
and stay under their own licenses (GPL-3.0, CC BY-SA, MIT, …). Full
attribution in [NOTICE](NOTICE).

## Privacy & security

- **On-device only.** No relay server, no account, no analytics, no
  browsing data sent anywhere. Diagnostics you choose to share contain
  counters and states — no domains, URLs, or history.
- **Local CA, per device.** The inspection certificate and its private
  key are generated on your phone; the key is encrypted with an Android
  Keystore key in app-private storage. There is no shared or hardcoded key.
- **Fail-open.** If inspection fails for a connection (pinning apps,
  handshake errors), traffic is relayed normally instead of breaking.
- **Verified updates.** The in-app updater installs only after SHA-256
  and signing-certificate checks, from this repository's releases only.
- **Audited.** The codebase went through a dedicated security audit
  (MITM/TLS, SOCKS/UDP, DNS validation, injection/CSP handling, updater,
  list-download integrity, exported components, supply chain); findings
  were fixed before release. See [PRIVACY.md](PRIVACY.md).

### Honest limits

- Apps that ignore user CAs or pin certificates (most banking apps) get
  DNS/SNI-level blocking only; exclude them per-app if anything breaks.
- First-party in-app ads served from the app's own domain cannot be
  blocked at network level.
- Private DNS / browser Secure DNS (DoH) can bypass DNS-layer blocking;
  SNI and HTTPS inspection remain as second lines.
- Adult-content page classification reads page signals, not the video
  itself; a page that declares nothing may pass until reported.

## FAQ

**Does AG-Guard slow down my connection or drain battery?**
It is built to run always-on: a single NIO selector thread for ordinary
relay, bounded pools, no polling or wake locks, compact in-memory rules.
Android attributes VPN traffic to the app in battery stats, which makes
the number look larger than the real CPU cost.

**Why does Android warn about a VPN / certificate?**
A local VPN is the only no-root way to filter other apps' traffic, and
the optional certificate is what lets AG-Guard see inside encrypted web
pages. Both are generated and used only on your device; you can turn
inspection off with one tap and keep DNS/SNI blocking.

**A site/app broke. What do I do?**
Allowlist the domain from the blocked log, or exclude the app in
Settings → Excluded apps. Your allowlist always beats every filter list.

**Can I use it with another VPN?**
Android allows one active VPN at a time, so no — AG-Guard replaces the
VPN slot while filtering.

## Contributing

Issues and pull requests are welcome. Please:

- Keep changes small and focused; match the existing Kotlin/Compose style.
- Add or update a test for non-trivial logic; CI runs unit tests plus an
  Android 16 emulator smoke test on the minified, release-signed build,
  and publication is gated on it.
- Never commit keys, tokens, personal data, or screenshots with real
  browsing data. Filter lists must stay download-on-device, never bundled.
- Build locally with `./scripts/setup.sh` then `./gradlew assembleDebug`
  (JDK 17, Android SDK 35, NDK 27).

## Roadmap

- [x] Local VPN + DNS/SNI blocking, filter lists with auto-update
- [x] Local-CA HTTPS inspection, URL rules, scriptlets, cosmetic rules
- [x] Popup guard, family protection, per-app exclusion
- [x] In-app updater, scheduled blocking, weekly stats, settings backup
- [ ] Clean screenshots + F-Droid submission (metadata prepared)
- [ ] Lighter tracking coverage, more scriptlet support
- [ ] Respect Private DNS end-to-end

## License

[Apache-2.0](LICENSE) © AG-Guard contributors. Third-party components and
filter lists keep their own licenses — see [NOTICE](NOTICE).
