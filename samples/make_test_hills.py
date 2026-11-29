#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Builds test-hills.gpx: a synthetic 8 km course with known grades at known distances.

It is not a real road. It starts at "Null Island" (0° N, 0° E, in the Gulf of Guinea) so that
nobody mistakes it for one, and so that maps and photo sources show nothing there.
Run: python3 samples/make_test_hills.py > samples/test-hills.gpx
"""
import math

STEP_M = 10.0
START_ELE_M = 450.0
LENGTH_M = 8000.0
M_PER_DEG = 111_195.0  # metres per degree of latitude (mean Earth radius)

# (from metre, to metre, grade in percent or "rolling")
SEGMENTS = [
    (0, 1000, 0.0),        # warm-up, flat
    (1000, 2000, 3.0),     # steady climb
    (2000, 2500, 6.0),     # steeper
    (2500, 3000, 9.0),     # steep finish to the top
    (3000, 3500, 0.0),     # flat summit
    (3500, 5000, -5.0),    # descent
    (5000, 7000, "rolling"),  # ±3 % waves, 500 m long
    (7000, 8000, 0.0),     # flat run-in
]


def grade_at(d):
    for start, end, grade in SEGMENTS:
        if start <= d < end:
            if grade == "rolling":
                return 3.0 * math.sin(2 * math.pi * (d - start) / 500.0)
            return grade
    return 0.0


def main():
    lat, lon, ele = 0.0, 0.0, START_ELE_M
    points = [(lat, lon, ele)]
    d = 0.0
    while d < LENGTH_M - 1e-9:
        mid = d + STEP_M / 2
        # A gentle S-bend, so the heading changes along the way.
        heading = math.radians(60.0 * math.sin(2 * math.pi * mid / LENGTH_M))
        lat += STEP_M * math.cos(heading) / M_PER_DEG
        lon += STEP_M * math.sin(heading) / (M_PER_DEG * math.cos(math.radians(lat)))
        ele += STEP_M * grade_at(mid) / 100.0
        d += STEP_M
        points.append((lat, lon, ele))

    out = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<gpx version="1.1" creator="OpenScenicRide samples/make_test_hills.py" '
        'xmlns="http://www.topografix.com/GPX/1/1">',
        "  <metadata>",
        "    <name>Test hills (synthetic)</name>",
        "    <desc>Not a real road. 0-1 km flat, 1-2 km 3 %, 2-2.5 km 6 %, 2.5-3 km 9 %, "
        "3-3.5 km flat, 3.5-5 km -5 %, 5-7 km rolling +-3 % (500 m waves), 7-8 km flat.</desc>",
        "  </metadata>",
        "  <trk>",
        "    <name>Test hills (synthetic)</name>",
        "    <trkseg>",
    ]
    for lat, lon, ele in points:
        out.append(f'      <trkpt lat="{lat:.7f}" lon="{lon:.7f}"><ele>{ele:.1f}</ele></trkpt>')
    out += ["    </trkseg>", "  </trk>", "</gpx>"]
    print("\n".join(out))


if __name__ == "__main__":
    main()
