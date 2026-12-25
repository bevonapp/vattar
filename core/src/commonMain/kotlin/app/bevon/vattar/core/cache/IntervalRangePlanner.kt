package app.bevon.vattar.core.cache

import kotlinx.serialization.Serializable

/**
 * Half-open UTC epoch-second range `[startEpochSeconds, endEpochSeconds)`.
 */
@Serializable
data class CachedTimeRange(
    val startEpochSeconds: Long,
    val endEpochSeconds: Long
)

/**
 * Pure Kotlin range-subtraction and merging helper for incremental meter & spot price caching.
 *
 * Tracks which past time windows have already been fetched so repeat app launches only query
 * the uncached tail (e.g. the last few hours) instead of re-downloading 600+ Shelly pages.
 */
object IntervalRangePlanner {

    /**
     * Merges overlapping or adjacent `[start, end)` ranges into sorted, disjoint ranges.
     */
    fun mergeRanges(ranges: List<CachedTimeRange>): List<CachedTimeRange> {
        val valid = ranges
            .filter { it.endEpochSeconds > it.startEpochSeconds }
            .sortedBy { it.startEpochSeconds }
        if (valid.isEmpty()) return emptyList()

        val merged = mutableListOf(valid.first())
        for (i in 1 until valid.size) {
            val next = valid[i]
            val last = merged.last()
            if (next.startEpochSeconds <= last.endEpochSeconds) {
                merged[merged.lastIndex] = last.copy(
                    endEpochSeconds = maxOf(last.endEpochSeconds, next.endEpochSeconds)
                )
            } else {
                merged += next
            }
        }
        return merged
    }

    /**
     * Returns the sorted, disjoint sub-ranges inside `[fromEpochSeconds, toEpochSeconds)` that are
     * NOT covered by [coveredRanges].
     */
    fun computeMissingRanges(
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        coveredRanges: List<CachedTimeRange>
    ): List<CachedTimeRange> {
        if (toEpochSeconds <= fromEpochSeconds) return emptyList()
        val merged = mergeRanges(coveredRanges)
        val missing = mutableListOf<CachedTimeRange>()
        var cursor = fromEpochSeconds

        for (cov in merged) {
            if (cov.endEpochSeconds <= cursor) continue
            if (cov.startEpochSeconds >= toEpochSeconds) break
            if (cov.startEpochSeconds > cursor) {
                missing += CachedTimeRange(cursor, minOf(cov.startEpochSeconds, toEpochSeconds))
            }
            cursor = maxOf(cursor, cov.endEpochSeconds)
            if (cursor >= toEpochSeconds) break
        }
        if (cursor < toEpochSeconds) {
            missing += CachedTimeRange(cursor, toEpochSeconds)
        }
        return missing
    }

    /**
     * Clips [ranges] to `[minStartEpochSeconds, Long.MAX_VALUE)` and drops fully expired ranges.
     */
    fun pruneRangesBefore(
        ranges: List<CachedTimeRange>,
        minStartEpochSeconds: Long
    ): List<CachedTimeRange> {
        return mergeRanges(
            ranges.mapNotNull { r ->
                if (r.endEpochSeconds <= minStartEpochSeconds) {
                    null
                } else {
                    CachedTimeRange(
                        startEpochSeconds = maxOf(r.startEpochSeconds, minStartEpochSeconds),
                        endEpochSeconds = r.endEpochSeconds
                    )
                }
            }
        )
    }
}
