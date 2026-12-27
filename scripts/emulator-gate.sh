#!/usr/bin/env bash
# Android 16 emulator release gate, run inside the emulator-runner
# step (which splits its script by line, so all logic lives here).
#
# Skip-version upgrade: pre-install the published v0.12.2 (several
# releases older, same signing key), launch it once so its data
# directory exists, then the connected test installs this build
# over it and asserts data directory + signer survived.
set -uo pipefail

PKG="io.github.ahmedgamalfawzyabdelaziz.agguard"
OLD_BASE="https://github.com/ahmedgamalfawzyabdelaziz/AG-Guard/releases/download/v0.12.2"

curl -fsSL -o /tmp/old.apk "$OLD_BASE/AG-Guard-0.12.2-universal.apk" || exit 1
curl -fsSL -o /tmp/old.apk.sha256 "$OLD_BASE/AG-Guard-0.12.2-universal.apk.sha256" || exit 1
(cd /tmp && sed 's/AG-Guard-0.12.2-universal.apk/old.apk/' old.apk.sha256 | sha256sum -c -) || exit 1
adb install -r /tmp/old.apk || exit 1
adb shell am start -n "$PKG/.MainActivity" || true
sleep 5

# Exact firstInstallTime of the old install (device-local time in
# dumpsys; convert with the device timezone) so the test can prove
# install-over kept the original data directory.
DUMP="$(adb shell dumpsys package "$PKG")"
echo "$DUMP" | grep -E 'versionName|firstInstallTime' || true
FIRST_LOCAL="$(echo "$DUMP" | grep -m1 'firstInstallTime=' | sed 's/.*firstInstallTime=//' | tr -d '\r')"
DEVICE_TZ="$(adb shell getprop persist.sys.timezone | tr -d '\r')"
FIRST_EPOCH_MS=""
if [ -n "$FIRST_LOCAL" ]; then
  FIRST_EPOCH_MS="$(TZ="${DEVICE_TZ:-UTC}" date -d "$FIRST_LOCAL" +%s%3N 2>/dev/null || true)"
fi
EXPECTED_VERSION="$(grep -m1 'versionName = ' app/build.gradle.kts | sed 's/.*"\(.*\)".*/\1/')"
echo "upgrade gate: firstInstallTime=$FIRST_LOCAL tz=$DEVICE_TZ epochMs=$FIRST_EPOCH_MS expectedVersion=$EXPECTED_VERSION"

gradle --no-daemon connectedReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.upgradeFirstInstallTime="${FIRST_EPOCH_MS:-1}" \
  -Pandroid.testInstrumentationRunnerArguments.expectedVersion="$EXPECTED_VERSION" \
  2>&1 | tee -a emulator-test.log
rc=${PIPESTATUS[0]}
mkdir -p screenshots-ci
adb pull /sdcard/Pictures/ag-guard/. screenshots-ci/ || true
ls -lh screenshots-ci/ || true
exit $rc
