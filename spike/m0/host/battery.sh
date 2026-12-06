#!/usr/bin/env bash
# Capture the battery and thermal state before and after a 15-minute run.
# Usage: battery.sh start|end
set -euo pipefail
export PATH="$HOME/tools/android-sdk/platform-tools:$PATH"

MODE="${1:-start}"
OUT="$(dirname "$0")/../results"
mkdir -p "$OUT"
FILE="$OUT/battery-$MODE.txt"

{
  date -Is
  adb shell dumpsys battery
  echo "--- thermal ---"
  adb shell dumpsys thermalservice | sed -n '/Current temperatures/,/^$/p'
  echo "--- power ---"
  adb shell dumpsys power | grep -E 'mWakefulness|Display Power' | head -5
} | tee "$FILE"

echo "saved $FILE"
