package app.bevon.vattar.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IntervalRangePlannerTest {

    @Test
    fun mergesOverlappingAndAdjacentRanges() {
        val merged = IntervalRangePlanner.mergeRanges(
            listOf(
                CachedTimeRange(100, 200),
                CachedTimeRange(200, 300),
                CachedTimeRange(250, 400),
                CachedTimeRange(500, 600),
                CachedTimeRange(700, 700) // empty ignored
            )
        )
        assertEquals(
            listOf(CachedTimeRange(100, 400), CachedTimeRange(500, 600)),
            merged
        )
    }

    @Test
    fun computesOnlyUncachedTailAndLeadingGaps() {
        val covered = listOf(CachedTimeRange(1000, 5000))

        // Repeat MTD launch: only missing tail [5000, 5900)
        assertEquals(
            listOf(CachedTimeRange(5000, 5900)),
            IntervalRangePlanner.computeMissingRanges(1000, 5900, covered)
        )

        // Fully cached previous month: zero requests needed!
        assertTrue(IntervalRangePlanner.computeMissingRanges(1000, 5000, covered).isEmpty())

        // Request spanning before and after cache: two disjoint missing sub-ranges
        assertEquals(
            listOf(CachedTimeRange(0, 1000), CachedTimeRange(5000, 6000)),
            IntervalRangePlanner.computeMissingRanges(0, 6000, covered)
        )
    }

    @Test
    fun prunesExpiredRangesCleanly() {
        val pruned = IntervalRangePlanner.pruneRangesBefore(
            listOf(CachedTimeRange(0, 500), CachedTimeRange(400, 1500)),
            minStartEpochSeconds = 1000
        )
        assertEquals(listOf(CachedTimeRange(1000, 1500)), pruned)
    }
}
