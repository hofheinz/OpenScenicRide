// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.scene

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Ground cover of an area, from OpenStreetMap; [priority] decides where areas overlap. */
enum class Cover(val priority: Int) {
    GRASS(1), FARMLAND(2), WETLAND(3), SAND(4), SCREE(5), ROCK(6), FOREST(7), INDUSTRY(8), TOWN(9), ICE(10), WATER(11),
}

/** Kinds of lines drawn over the ground, with their width in metres. */
enum class LineKind(val widthM: Float, val water: Boolean = false) {
    MAJOR_ROAD(10f), ROAD(7f), MINOR_ROAD(5f), TRACK(3f), RAIL(4f), RIVER(14f, water = true), STREAM(3f, water = true),
}

/**
 * What the landscape shows of OpenStreetMap around a route: areas (forest, fields, water,
 * towns…), lines (roads, railways, rivers) and buildings. Coordinates are flat arrays of
 * longitude, latitude pairs. Kept with a ride (see [write]) so it also works offline.
 */
class MapFeatures(val areas: List<Area>, val lines: List<Line>, val buildings: List<Building>) {
    /** An area: rings (outer and holes, fill even-odd), each lon, lat, lon, lat, …. */
    class Area(val cover: Cover, val rings: List<DoubleArray>)
    class Line(val kind: LineKind, val points: DoubleArray)
    class Building(val ring: DoubleArray, val heightM: Float, val minHeightM: Float)

    val isEmpty: Boolean get() = areas.isEmpty() && lines.isEmpty() && buildings.isEmpty()

    fun write(out: OutputStream) {
        val d = DataOutputStream(out.buffered())
        d.writeInt(MAGIC)
        fun coords(a: DoubleArray) { d.writeInt(a.size); for (v in a) d.writeFloat(v.toFloat()) }
        d.writeInt(areas.size)
        for (a in areas) { d.writeByte(a.cover.ordinal); d.writeInt(a.rings.size); a.rings.forEach(::coords) }
        d.writeInt(lines.size)
        for (l in lines) { d.writeByte(l.kind.ordinal); coords(l.points) }
        d.writeInt(buildings.size)
        for (b in buildings) { coords(b.ring); d.writeFloat(b.heightM); d.writeFloat(b.minHeightM) }
        d.flush()
    }

    companion object {
        private const val MAGIC = 0x4F53524D // "OSRM"
        val EMPTY = MapFeatures(emptyList(), emptyList(), emptyList())

        fun read(input: InputStream): MapFeatures {
            val d = DataInputStream(input.buffered())
            require(d.readInt() == MAGIC) { "not a map features file" }
            fun coords(): DoubleArray {
                val n = d.readInt()
                require(n in 0..10_000_000)
                return DoubleArray(n) { d.readFloat().toDouble() }
            }
            val areas = List(d.readInt()) { Area(Cover.entries[d.readByte().toInt()], List(d.readInt()) { coords() }) }
            val lines = List(d.readInt()) { Line(LineKind.entries[d.readByte().toInt()], coords()) }
            val buildings = List(d.readInt()) { Building(coords(), d.readFloat(), d.readFloat()) }
            return MapFeatures(areas, lines, buildings)
        }
    }
}
