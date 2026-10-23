#!/usr/bin/env bash
# Fails if dev launch hooks leak into Release (the Android twin of
# ios/scripts/check_release_hooks.sh). Two passes:
#   1. Source: no "--flag" string literal outside src/debug (hooks live only in
#      the debug source set; src/release has a stub).
#   2. Binary: builds the release APK and greps its dex for the hook names.
# --source-only skips the build.
set -euo pipefail
cd "$(dirname "$0")/.."

leaked=$(grep -rnE '"--[a-z]' app/src/main app/src/release --include='*.kt' --include='*.java' || true)
if [[ -n "$leaked" ]]; then
  echo "Dev hook flags outside src/debug:"; echo "$leaked"; exit 1
fi
echo "Sources: every dev hook flag is in src/debug."
[[ "${1:-}" == "--source-only" ]] && exit 0

# Hook names are read from the debug DevHooks, so a new hook is checked too.
hooks=$(grep -oE '"--[a-z][a-z-]*"' app/src/debug/java/com/haykg/nardi/dev/DevHooks.kt | tr -d '"' | sort -u)
./gradlew -q :app:assembleRelease
APK=app/build/outputs/apk/release/app-release-unsigned.apk
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
unzip -q -o "$APK" 'classes*.dex' -d "$WORK"
leaked=""
for h in $hooks; do
  if cat "$WORK"/classes*.dex | LC_ALL=C grep -aq -- "$h"; then leaked+="$h "; fi
done
# The hook dispatch and its positions (self-play seeding etc.) live in src/debug too.
if cat "$WORK"/classes*.dex | LC_ALL=C grep -aq -- "Lcom/haykg/nardi/dev/DevPositions;"; then leaked+="DevPositions "; fi
if [[ -n "$leaked" ]]; then
  echo "Dev hooks compiled into Release: $leaked"; exit 1
fi
echo "Release build has no dev hooks ($(echo $hooks | tr '\n' ' '))."
