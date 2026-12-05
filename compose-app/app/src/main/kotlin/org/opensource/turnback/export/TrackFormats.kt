package org.opensource.turnback.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.domain.Geo
import java.time.Instant
import java.util.Locale

/** Pure serializers for recorded tracks (no I/O). Same output as the Flutter app's exporters. */
object TrackFormats {

    enum class Format(val extension: String, val mimeType: String, val label: String) {
        GPX("gpx", "application/gpx+xml", "GPX"),
        TCX("tcx", "application/vnd.garmin.tcx+xml", "TCX"),
        KML("kml", "application/vnd.google-earth.kml+xml", "KML"),
        GEOJSON("geojson", "application/geo+json", "GeoJSON"),
        CSV("csv", "text/csv", "CSV"),
    }

    fun build(
        format: Format,
        points: List<TrackPoint>,
        name: String,
        activity: ActivityType,
        sessionId: Long,
        activeElapsedMs: Long? = null,
        exportedAt: Instant = Instant.now(),
    ): String =
        when (format) {
            Format.GPX -> gpx(points, name, exportedAt)
            Format.TCX -> tcx(points, activity, activeElapsedMs, exportedAt)
            Format.KML -> kml(points, name)
            Format.GEOJSON -> geoJson(points, name, sessionId, exportedAt)
            Format.CSV -> csv(points)
        }

    fun xmlEscape(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun iso(epochMs: Long) = Instant.ofEpochMilli(epochMs).toString()

    /** Fixed precision (7 decimals ~ 1 cm), never exponent notation, which GPX/KML parsers reject. */
    private fun coord(v: Double) = String.format(Locale.US, "%.7f", v)

    private fun fixed(v: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", v)

    /**
     * GPX 1.1 with elevation, UTC time and speed (Garmin TrackPointExtension v2). Each
     * recording segment is its own `<trkseg>`, so importers don't draw a line across a pause.
     */
    fun gpx(points: List<TrackPoint>, activityName: String, exportedAt: Instant = Instant.now()): String {
        val name = xmlEscape(activityName)
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine(
                """<gpx version="1.1" creator="TurnBack" xmlns="http://www.topografix.com/GPX/1/1" """ +
                    """xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v2" """ +
                    """xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" """ +
                    """xsi:schemaLocation="http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd">""",
            )
            appendLine("  <metadata>")
            appendLine("    <name>$name</name>")
            appendLine("    <time>$exportedAt</time>")
            appendLine("  </metadata>")
            appendLine("  <trk>")
            appendLine("    <name>$name</name>")
            points.forEachIndexed { i, p ->
                if (i == 0 || p.segment != points[i - 1].segment) {
                    if (i > 0) appendLine("    </trkseg>")
                    appendLine("    <trkseg>")
                }
                append("""      <trkpt lat="${coord(p.lat)}" lon="${coord(p.lng)}">""")
                append("<ele>${fixed(p.altitude, 1)}</ele>")
                append("<time>${iso(p.timestamp)}</time>")
                append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:speed>${fixed(p.speed, 2)}</gpxtpx:speed></gpxtpx:TrackPointExtension></extensions>")
                appendLine("</trkpt>")
            }
            if (points.isNotEmpty()) appendLine("    </trkseg>")
            appendLine("  </trk>")
            appendLine("</gpx>")
        }
    }

    /** TCX `Sport` attribute. */
    fun tcxSport(activity: ActivityType): String = when (activity) {
        ActivityType.RIDE -> "Biking"
        ActivityType.RUN, ActivityType.WALK, ActivityType.HIKE, ActivityType.FREE_RUN -> "Running"
        ActivityType.DRIVE -> "Other"
    }

    /**
     * Garmin Training Center v2 with cumulative distance per trackpoint (Garmin Connect, Strava
     * and TrainingPeaks need it). Distance uses the app's moving-distance rule, and
     * `TotalTimeSeconds` the recorded active time ([activeElapsedMs], pauses excluded) when known.
     */
    fun tcx(points: List<TrackPoint>, activity: ActivityType, activeElapsedMs: Long? = null, fallbackStart: Instant = Instant.now()): String {
        val startIso = points.firstOrNull()?.let { iso(it.timestamp) } ?: fallbackStart.toString()
        val totalSeconds = activeElapsedMs?.let { Math.round(it / 1000.0) }
            ?: if (points.size >= 2) Math.round((points.last().timestamp - points.first().timestamp) / 1000.0) else 0L
        val maxSpeed = points.maxOfOrNull { it.speed } ?: 0.0
        val cumulative = Geo.cumulativeDistanceMeters(points)
        val total = cumulative.lastOrNull() ?: 0.0
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine(
                """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2" """ +
                    """xmlns:ns3="http://www.garmin.com/xmlschemas/ActivityExtension/v2" """ +
                    """xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" """ +
                    """xsi:schemaLocation="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2 http://www.garmin.com/xmlschemas/TrainingCenterDatabasev2.xsd">""",
            )
            appendLine("  <Activities>")
            appendLine("""    <Activity Sport="${tcxSport(activity)}">""")
            appendLine("      <Id>$startIso</Id>")
            appendLine("""      <Lap StartTime="$startIso">""")
            appendLine("        <TotalTimeSeconds>$totalSeconds</TotalTimeSeconds>")
            appendLine("        <DistanceMeters>${fixed(total, 1)}</DistanceMeters>")
            appendLine("        <MaximumSpeed>${fixed(maxSpeed, 2)}</MaximumSpeed>")
            appendLine("        <Calories>0</Calories>")
            appendLine("        <Intensity>Active</Intensity>")
            appendLine("        <TriggerMethod>Manual</TriggerMethod>")
            appendLine("        <Track>")
            points.forEachIndexed { i, p ->
                appendLine("          <Trackpoint>")
                appendLine("            <Time>${iso(p.timestamp)}</Time>")
                appendLine("            <Position>")
                appendLine("              <LatitudeDegrees>${coord(p.lat)}</LatitudeDegrees>")
                appendLine("              <LongitudeDegrees>${coord(p.lng)}</LongitudeDegrees>")
                appendLine("            </Position>")
                appendLine("            <AltitudeMeters>${fixed(p.altitude, 1)}</AltitudeMeters>")
                appendLine("            <DistanceMeters>${fixed(cumulative[i], 1)}</DistanceMeters>")
                appendLine("            <Extensions>")
                appendLine("              <ns3:TPX>")
                appendLine("                <ns3:Speed>${fixed(p.speed, 2)}</ns3:Speed>")
                appendLine("              </ns3:TPX>")
                appendLine("            </Extensions>")
                appendLine("          </Trackpoint>")
            }
            appendLine("        </Track>")
            appendLine("      </Lap>")
            appendLine("    </Activity>")
            appendLine("  </Activities>")
            appendLine("</TrainingCenterDatabase>")
        }
    }

