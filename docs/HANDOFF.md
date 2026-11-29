# OpenScenicRide – project handoff

This file is the project's memory. It records what the owner asked for, what was decided and
why, how the bike protocols work, and what comes next. To continue the work in a new chat with
Claude (or to bring in a contributor), share this file plus the latest app log and, if a build
failed, the error output from GitHub Actions.

Last updated: 29 November 2026, end of milestone 1 (code written, first CI build and bike test
still pending).

## 1. Goal

One integrated, open-source Android app (no bridge app such as QZ) that:

- connects to the exercise bike over Bluetooth Low Energy,
- turns the rider's power into a realistic virtual road speed,
- follows a route and shows street-level photos that advance with that speed,
- changes the bike's resistance with the road's ups and downs (automatically if possible),
- lets the rider plan routes comfortably inside the app.

Commercial apps in this space: Rouvy, Kinomap, FulGaz, Peloton. QZ (qdomyos-zwift) works with
the owner's bike but is a bridge and clunky to set up, which is why this app exists.

## 2. Owner's hardware and requirements

- **Bike:** Decathlon Domyos; the frame sticker says "DOMYOS EB 900". The owner believes it is
  the Bluetooth variant (EB 900 B / "Connected Exercise Bike 900"), since the original 2019
  EB 900 had no Bluetooth, and that those variants differ only in the console. Self-powered
  console (it switches off when the rider stops pedalling).
- **Bluetooth facts seen with nRF Connect:** advertises as `Domyos-Bike-0148`; the
  advertisement lists the Fitness Machine service UUID `00001826-0000-1000-8000-00805f9b34fb`;
  flags `0x06` (normal: LE general discoverable, no classic Bluetooth). nRF Connect could not
  connect. Likely causes, unconfirmed: the console fell asleep, or another app (E-Connected,
  QZ) still held the bike's single connection. The bike does not appear in Android's Bluetooth
  settings, which is normal for BLE fitness devices (they are not paired).
- **Official app:** Domyos E-Connected (shows up as "Domyos E-connected FR Mobile (Android)").
- **QZ works with this bike**, so QZ's protocol code is the reference implementation.
- **Phone:** Samsung Galaxy S24+, latest Android available for it.
- **Imagery:** Panoramax and Mapillary. Image quality and smooth integration matter more than
  coverage. Imagery sources must be pluggable. **No Google API key**; the app must work
  without one.
- **Routes:** planning inside the app must be possible and comfortable.
- **Ride feel:** ups and downs that adjust the bike's resistance, automatically if possible.
  Desired but not crucial.
- **License:** GPL-3.0. **Builds:** GitHub repository with automatic APK builds.

## 3. Technical decisions

| Topic | Decision | Why |
|---|---|---|
| Language/UI | Kotlin, Jetpack Compose, Material 3 | Modern, one codebase |
| Android versions | minSdk 33 (Android 13), compile/target 35 | Only the modern BLE APIs, less code |
| Toolchain | Gradle 8.11.1, AGP 8.7.3, Kotlin 2.1.0, Compose BOM 2024.12.01, coroutines 1.9.0 | Conservative, well-known versions; upgrade later in one go |
| Google | No Play Services, no Google APIs | Owner's requirement |
| Threading | All bike logic on one background thread (`bike-connection`); `GattClient` runs GATT operations one at a time | Android allows one GATT operation at a time; avoids races |
| Versioning | `versionCode` = GitHub Actions run number | Every CI build installs over the last |
| Signing | Shared development key committed at `app/signing/dev.keystore` (password `openscenicride`) | CI builds install over each other without setup. See section 9 |
| Package | `org.openscenicride.app` | Rename before any store release if wanted |

Planned for later milestones (to be verified when implemented): MapLibre Native for maps with
OpenFreeMap vector tiles (no key), BRouter for cycling routes with elevation (public server
`brouter.de`, URL configurable), Panoramax API (no key), Mapillary Graph API v4 (free client
token entered by the user in settings).

