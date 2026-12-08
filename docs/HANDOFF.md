# OpenScenicRide – project handoff

This file is the project's memory. It records what the owner asked for, what was decided and
why, how the bike protocols work, and what comes next. Since 8 December 2026 the work happens
in Claude Code (cloud sessions with the Android SDK, a real Gradle build and push access to
`main`; section 11); before that it happened in Claude chats. The repository is public at
<https://github.com/hofheinz/OpenScenicRide>.

Last updated: 8 December 2026 (build 22). Build 22 puts OpenStreetMap's forests, fields, water,
roads and buildings into the landscape (section 5n). Build 21 switches the street photos off and adds route
planning on the map, ridden as a landscape (section 5m); the owner reported builds 17–20 working
apart from some black renderings. Nineteen builds have shipped, all green on CI.
Builds 1–16 are tested on the bike: the bike link, routes with grade-driven resistance and
reconnecting (v0.1, v0.2; section 4), Panoramax photo rides with preview, maps, ride view,
library, riding in the background and offline favourites (v0.3; sections 5b–5i) all work.
KartaView (builds 14–16, section 5j) finds sequences, but its photos do not load because of
KartaView's storage. Builds 17–19 await the owner's first test: ghost rides, personal bests and
worlds (5k), the 3D landscape and famous climbs (5l); build 18's climbs failed on the BRouter
URL, fixed in build 19. On 8 December 2026 build 19 was built for the first time with real
Gradle outside CI (`assembleRelease` and all 85 unit tests pass) and BRouter's answers for all
seven climbs were checked (section 5l). The current checklist is section 10.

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
- **Bluetooth facts (confirmed by the app's first log):** advertises as `Domyos-Bike-0148`
  (address `FC:36:39:33:46:83`) with the Fitness Machine service UUID `0x1826` in the
  advertisement, but **the GATT table has no FTMS service**. Device Information: manufacturer
  "EW. Inc", model "Domyos FTMS", firmware "3221_V1.0 21051101", software "1.0.0". Services:
  Generic Access, Generic Attribute, Device Information, Heart Rate (`0x180D`, notify `0x2A37`),
  the Domyos serial service (`49535343-…`), and an unknown vendor service
  `02f00000-0000-0000-0000-00000000fe00` (characteristics `ff00`–`ff03`; probably the module's
  firmware update service; left alone). The bike is not paired, which is normal for BLE fitness
  devices. The console switches off about 15 s after the pedals stop, which drops the connection.
- **Console display:** shows a Bluetooth "B" while connected, and rpm, heart rate and the
  usual stats. It has **no watt display**, so the power in status bytes 4–5 can only be judged
  for plausibility (owner: plausible; cadence matches the console exactly). Heart rate works
  (hand grips), in status byte 18.
- **Official app:** Domyos E-Connected (shows up as "Domyos E-connected FR Mobile (Android)").
- **QZ works with this bike**, so QZ's protocol code is the reference implementation.
- **Devices:** Samsung Galaxy S24+ (latest Android), and an Android tablet used in landscape,
  on a somewhat older Android version. The app must run well on other devices too.
- **Imagery:** Panoramax. The owner prefers not to create a Mapillary developer account, so
  Mapillary (which needs a client token) is out for now; the provider interface keeps the door
  open. Image quality and smooth integration matter more than coverage. Imagery sources must be
  pluggable. **No Google API key**; the app must work without one.
- **Test routes:** `samples/haiger-herborn.gpx` (14.6 km along the Dill valley in Hesse,
  planned with BRouter-Web) is the reference real route. Do not record personal details about
  the owner (such as where they live) in this public repository. If
  Panoramax has too little there, the fallback is a route in Zurich. Result (build 4): forward
  coverage 17 %, 140 photos within 20 m (4 of them 360°), 2024–2025, all CC BY-SA 4.0 on
  panoramax.openstreetmap.fr. Zurich is unlikely to be better: the Swiss OSM association has
  put plans for a Swiss Panoramax instance on hold over Swiss data-protection rules (OSM
  community forum, 2025). Hence photo rides (section 5c).
- **Routes:** planning inside the app must be possible and comfortable.
- **Ride feel:** ups and downs that adjust the bike's resistance, automatically if possible.
  Desired but not crucial.
- **License:** GPL-3.0. **Builds:** GitHub repository with automatic APK builds.

## 3. Technical decisions

| Topic | Decision | Why |
|---|---|---|
| Language/UI | Kotlin, Jetpack Compose, Material 3 | Modern, one codebase |
| Android versions | minSdk 26 (Android 8), compile/target 35 | Was 33; lowered for the owner's tablet and other devices (section 5e). 26 is the floor for `java.time` without desugaring |
| Toolchain | Gradle 8.11.1, AGP 8.7.3, Kotlin 2.1.0, Compose BOM 2024.12.01, coroutines 1.9.0 | Conservative, well-known versions; upgrade later in one go |
| Google | No Play Services, no Google APIs | Owner's requirement |
| Threading | All bike logic on one background thread (`bike-connection`); `GattClient` runs GATT operations one at a time | Android allows one GATT operation at a time; avoids races |
| Versioning | `versionCode` = GitHub Actions run number | Every CI build installs over the last |
| Signing | Shared development key committed at `app/signing/dev.keystore` (password `openscenicride`) | CI builds install over each other without setup. See section 9 |
| Package | `org.openscenicride.app` | Rename before any store release if wanted |
| Maps | MapLibre Native Android 11.8.0 (`org.maplibre.gl:android-sdk`), OpenFreeMap "liberty" style | No key; 11.8.0 (Jan 2025) matches this toolchain, 13.x targets newer tooling. Native code limited to arm64-v8a and armeabi-v7a |

Planned for later milestones (to be verified when implemented): MapLibre Native for maps with
OpenFreeMap vector tiles (no key), BRouter for cycling routes with elevation (public server
`brouter.de`, URL configurable), Panoramax API (no key, in use since v0.3). Mapillary Graph API
v4 would need a client token from a developer account; dropped for now (owner's choice).

## 4. Bike protocols as implemented

### Protocol selection and reconnecting (`BikeConnection`)

After connecting, the app lists the GATT table in the log. **Automatic** uses the Domyos
proprietary service when present, otherwise FTMS (the same order as QZ's `domyosbike` class).
The user can force either protocol on the connect screen. On the EB 900 only the Domyos protocol
exists; forcing FTMS fails with a message saying so.

Once the bike has been ready, a lost connection does not end the session: the status becomes
`Reconnecting`, the live screen stays up with a notice, and the app tries one connection every
~1.5 s until the console wakes. While the console is off, each attempt ends after ~10 s with
status 147, without waking it (second ride). Route progress lives in the view model and carries
on; the virtual rider stands still while no bike is connected, so a break on a descent does not
roll on. It gives up after 20 minutes, or at once if Bluetooth is switched off. On reconnect the
GATT table is not logged again.

### Domyos proprietary protocol (`DomyosProtocol`, `DomyosDriver`)

Ported from QZ `src/devices/domyosbike/domyosbike.cpp`.

- Service `49535343-fe7d-4ae5-8fa9-9fafd205e455` (Microchip transparent UART); write
  characteristic `49535343-8841-43f4-a8d4-ecbe34729bb3`; notify characteristic
  `49535343-1e4d-4bd9-ba61-23c647249616`.
- Packets start with `f0`; the last byte is the sum of all previous bytes modulo 256.
  Packets longer than 20 bytes are written in 20-byte chunks, with write-with-response.
- **Init:** 10 steps (QZ's "changyow" sequence). Each step waits up to 1 s for a notification
  that is not exactly 20 bytes long (QZ's test for "the bike answered"); 2 attempts, then the
  app carries on (QZ retries forever). The EB 900 answers most steps within ~120 ms, but answers
  after 600–700 ms are common. Step 6 (`f0 ab 9b`) is answered only some of the time (with
  `f0 bb 09 1d 00 00 00 d1`); the bike works either way.
- **Console start state (status byte 22 = `06`):** QZ calls it "start button pressed" and re-runs
  the whole init with the extra "start tape" step for *every* status packet that carries it. On
  the EB 900, byte 22 was `00` throughout the first ride, but in the second ride the console sat
  in this state (cadence 0, resistance 1, counters at 0) and kept reporting `06` after each
  start sequence, so the app re-ran the init every 5–10 s: each one made the console beep, reset
  its counters and its resistance to level 1, and kept it awake. The app now treats `06` as a
  state: it logs entering and leaving it, restores the resistance, and sends the start sequence
  at most once per episode, and only if the rider pedals for 5 s while the state persists.
  `07` (stop) is only logged.
- **Resistance restore:** the app keeps the level it last asked for and sends it again after
  every start-up sequence, when the console enters its start state, and when pedalling resumes
  after a stop of 2 s or more (twice: after 0.3 s and 3.5 s). A watchdog also resends it when the
  console reports the lowest level while the rider pedals and the app wants more. Other
  differences are left alone, since they may come from the console's own buttons. Across
  reconnects, `BikeConnection` hands the last requested level to the new driver.
- **Dead link:** when the console shuts down, writes fail ("could not be started") until
  Android reports the lost link a few seconds later. After 4 failed writes in a row the driver
  gives up, and the connection goes straight to reconnecting.
- **Loop every 300 ms:** poll with `f0 ac 9c`; every third tick send the distance packet
  (`f0 cd …`) and the display packet (`f0 cb …`), using QZ's default settings (values ×10).
- **Status packet:** 26 bytes starting `f0 bc`, sometimes split 20 + 6 (the EB 900 sends it
  whole). Byte 3 = cadence again; **bytes 4–5 = power in W as the console computes it**; speed
  = bytes 6–7 / 10 km/h; cadence = byte 9; kcal = bytes 10–11 (`ff` in byte 10 means 0);
  distance = bytes 12–13 / 10 km; resistance = byte 14; heart rate = byte 18; byte 20 unknown
  (rises to about `c6` while pedalling, drops slowly when stopped; perhaps the generator
  voltage); byte 22 = console button.
- **How bytes 4–5 were identified:** QZ ignores them. In the first log they are 0 when the
  pedals stand still, grow with cadence at a fixed level and jump with the level at a fixed
  cadence (level 1 / 60 rpm: 56; level 15 / 60 rpm: 301), and the console's speed is a strictly
  increasing function of them across the whole ride (42 W → 16.0 km/h … 301 W → 35.2 km/h).
  So the console turns its power figure into its speed. Unit test
  `consoleSpeedRisesWithConsolePower` keeps those packets. Still to confirm by eye against
  the console's watt display.
- **Echoes:** the console answers a resistance packet `f0 ad …` with the same bytes as
  `f0 bd …`, the display packet `f0 cb …` with `f0 db …` and the distance packet `f0 cd …` with
  `f0 dd …` (27 bytes, carrying the values we sent). These are logged as "27 bytes" / "23 bytes".
- **Resistance:** 23-byte packet `f0 ad …` with the level in byte 10; levels 1–15, confirmed on
  the EB 900. The console's status shows the new level ~1–1.5 s after the command; the rider
  feels it at about the same time. Requests are coalesced (only the latest pending level is
  sent).
- **Power:** the console's figure (bytes 4–5) once any status has carried a plausible value
  (1–2500 W); until then, QZ's estimate (10.39 + 1.45 × (level − 1)) × e^(0.028 × cadence),
  marked "≈" in the app. QZ's formula is far lower at high levels (level 15 / 60 rpm: 165 W
  against the console's 301 W).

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
- Not usable on the owner's EB 900 (no FTMS service in its GATT table, see section 2). The
  driver stays for other bikes.
- Simulation mode (op code `0x11`: grade, wind, rolling resistance) is offered as a switch
  when the feature bits claim support. QZ does not use it for Domyos bikes; to be tested.

## 5. Virtual speed and resistance (`sim/`)

- `RiderPhysics`: power and grade in, speed out, with momentum (75 kg rider + 9 kg bike,
  CdA 0.35, Crr 0.005, 97 % drivetrain). 200 W on the flat ≈ 32.6 km/h; 200 W at 8 % ≈ 9.8 km/h;
  coasting down 6 % ≈ 53 km/h. Unit-tested.
- `ResistanceMapper`: level = flat-road level + grade × levels per percent (1 per % on 15-level
  bikes, 2 per % on 32-level bikes), clamped. The flat-road level is a user setting.
- `PowerEstimator`: QZ's Domyos formula; bikes with more than 15 levels are scaled to 15.
  Now only a fallback for Domyos consoles that do not report power.
- Grade source: the hand-set slider, or the route at the current route distance when a route
  is open (section 7, milestone 2). The grade is pushed to the resistance logic whenever it
  changes by 0.1 % or more; the Domyos path only sends a command when the level changes.

## 5b. Street-level photos (`imagery/`)

- `ImageryProvider` is the pluggable interface (`search(box, limit)` → `StreetImage`s);
  `StreetImage` holds position, camera direction (`view:azimuth`), 360° flag, capture date,
  sequence, `thumb`/`sd`/`hd` URLs, licence, producer and host.
- `PanoramaxProvider` queries the federated catalogue
  `https://api.panoramax.xyz/api/search?bbox=west,south,east,north&limit=N` (STAC; the answer is
  a GeoJSON FeatureCollection). This is the same call the official web viewer makes. 360° is
  `properties.pers:interior_orientation.field_of_view` = 360. Host and producer come from
  `providers[].roles`. Photos stay on the instance that hosts them (the URLs say which).
- `PhotoCoverage.queryBoxes` cuts the route into 250 m pieces, each a bounding box widened by
  30 m (59 searches for Haiger–Herborn); the app runs 3 at a time, with up to 1000 photos each.
  `PhotoCoverage.analyse` samples the route every 20 m: a sample is *covered* if a photo is
  within 20 m, and *covered facing forward* if that photo is 360° or looks within 60° of the
  direction of travel. The route panel shows both percentages and a strip under the elevation
  profile (green: photos ahead; blue: photos looking elsewhere; grey: none).
- The photo list is cached as `routes/current-photos.json`, keyed by the GPX's CRC32 and size,
  and restored with the route. The log gets a summary: counts, 360° share, date range, forward
  coverage per km, licences, hosts, and three example photo URLs.
- `util/Json.kt` is a small JSON reader/writer, because Android's `org.json` does not run in
  plain JVM unit tests.
- Real Panoramax answers for local experiments: the npm package `@panoramax/web-viewer@4.1.0`
  ships one in `tests/data/Viewer_pictures_1.json` (npm is reachable from Claude's sandbox;
  Panoramax itself is not).

## 5c. Photo rides (`imagery/Sequences.kt`, Rides tab)

The "photo-first" way to get a route, for where planned routes find few photos: ride along a
Panoramax *sequence* (one drive, ride or walk, photographed in order), so there are photos all
the way, from one camera, in one light. It complements planned routes; it does not replace them.

- Place search: Open-Meteo geocoding (`geocoding-api.open-meteo.com/v1/search?name=…`, GeoNames
  data, no key). The place field starts empty (owner's wish) and is not remembered.
- Discovery: a 12 km square around the place, cut into 1.5 km cells (64 searches, 3 at a time,
  at most 40 photos each, so a sample). Photos are grouped by `collection` (the sequence),
  ordered, and summarised: length seen (a lower bound), photos seen, 360° share, date, host,
  distance from the centre. Sequences seen over 300 m or more are listed, longest first.
- Ride this: `/api/search?collections=<id>&limit=6000` loads the sequence (the same call the
  web viewer uses). Photos are ordered by `geovisio:rank_in_collection` when present, otherwise
  by capture time, with photos of the same second chained by nearest distance. The longest run
  without a gap over 300 m is thinned to points ≥ 15 m apart. Elevations come from Open-Meteo
  (`api.open-meteo.com/v1/elevation`, Copernicus DEM GLO-90, 100 points per request), for one
  point every 90 m only (the model's cell size; `OpenMeteo.sampleForElevation`), the route
  interpolating the rest. Build 5 asked for every 15 m (~730 points for 11 km) and often got
  HTTP 429: Open-Meteo's free tier counts each point against a per-minute limit. On 429 or 5xx
  the app waits (Retry-After, else 5, 15, 30 s) and retries; if it still fails, the ride is
  built flat with a notice instead of failing. The result is written as GPX
  (`route/GpxWriter.kt`, with credits in `<desc>`) and installed like an opened file; the
  sequence's photos become the route's cached photo list, so coverage is near 100 %.
- Preview: "Preview" on a sequence loads it (the same load is reused by "Ride this") and shows
  a slideshow, a photo every ~30 m along the stretch to be ridden, with play/pause, a slider,
  the photo credit, and a map with the stretch and the current photo. While the slider is
  dragged, only the position text and the map dot follow the finger; the photo follows once the
  finger rests for 300 ms or lets go. (Build 6 loaded a photo for every position passed while
  dragging and showed whichever finished, which looked unrelated to the position.)
- Search area (build 8): 2, 5, 10 or 20 km around the place (remembered). The grid has 4 to 10
  cells a side (16 to 100 searches), cells of 1.5 km or more; cells over 2.5 km sample 80
  photos instead of 40.
- Road type (build 8): Panoramax has no road class, and most sequences are cars on main roads.
  The app judges a sequence by its typical capture speed (`Sequences.typicalSpeedKmh`: median
  over stretches of ≥ 50 m or ≥ 60 s, from capture times and positions): on foot < 8 km/h, by
  bike < 30, by car < 85, fast road above. Filters: All, No fast roads, Bike & foot (the last
  hides sequences without usable times). Shown on each card; logged. Cheap and keyless, but
  only a proxy: a car on a scenic country road at 70 km/h counts as "by car".
- Photo collections (build 9): a Panoramax "sequence" is not always a ride. MapComplete (an
  OSM editing app) files each user's point photos into one long-running sequence spanning
  months and countries. Build 8 listed one near Haiger as "150 km" (the catalogue's length)
  and, loading its first 6000 photos, built a 2 km ride in Spain. Now: sequences whose sampled
  photos span more than 24 h are left out of the list (with a note); sequences are loaded only
  within the search area plus a margin (`/api/search?collections=<id>&bbox=…`, falling back to
  no bbox if that returns nothing); and a stretch under 300 m near the place is refused with
  an explanation. The list's length is "about … here" (estimate) or "… to ride" (once loaded);
  the catalogue's length shows as "whole sequence … km".
- Order (build 9): nearest first (default) or longest first; distance is to the nearest photo.
  Build 12: "Longest first" sorts by the length the card shows (`shownLengthM`); build 11 sorted
  by "to ride" or the estimate while some cards showed the catalogue's length.
- Lengths, build 11: builds 9–10 loaded rides from the search area plus a margin of at least
  5 km, while the estimate covered only the search area, so "about … here" and "… to ride"
  could differ threefold. Now both use the search area (+1 km); the estimate counts gaps up to
  twice the sampling cell; and when the sequence's catalogue extent (`extent.spatial.bbox`)
  lies inside that area, the catalogue's length is shown as the length. Rides therefore stay
  within the area searched: choose a larger radius for longer rides.
- Favourites from the search (build 9): ☆ on a result or in its preview builds the ride (with
  elevations) and keeps it as a favourite without riding it now.
- Lengths in the list (build 7): the search sample is sparse (40 photos per 1.5 km cell), so
  build 5–6's "length seen" (only gaps ≤ 300 m counted) was often 50× too short. Now the list
  shows, best first: the length of the stretch a ride would follow (known once the sequence
  was previewed or ridden), the catalogue's length (`geovisio:length_km` from
  `/api/collections/<id>`, fetched in the background; whether the federated catalogue has this
  field is *unverified*, the log lists the fields it returns), else an estimate joining the
  sampled photos in order across gaps up to 2 km ("about …"). The list is sorted and filtered
  by that estimate.
- Credits shown on the Rides tab: Panoramax contributors (mostly CC BY-SA 4.0), GeoNames via
  Open-Meteo, Copernicus DEM via Open-Meteo. The photo player must show the photo credit too.
- Unverified until the first test: whether search answers carry `geovisio:rank_in_collection`,
  how the catalogue orders results inside a cell (affects which sequences the sample sees), and
  how large typical sequence answers are (each photo is ~2–3 KB of JSON).

## 5d. Showing photos and maps

- `imagery/PhotoLoader.kt`: downloads photos (`sd` size; 2048 px wide for 360°), at most 4 at a
  time, keeps decoded bitmaps (RGB_565, 64 MB LRU) in memory and the files on disk
  (`cache/photos`, trimmed to ~300 MB), and merges duplicate requests. Logs the first 5
  failures.
- `imagery/PanoramaCrop.kt` (unit-tested): a 360° photo is equirectangular, its centre looking
  along `view:azimuth`; the app cuts a 100°-wide window centred on the direction of travel,
  slightly below the horizon, wrapping around the image edge when needed. Flat photos are
  centre-cropped to fill. The direction of travel comes from the photo positions ~20 m ahead
  (`Sequences.frames`). *Unverified:* that Panoramax's azimuth of a 360° photo really is the
  direction of its centre; if previews look sideways or backwards, that is the place to look.
- `ui/PhotoView.kt`: `StreetPhoto` (crop, 450 ms crossfade) and `photoCredit` (producer,
  licence, Panoramax host, date), to be reused by the ride player.
- `ui/RouteMap.kt`: MapLibre `MapView` in Compose, lifecycle forwarded and destroyed on dispose;
  a route line and a position dot from GeoJSON strings; camera fitted to the route. Used in the
  preview (interactive) and in the route panel (still, so it does not steal scrolling).

## 5e. Android versions and screens (build 7)

- **Android 8 to 16:** minSdk 26. Below Android 13, `GattClient` uses the older GATT calls (the
  value travels in the characteristic or descriptor object; the older callbacks are overridden
  too and ignored on 13+), and `MainActivity` the older `getParcelableExtra`. Below Android 12,
  the manifest declares BLUETOOTH and BLUETOOTH_ADMIN (maxSdkVersion 30) and the app asks for
  location instead of "Nearby devices", because those versions only deliver Bluetooth scan
  results with location permission and Location switched on; the permission and connect
  screens explain this. Trap to remember: with compileSdk 35, `list.reversed()`,
  `removeFirst()`, `removeLast()` on Java lists bind to methods that only exist from Android 15
  and crash older devices; the app has none (AppLog's `removeFirst` is on Kotlin's
  `ArrayDeque`, which is safe).
- **Screens:** the live screen uses two columns from 720 dp width (figures left; route, map,
  hills right; each scrolling); the connect screen and the Rides list are at most 720 dp wide,
  centred; the preview puts the photo left and controls and map right in landscape. The
  activity is recreated on rotation; the bike connection and ride live in the view model and
  carry on.
- **CPUs:** native libraries (MapLibre) for arm64-v8a, armeabi-v7a and x86_64 (Chromebooks,
  emulators).

## 5f. Ride library: history and favourites (build 8)

- `library/RideLibrary.kt` (unit-tested), files under the app's `files/library/<id>/`:
  `route.gpx`, `photos.json` (the photo list in the coverage cache format), `ride.json`
  (name, source file/panoramax, length, climb, sequence id, place, capture date, travel class
  and speed, 360° share, photo count, created, last used, favourite). The id is the GPX's
  CRC32 and size, the same as the route key, so opening the same GPX twice keeps one entry.
- Every route opened from a file or built from a sequence is recorded; opening a ride from the
  library only updates "last used". The coverage check also stores its photo list with the ride.
  History keeps the 30 most recently used non-favourites; favourites stay until removed. A ride
  takes a few kB (GPX) to a few MB (photo list of a long sequence); the photos themselves stay in
  the shared photo cache (`cache/photos`, ~300 MB, least recently used first).
- Rides tab: Find / Favourites / History. Each ride has Preview, Ride, ☆ Favourite and Remove;
  the history has "Clear history (keeps favourites)". Preview of a photo ride shows its sequence;
  preview of a GPX route shows, every 30 m, the nearest photo found for it (if any were found).
- Not yet: keeping a favourite's photos offline. Full `sd` photos every 30 m take ~150 MB for
  11 km; pre-cut forward views (~40 kB each) would take ~15 MB. Natural to add with the ride
  player, which defines what it needs.
- Back button (build 8): closes the preview; from the Rides or Log tab goes to the Bike tab;
  only on the Bike tab does it leave the app (`BackHandler` in AppRoot and RidesScreen; the
  inner one is registered later and runs first).

## 5g. Ride view (build 10)

- "Start ride view" in the route panel opens `ui/RideScreen.kt` over the whole screen (system
  bars hidden, a swipe shows them; back or "✕ Close" returns; the screen stays on).
- Photos: `MainViewModel.RideFrames` holds a frame every 10 m along the route
  (`Sequences.framesAlongRoute(…, skipRepeats = false)`: nearest photo within 20 m, preferring
  one facing the route's direction measured over ±15 m). The frame at the current route
  progress is shown with `StreetPhoto` (crossfade); 360° photos turned to that direction.
  More than 25 m past the last frame (a gap), the still map with the position shows instead.
  The next 15 frames (~150 m) are loaded ahead. Frames are rebuilt whenever the route's photo
  list changes (route opened, cache restored, coverage check).
- Overlay: top left virtual speed (larch) and grade; bottom power, cadence, heart rate, level,
  distance, elevation profile with position, a note (bike not connected, console asleep, no
  photos here) and the photo credit.
- Forward zoom (build 11): each photo zooms in by up to 18 % over its stretch of the route
  (`RideFrames.stretchFraction`, animated between the 4-per-second progress steps), then the
  next photo crossfades in unzoomed; the outgoing photo keeps its zoom while fading. 360°
  photos zoom by narrowing the view window; flat photos by a smaller centre crop.
- Move (build 11): "Move…" in the ride view shows a slider over the route; the profile follows
  the finger; letting go continues the ride from there (`MainViewModel.jumpTo`).
- Riding a section (build 11): "Shorten…" in the route panel, a range slider (the profile dims
  the rest), "Use this section": `Route.slice` writes the section as GPX (smoothed elevations
  kept) and installs it like any route, with the same photo list; it goes into the history
  as "Name (km a–b)", the full route stays there. Library previews now follow the stored
  route, so a shortened ride previews only its section.
- Gaps (build 12): the map is created at the first stretch without photos and then stays under
  the photo; the photo fades out over it (700 ms) and back in. A photo that fails to load
  leaves the previous one shown.

## 5h. Riding in the background (build 12)

- `ride/RideService.kt`: a foreground service (type `connectedDevice`, ongoing low-importance
  notification "Riding with …", tap opens the app) plus a partial wake lock (6 h safety
  timeout). It does not own the connection: it keeps the process and CPU alive so the view
  model's Bluetooth session and physics go on with the screen locked or another app in front.
- `MainViewModel` starts it when the connection is connecting, connected or reconnecting, and
  stops it when idle or failed, and in `onCleared` (app closed from recent apps: the ride ends).
- Manifest: FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE (Android 14 also requires a
  Bluetooth runtime permission, which the app has), WAKE_LOCK, POST_NOTIFICATIONS. On Android
  13+ the app asks for notifications once when the bike first connects; if declined, the
  service still runs, only its notification is hidden.

## 5i. Offline photos for favourites (build 13)

- On a favourite with photos: "Keep photos offline (≈ N MB)". The app picks the photo the
  ride would show every ~20 m (`Sequences.framesAlongRoute`, 20 m, repeats skipped), downloads
  each full `sd` photo once (not into the shared cache; 3 at a time) and keeps only the
  forward view (`library/OfflinePhotos.kt`): a 110° × 73° window of a 360° photo towards the
  direction of travel (626 × 417 px, ~50 kB JPEG), or a flat photo whole, at most 1280 px
  wide. Roughly 25–30 MB per 10 km.
- Stored in the ride's folder (`offline/<photo id>.jpg`, index `offline.json` written last, so
  an interrupted save counts as none). `RideLibrary.offlinePhotos` maps the ride's photo list
  to the kept files (`file:` URLs, flat, facing the stored direction); riding or previewing
  from the library uses them when present, otherwise the online photos. The photo loader reads
  `file:` URLs directly. Removing the ride (or "Remove" next to the offline size) deletes them.
- Trade-off: offline photos are cut for a landscape-ish view; on a phone in portrait the ride
  view shows a narrower part of them (more zoomed in) than online 360° photos.

## 5j. KartaView, the second photo source (build 14)

- `imagery/KartaViewProvider.kt` (parsing unit-tested). KartaView (Grab; CC BY-SA 4.0; mostly
  phone photos from car dashboards) is used exactly as the OSM iD editor uses it
  (`modules/services/kartaview.ts` in openstreetmap/iD, fetched from GitHub as the reference):
  `POST <api>/1.0/list/nearby-photos/`, form fields `ipp` (≤ 1000), `page`,
  `bbTopLeft` ("maxLat,minLon"), `bbBottomRight` ("minLat,maxLon"); answer
  `currentPageItems[]` with string fields `id`, `lat`, `lng`, `heading`, `shot_date`
  ("2017-09-24 23:58:07", no zone) or `date_added`, `username`, `name` (storage path),
  `th_name`, `sequence_id`, `sequence_index`. Photo address: `https://kartaview.org/<path>`
  with `kartaview.org/storageN/` rewritten to `storageN.openstreetcam.org/`. Errors can come
  inside an HTTP 200 answer (`status.apiCode` other than "600"); they are reported. The 2.0 API
  needs authentication and is not used. No keyless one-sequence call is relied on: a sequence is
  loaded by paging the area where it was seen (+3 km) and keeping its photos. Ids are prefixed
  "kartaview:" so they never clash with Panoramax ids.
- API address (build 15): `https://kartaview.org/1.0/…` answers HTTP 404 since about October
  2026 (KartaView issue kartaview/openstreetcam.org#407, still open in November 2026). A
  KartaView staff member's fix for iD (openstreetmap/iD pull request 13294, 27 Nov 2026, not
  yet merged then) moves to `https://api.kartaview.org`, same path and fields, reported to
  answer with 1000 photos. The app tries api.kartaview.org first, then kartaview.org,
  remembers the one that answered, and reports the new address's error if both fail. Photo
  addresses are unchanged; iD issue 10927 found that the `lth` thumbnails often 404 while the
  full photos (`name`, which the app uses) load. KartaView's service has been unreliable in
  2025–2026 (several community reports), so it stays a second source.
- Photos (build 16): KartaView's photo storage fails for parts of its collection (KartaView
  issues #398 missing "lth" files, #399 broken storage redirects, #406 "502 Bad Gateway" /
  "BlobNotFound" for photos the website shows; all open, unanswered in Nov 2026). The app
  tries, per photo (`StreetImage.photoUrls`): `storageN.openstreetcam.org/…/proc/…`, the
  website redirect `kartaview.org/storageN/…`, the large thumbnail `…/lth/…`, then `th_name`.
  `PhotoLoader` remembers the error per address (`errorFor`). Before a KartaView sequence is
  previewed or built, three photos spread over it are tried (`checkPhotosArrive`); if none
  loads, a clear error names KartaView's storage and the server's answer. If KartaView stays
  broken, the "Photos from" default could become Panoramax only.
- 360°: KartaView does not flag panoramas; an image from there exactly 2:1 is treated as one
  (`PanoramaCrop.isPanorama`).
- Where it is used: the ride search ("Photos from": Both / Panoramax / KartaView, remembered;
  default Both; each card names its source; a service that fails while the other answers gives
  a note instead of an error), the coverage check (always both, counts per source), sequence
  loading and ride building (by the summary's source; library source "kartaview"), credits.
  The catalogue-length lookup stays Panoramax-only.
- `ImageryProvider` now includes `sequence(id, limit, box)`; `imagery/PhotoSources.kt` maps
  service names to providers; `MainViewModel.searchAll` searches several services over many
  boxes with per-service failure counts.
- Mapilio, examined and NOT used (Nov 2026; the owner asked for it only if its API is open):
  photos are CC BY-SA and its terms explicitly allow OSM use, but the backend is proprietary,
  its terms (mapilio.com/terms, 2023-07-07) allow access only "through the currently available,
  published interfaces" and forbid unapproved data extraction, and they forbid use "in
  connection with real-time navigation or route guidance … synchronized to the position of a
  sensor-enabled device". The endpoints iD uses (`geo.mapilio.com` WMTS vector tiles at
  z ≥ 14, layer `mapilio:map_points` with `id`, `sequence_uuid`, `heading`, `capture_time`,
  `resolution`; `end.mapilio.com/api/sequence-detail?sequence_uuid=…` giving `filename`,
  `uploaded_hash`; photos at `cdn.mapilio.com/im/<hash>/<file>/<1080|2080>`) come from
  Mapilio's own iD integration, not a published API; docs.mapilio.com refused automated
  requests. Implement only with Mapilio's written permission.

## 5k. Ghost rides, personal bests and worlds (build 17)

- A run (`ride/Runs.kt`, unit-tested) starts when a route is ridden from its start (opened,
  restarted, restored at 0, or moved back to 0) and counts moving time only (virtual speed
  > 0.3 m/s), sampling the route distance every 2 s of moving time. Moving elsewhere with
  "Move…" or changing the world mid-ride makes it unofficial. At the finish an official run is
  saved in the ride's library folder (`runs/<start>.json`; the 20 most recent and the best of
  each world are kept) and a note says the time, "New personal best" or the gap to the best.
- Ghost: the fastest finished run in the same world. Its position at the same moving time is
  a pale second marker on the elevation profiles; "Ghost −0:12" (ahead, larch) or "+0:08"
  (behind) compares the times at which both reached the rider's current point. Library cards
  show "Best 42:13 · 3 rides" (Earth).
- Worlds (`sim/World.kt`, unit-tested): Earth; Moon (g 1.62, no air); Mars (g 3.71, air
  density 0.02); Storm (headwind 11 m/s with slow gusts ±45 %). `RiderPhysics` takes gravity
  and headwind. The bike's resistance follows the "effective grade": the grade scaled by
  gravity plus the grade whose climbing force equals the extra wind drag; recomputed every 3 s
  in a storm. Chosen in the route panel ("World"), remembered.

## 5l. Landscapes and famous climbs (build 18)

- The ride view switches between "Photos" and "Landscape" (top right; default: photos when the
  route has photo frames, else the landscape; while it loads, the map shows).
- Terrain: the open Terrain Tiles (Mapzen, AWS Registry of Open Data; no account or key):
  `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png`, height =
  R·256 + G + B/256 − 32768 (decoded unpremultiplied). The route's box plus 3 km, at the most
  detailed zoom ≤ 12 with ≤ 16 tiles, sampled every ~70 m (at most 220 × 220 points) into a
  `scene/Heightmap` and kept as `terrain.bin` in the ride's library folder (offline), else in
  `files/terrain/`. Attribution required (tilezen/joerd docs/attribution.md): short credit in
  the view, full text in the Climbs list and the README.
- Scene (`scene/Landscape.kt`, plain Kotlin): flat-shaded triangles per grid cell, coloured by
  height band (valley / meadow from 900 m / alpine from 1900 m / snow from 2700 m), rock where
  steep, lit from the south-west, ±4 % variation; the road as a 12 m ribbon 2.5 m above the
  ground; low-poly conifers below the tree line (Earth, Storm). Palettes per world (`Palette`):
  Moon grey under a black sky, Mars rust under a butterscotch sky, Storm dark with haze at
  3.2 km.
- Renderer (`scene/Renderer.kt`, plain Kotlin, unit-tested): chase camera 85 m behind and 38 m
  above the rider (never inside a hill), looking 160 m ahead; perspective projection,
  near-plane clipping, frustum and back-face culling, haze with distance; ground drawn farthest
  first, then road, trees and riders (you, and the ghost in pale white) as a second layer, each
  hidden if the terrain blocks the line of sight (10 samples). Output: screen triangles with
  colours. `ui/LandscapeView.kt` draws them ~20 times a second with `Canvas.drawVertices` into a
  software bitmap at 50–70 % resolution (off the main thread; triple-buffered). Heading eased
  over ±60 m of road so hairpins swing the camera smoothly.
- Checked in the sandbox by rendering the same pipeline with java.awt on a synthetic massif
  (harness not in the repository): 1–20 ms per frame on the sandbox's JVM. Not yet seen on a
  device.
- Climbs (`route/Climbs.kt`): Alpe d'Huez, Mont Ventoux (Bédoin), Tourmalet (Luz), Galibier
  (Valloire), Stelvio (Prato), Gotthard (Airolo), Klausen (Linthal). Start and summit
  coordinates are approximate, typed from memory; BRouter (`fastbike` profile,
  `https://brouter.de/brouter?lonlats=…&profile=fastbike&alternativeidx=0&format=gpx`) finds the
  road; if its length differs from the classic figure by more than 25 %, the route panel says
  so. Rides → Climbs → "Ride this climb" keeps it in the library (source "climb").
- Build 19: build 18's climbs failed with URISyntaxException: BRouter's "|" between points is
  illegal in a Java URI, so it is sent as %7C (the server decodes it); the test now parses every
  climb address with java.net.URI. The Rides view buttons (Find, Climbs, Favourites, History)
  scroll sideways on narrow screens instead of squeezing the last one.
- Checked 8 December 2026 against the real BRouter (same URLs as the app) and parsed with the
  app's own `Route.fromGpx`: every climb finds its road, within the 25 % warning by far.
  BRouter km / classic km, climbing m / classic m, bottom → top m: Alpe d'Huez 14.6 / 13.8,
  1136 / 1071, 718 → 1822; Ventoux 21.6 / 21.5, 1597 / 1610, 315 → 1906; Tourmalet 18.3 / 19.0,
  1411 / 1404, 717 → 2116; Galibier 18.0 / 18.1, 1240 / 1245, 1403 → 2642; Stelvio 25.2 / 24.3,
  1855 / 1808, 905 → 2758; Gotthard 13.0 / 12.9, 940 / 930, 1167 → 2107; Klausen 22.6 / 23.0,
  1336 / 1290, 650 → 1980. The tops match the passes' known heights (Klausen's 1948 m pass
  reads ~30 m high in BRouter's elevation data). Which variant of a road BRouter picks (e.g.
  Gotthard's old Tremola or the new road) was not checked on a map.

## 5m. Planned routes, landscape first; street photos off (build 21)

- The owner, 8 December 2026: the street photos (Panoramax, KartaView) have too few good
  pictures; the rendered landscape of the climbs is what works. So the landscape becomes the
  main view, and routes can be planned anywhere.
- Street photos are switched off, not removed: `Features.STREET_PHOTOS = false` hides the photo
  search ("Photos" view), the coverage check in the route panel, offline photos for favourites,
  photo counts on ride cards, and the Photos/Landscape switch in the ride view (always the
  landscape; no photo prefetching). All photo code stays and returns with the switch.
- Rides → **Plan** (the first view): an interactive map (OpenFreeMap). Tap the start, then the
  finish; each further tap goes on from the finish (stops: start green, between yellow, finish
  red; at most 25). "Go to a place" centres the map (Open-Meteo place search). "Roads for":
  Road bike (`fastbike`), Quiet roads (`safety`), Touring (`trekking`). After 1.2 s without a
  new tap BRouter is asked for the road through all points (`route/BRouter.kt`, one request);
  the panel shows km and metres up. "Ride this route" keeps it in the library (source
  "planned", name "Planned route, near <place>, <km> km") and opens it like a climb.
- brouter.de as seen 8 December 2026 (curl): ~100 km routes answer in ~2 s; ~160 km fail with
  HTTP 400 "operation killed by thread-priority-watchdog after 2 seconds"; a point at sea gives
  HTTP 400 "datafile W30_N40.rd5 not found"; after about ten quick requests it answered HTTP 403
  "Please, retry later!". `BRouter.explain` turns these into plain advice; `Http` now keeps the
  start of an error answer's text (`HttpStatusException.body`) and logs it.
- Black renderings (owner, after build 20: "some renderings are all-black or mostly black").
  Not reproduced: the same scene and renderer drawn on the JVM (`LandscapePreview`, below) give
  correct pictures for all seven climbs and Haiger–Herborn, so the cause is on the device.
  Changes, each harmless if it was not the cause: (1) the paint for `drawVertices` is white
  instead of the default black, in case Skia multiplies vertex colours by the paint colour
  when there is no shader (not confirmed: the Skia sources could not be reached; a Robolectric
  native-graphics test could not be downloaded, Maven Central answered 429); (2) an exception
  in a frame used to end the drawing loop for good and leave the black background showing; now
  it is logged (first three) and the next frame is tried; (3) no `drawVertices` call with zero
  vertices; (4) about every 5 s a frame is sampled, and one that is over 60 % black is logged
  ("Frame n: x % black", with triangles, size, position, camera and world) at most once a
  minute. The Moon's sky is near-black by design. Unverified until the owner sends a log.
- Landscape preview without a device: `app/src/test/.../scene/LandscapePreview.kt` (skipped
  unless `OSR_PREVIEW_DIR` is set) loads the climbs from BRouter (or `OSR_PREVIEW_GPX`, a GPX
  path), the terrain from Terrain Tiles, runs `Landscape` and `Renderer`, and writes PNGs with
  `PixelImage` (scan-line fill, PNG reader/writer; the unit-test classpath has no `java.awt`).
  `OSR_PREVIEW_DIR=/tmp/p ./gradlew testReleaseUnitTest --tests '*LandscapePreview*'`.
- Seen in the previews: mountains look good; lowland routes (Haiger–Herborn) are plain green
  hills with random trees, no towns, fields, forests or rivers. Long routes get coarse terrain
  (the grid is at most 220 × 220 points over the route's box: ~70 m for a 15 km box, ~450 m for
  100 km).
- Data checked for the next steps: OpenFreeMap's vector tiles (OpenMapTiles schema, no key; the
  app's map already uses them) carry `landcover` (wood/forest, grass/meadow/grassland/scrub,
  farmland, rock/bare_rock/scree), `landuse` (residential, industrial, …), `water` (lake,
  river, pond), `waterway` (river, stream), `building` (z14), `transportation` (all roads and
  paths) and `mountain_peak`; seen at z13/z14 around Alpe d'Huez, Stelvio, Ventoux and Haiger.
  OpenFreeMap refuses Python's default User-Agent (HTTP 403); curl and the app's own agent work.
  Satellite imagery: not checked yet (the terms pages of EOX Sentinel-2 cloudless, Esri,
  swisstopo, IGN and basemap.at could not be reached from the session).

## 5n. OpenStreetMap in the landscape (build 22)

- Source: OpenFreeMap's vector tiles (OpenMapTiles schema, no account or key; the app's maps
  already use them). The tile address comes from the TileJSON `https://tiles.openfreemap.org/planet`
  (its `tiles` entry names the data version, e.g. `…/planet/20261122_124456_pt/{z}/{x}/{y}.pbf`).
  Tiles arrive gzip-compressed (`Content-Encoding: gzip`): Android's client unpacks them, plain
  Java does not; `VectorTile.decode` handles both. Checked against the Python reference decoder
  (mapbox-vector-tile) on a real z14 tile: same layers, feature counts, point counts and classes.
- Which tiles (`OsmTiles.plan`): area tiles over the terrain box at the most detailed zoom ≤ 13
  with ≤ 36 tiles; detail tiles at zoom 14 within 700 m of the route, at most 100 (else none).
  Haiger–Herborn: 25 + 23 tiles; Alpe d'Huez: 12 + 9.
- What is read: `landcover` (wood → forest; grass; farmland; rock, scree; ice; sand; wetland),
  `landuse` (residential and similar → town; commercial, retail, industrial, railway →
  industry; quarry → rock), `water` (not swimming pools), `waterway` (river and canal from area
  tiles, streams from detail tiles), `transportation` (motorway/trunk/primary, secondary/
  tertiary, minor/service, track, rail; no paths, no tunnels; from detail tiles when there are
  any, else only the bigger roads from area tiles), `building` (outer rings only;
  `render_height`, default 8 m; OpenMapTiles merges a tile's buildings into one multipolygon).
  Kept with the ride as `map.bin` (library folder, else `files/map/<key>.bin`); not kept when a
  tile failed, so the next ride tries again. Without the map (offline, failure) the landscape
  is built as before.
- Landscape (`Landscape(map, route, palette, features)`): each terrain cell takes the cover of
  the highest-priority area over its centre (`Cover.priority`: water > ice > town > industry >
  forest > rock > scree > sand > wetland > farmland > grass); unmapped cells and grass keep the
  height bands. Farmland is a patchwork of four field colours in 3 × 3-cell blocks. Roads,
  railways and rivers are ribbons (resampled every 25 m, 0.8–1.2 m above the ground, widths in
  `LineKind`; at most 60 000 triangles, the most important kinds first); the route ribbon
  stays on top (2.5 m, depth bias 6 m). Buildings within 900 m of the route (nearest 2500) are
  blocks: walls lit by their facing, flat roofs in three colours. Trees: three per forest cell,
  a few in grass, fields and towns, some leafy in the valleys; at most 60 000. The Moon and
  Mars ignore the map; Storm uses darker map colours.
- Renderer: ribbons within 3 km (one visibility test per pair of triangles), buildings within
  2.5 km, each tested once at its roof's centre.
- Seen in the JVM previews (`LandscapePreview`, which now loads the map through the same
  `OsmTiles` code): Haiger–Herborn shows Haiger's houses, the A45 junction, the railway, the
  forested hills and a lake; Alpe d'Huez shows Le Bourg-d'Oisans and the Romanche, forest and
  meadows on the hairpins, and the resort at the top.
- Cost (projection only, JVM on the sandbox, 960 × 540, mean of 40 frames along the route):
  Haiger–Herborn 2.5 ms without the map, 6.1 ms with it (about 6 000 vs 14 700 triangles drawn);
  Alpe d'Huez 3.1 ms. The phone also draws the triangles; the ride view now logs its frame time
  every ~30 s ("x ms a frame (aim: under 50)"). If the tablet is too slow, build 23 (OpenGL ES)
  is the answer.

## 6. Code map

```
app/src/main/java/org/openscenicride/app/
  MainActivity.kt              Compose entry point
  Features.kt                  Feature switches (STREET_PHOTOS off since build 21)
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
  route/
    Gpx.kt                     GPX 1.0/1.1 reader (SAX: runs on Android and in JVM tests)
    Route.kt                   Distance, smoothed elevation and grade, position and heading
                               along the route (unit-tested)
  imagery/
    StreetImage.kt             Photo model, GeoBox, ImageryProvider interface
    PanoramaxProvider.kt       Panoramax search by area and by sequence, parsing (unit-tested)
    KartaViewProvider.kt       KartaView search by area, sequences by paging (unit-tested)
    PhotoSources.kt            Which services a search uses; provider by service name
    PhotoCoverage.kt           Search boxes along a route, coverage analysis, cache file
    Sequences.kt               Photo rides: discovery grid, ordering, ride path (unit-tested)
  geo/OpenMeteo.kt             Place search and elevations (unit-tested parsing)
  library/RideLibrary.kt       Ride history and favourites as files, offline photo storage
                               (unit-tested)
  library/OfflinePhotos.kt     Cuts and encodes the forward view of a photo for offline use
  ride/RideService.kt          Foreground service and wake lock for riding in the background
  ride/Runs.kt                 Runs, run recorder, time formatting (unit-tested)
  sim/World.kt                 Earth, Moon, Mars, Storm: physics and effective grade (tested)
  scene/Heightmap.kt           Terrain grid, terrain-tile decoding and tile maths (tested)
  scene/Landscape.kt           Triangles, colours, light, road, map cover, ribbons, buildings, trees; palettes
  scene/Renderer.kt            Camera, projection, clipping, culling, haze, sorting (tested)
  scene/TerrainTiles.kt        Terrain tile address and required attribution
  scene/VectorTile.kt          Mapbox Vector Tile (protobuf) decoder, gzip-aware (tested)
  scene/OsmTiles.kt            OpenFreeMap tiles: which to load, OpenMapTiles classes → features (tested)
  scene/MapFeatures.kt         Areas (Cover), lines (LineKind), buildings; saved as map.bin (tested)
  route/Climbs.kt              Famous climbs and their BRouter requests
  route/BRouter.kt             BRouter addresses (points, profile) and its error texts (tested)
  ui/LandscapeView.kt          Draws the rendered scene ~20 times a second
  route/GpxWriter.kt           Writes the GPX of a photo ride
  util/Json.kt, util/Http.kt   Small JSON reader/writer (unit-tested); HTTPS GET
  log/                         AppLog (in-app log), LogExport (share file / copy)
  imagery/PhotoLoader.kt       Photo download, memory and disk cache
  imagery/RideFrames.kt        Ride view: photo per position, zoom stretch (unit-tested)
  imagery/PanoramaCrop.kt      Which part of a photo to show (unit-tested)
  ui/                          MainViewModel, AppRoot, BikeScreens, RouteViews (route panel,
                               map, elevation profile, photo coverage), RidesScreen (search,
                               library, preview), RideScreen (ride view), PhotoView, RouteMap,
                               LogScreen, theme/
samples/
  test-hills.gpx               Synthetic 8 km course with known grades (not a real road; it
                               starts at 0° N 0° E), used by RouteTest and for bike tests
  make_test_hills.py           Generates it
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

1. **Bike link (v0.1).** Connect, live data, resistance buttons, hand-set grade with physics
   and auto resistance, log sharing, CI. *Done and tested (build 1).*
2. **Route player core (v0.2).** Console power, auto-reconnect, GPX import (also from other
   apps), resampled and smoothed route model, elevation profile, resistance from the grade.
   *Done and tested (builds 2–3).*
3. **Street-level photos and rides (v0.3, current).** *Done and tested:* `ImageryProvider`,
   Panoramax coverage check and photo rides, preview slideshow, maps (MapLibre, OpenFreeMap),
   ride view, ride library, riding a section, background riding, offline favourites
   (builds 4–13). *Done, half working:* KartaView as a second source (builds 14–16; search
   works, photos do not load). *Done, pending test:* ghost rides, personal bests, worlds
   (build 17); 3D landscape and famous climbs (builds 18–19).
   *Next candidates:* landscape camera choices; real forests, lakes and rivers from
   OpenStreetMap; target-power workouts; splitting `ui/MainViewModel.kt`.
4. **Route planning.** Tap waypoints on the map; BRouter routing with bike profiles and
   elevation; show photo coverage along candidate routes (quality over coverage). BRouter is
   already used for the climbs (5l).
5. **Rides and polish.** Recording and export (FIT/GPX), heart-rate strap, settings (rider
   weight etc.), power calibration, workouts, general polish.

## 8. Open questions

- Answered: the EB 900 has only the Domyos service (FTMS advertised, not offered); 15 levels;
  resistance commands work within ~1.5 s; the console has no watt display; hand-grip heart rate
  arrives in byte 18; the console shows a Bluetooth "B" while connected.
- KartaView (section 5j): the search at `api.kartaview.org` works, the photos do not load
  (KartaView's storage; their issues #398, #399, #406). If it stays broken, make "Photos from"
  default to Panoramax. Other photo sources: Mapillary needs a developer token (owner
  declined); Mapilio only with its written permission; Wikimedia Commons has geotagged photos
  but no sequences.
- Builds 17–19 on the bike: does the landscape run smoothly on the S24+ and the older tablet
  (`ui/LandscapeView.kt`: 50–70 % resolution, ~20 frames a second, `Canvas.drawVertices`)?
- Tablet and Android 8–12 behaviour has never been tested on a device.
- What puts the console into its start state (byte 22 = `06`), and does it leave it by itself
  when pedalling resumes? Build 3 logs both transitions.
- Does a short stop still lose the resistance with build 3 (it should be restored within ~4 s)?
- How quickly does the automatic reconnect catch the console after it wakes?
- How realistic is the console's power (a power-meter comparison would settle it)?
- How do real GPX files from planners and recorded rides feel with the current smoothing?

## 9. Signing

The development key in `app/signing/dev.keystore` is public (it is in the repository), so anyone
could sign an APK that Android would accept as an update to this app. That is fine for personal
use. Before distributing the app publicly, create a private key, store it as a GitHub Actions
secret, and change `app/build.gradle.kts` to read it from there. Changing the key means
uninstalling the old app once.

## 10. Test checklist (v0.4, build 22: OpenStreetMap in the landscape)

1. Ride a climb or a planned route through a village: "Loading the map… n of m", then forests
   (dark green with trees), fields, lakes and rivers, roads and railways, and houses.
2. Ride it again (or offline): the map comes from the ride's folder without loading.
3. Moon and Mars: no map (as before); Storm: the map in darker colours.
4. Smoothness on the phone and the tablet: share a log after a few minutes of riding; look for
   "ms a frame" lines.
5. Credits: the ride view shows "Map: OpenFreeMap, © OpenMapTiles, © OpenStreetMap contributors".

## 10a. Checklist build 21 (planned routes, landscape only)

1. Rides opens on **Plan**. "Go to a place" (e.g. Herborn) centres the map.
2. Tap a start and a finish: after a moment "x km · y m up" and the road on the map; tap a third
   point: the route goes on from the old finish. Undo and Clear work; the road types change the
   route.
3. "Ride this route": the Bike tab shows it; the ride view shows the landscape (no Photos
   switch). It appears under History as "Planned route, near …".
4. A very long route (> 100 km) or a point at sea gives a plain error, not a crash.
5. The black renderings: if they come back, share the log (look for "% black" and "Could not
   draw a frame") and a screenshot, and say which world was chosen.
6. No photo features visible: no Photos view, no "Check street photos", no "Keep photos offline".

## 10a. Checklist build 18 (landscapes and climbs)

1. Rides → Climbs → "Ride this climb" (e.g. Alpe d'Huez): the route appears on the Bike tab
   with its length and climbing; a note if BRouter's road differs a lot.
2. "Start ride view": "Loading the terrain… n of m", then the polygon landscape follows you up
   the hairpins; "Photos"/"Landscape" switches (top right).
3. Worlds in the landscape: Moon (grey, black sky), Mars (rust), Storm (dark, hazy).
4. Ghost: ride a climb twice; the pale marker races you in the landscape.
5. Smoothness on the phone and the older tablet; send a log (frame sizes and terrain heights
   are logged).

## 10a. Checklist build 17 (ghosts, bests, worlds)

1. Ride a short route from its start to the finish: a note gives the time; the library card
   shows "Best … · 1 ride".
2. Ride it again: "Ghost +/−" in the ride view and route panel, a pale ghost marker on the
   profile; at the finish "New personal best" or the gap.
3. World → Moon: climbs feel easy, the virtual speed is high; Storm: resistance rises and
   varies on the flat. Times are kept per world.

## 10a. Earlier checklist (v0.3, builds 15 and 16: KartaView)

0. Build 16: preview a KartaView sequence. Either photos show, or a message says KartaView did
   not deliver them, with the server's answer; send the log either way.

1. Rides → Find, "Photos from: Both": cards say "Panoramax" or "KartaView". Try "KartaView"
   alone near Haiger and near a city you know has KartaView photos.
2. Preview and ride a KartaView sequence: photos load (from storageN.openstreetcam.org), face
   forward, credit says KartaView.
3. Route panel → "Check street photos": the summary lists counts per source.
4. If KartaView fails, a note says so while Panoramax results still show. Send the log.

## 10a. Earlier checklist (v0.3, builds 12 and 13, done)

1. Rides → Find → "Longest first": cards in descending order of the length they show.
2. Connect the bike and start a ride; a "Riding with …" notification appears (on Android 13+
   after allowing notifications). Switch to another app or lock the screen for a minute while
   pedalling: on return, the distance has kept counting.
3. Ride view on a route with gaps: the photo fades into the map and back, without flicker.
4. Favourites: "Keep photos offline" on a favourite; afterwards, with flight mode on, the
   favourite's preview and ride view still show photos.
5. Send a log.

## 10a. Earlier checklist (v0.3, build 11, done)

1. Rides → Find: lengths "about … here" should now be close to "… to ride" after a preview;
   some show an exact length straight away (sequences entirely inside the area).
2. Stars: large ☆/★ on search results, library cards and in the preview.
3. Bike tab → route panel → "Shorten…": pick a section, "Use this section". The route becomes
   that section; History has both.
4. Ride view: photos zoom gently forward and fade into the next; "Move…" jumps elsewhere.
5. Send a log.

## 10a. Earlier checklist (v0.3, builds 9 and 10, done)

1. Rides → Find near Haiger with 20 km: no "150 km" MapComplete entry (a note says collections
   were left out); "Nearest first" orders by distance; the radius buttons stay on one line.
2. ☆ Favourite on a search result (or in its preview) saves it: it appears under Favourites
   without becoming the current route.
3. Ride a photo sequence, connect the bike, tap "Start ride view" in the route panel. The photo
   fills the screen and moves on as you pedal; figures in the corners; back closes it.
4. A GPX route with few photos: the map shows on stretches without photos.
5. Send a log.

## 10a. Earlier checklist (v0.3, build 8: back button, road filter, radius, library)

1. Back button: in a preview it closes the preview; on the Rides or Log tab it goes to the Bike
   tab; on the Bike tab it leaves the app.
2. Rides → Find: pick a radius and a road filter, search. Cards show "by car, ~60 km/h" and the
   like; the filter hides fast roads or keeps bike and foot only. Changing the filter needs no
   new search.
3. Ride a sequence, then open History: it is there; Preview and Ride work without downloads
   (photos come from the cache); ☆ makes it a favourite; Remove and Clear history work.
4. Open a GPX file, run "Check street photos", then preview it from History: photos along it.
5. Send a log.

## 10a. Earlier checklist (v0.3, build 7: tablets, older Android, lengths, slider)

1. Phone, Rides tab: search a place. Lengths show "about …" first; some may turn into exact
   lengths within seconds (if the catalogue provides them). Open a preview: the title then says
   "… km to ride", the real length of the stretch.
2. In the preview, drag the slider: the position and the map dot follow the finger; the photo
   changes when you pause or let go, and matches the position.
3. Tablet: install the same APK. On Android 11 or older, the app asks for location (needed for
   Bluetooth scanning there) and Location must be on. Connect the bike, ride a little.
4. Tablet in landscape: the live screen shows two columns; the Rides list is centred; the
   preview shows the photo left and controls and map right.
5. Send a log ("Share log") from each device; mention the tablet's model and Android version.

## 10a. Earlier checklist (v0.3, build 6: preview and maps, done)

Preview a sequence (photos face forward, Play, map), Ride this, map in the route panel.

## 10a. Earlier checklist (v0.3, build 5: photo rides, done)

Search the Rides tab near a place; "Ride this" on a long sequence; send the log.

## 10a. Earlier checklist (v0.3, coverage check, done)

1. Open `samples/haiger-herborn.gpx`, tap "Check street photos (Panoramax)", send the log.

## 10a. Earlier checklist (v0.2, build 3)

1. Install the APK from the "latest" release (it installs over the previous build).
2. Connect as before (protocol: Automatic).
3. Short stop: with the resistance above 1, stop pedalling for 5–10 s, then pedal again. The
   resistance should come back within a few seconds, with no beeping.
4. Long stop: stop until the console switches off (~15 s). The live screen should stay, with a
   notice, and the console should go quiet (no beeping, no resets). Pedal again: the app should
   reconnect by itself and restore the resistance.
5. Download the sample course on the phone: open
   <https://github.com/hofheinz/OpenScenicRide/blob/main/samples/test-hills.gpx> and tap the
   "Download raw file" button. Then Bike tab → "Open GPX file" → pick `test-hills.gpx` from
   Downloads. It should show "Test hills (synthetic)", 8.0 km, about 120 m of climbing.
6. Switch on "Change resistance with the grade" and ride: the marker moves along the profile,
   the grade follows the route, the resistance follows the grade. With the flat-road level at
   5, the course should give: 0–1 km flat, level 5; 1–2 km 3 %, level 8; 2–2.5 km 6 %,
   level 11; 2.5–3 km 9 %, level 14; 3–3.5 km flat, level 5; 3.5–5 km −5 %, level 1;
   5–7 km waves of about ±3 %, levels 2–8; 7–8 km flat, level 5. Grade changes are smoothed
   over about ±60 m, so each change starts a little before the boundary. Then try a real
   GPX (komoot, gpx.studio, brouter.de/brouter-web).
7. Close and reopen the app: the route and progress should still be there.
8. Open a GPX file from the file manager (or share one from another app): the app should open
   it as the current route.
9. Log tab → Share log (the whole log, not just the recent part) and send it to Claude,
   together with the GPX file if anything looked wrong with the route.

## 11. Working on the code with Claude

- Since 8 December 2026: Claude Code cloud sessions on the personal environment
  "OpenScenicRide", which allows the Android SDK download (`dl.google.com`) and the app's
  services (Panoramax, BRouter, Open-Meteo, KartaView, OpenFreeMap; Terrain Tiles on S3 and
  Google's Maven repository were reachable already). Claude installs the SDK (command-line
  tools, `platforms;android-35`, `build-tools;34.0.0`) to `/opt/android-sdk`, writes
  `local.properties` (git-ignored), and runs `./gradlew assembleRelease testReleaseUnitTest`
  before every push. It calls the real services to check their answers.
- GitHub access comes from the owner's connected GitHub account and the Claude GitHub App; no
  tokens are handed over. The owner allowed pushing to `main` directly; CI then builds the APK
  as before. Claude can read CI runs through the GitHub API.
- Earlier (chats, builds 1–19): no Android SDK and no Gradle; the code was type-checked against
  `android.jar`, the MapLibre AAR and hand-written stubs, and CI was the first real build.
  Patches were pushed with a short-lived fine-grained token per chat.
