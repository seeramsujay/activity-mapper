package org.opensource.turnback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opensource.turnback.map.OfflinePacks
import org.opensource.turnback.map.TileMath

class OfflinePacksTest {
    @Test fun `count matches the planned tile list`() {
        val plan = OfflinePacks.plan(51.5, -0.12, 5.0, 10, 15)
        assertEquals(plan.size, OfflinePacks.count(51.5, -0.12, 5.0, 10, 15))
        assertEquals(plan.size, plan.toSet().size)
    }

    @Test fun `tile math round-trips`() {
        val z = 15.0
        assertEquals(51.5, TileMath.yToLat(TileMath.latToY(51.5, z), z), 1e-9)
        assertEquals(-0.12, TileMath.xToLng(TileMath.lngToX(-0.12, z), z), 1e-9)
        // London at z10 is tile (511, 340).
        assertEquals(511, TileMath.tileX(-0.12, 10))
        assertEquals(340, TileMath.tileY(51.5, 10))
    }

    @Test fun `a pack near the antimeridian covers both sides of it`() {
        for (lng in listOf(179.99, -179.99)) {
            val plan = OfflinePacks.plan(-17.0, lng, 5.0, 10, 13) // Fiji straddles 180
            assertEquals(plan.size, OfflinePacks.count(-17.0, lng, 5.0, 10, 13))
            assertEquals(plan.size, plan.toSet().size)
            for (z in 10..13) {
                val xs = plan.filter { it.z == z }.map { it.x }.toSet()
                assertTrue("z$z has the first column", 0 in xs)
                assertTrue("z$z has the last column", (1 shl z) - 1 in xs)
            }
        }
        // Same area either side of the line: same tiles.
        assertEquals(OfflinePacks.plan(-17.0, 179.99, 5.0, 12, 12).size, OfflinePacks.plan(-17.0, -179.99, 5.0, 12, 12).size)
    }

    @Test fun `a pack centred on an unnormalized longitude matches its normalized twin`() {
        assertEquals(OfflinePacks.plan(10.0, -170.0, 5.0, 10, 12).toSet(), OfflinePacks.plan(10.0, 190.0, 5.0, 10, 12).toSet())
    }

    @Test fun `a larger radius never needs fewer tiles`() {
        assertTrue(OfflinePacks.count(0.0, 0.0, 10.0, 10, 14) >= OfflinePacks.count(0.0, 0.0, 5.0, 10, 14))
    }
}
