#!/usr/bin/env bash
set -euo pipefail

apk_103="$RUNNER_TEMP/sidebar-install-check/103/nuvio-sidebar-shared-rendering-debug.apk"
apk_105="$RUNNER_TEMP/sidebar-install-check/105/nuvio-sidebar-legacy-transparency-debug.apk"
package_name=com.nuviodebug.com

sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
test "$sdk" = 29
printf 'Android SDK %s, supported ABIs: ' "$sdk"
adb shell getprop ro.product.cpu.abilist
if adb shell pm path "$package_name" | grep -q '^package:'; then
    echo 'The emulator must start without Nuvio Debug installed.' >&2
    exit 1
fi

echo 'Fresh install of build 105'
adb install --no-streaming "$apk_105"
adb shell pm path "$package_name" | grep '^package:'
adb shell am start -W -n "$package_name/com.nuvio.tv.launcher.AppIconDefault" | tee "$RUNNER_TEMP/sidebar-install-check/launch.txt"
grep -q '^Status: ok' "$RUNNER_TEMP/sidebar-install-check/launch.txt"

echo 'Reinstall of the same APK'
adb install --no-streaming -r "$apk_105"

# The emulator contains only test data and is discarded after this job.
adb uninstall "$package_name"
echo 'Fresh install of build 103 to test the update to build 105'
adb install --no-streaming "$apk_103"
if output=$(adb install --no-streaming -r "$apk_105" 2>&1); then
    printf 'Unexpected success while updating build 103 to 105.\n%s\n' "$output" >&2
    exit 1
fi
printf '%s\n' "$output"
if [[ "$output" != *INSTALL_FAILED_UPDATE_INCOMPATIBLE* ]]; then
    echo 'Update was rejected for an unexpected reason.' >&2
    exit 1
fi

echo 'Verified fresh install, launch, reinstall and rejection of differently signed updates on Android TV 10.'
