package app.bevon.vattar.core.meter

import app.bevon.vattar.core.net.readBoundedUtf8
import app.bevon.vattar.core.net.sanitizeDisplayName
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Thrown when Shelly Cloud rejects the user's Authorization Cloud Key or Server URL.
 * Never includes the auth key in the message.
 */
class ShellyCloudAuthException(message: String) : IllegalStateException(message)

/**
 * Optional, opt-in adapter for Shelly Cloud remote access.
 *
 * Uses the user's own Shelly Cloud Server URL (`https://<server>.shelly.cloud`) and
 * Authorization Cloud Key from the official Shelly Smart Control app:
 * - Discovery & live status: `POST https://<server>/device/all_status` (`show_info=true`)
 * - Friendly device names (best-effort): `POST https://<server>/interface/device/list`
 * - Single device live status: `POST https://<server>/device/status`
 * - Historical 3-phase consumption: `GET https://<server>/v2/statistics/power-consumption/em-3p`
 *
 * Rate limiting: Shelly Cloud enforces 1 request/second per account. All requests are serialized
 * through a [Mutex] with a shared next-allowed timestamp ([minRequestIntervalMs]) and automatic
 * backoff retry on HTTP 429.
 */
class ShellyCloudAdapter(
    private val httpClient: HttpClient,
    private val serverUrl: String,
    private val authKey: String,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
    private val minRequestIntervalMs: Long = DEFAULT_MIN_REQUEST_INTERVAL_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) : EnergyMeterAdapter {

    override val adapterType: String = ADAPTER_TYPE

    private val normalizedBaseUrl: String = normalizeAndValidateServerUrl(serverUrl)
    private val cleanAuthKey: String = validateAuthKey(authKey)
    private val encodedAuthKey: String = cleanAuthKey.encodeURLParameter()

    private val rateLimitMutex = Mutex()
    private var nextAllowedRequestMs: Long = Long.MIN_VALUE

    private val cacheMutex = Mutex()
    private val cachedLiveStatus = mutableMapOf<String, MeterLiveStatus>()

    /**
     * Lists all 3-phase Shelly Pro 3EM / 3EM meters attached to the user's Shelly Cloud account.
     */
    suspend fun discoverDevices(): List<DiscoveredMeter> {
        val response = executeRateLimited {
            httpClient.post("$normalizedBaseUrl/device/all_status") {
                setBody(FormDataContent(Parameters.build {
                    append("auth_key", cleanAuthKey)
                    append("show_info", "true")
                }))
            }
        }
        val body = readBoundedBody(response)
        val root = parseJsonObject(body)
        checkApiErrors(root)

        val devicesStatus = (root["data"] as? JsonObject)
            ?.get("devices_status") as? JsonObject
            ?: return emptyList()
        if (devicesStatus.isEmpty()) return emptyList()

        // Best-effort lookup of user-configured friendly names from Shelly Smart Control
        val friendlyNames = fetchFriendlyNamesBestEffort()

        val result = mutableListOf<DiscoveredMeter>()
        val nowSec = Clock.System.now().epochSeconds

        for ((rawKey, element) in devicesStatus) {
            val deviceObj = element as? JsonObject ?: continue
            if (!isSupportedThreePhaseCloudDevice(rawKey, deviceObj)) continue

            val devInfo = deviceObj["_dev_info"] as? JsonObject
            val cloudId = (devInfo?.stringOrNull("id") ?: deviceObj.stringOrNull("id") ?: rawKey)
                .trim()
                .lowercase()
            if (cloudId.isBlank()) continue

            val code = devInfo?.stringOrNull("code")
                ?: deviceObj.stringOrNull("code")
                ?: "Pro3EM"
            val name = sanitizeDisplayName(
                friendlyNames[cloudId]
                    ?: deviceObj.stringOrNull("name")?.takeIf { it.isNotBlank() }
                    ?: devInfo?.stringOrNull("name")?.takeIf { it.isNotBlank() }
                    ?: "Shelly Pro 3EM"
            ).ifBlank { "Shelly Pro 3EM" }

            // Match local Shelly.GetDeviceInfo ID convention (shellypro3em-<mac>) when possible
            val meterId = if (cloudId.contains('-')) cloudId else "shellypro3em-$cloudId"

            val live = parseLiveStatus(deviceObj, nowSec)
            cacheMutex.withLock {
                if (live != null) {
                    cachedLiveStatus[cloudId] = live
                } else {
                    cachedLiveStatus.remove(cloudId)
                }
            }

            result += DiscoveredMeter(
                id = meterId,
                name = name,
                host = cloudId,
                port = 443,
                model = code,
                adapterType = adapterType
            )
        }

        return result.sortedBy { it.name.lowercase() }
    }

    override suspend fun probeDevice(host: String, port: Int): DiscoveredMeter? {
        val targetId = host.trim().lowercase()
        return discoverDevices().firstOrNull {
            it.host.equals(targetId, ignoreCase = true) || it.id.equals(targetId, ignoreCase = true)
        }
    }

    override suspend fun fetchLiveStatus(meter: DiscoveredMeter): MeterLiveStatus {
        val cloudId = extractCloudDeviceId(meter)
        val nowSec = Clock.System.now().epochSeconds
        val cached = cacheMutex.withLock { cachedLiveStatus[cloudId] }
        if (cached != null && (nowSec - cached.timestampEpochSeconds) <= LIVE_CACHE_TTL_SECONDS) {
            return cached
        }

        val response = executeRateLimited {
            httpClient.post("$normalizedBaseUrl/device/status") {
                setBody(FormDataContent(Parameters.build {
                    append("id", cloudId)
                    append("auth_key", cleanAuthKey)
                }))
            }
        }
        val body = readBoundedBody(response)
        val root = parseJsonObject(body)
        checkApiErrors(root)

        val deviceStatus = (root["data"] as? JsonObject)
            ?.get("device_status") as? JsonObject
            ?: throw IllegalStateException("Shelly Cloud returned no device status")

        val live = parseLiveStatus(deviceStatus, nowSec)
            ?: throw IllegalStateException("Shelly Cloud device does not report 3-phase power")
        cacheMutex.withLock {
            cachedLiveStatus[cloudId] = live
        }
        return live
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

        val cloudId = extractCloudDeviceId(meter)
        val dedupedByTs = LinkedHashMap<Long, Pair<Int, Double>>() // startEpoch -> (durationSec, wh)

        // Shelly Cloud's /v2/statistics/power-consumption/em-3p flattens multi-day `date_range=custom`
        // queries into daily (00:00) totals. Querying one calendar day at a time with `date_range=day`
        // guarantees hourly (3600s) resolution for accurate day/night grid tariffs and spot prices.
        val firstDayUtc = ((fromEpochSeconds - DAY_QUERY_PAD_SECONDS) / 86_400L) * 86_400L
        val lastDayUtc = ((toEpochSeconds + DAY_QUERY_PAD_SECONDS) / 86_400L) * 86_400L
        val dayStarts = mutableListOf<Long>()
        var dayCursor = firstDayUtc
        while (dayCursor <= lastDayUtc && dayStarts.size < MAX_DAY_REQUESTS) {
            dayStarts += dayCursor
            dayCursor += 86_400L
        }
        if (dayCursor <= lastDayUtc) {
            throw IllegalStateException(
                "Shelly Cloud pagination limit ($MAX_DAY_REQUESTS days) reached before end of billing period"
            )
        }

        val totalDays = dayStarts.size.coerceAtLeast(1).toDouble()
        onProgress?.invoke(0f)

        dayStarts.forEachIndexed { index, dayStart ->
            val response = executeRateLimited {
                httpClient.get("$normalizedBaseUrl/v2/statistics/power-consumption/em-3p") {
                    parameter("id", cloudId)
                    parameter("channel", "0")
                    parameter("date_range", "day")
                    parameter("date_from", formatUtcDateTime(dayStart))
                    parameter("auth_key", cleanAuthKey)
                }
            }
            val body = readBoundedBody(response)
            val root = parseJsonObject(body)
            checkApiErrors(root)

            val dataObj = root["data"] as? JsonObject
            val tzName = root.stringOrNull("timezone") ?: dataObj?.stringOrNull("timezone")
            val tz = tzName?.let {
                try {
                    TimeZone.of(it)
                } catch (_: Exception) {
                    TimeZone.UTC
                }
            } ?: TimeZone.UTC

            val explicitIntervalSec = parseIntervalHint(
                root.stringOrNull("interval") ?: dataObj?.stringOrNull("interval")
            )

            val (allTimestamps, validEntries) = parseThreePhaseConsumption(root, dataObj, tz)
            val stepSeconds = explicitIntervalSec ?: inferStepSeconds(allTimestamps)

            for ((ts, wh) in validEntries) {
                if (ts in fromEpochSeconds until toEpochSeconds) {
                    val existing = dedupedByTs[ts]
                    // Always prefer higher resolution (smaller stepSeconds, e.g. 3600s over 86400s)
                    if (existing == null || stepSeconds < existing.first) {
                        dedupedByTs[ts] = stepSeconds to wh
                    }
                }
            }

            val fraction = ((index + 1).toDouble() / totalDays).toFloat().coerceIn(0f, 0.99f)
            onProgress?.invoke(fraction)
        }

        onProgress?.invoke(1f)
        return dedupedByTs.entries
            .sortedBy { it.key }
            .map { (startTs, pair) ->
                EnergyInterval(
                    startEpochSeconds = startTs,
                    durationSeconds = pair.first,
                    activeEnergyWh = pair.second
                )
            }
    }

    /**
     * Parses 3-phase consumption from `/v2/statistics/power-consumption/em-3p` in priority order:
     * 1. 2D per-phase `history` (`[[phase0...], [phase1...], [phase2...]]`) — summed across non-missing phases
     * 2. `sum` array of `{datetime, consumption, missing}` objects (3-phase total)
     * 3. 1D `history` array of `{datetime, consumption, missing}` objects
     *
     * Returns `(allTimestampsForStepInference, validTimestampToWhPairs)`.
     */
    private fun parseThreePhaseConsumption(
        root: JsonObject,
        dataObj: JsonObject?,
        tz: TimeZone
    ): Pair<List<Long>, List<Pair<Long, Double>>> {
        val historyArr = (root["history"] as? JsonArray) ?: (dataObj?.get("history") as? JsonArray)
        val sumArr = (root["sum"] as? JsonArray) ?: (dataObj?.get("sum") as? JsonArray)

        // 1. 2D per-phase history arrays
        if (historyArr != null && historyArr.any { it is JsonArray }) {
            val allTimestamps = LinkedHashSet<Long>()
            val summedByTs = LinkedHashMap<Long, Double>()
            for (phaseElem in historyArr) {
                val phaseArr = phaseElem as? JsonArray ?: continue
                val (phaseAllTs, phaseValid) = parseSingleSeriesArray(phaseArr, tz)
                allTimestamps.addAll(phaseAllTs)
                for ((ts, wh) in phaseValid) {
                    summedByTs[ts] = (summedByTs[ts] ?: 0.0) + wh
                }
            }
            return allTimestamps.sorted() to summedByTs.entries.sortedBy { it.key }.map { it.key to it.value }
        }

        // 2. 3-phase `sum` array (preferred over single-channel 1D `history`)
        if (sumArr != null && sumArr.any { (it as? JsonObject)?.stringOrNull("datetime") != null }) {
            return parseSingleSeriesArray(sumArr, tz)
        }

        // 3. Fallback: 1D `history` array
        if (historyArr != null) {
            return parseSingleSeriesArray(historyArr, tz)
        }

        return emptyList<Long>() to emptyList()
    }

    private fun parseSingleSeriesArray(
        array: JsonArray,
        tz: TimeZone
    ): Pair<List<Long>, List<Pair<Long, Double>>> {
        val allTimestamps = mutableListOf<Long>()
        val validEntries = mutableListOf<Pair<Long, Double>>()
        var previousRawDatetime: String? = null
        var previousEpoch: Long? = null

        for (elem in array) {
            val entry = elem as? JsonObject ?: continue
            val dtRaw = entry.stringOrNull("datetime") ?: continue
            var epochSec = parseShellyDatetime(dtRaw, tz) ?: continue

            // Handle DST fall-back repeated local timestamp BEFORE skipping missing entries
            if (dtRaw == previousRawDatetime && previousEpoch != null && epochSec <= previousEpoch) {
                epochSec = previousEpoch + 3600L
            }
            previousRawDatetime = dtRaw
            previousEpoch = epochSec
            allTimestamps += epochSec

            val isMissing = (entry["missing"] as? JsonPrimitive)?.booleanOrNull == true
            if (isMissing) continue

            val consumptionWh = entry.doubleOrNull("consumption")
                ?: entry.doubleOrNull("total_consumption")
                ?: continue
            if (!consumptionWh.isFinite() || consumptionWh < 0.0) continue

            validEntries += epochSec to consumptionWh
        }
        return allTimestamps to validEntries
    }

    private suspend fun fetchFriendlyNamesBestEffort(): Map<String, String> {
        return try {
            val response = executeRateLimited {
                httpClient.post("$normalizedBaseUrl/interface/device/list") {
                    setBody(FormDataContent(Parameters.build {
                        append("auth_key", cleanAuthKey)
                    }))
                }
            }
            val body = readBoundedBody(response)
            val root = parseJsonObject(body)
            if ((root["isok"] as? JsonPrimitive)?.booleanOrNull == false) return emptyMap()
            val devicesElem = (root["data"] as? JsonObject)?.get("devices") ?: return emptyMap()
            val names = mutableMapOf<String, String>()
            when (devicesElem) {
                is JsonObject -> {
                    for ((k, v) in devicesElem) {
                        val obj = v as? JsonObject ?: continue
                        val id = (obj.stringOrNull("id") ?: k).trim().lowercase()
                        val name = obj.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: continue
                        if (id.isNotBlank()) names[id] = name
                    }
                }
                is JsonArray -> {
                    for (v in devicesElem) {
                        val obj = v as? JsonObject ?: continue
                        val id = obj.stringOrNull("id")?.trim()?.lowercase() ?: continue
                        val name = obj.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: continue
                        if (id.isNotBlank()) names[id] = name
                    }
                }
                else -> Unit
            }
            names
        } catch (e: CancellationException) {
            throw e
        } catch (e: ShellyCloudAuthException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun executeRateLimited(block: suspend () -> HttpResponse): HttpResponse {
        var attempt = 0
        while (true) {
            val response = rateLimitMutex.withLock {
                val now = nowMs()
                if (nextAllowedRequestMs != Long.MIN_VALUE && now < nextAllowedRequestMs) {
                    delayFn(nextAllowedRequestMs - now)
                }
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ShellyCloudAuthException) {
                    throw e
                } catch (e: Throwable) {
                    throw sanitizeException(e)
                } finally {
                    nextAllowedRequestMs = maxOf(nextAllowedRequestMs, nowMs() + minRequestIntervalMs)
                }
            }

            if (response.status == HttpStatusCode.Unauthorized || response.status == HttpStatusCode.Forbidden) {
                throw ShellyCloudAuthException("Shelly Cloud authentication failed (HTTP ${response.status.value})")
            }

            if (response.status == HttpStatusCode.TooManyRequests && attempt < MAX_RATE_LIMIT_RETRIES) {
                attempt++
                val retryAfterMs = response.headers[HttpHeaders.RetryAfter]
                    ?.toLongOrNull()
                    ?.coerceIn(1L, 10L)
                    ?.times(1000L)
                    ?: (1500L shl (attempt - 1)).coerceAtMost(10_000L)
                // Advance shared nextAllowedRequestMs so all queued coroutines honor the 429 window
                rateLimitMutex.withLock {
                    nextAllowedRequestMs = maxOf(nextAllowedRequestMs, nowMs() + retryAfterMs)
                }
                continue
            }

            if (!response.status.isSuccess()) {
                throw IllegalStateException("Shelly Cloud request failed with HTTP ${response.status.value}")
            }
            return response
        }
    }

    private fun sanitizeException(e: Throwable): IllegalStateException {
        fun redact(text: String): String = text
            .replace(cleanAuthKey, "[REDACTED]")
            .replace(encodedAuthKey, "[REDACTED]")
            .replace(AUTH_KEY_PARAM_REGEX, "auth_key=[REDACTED]")

        val raw = e.message ?: "Shelly Cloud network request failed"
        val sanitized = redact(raw)
        var cursor: Throwable? = e
        var containsSecret = false
        while (cursor != null) {
            val s = cursor.toString()
            if (s.contains(cleanAuthKey) || s.contains(encodedAuthKey) || AUTH_KEY_PARAM_REGEX.containsMatchIn(s)) {
                containsSecret = true
                break
            }
            cursor = cursor.cause
        }
        return if (containsSecret) {
            IllegalStateException(sanitized)
        } else {
            IllegalStateException(sanitized, e)
        }
    }

    private fun checkApiErrors(root: JsonObject) {
        val isOk = (root["isok"] as? JsonPrimitive)?.booleanOrNull
        if (isOk == false) {
            val errorsObj = root["errors"] as? JsonObject
            val errKeys = errorsObj?.keys?.joinToString(", ") ?: "unknown"
            if (errKeys.contains("token", ignoreCase = true) ||
                errKeys.contains("auth", ignoreCase = true) ||
                errKeys.contains("login", ignoreCase = true)
            ) {
                throw ShellyCloudAuthException("Shelly Cloud rejected the Authorization Key ($errKeys)")
            }
            throw IllegalStateException("Shelly Cloud error: $errKeys")
        }
    }

    private fun isSupportedThreePhaseCloudDevice(rawKey: String, deviceObj: JsonObject): Boolean {
        val devInfo = deviceObj["_dev_info"] as? JsonObject
        val code = (devInfo?.stringOrNull("code") ?: deviceObj.stringOrNull("code") ?: "").lowercase()
        val type = (deviceObj.stringOrNull("type") ?: "").lowercase()
        val fingerprint = "$rawKey $code $type".lowercase()

        if (fingerprint.contains("proem") || fingerprint.contains("spem-002")) return false
        val profile = (deviceObj["sys"] as? JsonObject)?.stringOrNull("profile")
        if (profile?.equals("monophase", ignoreCase = true) == true) return false

        if (fingerprint.contains("spem-003") || fingerprint.contains("3em") || fingerprint.contains("shem-3")) {
            return true
        }
        // Fallback: presence of Gen2/Gen3 3-phase `em:0` or Gen1 3-phase `emeters` (3 entries)
        if (deviceObj["em:0"] is JsonObject) return true
        val emeters = deviceObj["emeters"] as? JsonArray
        return emeters != null && emeters.size == 3
    }

    private fun parseLiveStatus(deviceObj: JsonObject, nowSec: Long): MeterLiveStatus? {
        val em0 = deviceObj["em:0"] as? JsonObject
        if (em0 != null) {
            val a = em0.doubleOrNull("a_act_power")
            val b = em0.doubleOrNull("b_act_power")
            val c = em0.doubleOrNull("c_act_power")
            val total = em0.doubleOrNull("total_act_power") ?: ((a ?: 0.0) + (b ?: 0.0) + (c ?: 0.0))
            val emData0 = deviceObj["emdata:0"] as? JsonObject
            val totalWh = emData0?.doubleOrNull("total_act")
            return MeterLiveStatus(
                totalPowerWatts = total,
                phaseAPowerWatts = a,
                phaseBPowerWatts = b,
                phaseCPowerWatts = c,
                totalActiveEnergyWh = totalWh,
                timestampEpochSeconds = nowSec
            )
        }

        // Gen1 3EM (`SHEM-3`): `emeters` array with 3 phase objects `{power, total}`
        val emeters = deviceObj["emeters"] as? JsonArray
        if (emeters != null && emeters.size >= 3) {
            val p0 = (emeters[0] as? JsonObject)?.doubleOrNull("power")
            val p1 = (emeters[1] as? JsonObject)?.doubleOrNull("power")
            val p2 = (emeters[2] as? JsonObject)?.doubleOrNull("power")
            if (p0 != null || p1 != null || p2 != null) {
                val t0 = (emeters[0] as? JsonObject)?.doubleOrNull("total")
                val t1 = (emeters[1] as? JsonObject)?.doubleOrNull("total")
                val t2 = (emeters[2] as? JsonObject)?.doubleOrNull("total")
                val totalWh = if (t0 != null || t1 != null || t2 != null) {
                    (t0 ?: 0.0) + (t1 ?: 0.0) + (t2 ?: 0.0)
                } else {
                    null
                }
                return MeterLiveStatus(
                    totalPowerWatts = (p0 ?: 0.0) + (p1 ?: 0.0) + (p2 ?: 0.0),
                    phaseAPowerWatts = p0,
                    phaseBPowerWatts = p1,
                    phaseCPowerWatts = p2,
                    totalActiveEnergyWh = totalWh,
                    timestampEpochSeconds = nowSec
                )
            }
        }
        return null
    }

    private fun parseIntervalHint(raw: String?): Int? = when (raw?.trim()?.lowercase()) {
        "15m", "quarter", "quarter_hour", "900" -> 900
        "hour", "1h", "hourly", "3600" -> 3600
        "day", "1d", "daily", "86400" -> 86400
        else -> null
    }

    private fun inferStepSeconds(timestamps: List<Long>): Int {
        if (timestamps.size < 2) return 3600
        var minPositiveDelta = Long.MAX_VALUE
        for (i in 1 until timestamps.size) {
            val delta = timestamps[i] - timestamps[i - 1]
            if (delta in 60L..172_800L && delta < minPositiveDelta) {
                minPositiveDelta = delta
            }
        }
        return when {
            minPositiveDelta == Long.MAX_VALUE -> 3600
            minPositiveDelta <= 900L -> 900
            minPositiveDelta >= 23L * 3_600L -> 86400
            else -> 3600
        }
    }

    private fun extractCloudDeviceId(meter: DiscoveredMeter): String {
        val candidate = meter.host.trim().lowercase()
        return if (candidate.isNotBlank() && !candidate.contains('.') && !candidate.contains(':')) {
            candidate
        } else {
            meter.id.substringAfterLast('-').trim().lowercase()
        }
    }

    private fun parseShellyDatetime(raw: String, tz: TimeZone): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val iso = trimmed.replace(' ', 'T')
        // ISO-8601 with explicit offset (Z, +HH:MM, or -HH:MM after date portion)
        if (iso.endsWith("Z", ignoreCase = true) || iso.contains('+') || iso.indexOf('-', 10) > 0) {
            try {
                return Instant.parse(iso).epochSeconds
            } catch (_: Exception) {
            }
        }
        return try {
            LocalDateTime.parse(iso).toInstant(tz).epochSeconds
        } catch (_: Exception) {
            null
        }
    }

    private fun formatUtcDateTime(epochSeconds: Long): String {
        val ldt = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(TimeZone.UTC)
        fun Int.pad2() = toString().padStart(2, '0')
        return "${ldt.year}-${ldt.monthNumber.pad2()}-${ldt.dayOfMonth.pad2()} " +
            "${ldt.hour.pad2()}:${ldt.minute.pad2()}:${ldt.second.pad2()}"
    }

    private fun parseJsonObject(body: String): JsonObject =
        json.parseToJsonElement(body) as? JsonObject
            ?: throw IllegalStateException("Shelly Cloud returned non-object JSON")

    private suspend fun readBoundedBody(response: HttpResponse): String =
        response.readBoundedUtf8(MAX_RESPONSE_BYTES, "Shelly Cloud")

    private fun JsonObject.stringOrNull(key: String): String? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.content
    }

    private fun JsonObject.doubleOrNull(key: String): Double? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.doubleOrNull
    }

    companion object {
        const val ADAPTER_TYPE = "shelly-cloud"
        private const val DEFAULT_MIN_REQUEST_INTERVAL_MS = 1_100L
        private const val MAX_RATE_LIMIT_RETRIES = 3
        // Pad by ±14h to cover all global UTC offsets when iterating UTC calendar days
        private const val DAY_QUERY_PAD_SECONDS = 14L * 3_600L
        private const val MAX_DAY_REQUESTS = 45
        private const val LIVE_CACHE_TTL_SECONDS = 30L
        private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024
        private val AUTH_KEY_PARAM_REGEX = Regex("auth_key=[^&\\s\"']+")

        private val SHELLY_CLOUD_HOST_REGEX =
            Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.shelly\\.cloud$")

        /**
         * Validates and normalizes a Shelly Cloud Server URL.
         * Strictly accepts only `https://<subdomain>.shelly.cloud` with no path, query, or userinfo.
         */
        fun normalizeAndValidateServerUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Shelly Cloud server URL cannot be empty" }
            require(!trimmed.startsWith("http://", ignoreCase = true)) {
                "Shelly Cloud server URL must use HTTPS"
            }
            val withoutScheme = if (trimmed.startsWith("https://", ignoreCase = true)) {
                trimmed.substring(8)
            } else {
                trimmed
            }
            require(withoutScheme.none { it == '/' || it == '?' || it == '#' || it == '@' || it == ':' || it.isWhitespace() }) {
                "Invalid Shelly Cloud server URL"
            }
            val lowerHost = withoutScheme.lowercase()
            require(SHELLY_CLOUD_HOST_REGEX.matches(lowerHost)) {
                "Shelly Cloud server URL must end with .shelly.cloud"
            }
            return "https://$lowerHost"
        }

        fun validateAuthKey(raw: String): String {
            val trimmed = raw.trim()
            require(trimmed.length in 16..512 && trimmed.none { it.isWhitespace() || it.isISOControl() }) {
                "Invalid Shelly Cloud Authorization Key"
            }
            return trimmed
        }

        fun isValidConfiguration(serverUrl: String, authKey: String): Boolean =
            try {
                normalizeAndValidateServerUrl(serverUrl)
                validateAuthKey(authKey)
                true
            } catch (_: Exception) {
                false
            }
    }
}
