// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.route

import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import javax.xml.parsers.SAXParserFactory

/** One point of a track or route as read from a file. Elevation is metres above sea level. */
data class GeoPoint(val lat: Double, val lon: Double, val ele: Double? = null)

class GpxException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads GPX 1.0 and 1.1 files. Takes the track (all segments joined) when there is one and the
 * route points otherwise; waypoints are ignored. Uses SAX, which Android and the JVM both have,
 * so the same code runs in the app and in unit tests.
 */
object Gpx {

    data class Parsed(val name: String?, val points: List<GeoPoint>)

    fun parse(input: InputStream): Parsed {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        // A GPX file has no business loading other files; switch that off where supported.
        for (feature in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
        )) {
            runCatching { factory.setFeature(feature.first, feature.second) }
        }
        val handler = Handler()
        try {
            factory.newSAXParser().parse(input, handler)
        } catch (e: SAXException) {
            throw GpxException("This is not a readable GPX file (${e.message})", e)
        }
        val points = handler.track.ifEmpty { handler.route }
        if (points.size < 2) throw GpxException("The file contains no track or route with at least two points")
        return Parsed(handler.name?.takeIf { it.isNotBlank() }, points)
    }

    private class Handler : DefaultHandler() {
        val track = ArrayList<GeoPoint>()
        val route = ArrayList<GeoPoint>()
        var name: String? = null

        private val path = ArrayList<String>()
        private val text = StringBuilder()
        private var lat = Double.NaN
        private var lon = Double.NaN
        private var ele: Double? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val element = local(localName, qName)
            path.add(element)
            text.setLength(0)
            if (element == "trkpt" || element == "rtept") {
                lat = attribute(attributes, "lat")
                lon = attribute(attributes, "lon")
                ele = null
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val element = local(localName, qName)
            val parent = path.getOrNull(path.size - 2)
            when (element) {
                "ele" -> if (parent == "trkpt" || parent == "rtept") ele = text.toString().trim().toDoubleOrNull()
                "name" -> if (name == null && parent in NAME_PARENTS) name = text.toString().trim()
                "trkpt", "rtept" -> {
                    if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                        val p = GeoPoint(lat, lon, ele?.takeIf { it.isFinite() })
                        if (element == "trkpt") track.add(p) else route.add(p)
                    }
                }
            }
            if (path.isNotEmpty()) path.removeAt(path.size - 1)
            text.setLength(0)
        }

        private fun local(localName: String?, qName: String?): String =
            localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')

        private fun attribute(attributes: Attributes, name: String): Double =
            (attributes.getValue(name) ?: attributes.getValue("", name))?.trim()?.toDoubleOrNull() ?: Double.NaN

        companion object {
            // GPX 1.1 keeps the file name in <metadata>, GPX 1.0 directly under <gpx>.
            private val NAME_PARENTS = setOf("metadata", "gpx", "trk", "rte")
        }
    }
}
