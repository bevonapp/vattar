package app.bevon.vattar.core.ios

import app.bevon.vattar.core.billing.BillingConfig
import app.bevon.vattar.core.billing.BillingPeriod
import app.bevon.vattar.core.billing.EnergyPricingMode
import app.bevon.vattar.core.billing.FixedFeeItem
import app.bevon.vattar.core.billing.InvoiceCalculator
import app.bevon.vattar.core.billing.InvoiceSummary
import app.bevon.vattar.core.cache.CachedTimeRange
import app.bevon.vattar.core.cache.IntervalRangePlanner
import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyInterval
import app.bevon.vattar.core.meter.EnergyMeterAdapter
import app.bevon.vattar.core.meter.MeterLiveStatus
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.meter.ShellyCloudAdapter
import app.bevon.vattar.core.meter.ShellyCloudAuthException
import app.bevon.vattar.core.meter.ShellyPro3EmAdapter
import app.bevon.vattar.core.pricing.BiddingZoneInfo
import app.bevon.vattar.core.pricing.BundledTariffLoader
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.GridTariffPreset
import app.bevon.vattar.core.pricing.SpotPriceClient
import app.bevon.vattar.core.pricing.SpotPricePoint
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData

/**
 * Swift-friendly input pairing a meter's reading series with its resolved [BillingConfig].
 */
data class MeterBillingInput(
    val series: MeterReadingSeries,
    val config: BillingConfig
)

/**
 * Swift-friendly date pair (ISO `YYYY-MM-DD`) computed in a bidding zone's timezone.
 */
data class InvoiceDates(
    val issueDate: String,
    val dueDate: String
)

/**
 * High-level iOS facade over the pure Kotlin `:core` module.
 *
 * Owns a single shared Ktor `Darwin` [HttpClient] (with redirects disabled and strict timeouts),
 * a cached [ShellyCloudAdapter] for 1 req/sec rate limiting, and exposes Swift-ergonomic methods
 * with no Kotlin `Pair` or boxed-primitive friction.
 */
class VattarCoreBridge {

    private val httpClient: HttpClient = HttpClient(Darwin) {
        followRedirects = false
        engine {
            configureSession {
                timeoutIntervalForRequest = 15.0
                timeoutIntervalForResource = 30.0
                HTTPShouldUsePipelining = false
                requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            }
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 15_000
        }
    }

    private val shellyAdapter = ShellyPro3EmAdapter(httpClient)
    private val spotPriceClient = SpotPriceClient(httpClient)
    private val cloudMutex = Mutex()
    private var cachedCloudKey: Pair<String, String>? = null
    private var cachedCloudAdapter: ShellyCloudAdapter? = null

    val tariffCatalog: GridTariffCatalog by lazy { BundledTariffLoader.loadCatalog() }

    // --- Discovery & Probing ---

    @Throws(Exception::class, CancellationException::class)
    suspend fun probeLocalDevice(host: String, port: Int = 80): DiscoveredMeter? =
        withContext(Dispatchers.Default) {
            shellyAdapter.probeDevice(host, port)
        }

    @Throws(Exception::class, CancellationException::class)
    suspend fun discoverCloudDevices(serverUrl: String, authKey: String): List<DiscoveredMeter> =
        withContext(Dispatchers.Default) {
            val adapter = getOrCreateCloudAdapter(serverUrl, authKey) ?: return@withContext emptyList()
            adapter.discoverDevices()
        }

    @Throws(Exception::class, CancellationException::class)
    suspend fun clearCachedCloudAdapter() {
        cloudMutex.withLock {
            cachedCloudKey = null
            cachedCloudAdapter = null
        }
    }

    // --- Live & Historical Meter Data ---

    @Throws(Exception::class, CancellationException::class)
    suspend fun fetchLiveStatus(
        meter: DiscoveredMeter,
        cloudServerUrl: String = "",
        cloudAuthKey: String = ""
    ): MeterLiveStatus = withContext(Dispatchers.Default) {
        val adapter = resolveAdapter(meter, cloudServerUrl, cloudAuthKey)
        adapter.fetchLiveStatus(meter)
    }

