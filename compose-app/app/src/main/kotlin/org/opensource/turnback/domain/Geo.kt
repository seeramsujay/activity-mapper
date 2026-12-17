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
     * Distance (metres) the step from [a] to [b] adds: zero across a segment boundary, for drift
     * or for jitter. The tracking service applies the same rule live, so a total rebuilt from
     * stored points always equals the live total.
     */
    fun stepMeters(a: TrackPoint, b: TrackPoint): Double {
        if (a.segment != b.segment) return 0.0
        val step = distanceMeters(a.lat, a.lng, b.lat, b.lng)
        return if (countsTowardDistance(b.speed, step)) step else 0.0
    }

    /** Moving length of a track in metres (sum of [stepMeters]). */
    fun trackDistanceMeters(points: List<TrackPoint>): Double {
        var total = 0.0
        for (i in 1 until points.size) total += stepMeters(points[i - 1], points[i])
        return total
    }

    /** Cumulative moving distance (metres) at each point index; same rule as [trackDistanceMeters]. */
    fun cumulativeDistanceMeters(points: List<TrackPoint>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + stepMeters(points[i - 1], points[i])
        return out
    }

    /**
     * Active (moving or resting, not paused) duration of a track: the sum of time steps within
     * a segment. Gaps between segments (pauses, merged recordings) are excluded.
     */
    fun activeDurationMs(points: List<TrackPoint>): Long {
        var total = 0L
        for (i in 1 until points.size) {
            if (points[i].segment == points[i - 1].segment) total += (points[i].timestamp - points[i - 1].timestamp).coerceAtLeast(0)
        }
        return total
    }

    /** Shortest signed longitude difference [to] - [from] in degrees, in [-180, 180). */
    fun deltaLng(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d >= 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    /** Longitude normalized into [-180, 180). */
    fun normalizeLng(lng: Double): Double = deltaLng(0.0, lng)

    /**
     * Elevation gain and loss in metres, ignoring changes smaller than [thresholdMeters] so GPS
     * altitude noise doesn't accumulate (hysteresis on a running reference altitude).
     */
    fun elevationGainLoss(altitudes: List<Double>, thresholdMeters: Double = 3.0): Elevation {
        if (altitudes.isEmpty()) return Elevation(0.0, 0.0)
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
        return Elevation(gain = gain, loss = loss)
    }

    /**
     * Elevation gain and loss of a track, measured within each recording segment and summed: the
     * altitude jump between two segments (a pause, or two merged recordings) is not a climb.
     */
    fun trackElevation(points: List<TrackPoint>, thresholdMeters: Double = 3.0): Elevation {
        var gain = 0.0
        var loss = 0.0
        var start = 0
        for (i in 1..points.size) {
            if (i == points.size || points[i].segment != points[i - 1].segment) {
                val e = elevationGainLoss(points.subList(start, i).map { it.altitude }, thresholdMeters)
                gain += e.gain
                loss += e.loss
                start = i
            }
        }
        return Elevation(gain = gain, loss = loss)
    }
}

/** Elevation gained and lost over a track, both positive metres. */
data class Elevation(val gain: Double, val loss: Double)

/**
 * Equirectangular projection around a reference latitude: accurate to well under a percent for
 * the few-metre to few-kilometre spans a GPS track segment covers.
 */
class LocalProjection(referenceLat: Double) {
    private val metersPerDegLat = 111_320.0
    private val metersPerDegLng = 111_320.0 * cos(referenceLat * Math.PI / 180.0)

    /**
     * Offset (east, north) in metres of ([lat], [lng]) from the origin ([originLat], [originLng]).
     * The longitude offset takes the short way across the antimeridian.
     */
    fun toMeters(originLat: Double, originLng: Double, lat: Double, lng: Double): Pair<Double, Double> =
        Geo.deltaLng(originLng, lng) * metersPerDegLng to (lat - originLat) * metersPerDegLat
}
