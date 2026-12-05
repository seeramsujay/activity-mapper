package org.opensource.turnback.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** Web Mercator (slippy map) math. "World pixels" are at 256 px per tile at the given zoom. */
object TileMath {
    const val TILE_SIZE = 256
    private const val MAX_LAT = 85.05112878

    fun worldSize(zoom: Double): Double = TILE_SIZE * Math.pow(2.0, zoom)

    fun lngToX(lng: Double, zoom: Double): Double = (lng + 180.0) / 360.0 * worldSize(zoom)

    fun latToY(lat: Double, zoom: Double): Double {
        val clamped = lat.coerceIn(-MAX_LAT, MAX_LAT)
        val rad = clamped * PI / 180.0
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * worldSize(zoom)
    }

    fun xToLng(x: Double, zoom: Double): Double = x / worldSize(zoom) * 360.0 - 180.0

    fun yToLat(y: Double, zoom: Double): Double {
        val n = PI - 2.0 * PI * y / worldSize(zoom)
        return atan(sinh(n)) * 180.0 / PI
    }

    /** Tile index containing a coordinate at an integer zoom. */
    fun tileX(lng: Double, z: Int): Int = floor(lngToX(lng, z.toDouble()) / TILE_SIZE).toInt().coerceIn(0, (1 shl z) - 1)

    fun tileY(lat: Double, z: Int): Int = floor(latToY(lat, z.toDouble()) / TILE_SIZE).toInt().coerceIn(0, (1 shl z) - 1)

    /**
     * Tile columns covering longitudes [west] eastward to [east] at zoom [z]. Either edge may lie
     * outside [-180, 180] (a box around a centre near the antimeridian): columns past the edge
     * wrap to the other side of the world instead of being clamped away. A span of 360 degrees
     * or more covers every column. An edge exactly on a tile boundary does not pull in the next tile.
     */
    fun tileXs(west: Double, east: Double, z: Int): List<Int> {
        val n = 1 shl z
        if (east - west >= 360.0) return (0 until n).toList()
        val x0 = floor((west + 180.0) / 360.0 * n).toInt()
        val x1 = maxOf(x0, ceil((east + 180.0) / 360.0 * n).toInt() - 1)
        return (x0..x1).map { Math.floorMod(it, n) }.distinct()
    }

    /**
     * All tiles covering a lat/lng box at zoom [z]. Corners may come in either order; a box across
     * the antimeridian is given with unnormalized longitudes (e.g. 179.9 to 180.1, see [tileXs]).
     */
    fun tilesInBox(south: Double, west: Double, north: Double, east: Double, z: Int): List<TileKey> {
        val y0 = tileY(north, z)
        val y1 = tileY(south, z)
        val xs = tileXs(minOf(west, east), maxOf(west, east), z)
        return buildList {
            for (x in xs) for (y in minOf(y0, y1)..maxOf(y0, y1)) add(TileKey(z, x, y))
        }
    }
}

data class TileKey(val z: Int, val x: Int, val y: Int)