    @Throws(Exception::class, CancellationException::class)
    suspend fun fetchEnergyIntervals(
        meter: DiscoveredMeter,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int = 900,
        cloudServerUrl: String = "",
        cloudAuthKey: String = "",
        onProgress: ((Float) -> Unit)? = null
    ): List<EnergyInterval> = withContext(Dispatchers.Default) {
        val adapter = resolveAdapter(meter, cloudServerUrl, cloudAuthKey)
        adapter.fetchEnergyIntervals(
            meter = meter,
            fromEpochSeconds = fromEpochSeconds,
            toEpochSeconds = toEpochSeconds,
            bucketSeconds = bucketSeconds,
            onProgress = onProgress
        )
    }

    // --- Spot Prices ---

    @Throws(Exception::class, CancellationException::class)
    suspend fun fetchSpotPrices(
        biddingZone: String,
        fromEpochSeconds: Long,
        toEpochSeconds: Long
    ): List<SpotPricePoint> = withContext(Dispatchers.Default) {
        spotPriceClient.fetchHistoricalPrices(
            biddingZone = biddingZone,
            fromEpochSeconds = fromEpochSeconds,
            toEpochSeconds = toEpochSeconds
        )
    }

    // --- Billing & Periods ---

    fun currentMonthToDatePeriod(biddingZone: String): BillingPeriod {
        val zone = EuropeanBiddingZones.findByCode(biddingZone)
        return BillingPeriod.currentMonthToDate(timeZone = TimeZone.of(zone.timezone))
    }

    fun previousCalendarMonthPeriod(biddingZone: String): BillingPeriod {
        val zone = EuropeanBiddingZones.findByCode(biddingZone)
        return BillingPeriod.previousCalendarMonth(timeZone = TimeZone.of(zone.timezone))
    }

    fun invoiceDates(biddingZone: String, paymentTermsDays: Int): InvoiceDates {
        val zone = EuropeanBiddingZones.findByCode(biddingZone)
        val tz = TimeZone.of(zone.timezone)
        val today = Clock.System.now().toLocalDateTime(tz).date
        val due = today.plus(paymentTermsDays.coerceAtLeast(1), DateTimeUnit.DAY)
        return InvoiceDates(issueDate = today.toString(), dueDate = due.toString())
    }

    fun calculateInvoice(
        period: BillingPeriod,
        inputs: List<MeterBillingInput>,
        spotPrices: List<SpotPricePoint>,
        defaultConfig: BillingConfig,
        spotPricesByZone: Map<String, List<SpotPricePoint>> = emptyMap()
    ): InvoiceSummary = InvoiceCalculator.calculatePerMeter(
        period = period,
        meterConfigs = inputs.map { it.series to it.config },
        spotPrices = spotPrices,
        defaultConfig = defaultConfig,
        tariffCatalog = tariffCatalog,
        spotPricesByZone = spotPricesByZone
    )

    fun buildBillingConfig(
        biddingZone: String,
        tariffPresetId: String?,
        useCustomGridFees: Boolean,
        customDayGridFeeCents: Double,
        customNightGridFeeCents: Double,
        energyPricingMode: EnergyPricingMode,
        fixedEnergyFlatCentsPerKwh: Double,
        fixedEnergyDayCentsPerKwh: Double,
        fixedEnergyNightCentsPerKwh: Double,
        fixedEnergyNightStartHour: Int,
        fixedEnergyNightEndHour: Int,
        supplierMarginCentsPerKwh: Double,
        fixedFeeLabel: String,
        fixedFeeAmountEur: Double,
        defaultFixedFeeLabel: String
    ): BillingConfig {
        val safeMargin = if (supplierMarginCentsPerKwh.isFinite() && supplierMarginCentsPerKwh >= 0.0) {
            supplierMarginCentsPerKwh / 100.0
        } else {
            0.0
        }
        val fixedFees = if (fixedFeeAmountEur.isFinite() && fixedFeeAmountEur > 0.0) {
            listOf(
                FixedFeeItem(
                    label = fixedFeeLabel.ifBlank { defaultFixedFeeLabel },
                    amountExclVatEur = fixedFeeAmountEur
                )
            )
        } else {
            emptyList()
        }
        return BillingConfig(
            biddingZone = biddingZone,
            tariffPresetId = tariffPresetId,
            customDayGridFeeCents = if (useCustomGridFees) customDayGridFeeCents else null,
            customNightGridFeeCents = if (useCustomGridFees) customNightGridFeeCents else null,
            energyPricingMode = energyPricingMode,
            fixedEnergyFlatCentsPerKwh = fixedEnergyFlatCentsPerKwh,
            fixedEnergyDayCentsPerKwh = fixedEnergyDayCentsPerKwh,
            fixedEnergyNightCentsPerKwh = fixedEnergyNightCentsPerKwh,
            fixedEnergyNightStartHour = fixedEnergyNightStartHour.coerceIn(0, 23),
            fixedEnergyNightEndHour = fixedEnergyNightEndHour.coerceIn(0, 23),
            supplierMarginEurPerKwh = safeMargin,
            fixedMonthlyFees = fixedFees
        )
    }