    /** Google Earth KML: start/finish placemarks and the route LineString. */
    fun kml(points: List<TrackPoint>, activityName: String): String {
        val name = xmlEscape(activityName)
        fun c(p: TrackPoint) = "${coord(p.lng)},${coord(p.lat)},${fixed(p.altitude, 1)}"
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<kml xmlns="http://www.opengis.net/kml/2.2">""")
            appendLine("  <Document>")
            appendLine("    <name>$name</name>")
            appendLine("""    <Style id="trackLine"><LineStyle><color>ff0000ff</color><width>4</width></LineStyle></Style>""")
            if (points.isNotEmpty()) {
                for ((label, p) in listOf("Start" to points.first(), "Finish" to points.last())) {
                    appendLine("    <Placemark><name>$label</name><Point><coordinates>${c(p)}</coordinates></Point></Placemark>")
                }
            }
            appendLine("    <Placemark>")
            appendLine("      <name>$name Route</name>")
            appendLine("      <styleUrl>#trackLine</styleUrl>")
            appendLine("      <LineString>")
            appendLine("        <tessellate>1</tessellate>")
            appendLine("        <altitudeMode>clampToGround</altitudeMode>")
            appendLine("        <coordinates>")
            points.forEach { appendLine("          ${c(it)}") }
            appendLine("        </coordinates>")
            appendLine("      </LineString>")
            appendLine("    </Placemark>")
            appendLine("  </Document>")
            appendLine("</kml>")
        }
    }

    private val prettyJson = Json { prettyPrint = true }

    /**
     * RFC 7946 FeatureCollection with per-point telemetry in the properties. Geometry is a
     * LineString for two or more points, a Point for one, and null for an empty track (a
     * LineString needs at least two positions).
     */
    fun geoJson(points: List<TrackPoint>, activityName: String, sessionId: Long, exportedAt: Instant = Instant.now()): String {
        val doc = buildJsonObject {
            put("type", "FeatureCollection")
            putJsonArray("features") {
                add(
                    buildJsonObject {
                        put("type", "Feature")
                        putJsonObject("properties") {
                            put("sessionId", sessionId)
                            put("activityName", activityName)
                            put("pointCount", points.size)
                            put("exportedAt", exportedAt.toString())
                            putJsonArray("telemetry") {
                                points.forEach { p ->
                                    add(
                                        buildJsonObject {
                                            put("timestamp", p.timestamp)
                                            put("time_iso", iso(p.timestamp))
                                            put("speed_mps", p.speed)
                                            put("accuracy_m", p.accuracy)
                                        },
                                    )
                                }
                            }
                        }
                        fun position(p: TrackPoint) = buildJsonArray { add(JsonPrimitive(p.lng)); add(JsonPrimitive(p.lat)); add(JsonPrimitive(p.altitude)) }
                        when (points.size) {
                            0 -> put("geometry", JsonNull)
                            1 -> putJsonObject("geometry") {
                                put("type", "Point")
                                put("coordinates", position(points.single()))
                            }
                            else -> putJsonObject("geometry") {
                                put("type", "LineString")
                                put("coordinates", JsonArray(points.map(::position)))
                            }
                        }
                    },
                )
            }
        }
        return prettyJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), doc)
    }

    const val CSV_HEADER = "index,timestamp_epoch_ms,datetime_utc,latitude,longitude,altitude_m,accuracy_m,speed_mps,speed_kmh"

    /** Raw telemetry, one row per point. */
    fun csv(points: List<TrackPoint>): String = buildString {
        appendLine(CSV_HEADER)
        points.forEachIndexed { i, p ->
            appendLine(
                listOf(
                    i.toString(),
                    p.timestamp.toString(),
                    iso(p.timestamp),
                    coord(p.lat),
                    coord(p.lng),
                    fixed(p.altitude, 2),
                    fixed(p.accuracy, 2),
                    fixed(p.speed, 2),
                    fixed(p.speed * 3.6, 2),
                ).joinToString(","),
            )
        }
    }
}
