#!/usr/bin/env bash
# Install the debug build on the connected device and use it like a person would.
#
#   ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
#   tests/device/run.sh [MOCK_FIRMWARE.img]
#
# Without an image from tests/mock-firmware only the parts that need no firmware are
# tested. SLOWNESS multiplies all time limits, for devices without hardware acceleration.
# Screenshots end up in app/build/screenshots/device-API_LEVEL.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
package=org.ccncemu.android
arguments=(-e slowness "${SLOWNESS:-1}")

adb wait-for-device
screenshots=$root/app/build/screenshots/device-$(adb shell getprop ro.build.version.sdk)
# -g answers the question for permission to show notifications, which would cover the app.
adb install -r -g "$root/app/build/outputs/apk/debug/app-debug.apk"
adb install -r -g "$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
if [ $# -gt 0 ]; then
    adb push "$1" /data/local/tmp/mock.img
    adb shell chmod 644 /data/local/tmp/mock.img
    arguments+=(-e firmware /data/local/tmp/mock.img)
fi

log=$(mktemp)
adb shell am instrument -w "${arguments[@]}" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$log"
rm -rf "$screenshots" && mkdir -p "$screenshots"
adb pull "/sdcard/Android/data/$package/files/screenshots/." "$screenshots" || true
# "am instrument" succeeds even when tests fail.
grep -q '^OK (' "$log"
