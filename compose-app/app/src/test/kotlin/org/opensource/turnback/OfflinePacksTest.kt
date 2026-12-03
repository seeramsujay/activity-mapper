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

    @Test fun `a larger radius never needs fewer tiles`() {
        assertTrue(OfflinePacks.count(0.0, 0.0, 10.0, 10, 14) >= OfflinePacks.count(0.0, 0.0, 5.0, 10, 14))
    }
}
