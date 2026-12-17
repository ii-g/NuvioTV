#!/usr/bin/env bash
set -euo pipefail

test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 29
echo "Android TV device: $(adb shell getprop ro.product.model)"
echo "Android release: $(adb shell getprop ro.build.version.release)"
echo "Android API: $(adb shell getprop ro.build.version.sdk)"
adb install app/build/outputs/apk/full/debug/app-full-x86-debug.apk
test_apk_dir=app/build/outputs/apk/androidTest/full/debug
mapfile -t test_apks < <(find "$test_apk_dir" -maxdepth 1 -name '*.apk' -type f)
test "${#test_apks[@]}" -eq 1
adb install -t "${test_apks[0]}"
runner=$(adb shell pm list instrumentation | tr -d '\r' | sed -n 's/^instrumentation:\([^ ]*\) (target=com.nuviodebug.com)$/\1/p')
test -n "$runner"
adb shell am instrument -w -e class 'com.nuvio.tv.SidebarGpuMaterialTest#legacySidebarStartsTranslucentAndSwitchControlsBackground' "$runner" | tee "$RUNNER_TEMP/sidebar-runtime-test.txt"
grep -F 'OK (1 test)' "$RUNNER_TEMP/sidebar-runtime-test.txt"
