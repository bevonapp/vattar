package app.bevon.vattar.data

import android.content.Context
import app.bevon.vattar.core.cache.CachedTimeRange
import app.bevon.vattar.core.cache.IntervalRangePlanner
import app.bevon.vattar.core.meter.EnergyInterval
import app.bevon.vattar.core.meter.ShellyCloudAdapter
import app.bevon.vattar.core.pricing.SpotPricePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

private const val CACHE_SCHEMA_VERSION = 3

@Serializable
internal data class MeterCachePayload(
    val schemaVersion: Int = CACHE_SCHEMA_VERSION,
    val coveredRanges: List<CachedTimeRange> = emptyList(),
    val intervals: List<EnergyInterval> = emptyList()
)

@Serializable
internal data class SpotCachePayload(
    val schemaVersion: Int = CACHE_SCHEMA_VERSION,
    val coveredRanges: List<CachedTimeRange> = emptyList(),
    val prices: List<SpotPricePoint> = emptyList()
)

/**
 * Ephemeral on-device cache in `context.cacheDir` for completed past meter energy intervals
 * and historical spot prices.
 *
 * - Never backs up to the cloud (`cacheDir` + `allowBackup="false"`).
 * - Automatically prunes entries older than 75 days (keeps current + previous month only).
 * - Never marks the trailing 15 minutes as cached so in-progress intervals are always fetched fresh.
 */
