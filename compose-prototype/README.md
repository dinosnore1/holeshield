# Hole Shield Compose Query Log

A standalone Kotlin/Compose Multiplatform prototype for macOS, Windows, Linux,
Android phones, and Android TV. The standalone app reads from a dashboard or
uses sample data. The main desktop app now embeds the same Compose Query Log for
local and Companion modes and bundles its UI runtime. The desktop history store
remains JDK-only. Further platform testing is deferred.

## Run

Requirements: JDK 27; Android SDK Platform 37.2 for the Android build. Set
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
measure end-to-end behavior when platform testing resumes.

### Live comparison — November 29, 2026

MacBook Air (M2, 8 GB, macOS 27.2.1): Compose `52a9332` versus
Hole Shield 2.3.6 Swing in Companion mode. Both showed live data from the same
Android 11 STB through a Mac loopback relay. The STB returned a full 150-row page
at offset 80,000, confirming at least 80,150 rows. Background DNS traffic
continued during the comparison.

| Check | Compose | Swing |
| --- | ---: | ---: |
| Visible idle process RSS | 214 MiB | 269 MiB |
| Hidden process RSS | 216 MiB | 269 MiB |
| Visible / hidden sampled CPU | 0.1% / 0.1% | 0.0% / 0.0% |
| Search, scroll and live refresh | Inconclusive | Inconclusive |
| Cold/warm time to usable live rows | Not measured | Not measured |

RSS and CPU are medians of six `ps` samples per state, taken after the search
trials. RSS includes the whole process and does not isolate rendering.

The search trials alternated between clients and used a recent match and a
match last seen roughly seven hours earlier, three attempts per term per client.
Screen OCR detected one Compose result in 7.5 seconds; there were no repeatable
timings. Both apps showed dashboard errors during the run. A direct dashboard
health request also timed out while the resolver still answered a blocked DNS
query. The scroll and refresh observations could not be validated under those
conditions.

On the STB, the prototype launched to sample data in 3.9 seconds; live sign-in
timed out over both the LAN address and loopback. There is no comparable
live-start timing on TV: bringing the existing production activity to the
foreground took about 276 seconds, and UI Automator could not find a root node
to confirm that it was usable. Windows and Linux VMs were unavailable, and the
connected Android phone had no production app installed for comparison.

Follow-up: the STB recorded an input ANR in the production Server screen while
the main thread held the query-history lock and aggregated rolling totals in
SQLite. On relaunch the store reported 474,946 rows. Dashboard health briefly
recovered, then timed out again during the desktop retry while DNS blocking
still answered. The retry produced no comparative timing. An Android candidate
moves the Home and Server stats reads off the UI thread and reduces rolling
totals work.

#### Rerun after the in-place STB update

The updated Android build opened the existing store with 475,993 rows. The TV
showed live counters on the Server screen, the production Query Log displayed
rows, and the Compose TV app opened a live query's details with the D-pad and
loaded rows 151–300. At the end, dashboard health returned HTTP 200 in 18 ms,
DNS still blocked the test domain, and Android reported no new ANR during the
check.

| macOS check | Compose | Swing |
| --- | ---: | ---: |
| `doubleclick.net` search, median | 2.46 s | 2.29 s |
| `facebook.com` search, median | 1.50 s | 1.11 s |
| Visible idle process RSS | 234 MiB | 241 MiB |
| Hidden process RSS | 229 MiB | 231 MiB |
| Visible / hidden sampled CPU | 0.1% / 0.1% | 0.1% / 0.1% |

Search timings are from input to the first visible matching row detected by
screenshot OCR, two trials per term per client. Both lists scrolled, held
their visible rows for six seconds while away from the top, and displayed
different content after returning. The run did not measure frame timing,
isolate refresh latency, or establish comparable cold/warm startup times.
