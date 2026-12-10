#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JDK="$JAVA_HOME"
elif [ -x /opt/homebrew/opt/openjdk@27/bin/javac ]; then
  JDK=/opt/homebrew/opt/openjdk@27
else
  JDK="$(dirname "$(dirname "$(command -v javac)")")"
fi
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
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$KOTLINC" -cp "$STDLIB" -d "$OUT" "$ROOT/tools/IconDesigner.kt"
"$JDK/bin/java" -cp "$OUT:$STDLIB" IconDesigner "$ROOT"
