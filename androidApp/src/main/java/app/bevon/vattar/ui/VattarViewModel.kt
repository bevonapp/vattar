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
import app.bevon.vattar.core.meter.MeterLiveStatus
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.meter.ShellyPro3EmAdapter
import app.bevon.vattar.core.pricing.BundledTariffLoader
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.SpotPriceClient
import app.bevon.vattar.data.AppSettings
import app.bevon.vattar.data.MeterPricingOverride
import app.bevon.vattar.data.SettingsRepository
import app.bevon.vattar.discovery.MeterDiscoveryService
import app.bevon.vattar.pdf.InvoicePdfGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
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
    val isLoadingPreview: Boolean = false,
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

    private val httpClient = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 20_000
        }
    }

    private val shellyAdapter = ShellyPro3EmAdapter(httpClient)
    private val spotPriceClient = SpotPriceClient(httpClient)
    private val discoveryService = MeterDiscoveryService(application, listOf(shellyAdapter))
    private val settingsRepo = SettingsRepository(application)

    private var refreshJob: Job? = null
    private var previewJob: Job? = null

    val tariffCatalog: GridTariffCatalog by lazy { BundledTariffLoader.loadCatalog() }

    private val _uiState = MutableStateFlow(VattarUiState())
    val uiState: StateFlow<VattarUiState> = _uiState.asStateFlow()

    private val _shareEvents = MutableSharedFlow<SharePdfEvent>()
    val shareEvents: SharedFlow<SharePdfEvent> = _shareEvents.asSharedFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // Warm up catalog and prune stale cached PDFs off the main thread
            tariffCatalog
            InvoicePdfGenerator.purgeOldCachedPdfs(getApplication())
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
                            val custom = settings.meterCustomNames[card.meter.id]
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
        refreshJob = viewModelScope.launch {
            settingsRepo.saveMeterMetadata(meterId, customName, recipientName, pricingOverride)
            val currentPairs = _uiState.value.meters.map { it.meter to it.rawHardwareName }
            if (currentPairs.isNotEmpty()) {
                val updatedSettings = settingsRepo.settingsFlow.first()
                refreshMonthToDateData(currentPairs, updatedSettings)
            }
        }
    }

    fun discoverAndRefresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            _uiState.update { it.copy(isScanning = true, errorMessage = null) }

            val discovered = try {
                discoveryService.discoverMeters(settings.knownMeterHosts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isScanning = false, errorMessage = e.message) }
                return@launch
            }

            if (discovered.isNotEmpty()) {
                settingsRepo.rememberMeterHosts(discovered.map { formatHostPort(it) }.toSet())
            }

            val cardPairs = discovered.map { raw ->
                val custom = settings.meterCustomNames[raw.id]
                val displayMeter = if (!custom.isNullOrBlank()) raw.copy(name = custom) else raw
                displayMeter to raw.name
            }.sortedBy { it.first.name.lowercase() }

            _uiState.update { state ->
                val ids = cardPairs.map { it.first.id }.toSet()
                val retainedSelection = state.selectedMeterIds.intersect(ids)
                state.copy(
                    isScanning = false,
                    meters = cardPairs.map { (m, rawName) -> MeterCardState(meter = m, rawHardwareName = rawName) },
                    selectedMeterIds = retainedSelection.ifEmpty { ids }
                )
            }

            if (cardPairs.isNotEmpty()) {
                refreshMonthToDateData(cardPairs, settings)
            }
        }
    }

    fun addMeterByIp(host: String) {
        val clean = host.trim()
        if (clean.isBlank()) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, errorMessage = null) }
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

            settingsRepo.rememberMeterHosts(setOf(formatHostPort(rawMeter)))
            val settings = settingsRepo.settingsFlow.first()
            val existing = _uiState.value.meters
                .filterNot { it.meter.id == rawMeter.id }
                .map { it.meter to it.rawHardwareName }
            val custom = settings.meterCustomNames[rawMeter.id]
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
            val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
            val tz = TimeZone.of(zoneInfo.timezone)
            val period = BillingPeriod.previousCalendarMonth(timeZone = tz)

            _uiState.update { it.copy(isLoadingPreview = true, errorMessage = null) }
            try {
                val defaultFixedLabel = settingsRepo.defaultFixedFeeLabel()
                val perMeterConfigs = metersToBill.associate { it.id to settings.billingConfigForMeter(it.id, defaultFixedLabel) }
                val needsSpot = perMeterConfigs.values.any { it.energyPricingMode == EnergyPricingMode.SPOT }

                val (seriesList, spotPrices) = coroutineScope {
                    val spotDeferred = async {
                        if (needsSpot) {
                            spotPriceClient.fetchHistoricalPrices(
                                biddingZone = zoneInfo.code,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds
                            )
                        } else {
                            emptyList()
                        }
                    }
                    val meterDeferreds = metersToBill.map { meter ->
                        async {
                            val intervals = shellyAdapter.fetchEnergyIntervals(
                                meter = meter,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds
                            )
                            MeterReadingSeries(meter = meter, intervals = intervals)
                        }
                    }
                    meterDeferreds.awaitAll() to spotDeferred.await()
                }

                val defaultConfig = settings.toBillingConfig(defaultFixedLabel)
                val invoice = InvoiceCalculator.calculatePerMeter(
                    period = period,
                    meterConfigs = seriesList.map { it to (perMeterConfigs[it.meter.id] ?: defaultConfig) },
                    spotPrices = spotPrices,
                    defaultConfig = defaultConfig,
                    tariffCatalog = tariffCatalog
                )

                val effectiveHeader = if (metersToBill.size == 1) {
                    val overrideRecipient = settings.meterRecipients[metersToBill.first().id]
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
                        invoicePreview = InvoicePreviewState(invoice = invoice, header = effectiveHeader)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingPreview = false,
                        errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_generate_pdf)
                    )
                }
            }
        }
    }

    fun dismissInvoicePreview() {
        _uiState.update { it.copy(invoicePreview = null) }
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
        headerInfo: InvoiceHeaderInfo
    ) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            settingsRepo.savePricingAndHeader(
                biddingZone = biddingZone,
                tariffPresetId = tariffPresetId,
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
                headerInfo = headerInfo
            )
            val currentPairs = _uiState.value.meters.map { it.meter to it.rawHardwareName }
            if (currentPairs.isNotEmpty()) {
                val updatedSettings = settingsRepo.settingsFlow.first()
                refreshMonthToDateData(currentPairs, updatedSettings)
            }
        }
    }

    private suspend fun refreshMonthToDateData(
        meterPairs: List<Pair<DiscoveredMeter, String>>,
        settings: AppSettings
    ) {
        val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
        val tz = TimeZone.of(zoneInfo.timezone)
        val period = BillingPeriod.currentMonthToDate(timeZone = tz)

        _uiState.update { it.copy(isLoadingData = true, errorMessage = null) }
        try {
            val defaultFixedLabel = settingsRepo.defaultFixedFeeLabel()
            val defaultConfig = settings.toBillingConfig(defaultFixedLabel)
            val perMeterConfigs = meterPairs.associate { (m, _) ->
                m.id to settings.billingConfigForMeter(m.id, defaultFixedLabel)
            }
            val needsSpot = perMeterConfigs.values.any { it.energyPricingMode == EnergyPricingMode.SPOT }

            val (spotPrices, perMeterData) = coroutineScope {
                val spotDeferred = async {
                    if (needsSpot) {
                        spotPriceClient.fetchHistoricalPrices(
                            biddingZone = zoneInfo.code,
                            fromEpochSeconds = period.startEpochSeconds,
                            toEpochSeconds = period.endEpochSeconds
                        )
                    } else {
                        emptyList()
                    }
                }
                val meterDeferreds = meterPairs.map { (meter, rawName) ->
                    async {
                        try {
                            val live = shellyAdapter.fetchLiveStatus(meter)
                            val intervals = shellyAdapter.fetchEnergyIntervals(
                                meter = meter,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds
                            )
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
                    val summary = InvoiceCalculator.calculate(
                        period = period,
                        meterSeries = listOf(series),
                        spotPrices = spotPrices,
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
                    spotPrices = spotPrices,
                    defaultConfig = defaultConfig,
                    tariffCatalog = tariffCatalog
                )
            } else {
                null
            }

            _uiState.update {
                it.copy(
                    isLoadingData = false,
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
                    errorMessage = e.message ?: getApplication<Application>().getString(R.string.error_load_mtd)
                )
            }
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
