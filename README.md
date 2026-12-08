# OpenScenicRide

An open-source Android app for riding scenic routes on an indoor exercise bike. It talks to the
bike directly over Bluetooth (no bridge app), turns your effort into a virtual road speed, and
moves you through a 3D landscape of the route, built from open elevation and OpenStreetMap
data, while the bike's resistance follows the climbs and descents.

**Status (v0.4):** the app connects to the bike, shows live data (including the console's own
power figure), changes resistance, and reconnects by itself when the console falls asleep. Plan
a route by tapping start and finish on the map, ride a famous climb, or open a GPX file; the
ride is shown as a landscape, with ghost rides, personal bests and other worlds. (Street photos
from Panoramax and KartaView were tried and are switched off for now.) See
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

Landscapes and climbs (since build 18): roads © OpenStreetMap contributors (ODbL), routed by
[BRouter](https://brouter.de/). Forests, fields, water, roads and buildings in the landscape
(since build 22) from [OpenFreeMap](https://openfreemap.org/)'s vector tiles: © OpenMapTiles,
© OpenStreetMap contributors (ODbL). Terrain from the open
[Terrain Tiles](https://registry.opendata.aws/terrain-tiles/) (Mapzen, AWS Open Data), which
require this attribution: ArcticDEM terrain data DEM(s) were created from DigitalGlobe, Inc.,
imagery and funded under National Science Foundation awards 1043681, 1559691, and 1542736;
Australia terrain data © Commonwealth of Australia (Geoscience Australia) 2017; Austria terrain
data © offene Daten Österreichs – Digitales Geländemodell (DGM) Österreich; Canada terrain data
contains information licensed under the Open Government Licence – Canada; Europe terrain data
produced using Copernicus data and information funded by the European Union - EU-DEM layers;
Global ETOPO1 terrain data U.S. National Oceanic and Atmospheric Administration; Mexico terrain
data source: INEGI, Continental relief, 2016; New Zealand terrain data Copyright 2011 Crown
copyright (c) Land Information New Zealand and the New Zealand Government (All rights
reserved); Norway terrain data © Kartverket; United Kingdom terrain data © Environment Agency
copyright and/or database right 2015. All rights reserved; United States 3DEP (formerly NED)
and global GMTED2010 and SRTM terrain data courtesy of the U.S. Geological Survey.
