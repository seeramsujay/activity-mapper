package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opensource.turnback.data.ActivityType
import org.opensource.turnback.data.TrackPoint
import org.opensource.turnback.export.TrackFormats
import java.io.ByteArrayInputStream
import java.time.Instant
import javax.xml.parsers.DocumentBuilderFactory

class TrackFormatsTest {
    private val points = listOf(
        TrackPoint(1_700_000_000_000, 12.9716, 77.5946, 900.0, 4.0, 2.5),
        TrackPoint(1_700_000_001_000, 12.9726, 77.5946, 905.0, 4.0, 3.0),
    )
    private val at = Instant.parse("2026-12-03T10:00:00Z")

    private fun parseXml(xml: String) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray()))

    @Test fun `gpx is well-formed with escaped names and fixed-precision coordinates`() {
        val gpx = TrackFormats.gpx(points, "Run <& friends>", at)
        val doc = parseXml(gpx)
        assertEquals(2, doc.getElementsByTagNameNS("http://www.topografix.com/GPX/1/1", "trkpt").length)
        assertTrue(gpx.contains("""lat="12.9716000""""))
        assertTrue(gpx.contains("Run &lt;&amp; friends&gt;"))
    }

    @Test fun `tcx has sport, cumulative distance and is well-formed`() {
        val tcx = TrackFormats.tcx(points, ActivityType.RIDE, fallbackStart = at)
        parseXml(tcx)
        assertTrue(tcx.contains("""Sport="Biking""""))
        assertTrue(tcx.contains("<DistanceMeters>111.2</DistanceMeters>"))
    }

    @Test fun `tcx total time is the active time when known`() {
        val tcx = TrackFormats.tcx(points, ActivityType.RUN, activeElapsedMs = 600_000, fallbackStart = at)
        assertTrue(tcx.contains("<TotalTimeSeconds>600</TotalTimeSeconds>"))
    }

    @Test fun `gpx writes one trkseg per recording segment`() {
        val paused = points + points.map { it.copy(timestamp = it.timestamp + 60_000, segment = 1) }
        val doc = parseXml(TrackFormats.gpx(paused, "Run", at))
        assertEquals(2, doc.getElementsByTagNameNS("http://www.topografix.com/GPX/1/1", "trkseg").length)
    }

    @Test fun `geojson uses Point for one position and null geometry for none`() {
        assertTrue(TrackFormats.geoJson(points.take(1), "Run", 1, at).contains("\"Point\""))
        assertTrue(Regex("\"geometry\":\\s*null").containsMatchIn(TrackFormats.geoJson(emptyList(), "Run", 1, at)))
    }

    @Test fun `kml has start and finish placemarks`() {
        val doc = parseXml(TrackFormats.kml(points, "Ride"))
        assertEquals(3, doc.getElementsByTagNameNS("http://www.opengis.net/kml/2.2", "Placemark").length)
    }

    @Test fun `geojson coordinates are lng, lat, alt`() {
        val json = TrackFormats.geoJson(points, "Run", 7, at)
        assertTrue(json.contains("\"LineString\""))
        assertTrue(Regex("""\[\s*77\.5946,\s*12\.9716,\s*900\.0\s*]""").containsMatchIn(json))
    }

    @Test fun `csv has header and one row per point`() {
        val lines = TrackFormats.csv(points).trim().lines()
        assertEquals(TrackFormats.CSV_HEADER, lines.first())
        assertEquals(3, lines.size)
        assertTrue(lines[1].startsWith("0,1700000000000,2023-11-14T22:13:20Z,12.9716000,77.5946000"))
    }
}
