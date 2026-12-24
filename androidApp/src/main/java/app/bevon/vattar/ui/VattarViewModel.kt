package app.bevon.vattar.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.bevon.vattar.core.billing.BillingPeriod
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
import app.bevon.vattar.data.SettingsRepository
import app.bevon.vattar.discovery.MeterDiscoveryService
import app.bevon.vattar.pdf.InvoicePdfGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.Dispatchers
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
    val liveStatus: MeterLiveStatus? = null,
    val monthToDateSummary: InvoiceSummary? = null,
    val error: String? = null
)

data class VattarUiState(
    val isScanning: Boolean = false,
    val isLoadingData: Boolean = false,
    val isGeneratingPdf: Boolean = false,
    val meters: List<MeterCardState> = emptyList(),
    val combinedMonthToDate: InvoiceSummary? = null,
    val selectedMeterIds: Set<String> = emptySet(),
    val previousMonthLabel: String = "",
    val errorMessage: String? = null,
    val settings: AppSettings? = null
)

data class SharePdfEvent(
    val uri: Uri,
    val subject: String
)

class VattarViewModel(application: Application) : AndroidViewModel(application) {

    private val httpClient = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 15_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 15_000
        }
    }

    private val shellyAdapter = ShellyPro3EmAdapter(httpClient)
    private val spotPriceClient = SpotPriceClient(httpClient)
    private val discoveryService = MeterDiscoveryService(application, listOf(shellyAdapter))
    private val settingsRepo = SettingsRepository(application)

    val tariffCatalog: GridTariffCatalog = BundledTariffLoader.loadCatalog()

    private val _uiState = MutableStateFlow(VattarUiState())
    val uiState: StateFlow<VattarUiState> = _uiState.asStateFlow()

    private val _shareEvents = MutableSharedFlow<SharePdfEvent>()
    val shareEvents: SharedFlow<SharePdfEvent> = _shareEvents.asSharedFlow()

    init {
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
                            if (!custom.isNullOrBlank()) {
                                card.copy(meter = card.meter.copy(name = custom))
                            } else {
                                card
                            }
                        }
                    )
                }
            }
        }
        discoverAndRefresh()
    }

    fun updateMeterMetadata(meterId: String, customName: String, recipientName: String) {
        viewModelScope.launch {
            settingsRepo.saveMeterMetadata(meterId, customName, recipientName)
        }
    }

    private fun applyCustomNames(meters: List<DiscoveredMeter>, settings: AppSettings): List<DiscoveredMeter> {
        return meters.map { meter ->
            val custom = settings.meterCustomNames[meter.id]
            if (!custom.isNullOrBlank()) meter.copy(name = custom) else meter
        }.sortedBy { it.name.lowercase() }
    }

    fun discoverAndRefresh() {
        viewModelScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            _uiState.update { it.copy(isScanning = true, errorMessage = null) }

            val discovered = try {
                discoveryService.discoverMeters(settings.knownMeterHosts)
            } catch (e: Exception) {
                _uiState.update { it.copy(isScanning = false, errorMessage = e.message) }
                return@launch
            }

            if (discovered.isNotEmpty()) {
                settingsRepo.rememberMeterHosts(discovered.map { it.host }.toSet())
            }

            val namedMeters = applyCustomNames(discovered, settings)

            _uiState.update { state ->
                val retainedSelection = state.selectedMeterIds.intersect(namedMeters.map { it.id }.toSet())
                state.copy(
                    isScanning = false,
                    meters = namedMeters.map { MeterCardState(meter = it) },
                    selectedMeterIds = retainedSelection.ifEmpty { namedMeters.map { it.id }.toSet() }
                )
            }

            if (namedMeters.isNotEmpty()) {
                refreshMonthToDateData(namedMeters, settings)
            }
        }
    }

    fun addMeterByIp(host: String) {
        val clean = host.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, errorMessage = null) }
            val meter = discoveryService.probeSingleHost(clean)
            if (meter == null) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        errorMessage = "Could not connect to a Shelly Pro 3EM at $clean"
                    )
                }
                return@launch
            }
            settingsRepo.rememberMeterHosts(setOf(meter.host))
            val existing = _uiState.value.meters.map { it.meter }.filterNot { it.id == meter.id }
            val updatedList = (existing + meter).sortedBy { it.name.lowercase() }
            val settings = settingsRepo.settingsFlow.first()
            _uiState.update {
                it.copy(
                    isScanning = false,
                    meters = updatedList.map { m -> MeterCardState(meter = m) },
                    selectedMeterIds = it.selectedMeterIds + meter.id
                )
            }
            refreshMonthToDateData(updatedList, settings)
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

    fun generatePreviousMonthInvoice(metersToBill: List<DiscoveredMeter>) {
        if (metersToBill.isEmpty()) return
        viewModelScope.launch {
            val settings = settingsRepo.settingsFlow.first()
            val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
            val tz = TimeZone.of(zoneInfo.timezone)
            val period = BillingPeriod.previousCalendarMonth(timeZone = tz)

            _uiState.update { it.copy(isGeneratingPdf = true, errorMessage = null) }
            try {
                val (seriesList, spotPrices) = coroutineScope {
                    val spotDeferred = async {
                        spotPriceClient.fetchHistoricalPrices(
                            biddingZone = zoneInfo.code,
                            fromEpochSeconds = period.startEpochSeconds,
                            toEpochSeconds = period.endEpochSeconds
                        )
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

                val invoice = InvoiceCalculator.calculate(
                    period = period,
                    meterSeries = seriesList,
                    spotPrices = spotPrices,
                    config = settings.toBillingConfig(),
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

                val uri = withContext(Dispatchers.IO) {
                    InvoicePdfGenerator.generateAndGetShareUri(
                        context = getApplication(),
                        invoice = invoice,
                        header = effectiveHeader
                    )
                }

                val meterTitle = metersToBill.joinToString(", ") { it.name }
                _shareEvents.emit(
                    SharePdfEvent(
                        uri = uri,
                        subject = "Electricity invoice ${period.label} — $meterTitle"
                    )
                )
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to generate PDF invoice") }
            } finally {
                _uiState.update { it.copy(isGeneratingPdf = false) }
            }
        }
    }

    fun saveSettings(
        biddingZone: String,
        tariffPresetId: String?,
        supplierMarginCents: Double,
        fixedFeeLabel: String,
        fixedFeeAmountEur: Double,
        headerInfo: InvoiceHeaderInfo
    ) {
        viewModelScope.launch {
            settingsRepo.savePricingAndHeader(
                biddingZone = biddingZone,
                tariffPresetId = tariffPresetId,
                supplierMarginCentsPerKwh = supplierMarginCents,
                fixedFeeLabel = fixedFeeLabel,
                fixedFeeAmountEur = fixedFeeAmountEur,
                headerInfo = headerInfo
            )
            val meters = _uiState.value.meters.map { it.meter }
            if (meters.isNotEmpty()) {
                val updatedSettings = settingsRepo.settingsFlow.first()
                refreshMonthToDateData(meters, updatedSettings)
            }
        }
    }

    private suspend fun refreshMonthToDateData(
        meters: List<DiscoveredMeter>,
        settings: AppSettings
    ) {
        val zoneInfo = EuropeanBiddingZones.findByCode(settings.biddingZone)
        val tz = TimeZone.of(zoneInfo.timezone)
        val period = BillingPeriod.currentMonthToDate(timeZone = tz)

        _uiState.update { it.copy(isLoadingData = true, errorMessage = null) }
        try {
            val (spotPrices, perMeterData) = coroutineScope {
                val spotDeferred = async {
                    spotPriceClient.fetchHistoricalPrices(
                        biddingZone = zoneInfo.code,
                        fromEpochSeconds = period.startEpochSeconds,
                        toEpochSeconds = period.endEpochSeconds
                    )
                }
                val meterDeferreds = meters.map { meter ->
                    async {
                        try {
                            val live = shellyAdapter.fetchLiveStatus(meter)
                            val intervals = shellyAdapter.fetchEnergyIntervals(
                                meter = meter,
                                fromEpochSeconds = period.startEpochSeconds,
                                toEpochSeconds = period.endEpochSeconds
                            )
                            Triple(meter, live, intervals)
                        } catch (e: Exception) {
                            Triple(meter, null, null)
                        }
                    }
                }
                spotDeferred.await() to meterDeferreds.awaitAll()
            }

            val billingConfig = settings.toBillingConfig()
            val validSeries = mutableListOf<MeterReadingSeries>()

            val cardStates = perMeterData.map { (meter, live, intervals) ->
                if (intervals != null) {
                    val series = MeterReadingSeries(meter, intervals)
                    validSeries += series
                    val summary = InvoiceCalculator.calculate(
                        period = period,
                        meterSeries = listOf(series),
                        spotPrices = spotPrices,
                        config = billingConfig,
                        tariffCatalog = tariffCatalog
                    )
                    MeterCardState(meter = meter, liveStatus = live, monthToDateSummary = summary)
                } else {
                    MeterCardState(meter = meter, liveStatus = live, error = "Unreachable")
                }
            }

            val combined = if (validSeries.size > 1) {
                InvoiceCalculator.calculate(
                    period = period,
                    meterSeries = validSeries,
                    spotPrices = spotPrices,
                    config = billingConfig,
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
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isLoadingData = false,
                    errorMessage = e.message ?: "Failed to load month-to-date data"
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        httpClient.close()
    }
}
