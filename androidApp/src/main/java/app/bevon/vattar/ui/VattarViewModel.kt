package app.bevon.vattar.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.BillingPeriod
import app.bevon.vattar.core.billing.EnergyPricingMode
import app.bevon.vattar.core.billing.InvoiceCalculator
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.billing.InvoiceSummary
import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyMeterAdapter
import app.bevon.vattar.core.meter.MeterLiveStatus
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.meter.ShellyCloudAdapter
import app.bevon.vattar.core.meter.ShellyCloudAuthException
import app.bevon.vattar.core.meter.ShellyPro3EmAdapter
import app.bevon.vattar.core.pricing.BundledTariffLoader
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.SpotPriceClient
import app.bevon.vattar.data.AppSettings
import app.bevon.vattar.data.LocalIntervalCache
import app.bevon.vattar.data.MeterPricingOverride
import app.bevon.vattar.data.SettingsRepository
import app.bevon.vattar.data.extractHexDeviceSuffix
import app.bevon.vattar.discovery.MeterDiscoveryService
import app.bevon.vattar.pdf.InvoicePdfGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

data class MeterCardState(
    val meter: DiscoveredMeter,
    val rawHardwareName: String = meter.name,
    val liveStatus: MeterLiveStatus? = null,
    val monthToDateSummary: InvoiceSummary? = null,
    val error: String? = null
)

data class InvoicePreviewState(
    val invoice: InvoiceSummary,
    val header: InvoiceHeaderInfo
)

data class VattarUiState(
    val isScanning: Boolean = false,
    val isLoadingData: Boolean = false,
    val loadingProgress: Float? = null,
    val isLoadingPreview: Boolean = false,
    val previewProgress: Float? = null,
    val isGeneratingPdf: Boolean = false,
    val meters: List<MeterCardState> = emptyList(),
    val combinedMonthToDate: InvoiceSummary? = null,
    val selectedMeterIds: Set<String> = emptySet(),
    val previousMonthLabel: String = "",
    val invoicePreview: InvoicePreviewState? = null,
    val errorMessage: String? = null,
    val settings: AppSettings? = null
)

data class SharePdfEvent(
    val uri: Uri,
    val subject: String
)

class VattarViewModel(application: Application) : AndroidViewModel(application) {