    // --- Bidding Zones & Tariff Catalog ---

    fun allBiddingZones(): List<BiddingZoneInfo> = EuropeanBiddingZones.all

    fun findBiddingZone(code: String): BiddingZoneInfo = EuropeanBiddingZones.findByCode(code)

    fun resolveDefaultBiddingZone(timezoneId: String): String =
        EuropeanBiddingZones.resolveDefaultFromTimezone(timezoneId).code

    fun presetsForZone(zoneCode: String): List<GridTariffPreset> =
        tariffCatalog.presetsForZone(zoneCode)

    // --- Cache Range Planning ---

    fun computeMissingRanges(
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        coveredRanges: List<CachedTimeRange>
    ): List<CachedTimeRange> = IntervalRangePlanner.computeMissingRanges(
        fromEpochSeconds = fromEpochSeconds,
        toEpochSeconds = toEpochSeconds,
        coveredRanges = coveredRanges
    )

    fun pruneRangesBefore(
        ranges: List<CachedTimeRange>,
        minStartEpochSeconds: Long
    ): List<CachedTimeRange> = IntervalRangePlanner.pruneRangesBefore(
        ranges = ranges,
        minStartEpochSeconds = minStartEpochSeconds
    )

    // --- Shelly Cloud Validation ---

    fun isValidCloudConfiguration(serverUrl: String, authKey: String): Boolean =
        ShellyCloudAdapter.isValidConfiguration(serverUrl, authKey)

    fun isValidCloudServerUrl(serverUrl: String): Boolean =
        runCatching { ShellyCloudAdapter.normalizeAndValidateServerUrl(serverUrl) }.isSuccess

    fun isValidCloudAuthKey(authKey: String): Boolean =
        runCatching { ShellyCloudAdapter.validateAuthKey(authKey) }.isSuccess

    fun isCloudAuthError(errorMessage: String?): Boolean {
        val msg = errorMessage ?: return false
        return msg.contains("authentication failed", ignoreCase = true) ||
            msg.contains("rejected the Authorization Key", ignoreCase = true) ||
            msg.contains("credentials are not configured", ignoreCase = true)
    }

    fun close() {
        httpClient.close()
    }

    private suspend fun resolveAdapter(
        meter: DiscoveredMeter,
        cloudServerUrl: String,
        cloudAuthKey: String
    ): EnergyMeterAdapter {
        return if (meter.adapterType == ShellyCloudAdapter.ADAPTER_TYPE) {
            getOrCreateCloudAdapter(cloudServerUrl, cloudAuthKey)
                ?: throw ShellyCloudAuthException("Shelly Cloud credentials are not configured")
        } else {
            shellyAdapter
        }
    }

    private suspend fun getOrCreateCloudAdapter(
        serverUrl: String,
        authKey: String
    ): ShellyCloudAdapter? = cloudMutex.withLock {
        if (!ShellyCloudAdapter.isValidConfiguration(serverUrl, authKey)) {
            cachedCloudKey = null
            cachedCloudAdapter = null
            return null
        }
        val key = serverUrl.trim() to authKey.trim()
        if (cachedCloudKey == key && cachedCloudAdapter != null) {
            return cachedCloudAdapter
        }
        val adapter = ShellyCloudAdapter(
            httpClient = httpClient,
            serverUrl = key.first,
            authKey = key.second
        )
        cachedCloudKey = key
        cachedCloudAdapter = adapter
        adapter
    }
}
