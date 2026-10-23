#!/usr/bin/env bash
# Regenerate the golden fixtures from TODAY's iOS code (see README.md).
#
#   shared/fixtures/golden/regenerate.sh --recompute  # same games, recompute expected outputs
#   shared/fixtures/golden/regenerate.sh --record     # self-play NEW games (different every run)
#
# Either way it OVERWRITES the expected outputs with what today's app computes. Since
# ticket 04 the app's review IS the engine's, so this can no longer catch an engine
# regression: run it only on purpose (retrained nets, a deliberate review change),
# never to make a failing engine test pass. With no flag it refuses.
#
# Builds the Debug app, boots a throwaway simulator, copies the fixtures into the
# app's Documents/golden, launches the `--golden-fixtures` dev hook
# (ios/Nardi/Sources/GoldenFixtures.swift), waits for NARDI_READY golden and copies
# the results back here. The simulator and (unless DERIVED_DATA is set) the build
# are deleted afterwards. Env: DEVICE_TYPE (default "iPhone 17 Pro"), TIMEOUT
# (seconds, default 900), DERIVED_DATA.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"

if [[ -z "${DEVELOPER_DIR:-}" && "$(xcode-select -p)" != *Xcode*.app* && -d /Applications/Xcode.app ]]; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi

RECORD=()
case "${1:-}" in
  --record) RECORD=(--golden-record) ;;
  --recompute) ;;
  *) echo "usage: $0 --recompute | --record   (overwrites the expected outputs; see README.md)" >&2; exit 2 ;;
esac
DEVICE_TYPE="${DEVICE_TYPE:-iPhone 17 Pro}"
TIMEOUT="${TIMEOUT:-900}"
BUNDLE=com.haykg.nardi
DD="${DERIVED_DATA:-}"; OWN_DD=0
[[ -n "$DD" ]] || { DD="$(mktemp -d)"; OWN_DD=1; }
UDID=""; LOG="$(mktemp)"; APP_PID=""

cleanup() {
  [[ -n "$APP_PID" ]] && { kill "$APP_PID" 2>/dev/null || true; wait "$APP_PID" 2>/dev/null || true; }
  if [[ -n "$UDID" ]]; then
    xcrun simctl shutdown "$UDID" 2>/dev/null || true
    xcrun simctl delete "$UDID" 2>/dev/null || true
  fi
  (( OWN_DD )) && rm -rf "$DD"
  rm -f "$LOG"
}
trap cleanup EXIT

echo "[1/4] building Debug app ..."
xcodebuild build -project "$ROOT/ios/Nardi.xcodeproj" -scheme Nardi -configuration Debug \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath "$DD" \
  CODE_SIGNING_ALLOWED=NO -quiet

echo "[2/4] booting a throwaway simulator ($DEVICE_TYPE) ..."
UDID="$(xcrun simctl create "nardi-golden-$$" "$DEVICE_TYPE")"
xcrun simctl boot "$UDID"
xcrun simctl bootstatus "$UDID" -b >/dev/null
xcrun simctl install "$UDID" "$DD/Build/Products/Debug-iphonesimulator/Nardi.app"
DATA="$(xcrun simctl get_app_container "$UDID" "$BUNDLE" data)"
mkdir -p "$DATA/Documents/golden"
if [[ ${#RECORD[@]} -eq 0 ]]; then
  cp "$HERE"/*.json "$DATA/Documents/golden/"
fi

echo "[3/4] running the --golden-fixtures hook ${RECORD[*]:-} ..."
xcrun simctl launch --console-pty "$UDID" "$BUNDLE" --golden-fixtures ${RECORD[@]+"${RECORD[@]}"} >"$LOG" 2>&1 &
APP_PID=$!
waited=0
until grep -q "NARDI_READY golden" "$LOG"; do
  if (( waited >= TIMEOUT )); then echo "timed out after ${TIMEOUT}s"; cat "$LOG"; exit 1; fi
  sleep 2; waited=$((waited + 2))
done
grep "\[golden\]" "$LOG" || true
if grep -q "NARDI_READY golden-failed" "$LOG"; then echo "generation failed"; exit 1; fi

echo "[4/4] copying fixtures back ..."
cp "$DATA/Documents/golden/"*.json "$HERE/"
ls -l "$HERE"/*.json
