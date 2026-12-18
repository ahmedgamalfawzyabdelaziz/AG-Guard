# AG-Guard — open-source ad & tracker blocker for Android

[العربية](README.md) · **English** · [Install guide](docs/INSTALL.md) · [Privacy](PRIVACY.md)

A free, fully open-source Android app that blocks ads and trackers
**without root**: a local VPN (`VpnService`) intercepts network traffic on
the device itself and blocks ad/tracker domains. There is no relay server,
and nothing about your browsing is sent anywhere — all filtering happens
on your phone.

> **Independent project:** AG-Guard is not affiliated with or endorsed by
> any other company or product. Filter-list names and sources are mentioned
> only to describe where lists are downloaded on-device; those lists stay
> under their owners' licenses (see [NOTICE](NOTICE)).

## Install (for users)

1. From this repository's **Releases** page, download the latest
   `AG-Guard-<version>-arm64-v8a.apk` (most modern phones; use the
   `universal` build for other architectures). The matching `.sha256`
   file lets you verify the download.
2. Install the APK (Android may ask once to allow installs from your
   browser/file manager).
3. Open the app, tap **Start blocking**, and approve Android's official
   VPN permission. Blocking now works at DNS/SNI level in every app.
4. **Optional, recommended for browsers — HTTPS inspection:** Settings →
   Local certificate: create the certificate, then "Save certificate and
   open install settings", pick `AG-Guard-CA.crt` from Downloads in the
   Android screen, and return to the app to see "Inspection enabled".
   This also blocks ads and popups inside encrypted pages. Details and
   limits are below.
5. Updates then come from inside the app: Settings → App update (optional
   daily check + manual button). The file hash and signing certificate
   are verified before Android's installer opens.

Requirements: Android 8.0 (API 26) or newer. No root, no account.
Step-by-step help for non-technical users: [docs/INSTALL.md](docs/INSTALL.md).

## Features

- **Network-level blocking:** DNS (local NXDOMAIN replies) + TLS SNI
  inspection + URL rules inside HTTPS inspection, over an IPv4-only local VPN.
- **Real filter lists, downloaded on-device** from their official sources
  and auto-updated every 24 hours (plus a manual update button), grouped
  in Settings → Protection: ad blocking, annoyances (cookie notices,
  banners, widgets, social), tracking protection, DNS protection,
  browsing security, and optional family protection (adult-site blocking,
  off by default). Every toggle applies immediately, no restart, and your
  personal allowlist always wins over every list.
- **Popup prevention** via a guard injected into inspected pages and
  frames, while genuine external links keep working; optional QUIC
  blocking so HTTPS rules can apply.
- **HTTPS inspection with a local certificate** generated only on your
  device (see below), one-tap off, and automatic bypass for apps that
  reject the certificate.
- **Per-app exclusion** (split tunneling) — for banking apps or rewarded
  ads — with a warning if "Block connections without VPN" would cut
  those apps off from the internet.
- **Light and always-on:** designed to run permanently with no polling,
  start-on-boot, in-memory-only counters/dashboard/blocked-domain log,
  and an estimated data-saved counter.
- **Full Arabic/English UI** (RTL/LTR), Material You dynamic colors, dark
  mode and true-black AMOLED, large touch targets, screen-reader support.
- **In-app updates** with SHA-256 and signing-fingerprint verification
  before install, and no token embedded in the app.

## Screenshots

Real screenshots are not published yet. Contributors: capture them from a
clean device/emulator with no personal data or real visited domains in
the log, and place them in
`fastlane/metadata/android/en-US/images/phoneScreenshots/` (and `ar/` for
Arabic) as `1.png`, `2.png`, … — see [fastlane/README.md](fastlane/README.md).
No mock or fake screenshots, please.

## How it works

