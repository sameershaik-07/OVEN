#!/usr/bin/env bash
# Install the M0 spike on a connected phone, map the host rig ports, and clear
# old results. Run spike/m0/host/run.sh first in another terminal.
set -euo pipefail

export PATH="$HOME/tools/android-sdk/platform-tools:$PATH"
cd "$(dirname "$0")/.."

APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
PKG="com.litetunnel.spike"

if ! adb get-state >/dev/null 2>&1; then
  echo "no device: connect a phone with USB debugging enabled" >&2
  exit 1
fi
if [ ! -f "$APK" ]; then
  echo "missing $APK: run :app:assembleDebug first" >&2
  exit 1
fi

adb reverse tcp:8080 tcp:8080
adb reverse tcp:8888 tcp:8888
for i in $(seq 1 10); do
  adb reverse "tcp:$((11000 + i))" "tcp:$((11000 + i))"
done

adb install -r "$APK"
adb shell am force-stop "$PKG"
adb shell run-as "$PKG" sh -c 'rm -f files/m0-results.jsonl' || true

echo "installed. Launch:"
echo "  adb shell am start -n $PKG/.MainActivity"
echo "Pull results with:"
echo "  adb exec-out run-as $PKG cat files/m0-results.jsonl > spike/m0/results/device.jsonl"
