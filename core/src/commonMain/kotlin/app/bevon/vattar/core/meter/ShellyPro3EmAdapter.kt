package app.bevon.vattar.core.meter

import app.bevon.vattar.core.net.readBoundedUtf8
import app.bevon.vattar.core.net.sanitizeDisplayName
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.Clock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Local JSON-RPC 2.0 adapter for Shelly Pro 3EM (Gen2/Pro 3-phase) energy meters.
 *
 * Uses only local HTTP endpoints — no Shelly Cloud account required:
 * - `GET http://<host>/rpc/Shelly.GetDeviceInfo`
 * - `GET http://<host>/rpc/EM.GetStatus?id=0`
 * - `GET http://<host>/rpc/EMData.GetStatus?id=0`
 * - `GET http://<host>/rpc/EMData.GetData?id=0&ts=<from>&end_ts=<to>`
 */
class ShellyPro3EmAdapter(
    private val httpClient: HttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) : EnergyMeterAdapter {

    override val adapterType: String = ADAPTER_TYPE

    override suspend fun probeDevice(host: String, port: Int): DiscoveredMeter? {
        return try {
            val baseUrl = buildBaseUrl(host, port)
            val response = httpClient.get("$baseUrl/rpc/Shelly.GetDeviceInfo")
            if (!response.status.isSuccess()) return null
            val body = response.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly")
            val info = json.decodeFromString<ShellyDeviceInfo>(body)
            if (!isSupportedThreePhaseEmModel(info)) return null

            val friendlyName = sanitizeDisplayName(
                info.name?.takeIf { it.isNotBlank() }
                    ?: info.app?.takeIf { it.isNotBlank() }
                    ?: info.model?.takeIf { it.isNotBlank() }
                    ?: "Shelly Pro 3EM"
            ).ifBlank { "Shelly Pro 3EM" }

            val (cleanHost, effectivePort) = parseHostAndPort(host, port)
            DiscoveredMeter(
                id = info.id ?: info.mac ?: cleanHost,
                name = friendlyName,
                host = cleanHost,
                port = effectivePort,
                model = info.model ?: info.app ?: "Pro3EM",
                adapterType = adapterType
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun fetchLiveStatus(meter: DiscoveredMeter): MeterLiveStatus {
        val baseUrl = buildBaseUrl(meter.host, meter.port)
        val emResp = httpClient.get("$baseUrl/rpc/EM.GetStatus?id=0")
        if (!emResp.status.isSuccess()) {
            throw IllegalStateException("Shelly EM.GetStatus failed with HTTP ${emResp.status.value}")
        }
        val em = json.decodeFromString<ShellyEmStatus>(emResp.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly"))

        val totalEnergyWh = try {
            val emDataResp = httpClient.get("$baseUrl/rpc/EMData.GetStatus?id=0")
            if (emDataResp.status.isSuccess()) {
                json.decodeFromString<ShellyEmDataStatus>(emDataResp.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly")).totalAct
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val totalPower = em.totalActPower
            ?: ((em.aActPower ?: 0.0) + (em.bActPower ?: 0.0) + (em.cActPower ?: 0.0))

        return MeterLiveStatus(
            totalPowerWatts = totalPower,
            phaseAPowerWatts = em.aActPower,
            phaseBPowerWatts = em.bActPower,
            phaseCPowerWatts = em.cActPower,
            totalActiveEnergyWh = totalEnergyWh,
            timestampEpochSeconds = Clock.System.now().epochSeconds
        )
    }

    override suspend fun fetchEnergyIntervals(
        meter: DiscoveredMeter,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int,
        onProgress: ((Float) -> Unit)?
    ): List<EnergyInterval> {
        require(bucketSeconds > 0) { "bucketSeconds must be positive" }
        if (toEpochSeconds <= fromEpochSeconds) {
            onProgress?.invoke(1f)
            return emptyList()
        }

        val baseUrl = buildBaseUrl(meter.host, meter.port)

        // Ask the meter which timestamp ranges actually exist in flash memory (1 tiny RPC call)
        // so we skip empty days before the meter was installed and avoid wasted requests.
        val effectiveFrom = resolveEarliestDataTimestamp(baseUrl, fromEpochSeconds, toEpochSeconds)
        if (effectiveFrom >= toEpochSeconds) {
            onProgress?.invoke(1f)
            return emptyList()
        }

        val totalSpan = (toEpochSeconds - effectiveFrom).coerceAtLeast(1L).toDouble()
        val buckets = LinkedHashMap<Long, Double>()
        val seenRecordTs = HashSet<Long>()
        onProgress?.invoke(0f)

        // Fetch 1 day at a time via fast CSV (/emdata/0/data.csv, ~400 KB/day, ~1-2s on ESP32).
        // If any single day's CSV fails or is unsupported, fall back to JSON-RPC for THAT day only
        // so already-fetched days are never discarded and progress never jumps back to 0%.
        var dayStart = effectiveFrom
        var csvSupported = true
        while (dayStart < toEpochSeconds) {
            val dayEnd = minOf(dayStart + CSV_CHUNK_SECONDS, toEpochSeconds)
            val daySpan = (dayEnd - dayStart).coerceAtLeast(1L).toDouble()
            val baseOffset = (dayStart - effectiveFrom).toDouble()

            val csvOk = if (csvSupported) {
                tryFetchDayViaCsv(
                    baseUrl = baseUrl,
                    dayStart = dayStart,
                    dayEnd = dayEnd,
                    fromEpochSeconds = fromEpochSeconds,
                    toEpochSeconds = toEpochSeconds,
                    bucketSeconds = bucketSeconds,
                    buckets = buckets,
                    seenRecordTs = seenRecordTs
                )
            } else {
                false
            }

            if (!csvOk) {
                if (dayStart == effectiveFrom) {
                    // Device does not support CSV at all — use RPC for remaining days directly
                    csvSupported = false
                }
                fetchRangeViaRpc(
                    baseUrl = baseUrl,
                    rangeStart = dayStart,
                    rangeEnd = dayEnd,
                    fromEpochSeconds = fromEpochSeconds,
                    toEpochSeconds = toEpochSeconds,
                    bucketSeconds = bucketSeconds,
                    buckets = buckets,
                    seenRecordTs = seenRecordTs
                ) { subFrac ->
                    val overall = ((baseOffset + subFrac * daySpan) / totalSpan).toFloat().coerceIn(0f, 0.99f)
                    onProgress?.invoke(overall)
                }
            }

            dayStart = dayEnd
            val overall = ((dayStart - effectiveFrom).toDouble() / totalSpan).toFloat().coerceIn(0f, 0.99f)
            onProgress?.invoke(overall)
        }

        onProgress?.invoke(1f)
        return buckets.entries
            .sortedBy { it.key }
            .map { (startTs, wh) ->
                EnergyInterval(
                    startEpochSeconds = startTs,
                    durationSeconds = bucketSeconds,
                    activeEnergyWh = wh
                )
            }
    }

    /**
     * Queries `EMData.GetRecords` to find the earliest stored timestamp >= [fromEpochSeconds].
     * Falls back silently to [fromEpochSeconds] if unsupported.
     */
    private suspend fun resolveEarliestDataTimestamp(
        baseUrl: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): Long {
        return try {
            var cursorTs: Long? = fromEpochSeconds
            var pages = 0
            var earliestOverlap: Long? = null
            var sawAnyBlock = false
            while (cursorTs != null && pages < MAX_RECORD_PAGES) {
                pages++
                val resp = httpClient.get("$baseUrl/rpc/EMData.GetRecords?id=0&ts=$cursorTs")
                if (!resp.status.isSuccess()) return fromEpochSeconds
                val payload = json.decodeFromString<ShellyEmRecordsResponse>(
                    resp.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly")
                )
                if (payload.dataBlocks.isNotEmpty()) {
                    sawAnyBlock = true
                    for (block in payload.dataBlocks) {
                        val blockEnd = block.ts + block.records.toLong() * block.period.coerceAtLeast(1)
                        if (blockEnd > fromEpochSeconds && block.ts < toEpochSeconds) {
                            val clamped = maxOf(block.ts, fromEpochSeconds)
                            if (earliestOverlap == null || clamped < earliestOverlap) {
                                earliestOverlap = clamped
                            }
                        }
                    }
                }
                val next = payload.nextRecordTs
                if (next == null || next <= cursorTs || next >= toEpochSeconds) {
                    cursorTs = null
                } else {
                    cursorTs = next
                }
            }
            when {
                earliestOverlap != null -> earliestOverlap
                cursorTs != null -> fromEpochSeconds // Pagination limit hit; fall back safely
                sawAnyBlock -> toEpochSeconds
                else -> fromEpochSeconds
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fromEpochSeconds
        }
    }

    /**
     * Fetches a single 1-day range via `/emdata/0/data.csv`. Returns true on success, false to trigger RPC fallback.
     */
    private suspend fun tryFetchDayViaCsv(
        baseUrl: String,
        dayStart: Long,
        dayEnd: Long,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int,
        buckets: LinkedHashMap<Long, Double>,
        seenRecordTs: HashSet<Long>
    ): Boolean {
        val url = "$baseUrl/emdata/0/data.csv?ts=$dayStart&end_ts=$dayEnd&add_keys=true"
        val response = try {
            httpClient.get(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (!response.status.isSuccess()) return false

        val body = try {
            response.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly CSV")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }

        val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return true

        val header = lines.first().trimStart('\uFEFF').split(',').map { it.trim() }
        val tsIdx = header.indexOfFirst {
            it.equals("timestamp", ignoreCase = true) || it.equals("ts", ignoreCase = true)
        }
        val keyIndices = resolveEnergyKeyIndices(header)
        val hasValidHeader = tsIdx >= 0 && (keyIndices.totalIndex != null || keyIndices.phaseIndices.isNotEmpty())
        if (!hasValidHeader) {
            return lines.size <= 1
        }

        for (i in 1 until lines.size) {
            val cols = lines[i].split(',')
            val recordTs = cols.getOrNull(tsIdx)?.trim()?.toLongOrNull() ?: continue
            if (recordTs in fromEpochSeconds until toEpochSeconds && seenRecordTs.add(recordTs)) {
                val energyWh = extractCsvActiveEnergyWh(cols, keyIndices)
                if (energyWh != null && energyWh.isFinite() && energyWh >= 0.0) {
                    val bucketStart = (recordTs / bucketSeconds) * bucketSeconds
                    buckets[bucketStart] = (buckets[bucketStart] ?: 0.0) + energyWh
                }
            }
        }
        return true
    }

    private suspend fun fetchRangeViaRpc(
        baseUrl: String,
        rangeStart: Long,
        rangeEnd: Long,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int,
        buckets: LinkedHashMap<Long, Double>,
        seenRecordTs: HashSet<Long>,
        onSubProgress: (Float) -> Unit
    ) {
        val span = (rangeEnd - rangeStart).coerceAtLeast(1L).toDouble()
        var cursorTs = rangeStart
        var pages = 0
        var truncated = false

        while (cursorTs < rangeEnd) {
            if (pages >= MAX_PAGES) {
                truncated = true
                break
            }
            pages++
            val url = "$baseUrl/rpc/EMData.GetData?id=0&ts=$cursorTs&end_ts=$rangeEnd"
            val response = httpClient.get(url)
            if (!response.status.isSuccess()) {
                throw IllegalStateException("Shelly EMData.GetData failed with HTTP ${response.status.value}")
            }

            val payload = json.decodeFromString<ShellyEmDataResponse>(response.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly"))
            val keyIndices = resolveEnergyKeyIndices(payload.keys)

            for (block in payload.data) {
                val period = block.period.coerceAtLeast(1)
                block.values.forEachIndexed { idx, row ->
                    val recordTs = block.ts + idx.toLong() * period
                    if (recordTs in fromEpochSeconds until toEpochSeconds && seenRecordTs.add(recordTs)) {
                        val energyWh = extractActiveEnergyWh(row, keyIndices)
                        if (energyWh != null && energyWh.isFinite() && energyWh >= 0.0) {
                            val bucketStart = (recordTs / bucketSeconds) * bucketSeconds
                            buckets[bucketStart] = (buckets[bucketStart] ?: 0.0) + energyWh
                        }
                    }
                }
            }

            val nextTs = payload.nextRecordTs
            if (nextTs == null || nextTs <= cursorTs || nextTs >= rangeEnd) {
                break
            }
            cursorTs = nextTs
            onSubProgress(((cursorTs - rangeStart).toDouble() / span).toFloat().coerceIn(0f, 0.99f))
        }

        if (truncated) {
            throw IllegalStateException(
                "Shelly EMData pagination limit ($MAX_PAGES pages) reached before end of billing period"
            )
        }
    }

    private fun extractCsvActiveEnergyWh(cols: List<String>, keyIndices: EnergyKeyIndices): Double? {
        keyIndices.totalIndex?.let { idx ->
            return cols.getOrNull(idx)?.trim()?.toDoubleOrNull()
        }
        if (keyIndices.phaseIndices.isNotEmpty()) {
            val values = keyIndices.phaseIndices.mapNotNull { idx ->
                cols.getOrNull(idx)?.trim()?.toDoubleOrNull()
            }
            return if (values.isNotEmpty()) values.sum() else null
        }
        return null
    }

    internal fun buildBaseUrl(host: String, port: Int): String {
        val (cleanHost, effectivePort) = parseHostAndPort(host, port)
        val hostWithoutZone = cleanHost.substringBefore('%')
        val formattedHost = if (hostWithoutZone.contains(':') && !hostWithoutZone.startsWith('[')) {
            "[$hostWithoutZone]"
        } else {
            hostWithoutZone
        }
        return URLBuilder(
            protocol = URLProtocol.HTTP,
            host = formattedHost,
            port = effectivePort
        ).buildString().trimEnd('/')
    }

    internal fun parseHostAndPort(rawHost: String, defaultPort: Int): Pair<String, Int> {
        val trimmed = rawHost.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        require(trimmed.isNotEmpty()) { "Meter host cannot be blank" }
        require(trimmed.none { it == '/' || it == '?' || it == '#' || it == '@' || it.isWhitespace() }) {
            "Invalid meter host: $rawHost"
        }

        // Bracketed IPv6 with optional :port, e.g. [fe80::1]:8080
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf(']')
            require(closeIdx > 1) { "Malformed IPv6 host: $rawHost" }
            val ipv6 = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            val parsedPort = if (rest.startsWith(':')) {
                rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: throw IllegalArgumentException("Invalid port in host: $rawHost")
            } else {
                defaultPort
            }
            return ipv6 to parsedPort
        }

        // Bare IPv6 literal (multiple colons)
        if (trimmed.count { it == ':' } > 1) {
            return trimmed to defaultPort
        }

        // IPv4 or hostname with optional :port
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx > 0) {
            val h = trimmed.substring(0, colonIdx)
            val p = trimmed.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65535 }
                ?: throw IllegalArgumentException("Invalid port in host: $rawHost")
            return h to p
        }

        return trimmed to defaultPort
    }

    private fun isSupportedThreePhaseEmModel(info: ShellyDeviceInfo): Boolean {
        if (info.profile?.equals("monophase", ignoreCase = true) == true) return false
        val fingerprint = listOfNotNull(info.app, info.model, info.id).joinToString(" ").lowercase()
        if (fingerprint.contains("proem") || fingerprint.contains("spem-002")) return false
        return fingerprint.contains("3em") || fingerprint.contains("spem-003")
    }

    private data class EnergyKeyIndices(
        val totalIndex: Int?,
        val phaseIndices: List<Int>
    )

    private fun resolveEnergyKeyIndices(keys: List<String>): EnergyKeyIndices {
        val totalIdx = keys.indexOfFirst { it == "total_act_energy" }.takeIf { it >= 0 }
        val phaseIndices = listOf("a_total_act_energy", "b_total_act_energy", "c_total_act_energy")
            .mapNotNull { key -> keys.indexOf(key).takeIf { it >= 0 } }
        return EnergyKeyIndices(totalIndex = totalIdx, phaseIndices = phaseIndices)
    }

    private fun extractActiveEnergyWh(row: List<Double?>, keyIndices: EnergyKeyIndices): Double? {
        keyIndices.totalIndex?.let { idx ->
            if (idx < row.size) return row[idx]
        }
        if (keyIndices.phaseIndices.isNotEmpty()) {
            val values = keyIndices.phaseIndices.mapNotNull { idx -> row.getOrNull(idx) }
            return if (values.isNotEmpty()) values.sum() else null
        }
        // Fallback when keys list is omitted: standard 3-phase Pro 3EM places phases at 0, 16, 32
        if (row.size >= 33) {
            val phases = listOfNotNull(row[0], row[16], row[32])
            if (phases.isNotEmpty()) return phases.sum()
        }
        return row.firstOrNull()
    }

    companion object {
        const val ADAPTER_TYPE = "shelly-pro-3em"
        const val MAX_PAGES = 5_000
        private const val MAX_RECORD_PAGES = 32
        private const val CSV_CHUNK_SECONDS = 86_400L
        private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024
    }
}

@Serializable
internal data class ShellyEmRecordsResponse(
    @SerialName("data_blocks") val dataBlocks: List<ShellyEmRecordBlock> = emptyList(),
    @SerialName("next_record_ts") val nextRecordTs: Long? = null
)

@Serializable
internal data class ShellyEmRecordBlock(
    val ts: Long,
    val period: Int = 60,
    val records: Int = 0
)

@Serializable
internal data class ShellyDeviceInfo(
    val id: String? = null,
    val name: String? = null,
    val mac: String? = null,
    val model: String? = null,
    val app: String? = null,
    val gen: Int? = null,
    val profile: String? = null,
    @SerialName("auth_en") val authEn: Boolean? = null
)

@Serializable
internal data class ShellyEmStatus(
    @SerialName("a_act_power") val aActPower: Double? = null,
    @SerialName("b_act_power") val bActPower: Double? = null,
    @SerialName("c_act_power") val cActPower: Double? = null,
    @SerialName("total_act_power") val totalActPower: Double? = null
)

@Serializable
internal data class ShellyEmDataStatus(
    @SerialName("total_act") val totalAct: Double? = null
)

@Serializable
internal data class ShellyEmDataResponse(
    val keys: List<String> = emptyList(),
    val data: List<ShellyEmDataBlock> = emptyList(),
    @SerialName("next_record_ts") val nextRecordTs: Long? = null
)

@Serializable
internal data class ShellyEmDataBlock(
    val ts: Long,
    val period: Int = 60,
    val values: List<List<Double?>> = emptyList()
)
