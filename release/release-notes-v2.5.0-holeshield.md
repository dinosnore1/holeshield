# Hole Shield 2.5.0 — Kotlin rewrite and latest toolchain

- The entire codebase is now Kotlin: the Android app, the desktop app and all
  test tools. No Java sources remain. Behavior, settings, databases and
  dashboard APIs are unchanged, and existing installs update in place.
- Android builds moved from the hand-rolled `javac`/`aapt2` script to Gradle
  (AGP 9.5.3, Kotlin 2.5.0, Compose 1.13.0, SDK 37.2). `./build.sh` still
  produces `build/holeshield.apk` with the same sideload signing key.
- The desktop Query Log now uses the shared Compose Multiplatform UI in the
  production app, replacing the Swing table.
- Built-in protection for operating-system update domains (Apple, Microsoft,
  Ubuntu/Debian and similar hosts) so third-party blocklists can no longer
  break system updates; explicit allow/block rules still override it.
- Fixes: encrypted DNS no longer blocks itself, the dashboard no longer sticks
  on "starting…", and the STB/TV first summary after a restart is fast using
  persisted rolling 30-day snapshots.

Android uses the same `com.dino.holeshield` package and signing key
(`versionCode 15`). On TV firmware that suppresses app-initiated updates,
install over the existing app with `adb install -r holeshield-2.5.0.apk`.
