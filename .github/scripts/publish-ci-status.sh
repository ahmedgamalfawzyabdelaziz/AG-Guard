#!/usr/bin/env bash
# Publish a small CI status file to the orphan `ci-status` branch.
#
# Why: the repo is private, so CI results are not visible through the
# public API, and the maintainer tooling has no Actions reader. Writing
# the outcome to a branch makes it readable with plain `git fetch`.
# The workflow only triggers on main / v* tags / manual dispatch, so
# pushes to ci-status never retrigger it (no loops).
#
# This script must NEVER fail the job it reports on: every failure is
# swallowed and it always exits 0.
#
# Usage: publish-ci-status.sh <output-file> <job-label> [log-file]
# Env:   JOB_STATUS (success|failure|cancelled), GITHUB_SHA, GITHUB_REF,
#        GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT, RUNNER_TEMP

set +e

OUT_FILE="${1:-ci-status.txt}"
JOB_LABEL="${2:-job}"
LOG_FILE="${3:-}"
STATUS_DIR="${RUNNER_TEMP:-/tmp}/ci-status-content"
mkdir -p "$STATUS_DIR"
STATUS_FILE="$STATUS_DIR/$OUT_FILE"

VERSION="$(grep -E 'versionName[[:space:]]*=' app/build.gradle.kts 2>/dev/null \
  | head -n 1 | sed -E 's/.*"([^"]+)".*/\1/')"
[ -z "$VERSION" ] && VERSION="unknown"

{
  echo "job: $JOB_LABEL"
  echo "status: ${JOB_STATUS:-unknown}"
  echo "commit: ${GITHUB_SHA:-unknown}"
  echo "ref: ${GITHUB_REF:-unknown}"
  echo "version: $VERSION"
  echo "run_id: ${GITHUB_RUN_ID:-unknown}"
  echo "run_attempt: ${GITHUB_RUN_ATTEMPT:-unknown}"
  echo "timestamp_utc: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo
  if [ -n "$LOG_FILE" ] && [ -f "$LOG_FILE" ]; then
    echo "--- tail of $LOG_FILE (last 200 lines) ---"
    tail -n 200 "$LOG_FILE"
    echo
  fi
  # Test reports, failing suites first so the failure detail is never
  # crowded out by passing suites in the tail.
  for report in $( { grep -rlE 'failures="[1-9]|errors="[1-9]' \
                        app/build/test-results app/build/outputs/androidTest-results \
                        2>/dev/null; \
                      find app/build/reports/androidTests app/build/test-results \
                        app/build/outputs/androidTest-results \
                        -type f \( -name '*.txt' -o -name '*.xml' \) 2>/dev/null; } \
                    | awk '!seen[$0]++' | head -n 3); do
    echo "--- tail of $report ---"
    tail -c 12000 "$report"
    echo
  done
} > "$STATUS_FILE" 2>/dev/null

# Bail out quietly if we are not in a git checkout (e.g. checkout failed).
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

git config user.name "github-actions[bot]"
git config user.email "41898282+github-actions[bot]@users.noreply.github.com"

if git fetch origin ci-status >/dev/null 2>&1; then
  git checkout -B ci-status FETCH_HEAD >/dev/null 2>&1 || exit 0
else
  git checkout --orphan ci-status >/dev/null 2>&1 || exit 0
  git rm -rf . >/dev/null 2>&1
fi

cp "$STATUS_FILE" "./$OUT_FILE" || exit 0
git add "./$OUT_FILE" || exit 0
# Visual-review screenshots captured on the emulator (demo data only),
# published beside the status so they are readable with plain git fetch.
if ls screenshots-ci/*.png >/dev/null 2>&1; then
  mkdir -p screenshots
  cp screenshots-ci/*.png screenshots/ 2>/dev/null
  git add screenshots 2>/dev/null
fi
if git diff --cached --quiet; then
  echo "ci-status: no change for $OUT_FILE"
  exit 0
fi
git commit -q -m "ci-status: $JOB_LABEL ${JOB_STATUS:-unknown} for ${GITHUB_SHA:-unknown}" || exit 0
# One retry after a rebase in case another run updated ci-status first.
if ! git push origin HEAD:ci-status; then
  git fetch origin ci-status >/dev/null 2>&1
  git rebase FETCH_HEAD >/dev/null 2>&1
  git push origin HEAD:ci-status || echo "ci-status: push failed (ignored)"
fi
exit 0
