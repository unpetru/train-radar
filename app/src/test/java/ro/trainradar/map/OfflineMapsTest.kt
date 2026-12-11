package ro.trainradar.map

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineMapsTest {
    @Test fun keepsCurrentAndNewestRoutes() {
        val saved = mapOf(
            "v2-1836-20261213" to 0L, // the train being followed now
            "1836-20261213" to 0L,    // made by an older version
            "v2-a" to 10L, "v2-b" to 20L, "v2-c" to 30L, "v2-d" to 40L,
        )
        val drop = OfflineMaps.routesToDelete(saved, "v2-1836-20261213", keep = 2)
        assertEquals(setOf("1836-20261213", "v2-a", "v2-b"), drop)
        assertEquals(emptySet<String>(), OfflineMaps.routesToDelete(mapOf("v2-x" to 1L), "v2-x"))
    }
}
