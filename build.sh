#!/bin/bash
# Builds holeshield.apk with Gradle (AGP + Kotlin Android).
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}"
JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@27}"
export JAVA_HOME ANDROID_SDK_ROOT="$SDK" ANDROID_HOME="$SDK"
export PATH="$JAVA_HOME/bin:$PATH"

KEYSTORE="$HOME/.android/holeshield-sideload.keystore"
mkdir -p "$(dirname "$KEYSTORE")"
if [ ! -f "$KEYSTORE" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -alias holeshield \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=Hole Shield, O=Local"
fi

./gradlew --no-daemon assembleRelease

mkdir -p build
cp build/outputs/apk/release/holeshield-release.apk build/holeshield.apk
cp build/holeshield.apk build/holeshield-2.0.0.apk
echo "built: $(pwd)/build/holeshield.apk ($(du -h build/holeshield.apk | cut -f1))"
