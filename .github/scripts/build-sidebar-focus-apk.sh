#!/usr/bin/env bash
set -euo pipefail

role=$1
sha=$2
checkout="$RUNNER_TEMP/$role"
test "$(git -C "$checkout" rev-parse HEAD)" = "$sha"

python3 - "$checkout" <<'PY'
import os
from pathlib import Path
import sys

checkout = Path(sys.argv[1])
gradle = checkout / "app/build.gradle.kts"
content = gradle.read_text()
replacements = {
    "        release {\n            isMinifyEnabled = true":
        '        release {\n            applicationIdSuffix = ".focustest"\n            isMinifyEnabled = true',
    'include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")': 'include("armeabi-v7a")',
    "isUniversalApk = true": "isUniversalApk = false",
}
for previous, updated in replacements.items():
    if content.count(previous) != 1:
        raise SystemExit(f"Expected one matching Release setting: {previous}")
    content = content.replace(previous, updated)
gradle.write_text(content)
(checkout / "local.properties").write_text(
    f'NUVIO_SUPABASE_URL={os.environ["CLOUD_URL"]}\n'
    f'NUVIO_SUPABASE_ANON_KEY={os.environ["CLOUD_PUBLISHABLE_KEY"]}\n'
)
PY

(
  cd "$checkout"
  python3 native/usenet/scripts/fetch_prebuilts.py
  python3 native/usenet/scripts/check_prebuilts.py
  ./gradlew :app:assembleFullRelease --build-cache --stacktrace
)

apk="$checkout/app/build/outputs/apk/full/release/app-full-armeabi-v7a-release.apk"
apksigner=$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -type f -name apksigner | sort -V | tail -n 1)
abis=$(unzip -Z1 "$apk" | awk -F/ '$1 == "lib" && $NF ~ /\.so$/ {print $2}' | sort -u)
echo "$role: $sha, architecture $abis"
test "$abis" = "armeabi-v7a"
badging=$("${apksigner%/*}/aapt" dump badging "$apk")
package=$(sed -n '/^package: /p' <<< "$badging")
echo "$package"
grep -Fq "name='com.nuvio.tv.focustest'" <<< "$package"
grep -Fq "versionCode='1085'" <<< "$package"
grep -Fq "versionName='1.2.0-beta.6'" <<< "$package"
if grep -q '^application-debuggable' <<< "$badging"; then
  echo "Unexpected debuggable APK" >&2
  exit 1
fi
signing=$("$apksigner" verify --min-sdk-version 29 --max-sdk-version 34 --print-certs "$apk")
certificate=$(awk '/certificate SHA-256 digest:/ {print $NF; exit}' <<< "$signing")
[[ "$certificate" =~ ^[0-9a-fA-F]{64}$ ]]
echo "$certificate" > "$RUNNER_TEMP/$role.sha256-cert"
cp "$apk" "$RUNNER_TEMP/nuvio-beta6-$role-armeabi-v7a-focustest.apk"
stat -c '%n %s bytes' "$RUNNER_TEMP/nuvio-beta6-$role-armeabi-v7a-focustest.apk"
