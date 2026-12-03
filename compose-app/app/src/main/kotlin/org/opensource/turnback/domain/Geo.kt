package org.opensource.turnback.domain

import org.opensource.turnback.data.TrackPoint
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sqrt

/** Geodesy helpers and the one distance rule every screen and the tracking service share. */
object Geo {
    private const val EARTH_DIAMETER_M = 12_742_000.0
    private const val DEG = Math.PI / 180.0

    /** Below this speed a step is GPS drift while standing still. */
    const val RESTING_SPEED_MPS = 0.2

    /** Steps shorter than this are jitter, not movement. */
    const val MIN_STEP_M = 0.5

    /** Great-circle distance in metres (haversine). */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val a = 0.5 - cos((lat2 - lat1) * DEG) / 2 +
            cos(lat1 * DEG) * cos(lat2 * DEG) * (1 - cos((lng2 - lng1) * DEG)) / 2
        return EARTH_DIAMETER_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Whether a step of [stepMeters] at [speedMps] counts as distance travelled. */
    fun countsTowardDistance(speedMps: Double, stepMeters: Double): Boolean =
        speedMps > RESTING_SPEED_MPS && stepMeters > MIN_STEP_M

    /**
     * Moving length of a track in metres. Each step is judged with the speed of the point it
     * ends on, exactly as the tracking service accumulates it live, so a total rebuilt from
     * stored points always equals the live total.
     */
    fun trackDistanceMeters(points: List<TrackPoint>): Double {
        var total = 0.0
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val step = distanceMeters(a.lat, a.lng, b.lat, b.lng)
            if (countsTowardDistance(b.speed, step)) total += step
        }
        return total
    }

    /** Cumulative moving distance (metres) at each point index; same rule as [trackDistanceMeters]. */
    fun cumulativeDistanceMeters(points: List<TrackPoint>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val step = distanceMeters(a.lat, a.lng, b.lat, b.lng)
            out[i] = out[i - 1] + if (countsTowardDistance(b.speed, step)) step else 0.0
        }
        return out
    }

    /**
     * Elevation gain and loss in metres, ignoring changes smaller than [thresholdMeters] so GPS
     * altitude noise doesn't accumulate (hysteresis on a running reference altitude).
     */
    fun elevationGainLoss(altitudes: List<Double>, thresholdMeters: Double = 3.0): Pair<Double, Double> {
        if (altitudes.isEmpty()) return 0.0 to 0.0
        var reference = altitudes.first()
        var gain = 0.0
        var loss = 0.0
        for (alt in altitudes.drop(1)) {
            val delta = alt - reference
            if (abs(delta) >= thresholdMeters) {
                if (delta > 0) gain += delta else loss -= delta
                reference = alt
            }
        }
        return gain to loss
    }

    /**
     * Ramer-Douglas-Peucker decimation: keeps the points needed to draw the track within
     * [toleranceMeters] of the original. Used for drawing long tracks cheaply.
     */
    fun decimate(points: List<TrackPoint>, toleranceMeters: Double): List<TrackPoint> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.size - 1)
        while (stack.isNotEmpty()) {
            val (first, last) = stack.removeLast()
            var maxDist = 0.0
            var index = -1
            for (i in first + 1 until last) {
                val d = perpendicularMeters(points[i], points[first], points[last])
                if (d > maxDist) {
                    maxDist = d
                    index = i
                }
            }
            if (index >= 0 && maxDist > toleranceMeters) {
                keep[index] = true
                stack.addLast(first to index)
                stack.addLast(index to last)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Distance from [p] to segment [a]-[b] in a local equirectangular frame (metres). */
    private fun perpendicularMeters(p: TrackPoint, a: TrackPoint, b: TrackPoint): Double {
        val proj = LocalProjection(a.lat)
        val (bx, by) = proj.toMeters(a.lat, a.lng, b.lat, b.lng)
        val (px, py) = proj.toMeters(a.lat, a.lng, p.lat, p.lng)
        val lenSq = bx * bx + by * by
        val t = if (lenSq == 0.0) 0.0 else ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy)
    }
}

/**
 * Equirectangular projection around a reference latitude: accurate to well under a percent for
 * the few-metre to few-kilometre spans a GPS track segment covers.
 */
class LocalProjection(referenceLat: Double) {
    private val metersPerDegLat = 111_320.0
    private val metersPerDegLng = 111_320.0 * cos(referenceLat * Math.PI / 180.0)

    /** Offset (east, north) in metres of ([lat], [lng]) from the origin ([originLat], [originLng]). */
    fun toMeters(originLat: Double, originLng: Double, lat: Double, lng: Double): Pair<Double, Double> =
        (lng - originLng) * metersPerDegLng to (lat - originLat) * metersPerDegLat
}
