# Hole Shield Compose Query Log

A standalone Kotlin/Compose Multiplatform prototype for macOS, Windows, Linux,
Android phones, and Android TV. It does not replace the production UI, run a
resolver or VPN, change settings on a server, or use a local database. The
production Java builds and desktop history store remain JDK-only.

## Run

Requirements: JDK 17; Android SDK Platform 36 for the Android build. Set
`ANDROID_HOME` (or configure `sdk.dir` in an untracked `local.properties`).
From this directory:

```sh
./gradlew desktopTest
./gradlew run
./gradlew assembleDebug
```

On Windows use `gradlew.bat`. Build a desktop app image for the current host
with `./gradlew createDistributable`, or run
`./gradlew packageDistributionForCurrentOS` for that host's installer, with
the usual jpackage prerequisites (for example, WiX for MSI). Use a packaging
JDK such as Temurin for installers; Compose rejects Homebrew OpenJDK by
default. For a **local smoke test only**, you can opt in to a Homebrew JDK
with `-Pcompose.desktop.packaging.checkJdkVendor=false`.

The [prototype workflow](../.github/workflows/compose-prototype.yml) builds
the desktop app image on each desktop OS and the debug APK on Linux. It does
not test on-device rendering or replace the production release workflows.

The Android APK appears under `build/outputs/apk/debug/`. Its package name
is `com.dino.holeshield.prototype`, so it can be sideloaded alongside the
production app. On TV, launch **Hole Shield Query Prototype** and use the D-pad
and Select. On a phone, tap a query to open its details.

## Design and data

The prototype starts with 50,000 generated sample entries. Search for
`older-record` to find an entry outside the first page, or select **Server**
to connect to a running Hole Shield dashboard. Enter the dashboard's HTTP(S)
address, including its port, and its credentials if required. Use HTTPS or
only send credentials over a trusted LAN. The prototype keeps credentials and
session tokens in memory, does not follow HTTP redirects, and only sends
sign-in and read requests.

- **Desktop:** a full-height table, visible column headers and keyboard focus.
- **Phone:** compact rows with the domain, status and client up front; details on tap.
- **TV:** larger rows and visible focus outlines; buttons and details are reachable with Select.
- **Shared:** charcoal surfaces, search and status filters sent to the server before
  paging, 150-row pages, and live refresh that pauses while browsing older rows.

## Before replacing the production UI

Compare this prototype against the existing app using the same resolver and
query traffic. Record the machine, OS, query load, retention size, and build.

| Check | What to compare |
| --- | --- |
| First launch | Time until the first query page is usable; repeat for cold and warm starts |
| Search | Input-to-result latency on old and recent matches while live queries are arriving |
| Scrolling | Dropped frames, scroll position stability, and correct pause/resume behavior |
| Idle | CPU and memory while open and while minimized or backgrounded |
| Accessibility | Keyboard tab order on all desktop OSes, touch and screen-reader labels on phone, D-pad focus on TV |

The sample mode tests the UI without network noise. Use a real dashboard to
measure end-to-end behavior. This is not a migration or a claim that Compose
outperforms the production app; decide after measurements on all target OSes.
