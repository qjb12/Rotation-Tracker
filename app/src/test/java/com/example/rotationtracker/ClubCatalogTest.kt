package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClubCatalogTest {

    @Test
    fun `only the longest clubs count parallel at the top as on target`() {
        assertTrue(0f in ClubCatalog.topTargetShortOfParallelDeg("Dr"))
        assertTrue(0f in ClubCatalog.topTargetShortOfParallelDeg("3w"))
        for (code in listOf("Hyb", "4i", "7i", "9i", "PW", "SW")) {
            assertFalse(code, 0f in ClubCatalog.topTargetShortOfParallelDeg(code))
        }
    }

    @Test
    fun `the shorter the club, the shorter of parallel the target`() {
        val order = listOf("Dr", "4i", "7i", "PW").map { ClubCatalog.topTargetShortOfParallelDeg(it).start }
        assertEquals(order.sorted(), order)
        // Unknown clubs get a mid-iron's.
        assertEquals(ClubCatalog.topTargetShortOfParallelDeg("7i"), ClubCatalog.topTargetShortOfParallelDeg("??"))
    }
}