## 4. Bike protocols as implemented

### Protocol selection (`BikeConnection`)

After connecting, the app lists the GATT table in the log. **Automatic** uses the Domyos
proprietary service when present, otherwise FTMS (the same order as QZ's `domyosbike` class).
The user can force either protocol on the connect screen.

### Domyos proprietary protocol (`DomyosProtocol`, `DomyosDriver`)

Ported from QZ `src/devices/domyosbike/domyosbike.cpp`.

- Service `49535343-fe7d-4ae5-8fa9-9fafd205e455` (Microchip transparent UART); write
  characteristic `49535343-8841-43f4-a8d4-ecbe34729bb3`; notify characteristic
  `49535343-1e4d-4bd9-ba61-23c647249616`.
- Packets start with `f0`; the last byte is the sum of all previous bytes modulo 256.
  Packets longer than 20 bytes are written in 20-byte chunks, with write-with-response.
- **Init:** 10 steps (QZ's "changyow" sequence). Each step waits up to 300 ms for a
  notification that is not exactly 20 bytes long (QZ's test for "the bike answered"); retried
  up to 8 times, then the app carries on (QZ retries forever). When the console's start button
  is pressed (status byte 22 = `06`), the init runs again with an extra "start" step.
- **Loop every 300 ms:** poll with `f0 ac 9c`; every third tick send the distance packet
  (`f0 cd …`) and the display packet (`f0 cb …`), using QZ's default settings (values ×10).
- **Status packet:** 26 bytes starting `f0 bc`, sometimes split 20 + 6. Speed = bytes 6–7 / 10
  km/h; cadence = byte 9; kcal = bytes 10–11 (`ff` in byte 10 means 0); distance = bytes
  12–13 / 10 km; resistance = byte 14; heart rate = byte 18; byte 22 = console button.
- **Resistance:** 23-byte packet `f0 ad …` with the level in byte 10; levels 1–15.
- **Power is not reported.** Estimated with QZ's formula
  (10.39 + 1.45 × (level − 1)) × e^(0.028 × cadence), marked "≈" in the app.

### FTMS (`Ftms`, `FtmsDriver`)

- Reads Fitness Machine Feature (logged in words) and Supported Resistance Level Range.
- Subscribes to Indoor Bike Data, Fitness Machine Status, Training Status; indications on
  the Control Point.
- Sends Request Control, then Start/Resume. At most one command every 1.5 s; "control not
  permitted" → request control again after 3 s; up to 4 attempts per command.
- **Domyos quirks (from QZ `ftmsbike.cpp`):** levels 1–32 sent as a plain byte (the spec says
  tenths); some Domyos bikes send neither power nor resistance, in which case power is
  estimated from the last requested level; some advertise FTMS but do not implement it.
- Indoor Bike Data may spread values over several notifications; the driver keeps the last
  known value of each field.
- Simulation mode (op code `0x11`: grade, wind, rolling resistance) is offered as a switch
  when the feature bits claim support. QZ does not use it for Domyos bikes; to be tested.

## 5. Virtual speed and resistance (`sim/`)

- `RiderPhysics`: power and grade in, speed out, with momentum (75 kg rider + 9 kg bike,
  CdA 0.35, Crr 0.005, 97 % drivetrain). 200 W on the flat ≈ 32.6 km/h; 200 W at 8 % ≈ 9.8 km/h;
  coasting down 6 % ≈ 53 km/h. Unit-tested.
- `ResistanceMapper`: level = flat-road level + grade × levels per percent (1 per % on 15-level
  bikes, 2 per % on 32-level bikes), clamped. The flat-road level is a user setting.
- `PowerEstimator`: QZ's Domyos formula; bikes with more than 15 levels are scaled to 15.
  Needs calibrating against a real power meter at some point.

## 6. Code map

```
app/src/main/java/org/openscenicride/app/
  MainActivity.kt              Compose entry point
  ble/
    GattClient.kt              Coroutine wrapper around BluetoothGatt (serialised operations)
    BikeScanner.kt             BLE scan, bikes listed first
    BikeConnection.kt          Connect with retries, choose protocol, run driver, report status
    BikeDriver.kt              Interface for protocols
    DomyosDriver.kt            Domyos proprietary protocol (init, poll, display, resistance)
    DomyosProtocol.kt          Pure packet building/parsing (unit-tested)
    FtmsDriver.kt              FTMS with Domyos quirks
    Ftms.kt                    Pure FTMS parsing/command building (unit-tested)
    BikeData.kt, Uuids.kt
  sim/                         RiderPhysics, ResistanceMapper, PowerEstimator (unit-tested)
  log/                         AppLog (in-app log), LogExport (share file / copy)
  ui/                          MainViewModel, AppRoot, BikeScreens, LogScreen, theme/
app/src/test/                  JUnit tests, run by CI after each build
.github/workflows/build.yml    Builds the APK, publishes the "latest" release, runs tests
```

Conventions: SPDX licence header in every source file; protocol and maths code stays in plain
Kotlin with unit tests; log generously through `AppLog` (the shared log is the main debugging
tool, since development happens without access to the bike).

Design direction ("larch and lake"): dark lake blue background, larch gold for the one
emphasised figure (virtual speed), glacier blue as secondary. Large tabular figures readable at
arm's length. The ride screen in milestone 2–3 should give the photo the full screen with a
quiet overlay of 3–4 figures.

## 7. Milestones

1. **Bike link (v0.1, current).** Connect, live data, resistance buttons, hand-set grade with
   physics and auto resistance, log sharing, CI. *Status: written; pure-Kotlin parts compiled
   and tested locally; Android parts type-checked against stubs only. First CI build and bike
   test pending.*
2. **Route player core.** GPX import; route model (distance, elevation, smoothed grade);
   position along the route from virtual distance; MapLibre map (OpenFreeMap tiles) and
   elevation profile; resistance from the route's grade; ride screen; foreground service so
   rides survive screen-off; automatic reconnect when the console sleeps and wakes.
3. **Street-level photos.** `ImageryProvider` interface; Panoramax provider (no key); Mapillary
   provider (user's free token); prefetch and cache along the route; choose the image by
   position and heading; smooth crossfade/zoom player; map fallback where there is no coverage;
   attribution and licence display.
4. **Route planning.** Tap waypoints on the map; BRouter routing with bike profiles and
   elevation; route library; show photo coverage along candidate routes (quality over
   coverage).
5. **Rides and polish.** Recording and export (FIT/GPX), heart-rate strap, settings (rider
   weight etc.), power calibration, general polish.

## 8. Open questions

- Does this bike expose the Domyos service, FTMS, or both in its GATT table? (First log.)
- Resistance range (15 or 32 levels?); do resistance commands work, and how fast?
- Over FTMS: does it report power and resistance? Is simulation mode honoured?
- Does the console behave well with the display packets?
- How accurate is the power estimate?

## 9. Signing

The development key in `app/signing/dev.keystore` is public (it is in the repository), so anyone
could sign an APK that Android would accept as an update to this app. That is fine for personal
use. Before distributing the app publicly, create a private key, store it as a GitHub Actions
secret, and change `app/build.gradle.kts` to read it from there. Changing the key means
uninstalling the old app once.

## 10. First-test checklist (milestone 1)

1. Install the APK from the "latest" release; allow "Nearby devices".
2. Force-stop E-Connected, Kinomap and QZ. Start pedalling.
3. Bike tab → "Find my bike" → tap `Domyos-Bike-0148` (protocol: Automatic).
4. Check speed, cadence, resistance and heart rate against the console.
5. Tap resistance − / + and feel whether the bike changes.
6. Switch on "Change resistance with the grade", move the grade slider, feel the change.
7. Log tab → Share log (or Copy recent) and send it to Claude.
8. Disconnect, choose the other protocol (Domyos or FTMS), repeat 3–7.
