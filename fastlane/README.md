# Fastlane / F-Droid metadata (preparation only)

This directory holds store metadata in the standard fastlane layout so
the project is ready if/when it is submitted to F-Droid or another store.
**Nothing has been submitted anywhere yet.**

```
fastlane/metadata/android/
  en-US/  title.txt  short_description.txt  full_description.txt
          changelogs/<versionCode>.txt
          images/icon.png  images/phoneScreenshots/1.png …
  ar/     (same structure, Arabic texts)
```

Limits respected: title ≤ 30 chars, short description ≤ 80,
full description ≤ 4000, changelog ≤ 500 per language.

## Screenshots

`images/phoneScreenshots/` holds five real app screens per language
(home, dashboard, filters, settings, local-certificate screen) rendered
with demo data — no real domains or personal data. Framed copies for the
READMEs live in `docs/screenshots/{ar,en}/`. To refresh them:

1. Use a clean device or emulator profile: fresh install, default
   settings, no personal accounts, notifications cleared.
2. The blocked-domain log and dashboard must not show real visited
   domains or any personal data — use a fresh session, or clear/stop
   blocking first so counters and log are empty/generic.
3. Capture in each language separately (`en-US` shots in English UI,
   `ar` shots in Arabic UI): home, dashboard, settings/protection,
   filters, local-certificate screen. 4–6 shots per language is enough.
4. Name them `1.png`, `2.png`, … in display order, portrait, at the
   device's native resolution (min. 320px, max. 3840px per side for
   F-Droid), PNG, no frames or marketing text baked in.
5. Keep the top-level README screenshot rows in sync with the new set.

`images/icon.png` (512×512) is rendered from the app's own launcher
vector (`app/src/main/res/drawable/ic_launcher.xml`) — regenerate it if
the launcher icon ever changes.

## Known F-Droid submission hurdles (not yet addressed)

- F-Droid builds from source and signs with its own key, so the in-app
  updater (which downloads signed APKs from GitHub Releases and verifies
  the release-key fingerprint) would need to be disabled or flavored out
  for an F-Droid build, or it would offer updates that cannot install.
- Filter lists are downloaded at runtime from third-party sources; expect
  F-Droid reviewers to ask about this (the lists themselves are free
  software under their own licenses and are never bundled).
- Native code (hev-socks5-tunnel submodule, NDK build) must build
  reproducibly in F-Droid's build environment; untested so far.
- `REQUEST_INSTALL_PACKAGES` (for the in-app updater) will draw review
  questions and is another reason the updater likely needs a build flavor.

## Per-release upkeep

With every release: add `changelogs/<versionCode>.txt` in both locales
(≤ 500 chars, plain language, honest limits), and update the
descriptions if a user-visible feature changed. See
`docs/RELEASE_NOTES_TEMPLATE.md`.
