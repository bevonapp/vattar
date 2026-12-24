package app.bevon.vattar.core.meter

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.datetime.Clock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Local JSON-RPC 2.0 adapter for Shelly Pro 3EM (Gen2/Pro) energy meters.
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
            val info = json.decodeFromString<ShellyDeviceInfo>(response.bodyAsText())
            if (!isSupportedEmModel(info)) return null

            val friendlyName = info.name?.takeIf { it.isNotBlank() }
                ?: info.app?.takeIf { it.isNotBlank() }
                ?: info.model?.takeIf { it.isNotBlank() }
                ?: "Shelly Pro 3EM"

            DiscoveredMeter(
                id = info.id ?: info.mac ?: host,
                name = friendlyName,
                host = host,
                port = port,
                model = info.model ?: info.app ?: "Pro3EM",
                adapterType = adapterType
            )
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun fetchLiveStatus(meter: DiscoveredMeter): MeterLiveStatus {
        val baseUrl = buildBaseUrl(meter.host, meter.port)
        val emResp = httpClient.get("$baseUrl/rpc/EM.GetStatus?id=0")
        val em = json.decodeFromString<ShellyEmStatus>(emResp.bodyAsText())

        val totalEnergyWh = try {
            val emDataResp = httpClient.get("$baseUrl/rpc/EMData.GetStatus?id=0")
            if (emDataResp.status.isSuccess()) {
                json.decodeFromString<ShellyEmDataStatus>(emDataResp.bodyAsText()).totalAct
            } else {
                null
            }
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
        bucketSeconds: Int
    ): List<EnergyInterval> {
        require(bucketSeconds > 0) { "bucketSeconds must be positive" }
        if (toEpochSeconds <= fromEpochSeconds) return emptyList()

        val baseUrl = buildBaseUrl(meter.host, meter.port)
        val buckets = LinkedHashMap<Long, Double>()

        var cursorTs = fromEpochSeconds
        var safetyPages = 0
        val maxPages = 200

        while (cursorTs < toEpochSeconds && safetyPages < maxPages) {
            safetyPages++
            val url = "$baseUrl/rpc/EMData.GetData?id=0&ts=$cursorTs&end_ts=$toEpochSeconds"
            val response = httpClient.get(url)
            if (!response.status.isSuccess()) {
                throw IllegalStateException("Shelly EMData.GetData failed with HTTP ${response.status.value}")
            }

            val payload = json.decodeFromString<ShellyEmDataResponse>(response.bodyAsText())
            val keyIndices = resolveEnergyKeyIndices(payload.keys)

            for (block in payload.data) {
                val period = block.period.coerceAtLeast(1)
                block.values.forEachIndexed { idx, row ->
                    val recordTs = block.ts + idx.toLong() * period
                    if (recordTs in fromEpochSeconds until toEpochSeconds) {
                        val energyWh = extractActiveEnergyWh(row, keyIndices)
                        if (energyWh >= 0.0) {
                            val bucketStart = (recordTs / bucketSeconds) * bucketSeconds
                            buckets[bucketStart] = (buckets[bucketStart] ?: 0.0) + energyWh
                        }
                    }
                }
            }

            val nextTs = payload.nextRecordTs
            if (nextTs == null || nextTs <= cursorTs || nextTs >= toEpochSeconds) {
                break
            }
            cursorTs = nextTs
        }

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

    private fun buildBaseUrl(host: String, port: Int): String {
        val cleanHost = host.removePrefix("http://").removePrefix("https://").trimEnd('/')
        return if (port == 80) "http://$cleanHost" else "http://$cleanHost:$port"
    }

    private fun isSupportedEmModel(info: ShellyDeviceInfo): Boolean {
        val fingerprint = listOfNotNull(info.app, info.model, info.id).joinToString(" ").lowercase()
        return fingerprint.contains("3em") ||
            fingerprint.contains("proem") ||
            fingerprint.contains("spem-")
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

    private fun extractActiveEnergyWh(row: List<Double>, keyIndices: EnergyKeyIndices): Double {
        keyIndices.totalIndex?.let { idx ->
            if (idx < row.size) return row[idx]
        }
        if (keyIndices.phaseIndices.isNotEmpty()) {
            return keyIndices.phaseIndices.sumOf { idx -> row.getOrElse(idx) { 0.0 } }
        }
        // Fallback when keys list is omitted by firmware: standard Shelly Pro 3EM order
        // puts a_total_act_energy at 0, b at 16, c at 32, or total_act_energy if single-column.
        return row.firstOrNull() ?: 0.0
    }

    companion object {
        const val ADAPTER_TYPE = "shelly-pro-3em"
    }
}

@Serializable
internal data class ShellyDeviceInfo(
    val id: String? = null,
    val name: String? = null,
    val mac: String? = null,
    val model: String? = null,
    val app: String? = null,
    val gen: Int? = null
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
    val values: List<List<Double>> = emptyList()
)
