# Architecture

**AG-Guard**, package `io.github.ahmedgamalfawzyabdelaziz.agguard`.

## Phase 1 data path

```
Other apps
   │  IP packets (TCP + UDP, IPv4 only)
   ▼
TUN interface            AdBlockVpnService (Android VpnService, foreground,
   │                     specialUse type on Android 14+)
   ▼
hev-socks5-tunnel        native tun2socks (C, MIT), pinned git submodule
   │  SOCKS5 over 127.0.0.1, ephemeral port, RFC 1929 auth with a
   │  per-session random password
   ▼
SocksServer (Kotlin)     filtering decisions:
   │                       • CONNECT to a blocked domain → refused
   │                       • UDP/53 DNS query for a blocked name →
   │                         synthesized NXDOMAIN, never forwarded
   │                       • CONNECT to an IP:443 → peek TLS ClientHello,
   │                         block on SNI match, forward prefix verbatim
   │                       • everything else → relayed
   ▼
Real internet            via VpnService.protect()ed sockets; the app also
                         excludes itself with addDisallowedApplication()
```

### Why hev-socks5-tunnel and not sing-box / libbox?

| | hev-socks5-tunnel | sing-box (libbox) |
|---|---|---|
| License | **MIT** | GPL-3.0 with additional terms — would force the whole app to GPL |
| Size / scope | Small C tun2socks: TUN ⇄ SOCKS5 only | Full proxy platform (protocols, routing, DNS engine, …) |
| Fit | Exactly the one job Phase 1 needs; filtering logic stays in our Kotlin code where it is testable | Powerful, but we would inherit its config model, release cadence, and copyleft |
| Android integration | `ndk-build`, JNI class `hev.htproxy.TProxyService`, YAML config | gomobile AAR, large |

AdGuard's own Android app uses a native core (AdGuard VPN / filtering libs)
under GPL-3.0. We deliberately choose permissive components so this project
can stay Apache-2.0 and be reused freely.

### DNS handling (no mapdns)