```
Apps
   │  IP packets (TCP + UDP, IPv4 only)
   ▼
TUN interface        AdBlockVpnService (foreground service, specialUse
   │                 type on Android 14+)
   ▼
hev-socks5-tunnel    native tun2socks engine (C), pinned git submodule
   │  SOCKS5 on 127.0.0.1, random port + random per-session password
   ▼
SocksServer (Kotlin) blocking decisions:
   │                   • TCP to a blocked domain → refused before connecting
   │                   • DNS query for a blocked domain → local NXDOMAIN
   │                   • TCP to an IP on 443 → SNI checked in ClientHello
   │                   • anything else → passed through unchanged
   ▼
Real internet        via sockets protected with VpnService.protect()
```

Design details and decisions: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Honest limits

- Since Android 7, most apps ignore user CA certificates by default, so
  HTTPS inspection mainly helps browsers and apps that allow it.
- Certificate pinning (banking apps etc.) can break connections during
  inspection; turn inspection off with one tap, or exclude the app
  entirely in Settings (app exclusion) to bypass blocking and inspection.
- DNS-over-HTTPS/TLS bypasses the DNS layer; SNI inspection is the second
  line for TCP/443. QUIC (UDP/443) and ECH are not inspected.
- First-party ads served from the same domain as the content cannot be
  blocked by domain/URL rules.
- Filter lists are downloaded on-device and never bundled (separate
  licenses, see [NOTICE](NOTICE)); the small built-in starter list is a
  fallback when downloads are unavailable. Very large lists may be
  skipped to protect memory, with a visible notice in Settings.
- IPv4 only by design: on a true dual-stack network, IPv6 traffic passes
  outside the VPN.

## Local certificate & HTTPS inspection

- A CA certificate with a unique key is generated on your device only and
  stored encrypted with an Android Keystore key; there is never a fixed
  key in the code.
- After installing the certificate in Android (Settings → Local
  certificate: create → save and open install settings → pick
  `AG-Guard-CA.crt` from Downloads), HTTPS inspection is **on by
  default**: local, on-device decryption to block ad/tracker requests
  inside encrypted pages, without logging any URL or content. It can be
  turned off with one tap, and the certificate can be removed from the
  app and from Android security settings at any time.
- The certificate's private key never leaves the device and is never
  exported; only the public certificate (PEM) is exported when needed.
  Never install a CA certificate from any other source under this app's name.

## Privacy

No account, no analytics, no tracking. Counters and the blocked-domain
log live in memory only and vanish when blocking stops. The app's only
outgoing connections of its own are filter-list downloads from their
official sources and update checks/downloads from this project's
Releases page — neither carries any user identifier. Full text:
[PRIVACY.md](PRIVACY.md).

## Build

Requirements: JDK 17, Android SDK (platform 35, build-tools 35),
NDK 27.2.12479018, and Git.

```bash
./scripts/setup.sh          # fetch hev-socks5-tunnel (pinned submodule)
./gradlew testDebugUnitTest # unit tests
./gradlew assembleDebug     # debug APK
```

`minSdk = 26` (Android 8.0), `targetSdk = 35`. ABIs: `armeabi-v7a`,
`arm64-v8a`, `x86_64` (emulator), with 16 KB page alignment.

Libraries: hev-socks5-tunnel (MIT), Kotlin + Jetpack Compose and
AndroidX (Apache-2.0), kotlinx-coroutines (Apache-2.0), Bouncy Castle
(MIT-style, for X.509 generation), JUnit 4 (EPL-1.0, tests only).
Rationale and permissions table: [README.md](README.md).

## Releases

Every release is a commit on `main` (or a `v*` tag) plus a GitHub Release
of the same number carrying installable APKs (arm64-v8a + universal) with
SHA-256 files, built and emulator-gated by GitHub Actions. Releases are
signed with a private release key held only in GitHub Actions secrets;
CI refuses to publish without it or if the signer fingerprint differs,
so updates always install over the current version. Release-notes
template: [docs/RELEASE_NOTES_TEMPLATE.md](docs/RELEASE_NOTES_TEMPLATE.md).

## License

Apache-2.0 — see [LICENSE](LICENSE). Third-party attributions in
[NOTICE](NOTICE). Filter lists are downloaded on-device from their
official sources, stay under their own licenses, and are never bundled.
