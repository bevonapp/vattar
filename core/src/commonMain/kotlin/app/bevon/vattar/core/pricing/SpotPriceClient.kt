package app.bevon.vattar.core.pricing

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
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
 * - Primary for all other European zones (and fallback): Energy-Charts public API
 *   by Fraunhofer ISE (`api.energy-charts.info/price`, CC BY 4.0).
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
        if (toEpochSeconds <= fromEpochSeconds) return emptyList()
        val zone = biddingZone.trim().uppercase()
        val eleringKey = ELERING_ZONES[zone]

        if (eleringKey != null) {
            try {
                val points = fetchFromElering(eleringKey, fromEpochSeconds, toEpochSeconds)
                if (points.isNotEmpty()) return points
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall through to Energy-Charts fallback
            }
        }

        val energyChartsZone = ENERGY_CHARTS_BZN_MAP[zone] ?: zone
        return fetchFromEnergyCharts(energyChartsZone, fromEpochSeconds, toEpochSeconds)
    }

    private suspend fun fetchFromElering(
        eleringKey: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        val startIso = Instant.fromEpochSeconds(fromEpochSeconds - 3600).toString()
        val endIso = Instant.fromEpochSeconds(toEpochSeconds + 3600).toString()

        val response = httpClient.get("https://dashboard.elering.ee/api/nps/price") {
            parameter("start", startIso)
            parameter("end", endIso)
            header("Accept", "application/json")
            header("User-Agent", USER_AGENT)
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Elering API returned HTTP ${response.status.value}")
        }

        val body = readBoundedBody(response.bodyAsText())
        val root = json.parseToJsonElement(body).jsonObject
        val dataObj = root["data"]?.jsonObject ?: return emptyList()
        val entries: JsonArray = dataObj[eleringKey]?.jsonArray ?: return emptyList()

        val rawPoints = entries.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val ts = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val eurPerMwh = obj["price"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            if (!eurPerMwh.isFinite()) return@mapNotNull null
            ts to (eurPerMwh / 1000.0)
        }.sortedBy { it.first }

        return toSpotPricePoints(rawPoints, fromEpochSeconds, toEpochSeconds)
    }

    private suspend fun fetchFromEnergyCharts(
        biddingZone: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        val response = httpClient.get("https://api.energy-charts.info/price") {
            parameter("bzn", biddingZone)
            parameter("start", fromEpochSeconds - 3600)
            parameter("end", toEpochSeconds + 3600)
            header("Accept", "application/json")
            header("User-Agent", USER_AGENT)
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Energy-Charts API returned HTTP ${response.status.value}")
        }

        val payload = json.decodeFromString<EnergyChartsResponse>(readBoundedBody(response.bodyAsText()))
        val count = minOf(payload.unixSeconds.size, payload.price.size)
        val rawPoints = buildList(count) {
            for (i in 0 until count) {
                val p = payload.price[i] ?: continue
                if (!p.isFinite()) continue
                add(payload.unixSeconds[i] to (p / 1000.0))
            }
        }.sortedBy { it.first }

        return toSpotPricePoints(rawPoints, fromEpochSeconds, toEpochSeconds)
    }

    internal fun toSpotPricePoints(
        rawPoints: List<Pair<Long, Double>>,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> {
        if (rawPoints.isEmpty()) return emptyList()

        // Infer canonical MTU step (900s, 1800s, or 3600s) from the smallest valid positive delta
        // so missing API gaps NEVER stretch a stale price across missing intervals.
        val positiveDeltas = (0 until rawPoints.lastIndex)
            .map { rawPoints[it + 1].first - rawPoints[it].first }
            .filter { it in 300L..3600L }

        val canonicalStep = when {
            positiveDeltas.any { it == 900L } -> 900
            positiveDeltas.any { it == 1800L } -> 1800
            positiveDeltas.isNotEmpty() -> positiveDeltas.min().toInt()
            else -> 3600
        }

        return rawPoints.mapIndexedNotNull { idx, (ts, eurPerKwh) ->
            val nextDelta = if (idx + 1 < rawPoints.size) {
                rawPoints[idx + 1].first - ts
            } else {
                canonicalStep.toLong()
            }
            // Cap duration at canonicalStep so missing intervals remain unpriced (surfaced as missingSpotIntervals)
            val duration = when {
                nextDelta in 300L..canonicalStep.toLong() -> nextDelta.toInt()
                else -> canonicalStep
            }
            val endTs = ts + duration
            if (endTs <= fromEpochSeconds || ts >= toEpochSeconds) {
                null
            } else {
                SpotPricePoint(
                    startEpochSeconds = ts,
                    durationSeconds = duration,
                    eurPerKwh = eurPerKwh
                )
            }
        }
    }

    private fun readBoundedBody(body: String): String {
        if (body.length > MAX_RESPONSE_CHARS) {
            throw IllegalStateException("Spot price API response exceeded maximum allowed size")
        }
        return body
    }

    companion object {
        private const val USER_AGENT = "Vattar/0.2 (+https://github.com/bevonapp/vattar)"
        private const val MAX_RESPONSE_CHARS = 4 * 1024 * 1024
        private val ELERING_ZONES = mapOf(
            "EE" to "ee",
            "FI" to "fi",
            "LV" to "lv",
            "LT" to "lt"
        )
        // Energy-Charts uses mixed-case names for Italian bidding zones
        private val ENERGY_CHARTS_BZN_MAP = mapOf(
            "IT-NORTH" to "IT-North",
            "IT-CENTRE-NORTH" to "IT-Centre-North",
            "IT-CENTRE-SOUTH" to "IT-Centre-South",
            "IT-SOUTH" to "IT-South",
            "IT-SICILY" to "IT-Sicily",
            "IT-SARDINIA" to "IT-Sardinia"
        )
    }
}

@Serializable
private data class EnergyChartsResponse(
    @SerialName("unix_seconds") val unixSeconds: List<Long> = emptyList(),
    val price: List<Double?> = emptyList()
)
