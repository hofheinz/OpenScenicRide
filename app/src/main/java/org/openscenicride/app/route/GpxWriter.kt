// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import java.util.Locale

/** Writes a single-track GPX 1.1 file, for routes the app builds itself. */
object GpxWriter {
    fun write(name: String, description: String?, points: List<GeoPoint>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"OpenScenicRide\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("  <metadata>\n    <name>").append(escape(name)).append("</name>\n")
        if (description != null) append("    <desc>").append(escape(description)).append("</desc>\n")
        append("  </metadata>\n  <trk>\n    <name>").append(escape(name)).append("</name>\n    <trkseg>\n")
        for (p in points) {
            append(String.format(Locale.US, "      <trkpt lat=\"%.7f\" lon=\"%.7f\">", p.lat, p.lon))
            if (p.ele != null) append(String.format(Locale.US, "<ele>%.1f</ele>", p.ele))
            append("</trkpt>\n")
        }
        append("    </trkseg>\n  </trk>\n</gpx>\n")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
