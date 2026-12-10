#!/bin/bash
# Runs the Android JVM checks without a device.
set -euo pipefail
cd "$(dirname "$0")/.."

JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@27}"
export JAVA_HOME
OUT=.test
rm -rf "$OUT"
mkdir -p "$OUT"

KOTLINC="${KOTLINC:-kotlinc}"
STDLIB="/opt/homebrew/opt/kotlin/libexec/lib/kotlin-stdlib.jar"
if [ ! -f "$STDLIB" ]; then
  STDLIB="$(find /opt/homebrew/Cellar/kotlin -name 'kotlin-stdlib.jar' 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ ! -f "$STDLIB" ] && command -v kotlinc >/dev/null 2>&1; then
  KH="$(cd "$(dirname "$(readlink -f "$(command -v kotlinc)")")/.." && pwd)"
  for p in "$KH/libexec/lib/kotlin-stdlib.jar" "$KH/lib/kotlin-stdlib.jar" "$KH/kotlinc/lib/kotlin-stdlib.jar"; do
    if [ -f "$p" ]; then STDLIB="$p"; break; fi
  done
fi
if [ ! -f "$STDLIB" ]; then
  echo "kotlin-stdlib.jar not found next to kotlinc" >&2
  exit 1
fi

KOTLIN_SOURCES=(
  src/com/dino/holeshield/Retention.kt
  src/com/dino/holeshield/IpPacket.kt
  src/com/dino/holeshield/UpdateVerifier.kt
  src/com/dino/holeshield/DnsPacket.kt
  src/com/dino/holeshield/Blocklists.kt
  src/com/dino/holeshield/Gravity.kt
  src/com/dino/holeshield/HostsParser.kt
  src/com/dino/holeshield/WebAuth.kt
  src/com/dino/holeshield/SystemUpdateDomains.kt
  tools/TestDns.kt
  tools/TestUpdate.kt
  tools/TestRetention.kt
)

"$KOTLINC" -cp "$STDLIB" -d "$OUT" "${KOTLIN_SOURCES[@]}"
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestDns
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestUpdate
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestRetention
