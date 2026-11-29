# OpenScenicRide

An open-source Android app for riding scenic routes on an indoor exercise bike. It talks to the
bike directly over Bluetooth (no bridge app), turns your effort into a virtual road speed, and
moves you along a route with street-level photos from open sources such as Panoramax and
Mapillary, while the bike's resistance follows the climbs and descents.

**Status: milestone 2 of 5 under way (v0.2).** The app connects to the bike, shows live data
(including the console's own power figure), changes resistance, reconnects by itself when the
console falls asleep, and rides GPX routes: the route's grade sets the resistance and an
elevation profile shows where you are. Maps and street-level photos come next. See
[docs/HANDOFF.md](docs/HANDOFF.md) for the full plan, decisions and protocol notes.

Built and tested against a Decathlon Domyos EB 900 and a Samsung Galaxy S24+. Bikes that speak
the standard FTMS protocol should work too.

## Install on your phone

1. Open this repository's **Releases** page on the phone and open the release called
   "Latest build".
2. Download `OpenScenicRide.apk` and open it. Allow your browser or file manager to install
   unknown apps when Android asks.
3. On Samsung phones, if the installation is blocked, switch off **Auto Blocker** for a moment
   (Settings → Security and privacy → Auto Blocker) and switch it back on afterwards.
4. Every new build installs over the previous one; your settings are kept.

## Build it yourself

Every push to `main` builds the APK on GitHub Actions and replaces the "Latest build" release.
To build locally, open the project in Android Studio, or run:

```
./gradlew assembleRelease
```

The APK ends up in `app/build/outputs/apk/release/`. Unit tests run with
`./gradlew testReleaseUnitTest`.

## Sample route

[`samples/test-hills.gpx`](samples/test-hills.gpx) is a synthetic 8 km course with known grades
(flat, 3 %, 6 %, 9 %, flat, −5 %, rolling ±3 %, flat) for checking that the resistance follows
the route. It is not a real road. On the phone, open it on GitHub, tap "Download raw file", and
open it in the app with "Open GPX file".

## Reporting problems

Open the **Log** tab in the app and tap **Share log**. The log lists the bike's Bluetooth
services, every command sent and the bike's answers, which is usually enough to see what went
wrong.

## License and credits

GNU General Public License v3.0 (see [LICENSE](LICENSE)).

The Domyos protocol handling is ported from [QZ (qdomyos-zwift)](https://github.com/cagnulein/qdomyos-zwift)
by Roberto Viola and contributors, also GPL-3.0. Thank you.
