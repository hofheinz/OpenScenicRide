# Sample routes

| File | What it is |
|---|---|
| `test-hills.gpx` | Synthetic 8 km course with known grades (flat, 3 %, 6 %, 9 %, flat, −5 %, rolling ±3 %, flat), made by `make_test_hills.py`. Not a real road: it starts at 0° N 0° E. Used by the unit tests and for checking that the resistance follows the route. |
| `haiger-herborn.gpx` | A real, mostly flat 14.6 km ride along the Dill valley in Hesse, Germany: Haiger station → Dillenburg → Herborn station, 55 m of climbing, a few short ramps up to ~9 %. Planned with BRouter-Web (trekking profile). |

## Licences and credits

`haiger-herborn.gpx` was produced by [BRouter](https://brouter.de/) from
[OpenStreetMap](https://www.openstreetmap.org/copyright) data, © OpenStreetMap contributors,
available under the Open Database License (ODbL). Its elevations come from BRouter's elevation
data (derived from SRTM). `test-hills.gpx` and its generator are part of this project (GPL-3.0).
