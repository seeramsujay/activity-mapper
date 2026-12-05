package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opensource.turnback.map.TileKey
import org.opensource.turnback.map.TileMath
import org.opensource.turnback.map.TileSource

class TileMathTest {
    @Test fun `world edges and equator map to pixel edges and centre`() {
        assertEquals(0.0, TileMath.lngToX(-180.0, 3.0), 1e-9)
        assertEquals(TileMath.worldSize(3.0), TileMath.lngToX(180.0, 3.0), 1e-9)
        assertEquals(TileMath.worldSize(3.0) / 2, TileMath.latToY(0.0, 3.0), 1e-9)
    }

    @Test fun `poles are clamped to the Mercator limit instead of going infinite`() {
        assertEquals(0.0, TileMath.latToY(90.0, 0.0), 1e-6)
        assertEquals(TileMath.worldSize(0.0), TileMath.latToY(-90.0, 0.0), 1e-6)
    }

    @Test fun `tile indices stay inside the zoom level's grid`() {
        assertEquals(0, TileMath.tileX(-180.0, 4))
        assertEquals(15, TileMath.tileX(180.0, 4)) // x == world width would be tile 16
        assertEquals(0, TileMath.tileY(89.0, 4))
        assertEquals(15, TileMath.tileY(-89.0, 4))
        assertEquals(TileKey(0, 0, 0), TileKey(0, TileMath.tileX(123.0, 0), TileMath.tileY(-45.0, 0)))
    }

    @Test fun `box covers every tile and ignores corner order`() {
        val box = TileMath.tilesInBox(51.4, -0.2, 51.6, 0.05, 12)
        val xs = TileMath.tileX(-0.2, 12)..TileMath.tileX(0.05, 12)
        val ys = TileMath.tileY(51.6, 12)..TileMath.tileY(51.4, 12)
        assertEquals(xs.count() * ys.count(), box.size)
        assertEquals(box.toSet(), TileMath.tilesInBox(51.6, 0.05, 51.4, -0.2, 12).toSet())
    }

    @Test fun `an edge exactly on a tile boundary does not pull in the next column`() {
        // Longitude 0 is the left edge of column 2048 at z12.
        assertEquals((TileMath.tileX(-0.2, 12)..2047).toList(), TileMath.tileXs(-0.2, 0.0, 12))
        assertEquals(listOf(TileMath.tileX(10.0, 12)), TileMath.tileXs(10.0, 10.0, 12))
        // The world's east edge is column n-1, not a wrap to column 0.
        assertEquals(listOf(15), TileMath.tileXs(179.0, 180.0, 4))
    }

    @Test fun `columns wrap across the antimeridian instead of being clamped`() {
        val z = 10
        val n = 1 shl z
        // 179.9 -> 180.1 spans the last column and the first one.
        assertEquals(listOf(n - 1, 0), TileMath.tileXs(179.9, 180.1, z))
        assertEquals(listOf(n - 1, 0), TileMath.tileXs(-180.1, -179.9, z))
        // An unnormalized box lands on the same columns as its normalized twin.
        assertEquals(TileMath.tileXs(-170.0, -169.0, z), TileMath.tileXs(190.0, 191.0, z))
        // 360 degrees or more is the whole world, each column once.
        assertEquals((0 until n).toList(), TileMath.tileXs(-200.0, 200.0, z))
    }

    @Test fun `tile source fills its URL template`() {
        assertEquals("https://tile.openstreetmap.org/5/10/12.png", TileSource.OSM.url(5, 10, 12))
    }

    @Test fun `custom templates must be https and contain z, x and y`() {
        assertEquals(true, TileSource.isValidTemplate("https://t.example/{z}/{x}/{y}.png"))
        assertEquals(false, TileSource.isValidTemplate("http://t.example/{z}/{x}/{y}.png"))
        assertEquals(false, TileSource.isValidTemplate("https://t.example/{z}/{x}.png"))
    }

    @Test fun `resolve falls back to OSM and keys custom caches by URL`() {
        val a = "https://a.example/{z}/{x}/{y}.png"
        val b = "https://b.example/{z}/{x}/{y}.png"
        assertEquals(TileSource.TOPO, TileSource.resolve("topo", ""))
        assertEquals(TileSource.OSM, TileSource.resolve("nope", ""))
        assertEquals(TileSource.OSM, TileSource.resolve(TileSource.CUSTOM_ID, "http://bad/{z}/{x}/{y}"))
        val custom = TileSource.resolve(TileSource.CUSTOM_ID, a)
        assertEquals(true, custom.allowsBulkDownload)
        assertEquals(false, TileSource.OSM.allowsBulkDownload)
        // Switching servers must never show the previous server's cached tiles.
        assert(custom.id != TileSource.custom(b).id)
        assertEquals(custom.id, TileSource.custom(a).id)
    }
}
