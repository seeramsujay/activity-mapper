package org.opensource.turnback.map

import kotlin.math.PI
import kotlin.math.atan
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

    /** All tiles covering a lat/lng box at zoom [z]. */
    fun tilesInBox(south: Double, west: Double, north: Double, east: Double, z: Int): List<TileKey> {
        val x0 = tileX(west, z)
        val x1 = tileX(east, z)
        val y0 = tileY(north, z)
        val y1 = tileY(south, z)
        return buildList {
            for (x in minOf(x0, x1)..maxOf(x0, x1)) for (y in minOf(y0, y1)..maxOf(y0, y1)) add(TileKey(z, x, y))
        }
    }
}

data class TileKey(val z: Int, val x: Int, val y: Int)