class LocalIntervalCache(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val cacheRoot = File(context.cacheDir, "vattar_interval_cache")
    private val fileLocks = ConcurrentHashMap<String, Mutex>()

    private fun lockFor(key: String): Mutex = fileLocks.computeIfAbsent(key) { Mutex() }

    /**
     * Loads cached meter intervals for `[fromEpochSeconds, toEpochSeconds)` and fetches ONLY
     * the missing time ranges via [fetcher], reporting overall progress `0f..1f` via [onProgress].
     */
    suspend fun getOrFetchMeterIntervals(
        meterId: String,
        adapterType: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int = 900,
        onProgress: ((Float) -> Unit)? = null,
        fetcher: suspend (missFrom: Long, missTo: Long, subProgress: (Float) -> Unit) -> List<EnergyInterval>
    ): List<EnergyInterval> {
        if (toEpochSeconds <= fromEpochSeconds) {
            onProgress?.invoke(1f)
            return emptyList()
        }

        val effectiveBucket = if (adapterType == ShellyCloudAdapter.ADAPTER_TYPE) 3600 else bucketSeconds.coerceAtLeast(900)
        val isCloud = adapterType == ShellyCloudAdapter.ADAPTER_TYPE
        val fileKey = "meter_${if (isCloud) "cloud_" else "lan_"}${sha256Prefix("$adapterType:$effectiveBucket:$meterId")}"
        val file = File(cacheRoot, "$fileKey.json")
        val nowSec = Clock.System.now().epochSeconds
        // Use a 2-hour finalization buffer for Shelly Cloud (which can lag behind real time)
        // and 15 minutes for local LAN, strictly floored to a full bucket boundary.
        val finalizationBuffer = if (isCloud) CLOUD_FINALIZATION_BUFFER_SECONDS else FINALIZATION_BUFFER_SECONDS
        val bucketAlignSec = effectiveBucket.toLong()
        val safeCacheCeiling = ((nowSec - finalizationBuffer) / bucketAlignSec) * bucketAlignSec
        val pruneBefore = ((nowSec - RETENTION_SECONDS) / bucketAlignSec) * bucketAlignSec

        val existing = lockFor(fileKey).withLock {
            readMeterCache(file)
        }

        // Only trust cached ranges up to safeCacheCeiling, floored to bucket boundary
        val validCovered = existing.coveredRanges.mapNotNull { r ->
            val cappedEnd = (minOf(r.endEpochSeconds, safeCacheCeiling) / bucketAlignSec) * bucketAlignSec
            if (cappedEnd > r.startEpochSeconds) CachedTimeRange(r.startEpochSeconds, cappedEnd) else null
        }

        val missingRanges = IntervalRangePlanner.computeMissingRanges(
            fromEpochSeconds = fromEpochSeconds,
            toEpochSeconds = toEpochSeconds,
            coveredRanges = validCovered
        )

        if (missingRanges.isEmpty()) {
            onProgress?.invoke(1f)
            return existing.intervals
                .filter { it.startEpochSeconds in fromEpochSeconds until toEpochSeconds }
                .sortedBy { it.startEpochSeconds }
        }

        val totalMissingSeconds = missingRanges.sumOf { (it.endEpochSeconds - it.startEpochSeconds).coerceAtLeast(1L) }.toDouble()
        var completedMissingSeconds = 0.0
        val fetchedIntervals = mutableListOf<EnergyInterval>()
        val newlyCovered = mutableListOf<CachedTimeRange>()

        for (miss in missingRanges) {
            // Always align fetch start down to a bucket boundary so we never build a partial bucket
            val alignedMissStart = (miss.startEpochSeconds / bucketAlignSec) * bucketAlignSec
            val missSpan = (miss.endEpochSeconds - alignedMissStart).coerceAtLeast(1L).toDouble()
            val chunk = fetcher(alignedMissStart, miss.endEpochSeconds) { sub ->
                val overall = ((completedMissingSeconds + sub.coerceIn(0f, 1f) * missSpan) / totalMissingSeconds)
                    .toFloat()
                    .coerceIn(0f, 0.99f)
                onProgress?.invoke(overall)
            }
            fetchedIntervals += chunk
            // Only mark ranges as covered up to the actual latest returned interval end (for Cloud)
            // so lagging/empty Cloud responses are never permanently cached as missing for 75 days.
            val maxReturnedEnd = chunk.maxOfOrNull { it.startEpochSeconds + it.durationSeconds.toLong() }
            val effectiveEnd = if (isCloud) {
                if (maxReturnedEnd != null) minOf(miss.endEpochSeconds, maxReturnedEnd, safeCacheCeiling) else Long.MIN_VALUE
            } else {
                minOf(miss.endEpochSeconds, safeCacheCeiling)
            }
            val cacheableEnd = if (effectiveEnd > alignedMissStart) {
                (effectiveEnd / bucketAlignSec) * bucketAlignSec
            } else {
                Long.MIN_VALUE
            }
            if (cacheableEnd > alignedMissStart) {
                newlyCovered += CachedTimeRange(alignedMissStart, cacheableEnd)
            }
            completedMissingSeconds += missSpan
        }

        val mergedIntervals = lockFor(fileKey).withLock {
            val latest = readMeterCache(file)
            val byTs = LinkedHashMap<Long, EnergyInterval>()
            for (iv in latest.intervals) {
                if (iv.startEpochSeconds >= pruneBefore) {
                    byTs[iv.startEpochSeconds] = iv
                }
            }
            for (iv in fetchedIntervals) {
                if (iv.startEpochSeconds >= pruneBefore) {
                    byTs[iv.startEpochSeconds] = iv
                }
            }
            val updatedCovered = IntervalRangePlanner.pruneRangesBefore(
                ranges = latest.coveredRanges + newlyCovered,
                minStartEpochSeconds = pruneBefore
            )
            val sortedAll = byTs.values.sortedBy { it.startEpochSeconds }
            writeMeterCache(file, MeterCachePayload(coveredRanges = updatedCovered, intervals = sortedAll))
            sortedAll
        }

        onProgress?.invoke(1f)
        return mergedIntervals
            .filter { it.startEpochSeconds in fromEpochSeconds until toEpochSeconds }
            .sortedBy { it.startEpochSeconds }
    }

    /**
     * Loads cached spot prices for `[fromEpochSeconds, toEpochSeconds)` in [biddingZone]
     * and fetches ONLY missing ranges via [fetcher].
     */
    suspend fun getOrFetchSpotPrices(
        biddingZone: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        fetcher: suspend (missFrom: Long, missTo: Long) -> List<SpotPricePoint>
    ): List<SpotPricePoint> {
        if (toEpochSeconds <= fromEpochSeconds) return emptyList()

        val cleanZone = biddingZone.trim().uppercase().filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val fileKey = "spot_$cleanZone"
        val file = File(cacheRoot, "$fileKey.json")
        val nowSec = Clock.System.now().epochSeconds
        val safeCacheCeiling = ((nowSec - FINALIZATION_BUFFER_SECONDS) / 3600L) * 3600L
        val pruneBefore = ((nowSec - RETENTION_SECONDS) / 3600L) * 3600L

        val existing = lockFor(fileKey).withLock {
            readSpotCache(file)
        }

        val validCovered = existing.coveredRanges.mapNotNull { r ->
            val cappedEnd = minOf(r.endEpochSeconds, safeCacheCeiling)
            if (cappedEnd > r.startEpochSeconds) CachedTimeRange(r.startEpochSeconds, cappedEnd) else null
        }

        val missingRanges = IntervalRangePlanner.computeMissingRanges(
            fromEpochSeconds = fromEpochSeconds,
            toEpochSeconds = toEpochSeconds,
            coveredRanges = validCovered
        )

        if (missingRanges.isEmpty()) {
            return existing.prices
                .filter { (it.startEpochSeconds + it.durationSeconds) > fromEpochSeconds && it.startEpochSeconds < toEpochSeconds }
                .sortedBy { it.startEpochSeconds }
        }

        val fetchedPrices = mutableListOf<SpotPricePoint>()
        val newlyCovered = mutableListOf<CachedTimeRange>()

        for (miss in missingRanges) {
            val chunk = fetcher(miss.startEpochSeconds, miss.endEpochSeconds)
            fetchedPrices += chunk
            // Only mark contiguous returned spot spans as covered so temporary API gaps are retried
            if (chunk.isNotEmpty()) {
                val sortedChunk = chunk.sortedBy { it.startEpochSeconds }
                var spanStart = maxOf(miss.startEpochSeconds, sortedChunk.first().startEpochSeconds)
                var spanEnd = sortedChunk.first().startEpochSeconds + sortedChunk.first().durationSeconds.toLong()
                for (i in 1 until sortedChunk.size) {
                    val pt = sortedChunk[i]
                    if (pt.startEpochSeconds <= spanEnd) {
                        spanEnd = maxOf(spanEnd, pt.startEpochSeconds + pt.durationSeconds.toLong())
                    } else {
                        val cappedEnd = (minOf(miss.endEpochSeconds, spanEnd, safeCacheCeiling) / 3600L) * 3600L
                        if (cappedEnd > spanStart) newlyCovered += CachedTimeRange(spanStart, cappedEnd)
                        spanStart = pt.startEpochSeconds
                        spanEnd = pt.startEpochSeconds + pt.durationSeconds.toLong()
                    }
                }
                val cappedEnd = (minOf(miss.endEpochSeconds, spanEnd, safeCacheCeiling) / 3600L) * 3600L
                if (cappedEnd > spanStart) newlyCovered += CachedTimeRange(spanStart, cappedEnd)
            }
        }

        val mergedPrices = lockFor(fileKey).withLock {
            val latest = readSpotCache(file)
            val byTs = LinkedHashMap<Long, SpotPricePoint>()
            for (p in latest.prices) {
                if (p.startEpochSeconds >= pruneBefore) {
                    byTs[p.startEpochSeconds] = p
                }
            }
            for (p in fetchedPrices) {
                if (p.startEpochSeconds >= pruneBefore) {
                    byTs[p.startEpochSeconds] = p
                }
            }
            val updatedCovered = IntervalRangePlanner.pruneRangesBefore(
                ranges = latest.coveredRanges + newlyCovered,
                minStartEpochSeconds = pruneBefore
            )
            val sortedAll = byTs.values.sortedBy { it.startEpochSeconds }
            writeSpotCache(file, SpotCachePayload(coveredRanges = updatedCovered, prices = sortedAll))
            sortedAll
        }

        return mergedPrices
            .filter { (it.startEpochSeconds + it.durationSeconds) > fromEpochSeconds && it.startEpochSeconds < toEpochSeconds }
            .sortedBy { it.startEpochSeconds }
    }

    suspend fun clearCloudCache() = withContext(Dispatchers.IO) {
        try {
            cacheRoot.listFiles()
                ?.filter { it.name.startsWith("meter_cloud_") }
                ?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    suspend fun pruneStaleFiles() = withContext(Dispatchers.IO) {
        try {
            val cutoffMs = System.currentTimeMillis() - RETENTION_SECONDS * 1000L
            cacheRoot.listFiles()?.forEach { f ->
                if (f.name.endsWith(".tmp") || f.lastModified() < cutoffMs) {
                    f.delete()
                }
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun readMeterCache(file: File): MeterCachePayload = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext MeterCachePayload()
        try {
            val parsed = json.decodeFromString<MeterCachePayload>(file.readText(Charsets.UTF_8))
            if (parsed.schemaVersion != CACHE_SCHEMA_VERSION) MeterCachePayload() else parsed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MeterCachePayload()
        }
    }

    private suspend fun writeMeterCache(file: File, payload: MeterCachePayload) = withContext(Dispatchers.IO) {
        try {
            cacheRoot.mkdirs()
            val tmp = File(cacheRoot, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(payload), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cache write failure is non-fatal
        }
    }

    private suspend fun readSpotCache(file: File): SpotCachePayload = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext SpotCachePayload()
        try {
            val parsed = json.decodeFromString<SpotCachePayload>(file.readText(Charsets.UTF_8))
            if (parsed.schemaVersion != CACHE_SCHEMA_VERSION) SpotCachePayload() else parsed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SpotCachePayload()
        }
    }

    private suspend fun writeSpotCache(file: File, payload: SpotCachePayload) = withContext(Dispatchers.IO) {
        try {
            cacheRoot.mkdirs()
            val tmp = File(cacheRoot, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(payload), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cache write failure is non-fatal
        }
    }

    private fun sha256Prefix(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        // Keep trailing 15 minutes uncached locally and 2 hours for Shelly Cloud
        private const val FINALIZATION_BUFFER_SECONDS = 900L
        private const val CLOUD_FINALIZATION_BUFFER_SECONDS = 7_200L
        // Keep up to 75 days (current + previous calendar month)
        private const val RETENTION_SECONDS = 75L * 86_400L
    }
}