hev-socks5-tunnel 2.9.3 has **no mapdns / fake-IP mode** (verified against
the pinned tag's README, `conf/main.yml`, and `hev-config.c`). So instead:

1. `VpnService.Builder.addDnsServer("198.18.0.2")` and `addDnsServer("fd00:1::2")`
   advertise fake DNS servers inside the TUN address space
   (198.18.0.0/15 is the RFC 2544 benchmarking range, never routed publicly,
   so it cannot shadow a real destination).
2. IPv4-only by design (2026-12-14): no IPv6 TUN address/route/DNS; AAAA and HTTPS/SVCB answers are suppressed (NODATA) and IPv6 destinations fail fast, because IPv6 is non-functional on some carrier networks and claiming it blackholed apps.
   hev turns them into SOCKS5 UDP datagrams to `SocksServer`.
3. `SocksServer` intercepts **any** UDP datagram to destination port 53
   (so apps with hard-coded resolvers are covered too), parses the QNAME,
   answers blocked names with a synthesized **NXDOMAIN** (chosen over
   `0.0.0.0`: resolvers fail fast and cache the negative answer; a null
   address makes some apps retry against a dead endpoint), and forwards
   allowed queries to the real upstream resolver — the active network's DNS
   server when available, else 1.1.1.1. Replies are reported back as coming
   from the address the client originally queried.
4. DNS-over-HTTPS / DNS-over-TLS bypass this layer by design. The backstop
   is the TLS SNI check on IP:443 connections. QUIC (UDP/443) is not
   inspected in Phase 1; DNS blocking still stops most ad/tracker QUIC
   because the name must resolve first. This is a documented limitation,
   revisited in Phase 4 (options: block UDP/443 to force TCP fallback —
   effective but breaks HTTP/3 — or parse QUIC Initial SNI).

### SNI peeking details

For CONNECT to a bare IP on port 443, the upstream TCP connection is opened
and the SOCKS success reply sent **before** peeking (a SOCKS client will not
send the ClientHello until it sees the reply, so peeking first would
deadlock). Then the client's first flight is read with a 1.5 s timeout and a
20 KB cap, the SNI is extracted (fragmented TCP segments and multi-record
ClientHellos handled), and either both sockets are dropped (blocked — no
payload ever reached the upstream) or the buffered prefix is forwarded
byte-for-byte. ECH-encrypted SNI yields "no SNI" and is allowed.

### Blocklist (Phase 1 subset)

Immutable snapshot, suffix matching, exceptions (`@@||domain^`) always win,
atomic swap via `AtomicReference` so the packet path never locks. Supported:
hosts format, plain domains, `||domain^`, `@@||domain^`. Everything else is
counted as ignored, not silently misapplied.

## Phase 2: local CA + HTTPS inspection (shipped in v0.2.0)

- Generate a **per-device** CA on first use: key pair created on-device
  with **Bouncy Castle** (bcprov-jdk18on + bcpkix-jdk18on 1.85,
  MIT-style Bouncy Castle Licence; see NOTICE) for X.509 generation —
  Android's platform APIs cannot mint certificates. Cost: a noticeably
  larger APK. **Never** ship a hardcoded CA key — a shared key would let
  anyone MITM every user of the app.
- Store the CA private key in app-private storage, encrypted with a key
  wrapped by Android Keystore (AES-GCM, key material never leaves the
  Keystore/TEE where available). The certificate (public) is exported for
  the user to install via Settings → Security → Install a certificate.
- MITM is **off by default**: no CA is generated before the user reads
  the scope explanation and explicitly agrees in Settings, and
  nothing activates until they also install the certificate manually
  in Android settings. New CAs are valid up to two years, leaf
  certificates up to 90 days. One-tap disable and certificate
  deletion are always available. QUIC (UDP/443) and ECH are not
  inspected.
- Reality checks that must be surfaced in the UI:
  - Since **Android 7**, apps ignore user-installed CAs by default unless
    they opt in via `networkSecurityConfig`. Most browsers honour user CAs;
    many apps do not. HTTPS inspection therefore mainly helps browser
    traffic — the same limitation AdGuard documents.
  - **Certificate pinning** (banking apps etc.) makes interception fail;
    those apps must be bypassed, never "fixed" by weakening validation.
  - Android 14+ further restricts user CA installation flows; guidance must
    be version-specific and tested per release.
  - QUIC/UDP-443 cannot be MITM'd the same way and is not inspected;
    Phase 4 may revisit blocking QUIC to force TCP/TLS fallback.

### UI (v0.2.0)

Jetpack Compose with a bottom navigation bar — Home (big start/stop,
inspection status), Dashboard (block/HTTPS stats), Log (recent blocked
domains + shareable diagnostics), Settings (HTTPS inspection toggle,
local CA management + step-by-step install wizard with SHA-256
fingerprint, appearance, language). Arabic (default) / English,
Material You dynamic colors, automatic dark theme + AMOLED option.

## Phase 3 design: full filter engine

Planned: **a Chromium browser adblock-rust** (MPL-2.0) via JNI — a mature Adblock/AdGuard
syntax engine (network + cosmetic rules, `$important`, exceptions) with
per-file copyleft that is compatible with an Apache-2.0 app. Alternative
considered: **AdGuard urlfilter** (Go) — capable, but pulling a Go runtime
into the APK costs size/startup and its license terms need re-checking per
component. Filter lists themselves are **downloaded, not bundled**
(EasyList is CC BY-SA 3.0, AdGuard lists are GPL-3.0 — bundling them would
change the app's licensing obligations; downloading at user request with
attribution is the established approach). Auto-update with ETag/If-Modified-
Since, atomic snapshot swap reusing the Phase 1 holder pattern.

## Phase 4 (shipped v0.4.0): performance, split tunneling, pinning

- Split tunneling via `Builder.addDisallowedApplication()` with a per-app
  picker in Settings (icon, name, package, search). Excluded apps bypass
  the TUN entirely — no blocking, no inspection — the escape hatch for
  rewarded ads and pinning/bank apps. One toggle, fully excluded (no
  separate inspection-only exclusion). Changing the selection while
  filtering restarts the tunnel in place (debounced, counters and
  desired state preserved, foreground notification stays up).
- Package visibility: the picker queries MAIN/LAUNCHER (declared in
  manifest `<queries>`), which covers user-facing apps without the
  broad QUERY_ALL_PACKAGES permission. Selections for uninstalled apps
  are pruned on load.
- Performance: relay/DNS buffers are ThreadLocal-reused (no per-connection
  16KB / per-query 64KB allocation), the SOCKS thread pool is capped at
  2x the connection semaphore with 60s idle expiry, no wake locks, no
  polling. Home shows the actual loaded rule count.
- Pinning: MITM bypass cache (bounded, TTL, parent-domain escalation)
  fails open fast; the live bypassed-host count is in diagnostics.
  Android 14+ user-CA limits remain documented in the README.

## Privacy / security invariants (all phases)

- SOCKS server: loopback only, ephemeral port, per-session random password.
- No logging of URLs, paths, or browsing history. In-memory counters and a
  bounded recent-blocked-domains list only; nothing persisted.
- No hardcoded keys or certificates anywhere in the tree.
- `allowBackup=false`; the hev config (contains the session password) lives
  in app-private storage only.
