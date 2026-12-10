#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JDK="$JAVA_HOME"
elif [ -x /opt/homebrew/opt/openjdk@27/bin/javac ]; then
  JDK=/opt/homebrew/opt/openjdk@27
elif [ -x /usr/local/opt/openjdk@27/bin/javac ]; then
  JDK=/usr/local/opt/openjdk@27
elif [ -n "$(/usr/libexec/java_home -v 17 2>/dev/null || true)" ]; then
  JDK="$(/usr/libexec/java_home -v 17)"
else
  JDK="$(dirname "$(dirname "$(command -v javac)")")"
fi

JAVA_HOME="$JDK" ./compose-prototype/gradlew -p desktop jar