    private val httpClient = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                // Enforce at connect time that cleartext HTTP only connects to private LAN addresses
                // (prevents DNS rebinding to loopback or public IPs).
                addNetworkInterceptor { chain ->
                    val req = chain.request()
                    if (!req.isHttps) {
                        val remoteAddr = chain.connection()?.socket()?.inetAddress
                        if (remoteAddr == null || !MeterDiscoveryService.isPrivateLanAddress(remoteAddr)) {
                            throw IOException("Blocked non-LAN cleartext HTTP connection")
                        }
                    }
                    chain.proceed(req)
                }
            }
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 45_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 30_000
        }
    }

    private val shellyAdapter = ShellyPro3EmAdapter(httpClient)
    private val spotPriceClient = SpotPriceClient(httpClient)
    private val discoveryService = MeterDiscoveryService(application, listOf(shellyAdapter))
    private val settingsRepo = SettingsRepository(application)
    private val intervalCache = LocalIntervalCache(application)

    private var cachedCloudAdapterKey: Pair<String, String>? = null
    private var cachedCloudAdapter: ShellyCloudAdapter? = null

    private var refreshJob: Job? = null
    private var previewJob: Job? = null

    val tariffCatalog: GridTariffCatalog by lazy { BundledTariffLoader.loadCatalog() }

    private val _uiState = MutableStateFlow(VattarUiState())
    val uiState: StateFlow<VattarUiState> = _uiState.asStateFlow()

    private val _shareEvents = MutableSharedFlow<SharePdfEvent>()
    val shareEvents: SharedFlow<SharePdfEvent> = _shareEvents.asSharedFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // Warm up catalog and prune stale cached PDFs & interval cache files off the main thread
            try {
                tariffCatalog
                InvoicePdfGenerator.purgeOldCachedPdfs(getApplication())
                intervalCache.pruneStaleFiles()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { settings ->
                val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
                val prevPeriod = BillingPeriod.previousCalendarMonth(timeZone = TimeZone.of(zoneInfo.timezone))
                _uiState.update { state ->
                    state.copy(
                        settings = settings,
                        previousMonthLabel = prevPeriod.label,
                        meters = state.meters.map { card ->
                            val custom = settings.customNameForMeter(card.meter.id)
                            val effectiveName = if (!custom.isNullOrBlank()) custom else card.rawHardwareName
                            card.copy(meter = card.meter.copy(name = effectiveName))
                        }
                    )
                }
            }
        }
        discoverAndRefresh()
    }

    fun updateMeterMetadata(
        meterId: String,
        customName: String,
        recipientName: String,
        pricingOverride: MeterPricingOverride? = null
    ) {
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            settingsRepo.saveMeterMetadata(meterId, customName, recipientName, pricingOverride)
            val currentPairs = _uiState.value.meters.map { it.meter to it.rawHardwareName }
            if (currentPairs.isNotEmpty()) {
                val updatedSettings = settingsRepo.settingsFlow.first()
                refreshMonthToDateData(currentPairs, updatedSettings)
            }
        }
        job.invokeOnCompletion {
            if (refreshJob === job) {
                _uiState.update { it.copy(isScanning = false, isLoadingData = false, loadingProgress = null) }
            }
        }
        refreshJob = job
    }

    fun discoverAndRefresh() {
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            _uiState.update { it.copy(isScanning = true, isLoadingData = false, loadingProgress = null, errorMessage = null) }

            val localDiscovered = try {
                discoveryService.discoverMeters(settings.knownMeterHosts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!settings.hasShellyCloudCredentials) {
                    _uiState.update { it.copy(isScanning = false, errorMessage = e.message) }
                    return@launch
                }
                emptyList()
            }

            if (localDiscovered.isNotEmpty()) {
                try {
                    settingsRepo.rememberMeterHosts(localDiscovered.map { formatHostPort(it) }.toSet())
                } catch (_: Exception) {
                }
            }

            var cloudError: String? = null
            val cloudDiscovered = if (settings.hasShellyCloudCredentials) {
                try {
                    getOrCreateCloudAdapter(settings)?.discoverDevices() ?: emptyList()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: ShellyCloudAuthException) {
                    cloudError = getApplication<Application>().getString(R.string.error_shelly_cloud_auth)
                    emptyList()
                } catch (e: Exception) {
                    if (localDiscovered.isEmpty()) {
                        cloudError = e.message
                    }
                    emptyList()
                }
            } else {
                emptyList()
            }

            // Local-first merge: keep LAN meter whenever same ID or hex MAC is reachable locally; add remote-only cloud meters
            val localIds = localDiscovered.map { it.id.lowercase() }.toSet()
            val localMacs = localDiscovered.mapNotNull { extractHexDeviceSuffix(it.id) }.toSet()
            val merged = localDiscovered + cloudDiscovered.filterNot { cloud ->
                cloud.id.lowercase() in localIds ||
                    (extractHexDeviceSuffix(cloud.id)?.let { it in localMacs } == true)
            }

            val cardPairs = merged.map { raw ->
                val custom = settings.customNameForMeter(raw.id)
                val displayMeter = if (!custom.isNullOrBlank()) raw.copy(name = custom) else raw
                displayMeter to raw.name
            }.sortedBy { it.first.name.lowercase() }

            _uiState.update { state ->
                val ids = cardPairs.map { it.first.id }.toSet()
                val retainedSelection = state.selectedMeterIds.intersect(ids)
                state.copy(
                    isScanning = false,
                    errorMessage = cloudError,
                    meters = cardPairs.map { (m, rawName) -> MeterCardState(meter = m, rawHardwareName = rawName) },
                    selectedMeterIds = retainedSelection.ifEmpty { ids }
                )
            }

            if (cardPairs.isNotEmpty()) {
                refreshMonthToDateData(cardPairs, settings, preservedError = cloudError)
            }
        }
        job.invokeOnCompletion {
            if (refreshJob === job) {
                _uiState.update { it.copy(isScanning = false, isLoadingData = false, loadingProgress = null) }
            }
        }
        refreshJob = job
    }

    fun addMeterByIp(host: String) {
        val clean = host.trim()
        if (clean.isBlank()) return
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, isLoadingData = false, loadingProgress = null, errorMessage = null) }
            val rawMeter = try {
                discoveryService.probeSingleHost(clean)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_connect_meter, clean)
                    )
                }
                return@launch
            }
            if (rawMeter == null) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        errorMessage = getApplication<Application>().getString(R.string.error_connect_meter, clean)
                    )
                }
                return@launch
            }

            try {
                settingsRepo.rememberMeterHosts(setOf(formatHostPort(rawMeter)))
            } catch (_: Exception) {
            }
            val settings = settingsRepo.settingsFlow.first()
            val newMac = extractHexDeviceSuffix(rawMeter.id)
            val existing = _uiState.value.meters
                .filterNot { card ->
                    card.meter.id.equals(rawMeter.id, ignoreCase = true) ||
                        (newMac != null && extractHexDeviceSuffix(card.meter.id) == newMac)
                }
                .map { it.meter to it.rawHardwareName }
            val custom = settings.customNameForMeter(rawMeter.id)
            val displayNew = if (!custom.isNullOrBlank()) rawMeter.copy(name = custom) else rawMeter
            val updatedPairs = (existing + (displayNew to rawMeter.name))
                .sortedBy { it.first.name.lowercase() }

            _uiState.update {
                it.copy(
                    isScanning = false,
                    meters = updatedPairs.map { (m, rawName) -> MeterCardState(meter = m, rawHardwareName = rawName) },
                    selectedMeterIds = it.selectedMeterIds + rawMeter.id
                )
            }
            refreshMonthToDateData(updatedPairs, settings)
        }
        job.invokeOnCompletion {
            if (refreshJob === job) {
                _uiState.update { it.copy(isScanning = false, isLoadingData = false, loadingProgress = null) }
            }
        }
        refreshJob = job
    }

    fun toggleMeterSelection(meterId: String) {
        _uiState.update { state ->
            val next = if (meterId in state.selectedMeterIds) {
                state.selectedMeterIds - meterId
            } else {
                state.selectedMeterIds + meterId
            }
            state.copy(selectedMeterIds = next)
        }
    }

    /**
     * Loads previous calendar month readings & spot prices and opens the in-app Invoice Preview screen.
     */
    fun openPreviousMonthInvoicePreview(metersToBill: List<DiscoveredMeter>) {
        if (metersToBill.isEmpty() || _uiState.value.isLoadingPreview || _uiState.value.isGeneratingPdf) return
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            val defaultFixedLabel = settingsRepo.defaultFixedFeeLabel()
            val perMeterConfigs = metersToBill.associate { it.id to settings.billingConfigForMeter(it.id, defaultFixedLabel) }
            val primaryZoneCode = if (metersToBill.size == 1) {
                perMeterConfigs[metersToBill.first().id]?.biddingZone ?: settings.biddingZone
            } else {
                settings.biddingZone
            }
            val zoneInfo = EuropeanBiddingZones.findByCode(primaryZoneCode)
            val tz = TimeZone.of(zoneInfo.timezone)
            val period = BillingPeriod.previousCalendarMonth(timeZone = tz)

            _uiState.update { it.copy(isLoadingPreview = true, previewProgress = 0f, errorMessage = null) }
            try {
                val neededZones = perMeterConfigs.values
                    .filter { it.energyPricingMode == EnergyPricingMode.SPOT }
                    .map { EuropeanBiddingZones.findByCode(it.biddingZone).code }
                    .toSet()
                val needsSpot = neededZones.isNotEmpty()
                val perMeterProgress = ConcurrentHashMap<String, Float>()
                val meterCount = metersToBill.size.coerceAtLeast(1)
                val meterWeight = if (needsSpot) 0.80f else 1.0f
                val spotWeight = if (needsSpot) 0.20f else 0.0f
                var spotDone = !needsSpot

                fun publishPreviewProgress() {
                    val mAvg = (perMeterProgress.values.sum() / meterCount).coerceIn(0f, 1f)
                    val sFrac = if (spotDone) 1f else 0f
                    val total = (mAvg * meterWeight + sFrac * spotWeight).coerceIn(0f, 0.99f)
                    _uiState.update { it.copy(previewProgress = total) }
                }

                val (seriesList, spotPricesByZone) = coroutineScope {
                    val spotDeferred = async {
                        if (needsSpot) {
                            val map = neededZones.map { zCode ->
                                async {
                                    zCode to intervalCache.getOrFetchSpotPrices(
                                        biddingZone = zCode,
                                        fromEpochSeconds = period.startEpochSeconds,
                                        toEpochSeconds = period.endEpochSeconds
                                    ) { missFrom, missTo ->
                                        spotPriceClient.fetchHistoricalPrices(
                                            biddingZone = zCode,
                                            fromEpochSeconds = missFrom,
                                            toEpochSeconds = missTo
                                        )
                                    }
                                }
                            }.awaitAll().toMap()
                            spotDone = true
                            publishPreviewProgress()
                            map
                        } else {
                            emptyMap()
                        }
                    }
                    val meterDeferreds = metersToBill.map { meter ->
                        async {
                            val adapter = resolveAdapter(meter, settings)
                            val intervals = intervalCache.getOrFetchMeterIntervals(
                                meterId = meter.id,
                                adapterType = meter.adapterType,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds,
                                bucketSeconds = settings.billingBucketSeconds,
                                onProgress = { p ->
                                    perMeterProgress[meter.id] = p
                                    publishPreviewProgress()
                                }
                            ) { missFrom, missTo, subProgress ->
                                adapter.fetchEnergyIntervals(
                                    meter = meter,
                                    fromEpochSeconds = missFrom,
                                    toEpochSeconds = missTo,
                                    bucketSeconds = settings.billingBucketSeconds,
                                    onProgress = subProgress
                                )
                            }
                            MeterReadingSeries(meter = meter, intervals = intervals)
                        }
                    }
                    meterDeferreds.awaitAll() to spotDeferred.await()
                }

                val defaultConfig = settings.toBillingConfig(defaultFixedLabel)
                val invoice = InvoiceCalculator.calculatePerMeter(
                    period = period,
                    meterConfigs = seriesList.map { it to (perMeterConfigs[it.meter.id] ?: defaultConfig) },
                    spotPrices = spotPricesByZone[zoneInfo.code].orEmpty(),
                    defaultConfig = defaultConfig,
                    tariffCatalog = tariffCatalog,
                    spotPricesByZone = spotPricesByZone
                )

                val effectiveHeader = if (metersToBill.size == 1) {
                    val overrideRecipient = settings.recipientForMeter(metersToBill.first().id)
                    if (!overrideRecipient.isNullOrBlank()) {
                        settings.headerInfo.copy(recipientName = overrideRecipient)
                    } else {
                        settings.headerInfo
                    }
                } else {
                    settings.headerInfo
                }

                _uiState.update {
                    it.copy(
                        isLoadingPreview = false,
                        previewProgress = null,
                        invoicePreview = InvoicePreviewState(invoice = invoice, header = effectiveHeader)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingPreview = false,
                        previewProgress = null,
                        errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_generate_pdf)
                    )
                }
            }
        }
    }

    fun cancelInvoicePreview() {
        previewJob?.cancel()
        previewJob = null
        _uiState.update { it.copy(isLoadingPreview = false, previewProgress = null) }
    }

    fun dismissInvoicePreview() {
        _uiState.update { it.copy(invoicePreview = null, errorMessage = null) }
    }

    fun shareCurrentPreviewPdf() {
        val preview = _uiState.value.invoicePreview ?: return
        if (_uiState.value.isGeneratingPdf) return
        viewModelScope.launch {
            _uiState.update { it.copy(isGeneratingPdf = true, errorMessage = null) }
            try {
                val uri = withContext(Dispatchers.IO) {
                    InvoicePdfGenerator.generateAndGetShareUri(
                        context = getApplication(),
                        invoice = preview.invoice,
                        header = preview.header
                    )
                }
                val meterTitle = preview.invoice.meters.joinToString(", ") { it.name }
                val subject = getApplication<Application>().getString(
                    R.string.share_invoice_subject,
                    preview.invoice.period.label,
                    meterTitle
                )
                _shareEvents.emit(SharePdfEvent(uri = uri, subject = subject))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_generate_pdf))
                }
            } finally {
                _uiState.update { it.copy(isGeneratingPdf = false) }
            }
        }
    }

    fun saveSettings(
        biddingZone: String,
        tariffPresetId: String?,
        billingBucketSeconds: Int,
        useCustomGridFees: Boolean,
        customDayGridFeeCents: Double,
        customNightGridFeeCents: Double,
        energyPricingMode: EnergyPricingMode,
        fixedEnergyFlatCentsPerKwh: Double,
        fixedEnergyDayCentsPerKwh: Double,
        fixedEnergyNightCentsPerKwh: Double,
        fixedEnergyNightStartHour: Int,
        fixedEnergyNightEndHour: Int,
        supplierMarginCents: Double,
        fixedFeeLabel: String,
        fixedFeeAmountEur: Double,
        headerInfo: InvoiceHeaderInfo,
        shellyCloudServerUrl: String = "",
        shellyCloudAuthKey: String = ""
    ) {
        val prevSettings = _uiState.value.settings
        val cloudChanged = prevSettings?.shellyCloudServerUrl != shellyCloudServerUrl.trim() ||
            prevSettings.shellyCloudAuthKey != shellyCloudAuthKey.trim()

        refreshJob?.cancel()
        val job = viewModelScope.launch {
            settingsRepo.savePricingAndHeader(
                biddingZone = biddingZone,
                tariffPresetId = tariffPresetId,
                billingBucketSeconds = billingBucketSeconds,
                useCustomGridFees = useCustomGridFees,
                customDayGridFeeCents = customDayGridFeeCents,
                customNightGridFeeCents = customNightGridFeeCents,
                energyPricingMode = energyPricingMode,
                fixedEnergyFlatCentsPerKwh = fixedEnergyFlatCentsPerKwh,
                fixedEnergyDayCentsPerKwh = fixedEnergyDayCentsPerKwh,
                fixedEnergyNightCentsPerKwh = fixedEnergyNightCentsPerKwh,
                fixedEnergyNightStartHour = fixedEnergyNightStartHour,
                fixedEnergyNightEndHour = fixedEnergyNightEndHour,
                supplierMarginCentsPerKwh = supplierMarginCents,
                fixedFeeLabel = fixedFeeLabel,
                fixedFeeAmountEur = fixedFeeAmountEur,
                headerInfo = headerInfo,
                shellyCloudServerUrl = shellyCloudServerUrl,
                shellyCloudAuthKey = shellyCloudAuthKey
            )
            if (cloudChanged) {
                clearCachedCloudAdapter()
                if (shellyCloudServerUrl.isBlank() && shellyCloudAuthKey.isBlank()) {
                    intervalCache.clearCloudCache()
                }
                discoverAndRefresh()
            } else {
                val currentPairs = _uiState.value.meters.map { it.meter to it.rawHardwareName }
                if (currentPairs.isNotEmpty()) {
                    val updatedSettings = settingsRepo.settingsFlow.first()
                    refreshMonthToDateData(currentPairs, updatedSettings)
                }
            }
        }
        job.invokeOnCompletion {
            if (refreshJob === job) {
                _uiState.update { it.copy(isScanning = false, isLoadingData = false, loadingProgress = null) }
            }
        }
        refreshJob = job
    }

    private suspend fun refreshMonthToDateData(
        meterPairs: List<Pair<DiscoveredMeter, String>>,
        settings: AppSettings,
        preservedError: String? = null
    ) {
        val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
        val tz = TimeZone.of(zoneInfo.timezone)
        val period = BillingPeriod.currentMonthToDate(timeZone = tz)

        _uiState.update { it.copy(isLoadingData = true, loadingProgress = 0f, errorMessage = preservedError) }
        try {
            val defaultFixedLabel = settingsRepo.defaultFixedFeeLabel()
            val defaultConfig = settings.toBillingConfig(defaultFixedLabel)
            val perMeterConfigs = meterPairs.associate { (m, _) ->
                m.id to settings.billingConfigForMeter(m.id, defaultFixedLabel)
            }
            val neededZones = perMeterConfigs.values
                .filter { it.energyPricingMode == EnergyPricingMode.SPOT }
                .map { EuropeanBiddingZones.findByCode(it.biddingZone).code }
                .toSet()
            val needsSpot = neededZones.isNotEmpty()
            val perMeterProgress = ConcurrentHashMap<String, Float>()
            val meterCount = meterPairs.size.coerceAtLeast(1)
            val meterWeight = if (needsSpot) 0.80f else 1.0f
            val spotWeight = if (needsSpot) 0.20f else 0.0f
            var spotDone = !needsSpot

            fun publishLoadingProgress() {
                val mAvg = (perMeterProgress.values.sum() / meterCount).coerceIn(0f, 1f)
                val sFrac = if (spotDone) 1f else 0f
                val total = (mAvg * meterWeight + sFrac * spotWeight).coerceIn(0f, 0.99f)
                _uiState.update { it.copy(loadingProgress = total) }
            }

            val (spotPricesByZone, perMeterData) = coroutineScope {
                val spotDeferred = async {
                    if (needsSpot) {
                        val map = neededZones.map { zCode ->
                            async {
                                zCode to intervalCache.getOrFetchSpotPrices(
                                    biddingZone = zCode,
                                    fromEpochSeconds = period.startEpochSeconds,
                                    toEpochSeconds = period.endEpochSeconds
                                ) { missFrom, missTo ->
                                    spotPriceClient.fetchHistoricalPrices(
                                        biddingZone = zCode,
                                        fromEpochSeconds = missFrom,
                                        toEpochSeconds = missTo
                                    )
                                }
                            }
                        }.awaitAll().toMap()
                        spotDone = true
                        publishLoadingProgress()
                        map
                    } else {
                        emptyMap()
                    }
                }
                val meterDeferreds = meterPairs.map { (meter, rawName) ->
                    async {
                        try {
                            val adapter = resolveAdapter(meter, settings)
                            // Guard live status independently so offline cloud meters still load MTD consumption
                            val live = try {
                                adapter.fetchLiveStatus(meter)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            val intervals = intervalCache.getOrFetchMeterIntervals(
                                meterId = meter.id,
                                adapterType = meter.adapterType,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds,
                                bucketSeconds = settings.billingBucketSeconds,
                                onProgress = { p ->
                                    perMeterProgress[meter.id] = p
                                    publishLoadingProgress()
                                }
                            ) { missFrom, missTo, subProgress ->
                                adapter.fetchEnergyIntervals(
                                    meter = meter,
                                    fromEpochSeconds = missFrom,
                                    toEpochSeconds = missTo,
                                    bucketSeconds = settings.billingBucketSeconds,
                                    onProgress = subProgress
                                )
                            }
                            Quad(meter, rawName, live, intervals)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Quad(meter, rawName, null, null)
                        }
                    }
                }
                spotDeferred.await() to meterDeferreds.awaitAll()
            }

            val validSeriesConfigs = mutableListOf<Pair<MeterReadingSeries, app.bevon.vattar.core.billing.BillingConfig>>()

            val cardStates = perMeterData.map { (meter, rawName, live, intervals) ->
                if (intervals != null) {
                    val series = MeterReadingSeries(meter, intervals)
                    val meterCfg = perMeterConfigs[meter.id] ?: defaultConfig
                    validSeriesConfigs += (series to meterCfg)
                    val meterZoneCode = EuropeanBiddingZones.findByCode(meterCfg.biddingZone).code
                    val summary = InvoiceCalculator.calculate(
                        period = period,
                        meterSeries = listOf(series),
                        spotPrices = spotPricesByZone[meterZoneCode].orEmpty(),
                        config = meterCfg,
                        tariffCatalog = tariffCatalog
                    )
                    MeterCardState(
                        meter = meter,
                        rawHardwareName = rawName,
                        liveStatus = live,
                        monthToDateSummary = summary
                    )
                } else {
                    MeterCardState(
                        meter = meter,
                        rawHardwareName = rawName,
                        liveStatus = live,
                        error = getApplication<Application>().getString(R.string.error_meter_unreachable)
                    )
                }
            }

            val combined = if (validSeriesConfigs.size > 1) {
                InvoiceCalculator.calculatePerMeter(
                    period = period,
                    meterConfigs = validSeriesConfigs,
                    spotPrices = spotPricesByZone[zoneInfo.code].orEmpty(),
                    defaultConfig = defaultConfig,
                    tariffCatalog = tariffCatalog,
                    spotPricesByZone = spotPricesByZone
                )
            } else {
                null
            }

            _uiState.update {
                it.copy(
                    isLoadingData = false,
                    loadingProgress = null,
                    meters = cardStates,
                    combinedMonthToDate = combined
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isLoadingData = false,
                    loadingProgress = null,
                    errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_load_mtd)
                )
            }
        }
    }

    @Synchronized
    private fun clearCachedCloudAdapter() {
        cachedCloudAdapterKey = null
        cachedCloudAdapter = null
    }

    @Synchronized
    private fun getOrCreateCloudAdapter(settings: AppSettings): ShellyCloudAdapter? {
        if (!settings.hasShellyCloudCredentials) {
            cachedCloudAdapterKey = null
            cachedCloudAdapter = null
            return null
        }
        val key = settings.shellyCloudServerUrl.trim() to settings.shellyCloudAuthKey.trim()
        if (cachedCloudAdapterKey == key && cachedCloudAdapter != null) {
            return cachedCloudAdapter
        }
        val adapter = ShellyCloudAdapter(
            httpClient = httpClient,
            serverUrl = key.first,
            authKey = key.second
        )
        cachedCloudAdapterKey = key
        cachedCloudAdapter = adapter
        return adapter
    }

    private fun resolveAdapter(meter: DiscoveredMeter, settings: AppSettings): EnergyMeterAdapter {
        return if (meter.adapterType == ShellyCloudAdapter.ADAPTER_TYPE) {
            getOrCreateCloudAdapter(settings)
                ?: throw ShellyCloudAuthException("Shelly Cloud credentials are not configured")
        } else {
            shellyAdapter
        }
    }

    private fun formatHostPort(meter: DiscoveredMeter): String =
        if (meter.port == 80) meter.host else "${meter.host}:${meter.port}"

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    override fun onCleared() {
        super.onCleared()
        httpClient.close()
    }
}
