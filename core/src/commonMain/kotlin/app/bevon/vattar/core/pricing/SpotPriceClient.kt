package app.bevon.vattar.core.pricing

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Single spot electricity price interval (net EUR/kWh, excluding VAT).
 */
@Serializable
data class SpotPricePoint(
    val startEpochSeconds: Long,
    val durationSeconds: Int,
    val eurPerKwh: Double
)

/**
 * Multi-source European historical spot price client.
 *
 * - Primary for EE, FI, LV, LT: Elering Live public API (`dashboard.elering.ee/api/nps/price`)
 * - Primary for all other European zones (and fallback): Energy-Charts public API (`api.energy-charts.info/price`)
 */
class SpotPriceClient(
    private val httpClient: HttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) {

    suspend fun fetchHistoricalPrices(
        biddingZone: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        val zone = biddingZone.uppercase()
        val eleringKey = ELERING_ZONES[zone]

        if (eleringKey != null) {
            try {
                val points = fetchFromElering(eleringKey, fromEpochSeconds, toEpochSeconds)
                if (points.isNotEmpty()) return points
            } catch (_: Exception) {
                // Fall through to Energy-Charts fallback
            }
        }

        return fetchFromEnergyCharts(zone, fromEpochSeconds, toEpochSeconds)
    }

    private suspend fun fetchFromElering(
        eleringKey: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        // Fetch slightly padded window to guarantee boundary coverage
        val startIso = Instant.fromEpochSeconds(fromEpochSeconds - 3600).toString()
        val endIso = Instant.fromEpochSeconds(toEpochSeconds + 3600).toString()
        val url = "https://dashboard.elering.ee/api/nps/price?start=$startIso&end=$endIso"

        val response = httpClient.get(url) {
            header("Accept", "application/json")
            header("User-Agent", USER_AGENT)
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Elering API returned HTTP ${response.status.value}")
        }

        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val dataObj = root["data"]?.jsonObject ?: return emptyList()
        val entries: JsonArray = dataObj[eleringKey]?.jsonArray ?: return emptyList()

        val rawPoints = entries.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val ts = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val eurPerMwh = obj["price"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            ts to (eurPerMwh / 1000.0)
        }.sortedBy { it.first }

        return toSpotPricePoints(rawPoints)
    }

    private suspend fun fetchFromEnergyCharts(
        biddingZone: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        val url = "https://api.energy-charts.info/price?bzn=$biddingZone&start=${fromEpochSeconds - 3600}&end=${toEpochSeconds + 3600}"
        val response = httpClient.get(url) {
            header("Accept", "application/json")
            header("User-Agent", USER_AGENT)
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Energy-Charts API returned HTTP ${response.status.value}")
        }

        val payload = json.decodeFromString<EnergyChartsResponse>(response.bodyAsText())
        val count = minOf(payload.unixSeconds.size, payload.price.size)
        val rawPoints = buildList(count) {
            for (i in 0 until count) {
                val p = payload.price[i] ?: continue
                add(payload.unixSeconds[i] to (p / 1000.0))
            }
        }.sortedBy { it.first }

        return toSpotPricePoints(rawPoints)
    }

    private fun toSpotPricePoints(rawPoints: List<Pair<Long, Double>>): List<SpotPricePoint> {
        if (rawPoints.isEmpty()) return emptyList()
        val defaultDuration = if (rawPoints.size >= 2) {
            val delta = (rawPoints[1].first - rawPoints[0].first).toInt()
            if (delta in listOf(900, 1800, 3600)) delta else 3600
        } else {
            3600
        }

        return rawPoints.mapIndexed { idx, (ts, eurPerKwh) ->
            val nextDelta = if (idx + 1 < rawPoints.size) {
                (rawPoints[idx + 1].first - ts).toInt()
            } else {
                defaultDuration
            }
            val duration = if (nextDelta in 300..7200) nextDelta else defaultDuration
            SpotPricePoint(
                startEpochSeconds = ts,
                durationSeconds = duration,
                eurPerKwh = eurPerKwh
            )
        }
    }

    companion object {
        private const val USER_AGENT = "Vattar/0.1 (+https://github.com/bevonapp/vattar)"
        private val ELERING_ZONES = mapOf(
            "EE" to "ee",
            "FI" to "fi",
            "LV" to "lv",
            "LT" to "lt"
        )
    }
}

@Serializable
private data class EnergyChartsResponse(
    @SerialName("unix_seconds") val unixSeconds: List<Long> = emptyList(),
    val price: List<Double?> = emptyList()
)
