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
  STDLIB="$(find /opt/homebrew/Cellar/kotlin -name 'kotlin-stdlib.jar' 2>/dev/null | sort -V | tail -1)"
fi

JAVA_SOURCES=(
  src/com/dino/holeshield/DnsPacket.java
  src/com/dino/holeshield/IpPacket.java
  src/com/dino/holeshield/HostsParser.java
  src/com/dino/holeshield/Blocklists.java
  src/com/dino/holeshield/WebAuth.java
  src/com/dino/holeshield/Gravity.java
  src/com/dino/holeshield/UpdateVerifier.java
  tools/TestDns.java
  tools/TestUpdate.java
  tools/TestRetention.java
)
KOTLIN_SOURCES=(
  src/com/dino/holeshield/Retention.kt
  src/com/dino/holeshield/SystemUpdateDomains.kt
)

"$KOTLINC" -cp "$STDLIB" -d "$OUT" "${KOTLIN_SOURCES[@]}" "${JAVA_SOURCES[@]}"
"$JAVA_HOME/bin/javac" -cp "$OUT:$STDLIB" -d "$OUT" "${JAVA_SOURCES[@]}"
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestDns
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestUpdate
"$JAVA_HOME/bin/java" -cp "$OUT:$STDLIB" com.dino.holeshield.TestRetention
