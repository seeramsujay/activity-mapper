package org.opensource.turnback.ui

import java.util.Locale

/** User-facing number formatting (metric or imperial). */
object Format {
    private const val METERS_PER_MILE = 1609.344

    fun distance(meters: Double, imperial: Boolean): String =
        if (imperial) String.format(Locale.US, "%.2f mi", meters / METERS_PER_MILE)
        else String.format(Locale.US, "%.2f km", meters / 1000.0)

    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }

    /** Pace per km/mi from distance and time; "--:--" when not moving. */
    fun pace(meters: Double, ms: Long, imperial: Boolean): String {
        val unit = if (imperial) METERS_PER_MILE else 1000.0
        if (meters < 10 || ms <= 0) return "--:--"
        val secPerUnit = (ms / 1000.0) / (meters / unit)
        if (secPerUnit > 99 * 60) return "--:--"
        return String.format(Locale.US, "%d:%02d /%s", (secPerUnit / 60).toInt(), (secPerUnit % 60).toInt(), if (imperial) "mi" else "km")
    }

    fun speed(mps: Double, imperial: Boolean): String =
        if (imperial) String.format(Locale.US, "%.1f mph", mps * 2.236936)
        else String.format(Locale.US, "%.1f km/h", mps * 3.6)

    fun elevation(meters: Double, imperial: Boolean): String =
        if (imperial) String.format(Locale.US, "%.0f ft", meters * 3.28084) else String.format(Locale.US, "%.0f m", meters)
}
