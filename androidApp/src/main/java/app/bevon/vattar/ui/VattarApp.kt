package app.bevon.vattar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.core.content.pm.PackageInfoCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.EnergyPricingMode
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.billing.InvoiceSummary
import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.ShellyCloudAdapter
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.data.AppSettings
import app.bevon.vattar.data.MeterPricingOverride
import java.text.NumberFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VattarApp(viewModel: VattarViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showAddIpDialog by rememberSaveable { mutableStateOf(false) }
    var editingMeterId by rememberSaveable { mutableStateOf<String?>(null) }

    val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()

    MaterialTheme(colorScheme = colorScheme) {
        val preview = state.invoicePreview
        if (preview != null) {
            InvoicePreviewScreen(
                preview = preview,
                isGeneratingPdf = state.isGeneratingPdf,
                errorMessage = state.errorMessage,
                onBack = { viewModel.dismissInvoicePreview() },
                onSharePdf = { viewModel.shareCurrentPreviewPdf() }
            )
            return@MaterialTheme
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_vattar_logo),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                        }
                    },
                    actions = {
                        IconButton(onClick = { showAddIpDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_add_manual_ip))
                        }
                        IconButton(
                            onClick = { viewModel.discoverAndRefresh() },
                            enabled = !state.isScanning && !state.isLoadingData
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.action_refresh))
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Home, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_home)) }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_settings)) }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .displayCutoutPadding()
            ) {
                if (selectedTab == 0) {
                    OverviewScreen(
                        state = state,
                        onScanAgain = { viewModel.discoverAndRefresh() },
                        onAddManualIp = { showAddIpDialog = true },
                        onToggleSelection = { viewModel.toggleMeterSelection(it) },
                        onEditMeter = { meter -> editingMeterId = meter.id },
                        onSendSingleInvoice = { meter -> viewModel.openPreviousMonthInvoicePreview(listOf(meter)) },
                        onSendCombinedInvoice = {
                            val selected = state.meters
                                .map { it.meter }
                                .filter { it.id in state.selectedMeterIds }
                            viewModel.openPreviousMonthInvoicePreview(selected)
                        }
                    )
                } else {
                    val settings = state.settings
                    if (settings != null) {
                        SettingsScreen(
                            settings = settings,
                            catalog = viewModel.tariffCatalog,
                            onSave = { zone, presetId, bucketSec, useCustomGrid, customGridDay, customGridNight, mode, fixedFlat, fixedDay, fixedNight, nightStart, nightEnd, margin, feeLabel, feeAmount, header, cloudUrl, cloudKey ->
                                viewModel.saveSettings(
                                    biddingZone = zone,
                                    tariffPresetId = presetId,
                                    billingBucketSeconds = bucketSec,
                                    useCustomGridFees = useCustomGrid,
                                    customDayGridFeeCents = customGridDay,
                                    customNightGridFeeCents = customGridNight,
                                    energyPricingMode = mode,
                                    fixedEnergyFlatCentsPerKwh = fixedFlat,
                                    fixedEnergyDayCentsPerKwh = fixedDay,
                                    fixedEnergyNightCentsPerKwh = fixedNight,
                                    fixedEnergyNightStartHour = nightStart,
                                    fixedEnergyNightEndHour = nightEnd,
                                    supplierMarginCents = margin,
                                    fixedFeeLabel = feeLabel,
                                    fixedFeeAmountEur = feeAmount,
                                    headerInfo = header,
                                    shellyCloudServerUrl = cloudUrl,
                                    shellyCloudAuthKey = cloudKey
                                )
                                selectedTab = 0
                            }
                        )
                    }
                }
            }
        }

        if (state.isLoadingPreview || state.isGeneratingPdf) {
            Dialog(
                onDismissRequest = { if (!state.isGeneratingPdf) viewModel.cancelInvoicePreview() },
                properties = DialogProperties(
                    dismissOnBackPress = !state.isGeneratingPdf,
                    dismissOnClickOutside = false
                )
            ) {
                Card(elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val previewProgress = if (!state.isGeneratingPdf) state.previewProgress else null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.height(22.dp).width(22.dp), strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(14.dp))
                            Text(
                                if (state.isGeneratingPdf) {
                                    stringResource(R.string.status_generating_pdf)
                                } else if (previewProgress != null && previewProgress > 0f) {
                                    "${stringResource(R.string.status_loading_data)} (${(previewProgress * 100).toInt()}%)"
                                } else {
                                    stringResource(R.string.status_loading_data)
                                }
                            )
                        }
                        if (previewProgress != null) {
                            LinearProgressIndicator(
                                progress = { previewProgress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (!state.isGeneratingPdf) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { viewModel.cancelInvoicePreview() }) {
                                    Text(stringResource(R.string.action_cancel))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showAddIpDialog) {
            ManualIpDialog(
                onDismiss = { showAddIpDialog = false },
                onConfirm = { ip ->
                    showAddIpDialog = false
                    viewModel.addMeterByIp(ip)
                }
            )
        }

        val editingCard = editingMeterId?.let { id -> state.meters.firstOrNull { it.meter.id == id } }
        if (editingCard != null) {
            key(editingCard.meter.id) {
                EditMeterDialog(
                    initialName = state.settings?.customNameForMeter(editingCard.meter.id) ?: editingCard.meter.name,
                    initialRecipient = state.settings?.recipientForMeter(editingCard.meter.id) ?: "",
                    initialOverride = state.settings?.pricingOverrideForMeter(editingCard.meter.id),
                    defaultSettings = state.settings,
                    catalog = viewModel.tariffCatalog,
                    onDismiss = { editingMeterId = null },
                    onConfirm = { newName, newRecipient, override ->
                        editingMeterId = null
                        viewModel.updateMeterMetadata(editingCard.meter.id, newName, newRecipient, override)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InvoicePreviewScreen(
    preview: InvoicePreviewState,
    isGeneratingPdf: Boolean,
    errorMessage: String?,
    onBack: () -> Unit,
    onSharePdf: () -> Unit
) {
    BackHandler(onBack = onBack)
    val invoice = preview.invoice
    val header = preview.header

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${stringResource(R.string.pdf_title)} (${invoice.period.label})") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_cancel))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .displayCutoutPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!errorMessage.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
            if (invoice.missingSpotIntervals > 0) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Text(
                            text = stringResource(R.string.warning_missing_spot_prices, invoice.missingSpotIntervals),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${stringResource(R.string.pdf_meters)}: ${invoice.meters.joinToString(", ") { it.name }}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${invoice.tariffName} (${invoice.biddingZone})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (header.recipientName.isNotBlank()) {
                        Text(
                            text = "${stringResource(R.string.pdf_to)}: ${header.recipientName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    val avgEnergyCents = formatNum(invoice.weightedAvgSpotEurPerKwh * 100.0, 2)
                    PreviewLineRow(
                        label = if (invoice.energyPricingMode == EnergyPricingMode.SPOT) {
                            stringResource(R.string.pdf_row_spot_energy, avgEnergyCents)
                        } else {
                            stringResource(R.string.pdf_row_fixed_energy, avgEnergyCents)
                        },
                        qty = "${formatNum(invoice.totalKwh, 2)} kWh",
                        amount = "${formatEur(invoice.spotEnergyCostEur)} €"
                    )
                    if (invoice.supplierMarginCostEur > 0.0001) {
                        PreviewLineRow(
                            label = stringResource(R.string.pdf_row_margin, formatNum(invoice.supplierMarginEurPerKwh * 100.0, 2)),
                            qty = "${formatNum(invoice.totalKwh, 2)} kWh",
                            amount = "${formatEur(invoice.supplierMarginCostEur)} €"
                        )
                    }
                    PreviewLineRow(
                        label = stringResource(R.string.pdf_row_grid_day),
                        qty = "${formatNum(invoice.dayKwh, 2)} kWh",
                        amount = "${formatEur(invoice.gridFeeDayEur)} €"
                    )
                    PreviewLineRow(
                        label = stringResource(R.string.pdf_row_grid_night),
                        qty = "${formatNum(invoice.nightKwh, 2)} kWh",
                        amount = "${formatEur(invoice.gridFeeNightEur)} €"
                    )
                    PreviewLineRow(
                        label = stringResource(R.string.pdf_row_state_levies),
                        qty = "${formatNum(invoice.totalKwh, 2)} kWh",
                        amount = "${formatEur(invoice.stateLeviesEur)} €"
                    )
                    invoice.fixedFees.forEach { fixed ->
                        PreviewLineRow(
                            label = fixed.label,
                            qty = "1",
                            amount = "${formatEur(fixed.amountExclVatEur)} €"
                        )
                    }
                    if (invoice.adValoremTaxEur > 0.0001) {
                        PreviewLineRow(
                            label = stringResource(R.string.pdf_row_ad_valorem),
                            qty = "",
                            amount = "${formatEur(invoice.adValoremTaxEur)} €"
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    PreviewLineRow(
                        label = stringResource(R.string.pdf_row_subtotal),
                        qty = "",
                        amount = "${formatEur(invoice.subtotalExclVatEur)} €",
                        bold = true
                    )
                    val vatPct = formatNum(invoice.vatRate * 100.0, if ((invoice.vatRate * 100.0) % 1.0 == 0.0) 0 else 1)
                    PreviewLineRow(
                        label = stringResource(R.string.pdf_row_vat, vatPct),
                        qty = "",
                        amount = "${formatEur(invoice.vatAmountEur)} €"
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_row_total),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${formatEur(invoice.totalInclVatEur)} €",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (invoice.perMeterBreakdown.size > 1) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_breakdown_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        invoice.perMeterBreakdown.forEach { m ->
                            PreviewLineRow(
                                label = m.meterName,
                                qty = "${formatNum(m.totalKwh, 2)} kWh",
                                amount = "${formatEur(m.totalInclVatEur)} €"
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onSharePdf,
                enabled = !isGeneratingPdf,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.share_invoice_chooser))
            }
        }
    }
}

@Composable
private fun PreviewLineRow(label: String, qty: String, amount: String, bold: Boolean = false) {
    val weight = if (bold) FontWeight.Bold else FontWeight.Normal
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
            if (qty.isNotBlank()) {
                Text(
                    text = qty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(text = amount, style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewScreen(
    state: VattarUiState,
    onScanAgain: () -> Unit,
    onAddManualIp: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onEditMeter: (DiscoveredMeter) -> Unit,
    onSendSingleInvoice: (DiscoveredMeter) -> Unit,
    onSendCombinedInvoice: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.isScanning || state.isLoadingData) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val progress = if (!state.isScanning) state.loadingProgress else null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.height(22.dp).width(22.dp), strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = when {
                                    state.isScanning -> stringResource(R.string.status_scanning)
                                    progress != null && progress > 0f ->
                                        "${stringResource(R.string.status_loading_data)} (${(progress * 100).toInt()}%)"
                                    else -> stringResource(R.string.status_loading_data)
                                }
                            )
                        }
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        state.errorMessage?.let { err ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        if (!state.isScanning && state.meters.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.empty_no_meters_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.empty_no_meters_body),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = onScanAgain) {
                                Text(stringResource(R.string.action_scan_again))
                            }
                            OutlinedButton(onClick = onAddManualIp) {
                                Text(stringResource(R.string.action_add_manual_ip))
                            }
                        }
                    }
                }
            }
            return@LazyColumn
        }

        val isMultiMeter = state.meters.size > 1

        if (isMultiMeter && state.combinedMonthToDate != null) {
            item {
                CombinedSummaryCard(
                    summary = state.combinedMonthToDate,
                    liveTotalWatts = state.meters.sumOf { it.liveStatus?.totalPowerWatts ?: 0.0 },
                    selectedCount = state.selectedMeterIds.size,
                    previousMonthLabel = state.previousMonthLabel,
                    buttonsEnabled = !state.isLoadingPreview && !state.isGeneratingPdf,
                    onSendCombined = onSendCombinedInvoice
                )
            }
        }

        items(state.meters, key = { it.meter.id }) { cardState ->
            MeterSummaryCard(
                cardState = cardState,
                isMultiMeter = isMultiMeter,
                isSelected = cardState.meter.id in state.selectedMeterIds,
                previousMonthLabel = state.previousMonthLabel,
                buttonsEnabled = !state.isLoadingPreview && !state.isGeneratingPdf,
                onToggleSelection = { onToggleSelection(cardState.meter.id) },
                onEditMeter = { onEditMeter(cardState.meter) },
                onSendInvoice = { onSendSingleInvoice(cardState.meter) }
            )
        }
    }
}

@Composable
private fun CombinedSummaryCard(
    summary: InvoiceSummary,
    liveTotalWatts: Double,
    selectedCount: Int,
    previousMonthLabel: String,
    buttonsEnabled: Boolean,
    onSendCombined: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.card_combined_total, summary.period.label),
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = "${formatEur(summary.totalInclVatEur)} €",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "${formatNum(summary.totalKwh, 1)} kWh · ${stringResource(R.string.label_live_power, formatNum(liveTotalWatts, 0))}",
                style = MaterialTheme.typography.bodyMedium
            )
            if (selectedCount >= 2) {
                Button(
                    onClick = onSendCombined,
                    enabled = buttonsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${pluralStringResource(R.plurals.action_send_combined_invoice, selectedCount, selectedCount)} ($previousMonthLabel)"
                    )
                }
            }
        }
    }
}

@Composable
private fun MeterSummaryCard(
    cardState: MeterCardState,
    isMultiMeter: Boolean,
    isSelected: Boolean,
    previousMonthLabel: String,
    buttonsEnabled: Boolean,
    onToggleSelection: () -> Unit,
    onEditMeter: () -> Unit,
    onSendInvoice: () -> Unit
) {
    val combineLabel = stringResource(R.string.label_select_to_combine)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cardState.meter.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    val shortId = cardState.meter.id.takeLast(6)
                    val isCloud = cardState.meter.adapterType == ShellyCloudAdapter.ADAPTER_TYPE
                    val sourceLabel = if (isCloud) {
                        stringResource(R.string.badge_connection_cloud)
                    } else {
                        "${stringResource(R.string.badge_connection_wifi)} · ${cardState.meter.host}"
                    }
                    Text(
                        text = "${cardState.meter.model} · #$shortId · $sourceLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onEditMeter) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.action_edit_meter)
                    )
                }
                if (isMultiMeter) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelection() },
                        modifier = Modifier.semantics { contentDescription = combineLabel }
                    )
                }
            }

            val summary = cardState.monthToDateSummary
            if (summary != null) {
                Text(
                    text = stringResource(R.string.card_this_month, summary.period.label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${formatEur(summary.totalInclVatEur)} €",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${formatNum(summary.totalKwh, 1)} kWh · " +
                        stringResource(
                            R.string.label_day_night_kwh,
                            formatNum(summary.dayKwh, 1),
                            formatNum(summary.nightKwh, 1)
                        ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    cardState.liveStatus?.let { live ->
                        Text(
                            text = stringResource(R.string.label_live_power, formatNum(live.totalPowerWatts, 0)),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (summary.energyPricingMode == EnergyPricingMode.SPOT) {
                        Text(
                            text = stringResource(R.string.label_avg_spot, formatNum(summary.weightedAvgSpotEurPerKwh * 100.0, 2)),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (summary.missingSpotIntervals > 0) {
                    Text(
                        text = stringResource(R.string.warning_missing_spot_prices, summary.missingSpotIntervals),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else if (cardState.error != null) {
                Text(cardState.error, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(4.dp))
            if (isMultiMeter) {
                FilledTonalButton(
                    onClick = onSendInvoice,
                    enabled = buttonsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("${stringResource(R.string.action_send_meter_invoice)} ($previousMonthLabel)")
                }
            } else {
                Button(
                    onClick = onSendInvoice,
                    enabled = buttonsEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_send_last_month_invoice, previousMonthLabel))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    settings: AppSettings,
    catalog: GridTariffCatalog,
    onSave: (
        zone: String,
        presetId: String?,
        bucketSec: Int,
        useCustomGrid: Boolean,
        customGridDay: Double,
        customGridNight: Double,
        mode: EnergyPricingMode,
        fixedFlat: Double,
        fixedDay: Double,
        fixedNight: Double,
        nightStart: Int,
        nightEnd: Int,
        margin: Double,
        feeLabel: String,
        feeAmount: Double,
        header: InvoiceHeaderInfo,
        shellyCloudServerUrl: String,
        shellyCloudAuthKey: String
    ) -> Unit
) {
    // Hash only pricing/header/cloud fields so background meter discovery (knownMeterHosts) never wipes typing on Activity recreation!
    val settingsKey = remember(
        settings.biddingZone,
        settings.tariffPresetId,
        settings.billingBucketSeconds,
        settings.useCustomGridFees,
        settings.customDayGridFeeCents,
        settings.customNightGridFeeCents,
        settings.energyPricingMode,
        settings.fixedEnergyFlatCentsPerKwh,
        settings.fixedEnergyDayCentsPerKwh,
        settings.fixedEnergyNightCentsPerKwh,
        settings.fixedEnergyNightStartHour,
        settings.fixedEnergyNightEndHour,
        settings.supplierMarginCentsPerKwh,
        settings.fixedFeeLabel,
        settings.fixedFeeAmountEur,
        settings.headerInfo,
        settings.shellyCloudServerUrl,
        settings.shellyCloudAuthKey
    ) {
        listOf(
            settings.biddingZone,
            settings.tariffPresetId,
            settings.billingBucketSeconds,
            settings.useCustomGridFees,
            settings.customDayGridFeeCents,
            settings.customNightGridFeeCents,
            settings.energyPricingMode,
            settings.fixedEnergyFlatCentsPerKwh,
            settings.fixedEnergyDayCentsPerKwh,
            settings.fixedEnergyNightCentsPerKwh,
            settings.fixedEnergyNightStartHour,
            settings.fixedEnergyNightEndHour,
            settings.supplierMarginCentsPerKwh,
            settings.fixedFeeLabel,
            settings.fixedFeeAmountEur,
            settings.headerInfo,
            settings.shellyCloudServerUrl,
            settings.shellyCloudAuthKey
        ).hashCode()
    }

    var zoneCode by rememberSaveable(settingsKey) { mutableStateOf(settings.biddingZone) }
    var billingBucketSeconds by rememberSaveable(settingsKey) { mutableIntStateOf(settings.billingBucketSeconds) }
    val presets = remember(zoneCode) { catalog.presetsForZone(zoneCode) }
    var useCustomGrid by rememberSaveable(settingsKey) { mutableStateOf(settings.useCustomGridFees) }
    var presetId by rememberSaveable(settingsKey, zoneCode) {
        mutableStateOf(
            presets.firstOrNull { it.id == settings.tariffPresetId }?.id
                ?: presets.firstOrNull()?.id
        )
    }
    var customGridDayText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.customDayGridFeeCents, 2)) }
    var customGridNightText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.customNightGridFeeCents, 2)) }

    var energyModeName by rememberSaveable(settingsKey) { mutableStateOf(settings.energyPricingMode.name) }
    val energyMode = EnergyPricingMode.entries.firstOrNull { it.name == energyModeName } ?: EnergyPricingMode.SPOT
    var fixedFlatText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.fixedEnergyFlatCentsPerKwh, 2)) }
    var fixedDayText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.fixedEnergyDayCentsPerKwh, 2)) }
    var fixedNightText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.fixedEnergyNightCentsPerKwh, 2)) }
    var nightStartText by rememberSaveable(settingsKey) { mutableStateOf(settings.fixedEnergyNightStartHour.toString()) }
    var nightEndText by rememberSaveable(settingsKey) { mutableStateOf(settings.fixedEnergyNightEndHour.toString()) }

    var marginText by rememberSaveable(settingsKey) { mutableStateOf(formatNum(settings.supplierMarginCentsPerKwh, 2)) }
    var fixedLabel by rememberSaveable(settingsKey) { mutableStateOf(settings.fixedFeeLabel) }
    var fixedAmountText by rememberSaveable(settingsKey) {
        mutableStateOf(if (settings.fixedFeeAmountEur > 0.0) formatNum(settings.fixedFeeAmountEur, 2) else "")
    }
    var senderName by rememberSaveable(settingsKey) { mutableStateOf(settings.headerInfo.senderName) }
    var senderIban by rememberSaveable(settingsKey) { mutableStateOf(settings.headerInfo.senderIban) }
    var recipientName by rememberSaveable(settingsKey) { mutableStateOf(settings.headerInfo.recipientName) }
    var paymentTermsText by rememberSaveable(settingsKey) { mutableStateOf(settings.headerInfo.paymentTermsDays.toString()) }
    var cloudServerUrl by rememberSaveable(settingsKey) { mutableStateOf(settings.shellyCloudServerUrl) }
    // Keep Auth Key in memory only (not rememberSaveable) so it is never written to IPC SavedInstanceState Bundles
    var cloudAuthKey by remember(settingsKey) { mutableStateOf(settings.shellyCloudAuthKey) }
    var showAboutDialog by remember { mutableStateOf(false) }

    var zoneExpanded by remember { mutableStateOf(false) }
    var resolutionExpanded by remember { mutableStateOf(false) }
    var presetExpanded by remember { mutableStateOf(false) }
    var modeExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_pricing_section),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        ExposedDropdownMenuBox(expanded = zoneExpanded, onExpandedChange = { zoneExpanded = !zoneExpanded }) {
            OutlinedTextField(
                value = EuropeanBiddingZones.findByCode(zoneCode).displayName,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_bidding_zone)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = zoneExpanded) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = zoneExpanded, onDismissRequest = { zoneExpanded = false }) {
                EuropeanBiddingZones.all.forEach { zone ->
                    DropdownMenuItem(
                        text = { Text(zone.displayName) },
                        onClick = {
                            zoneCode = zone.code
                            presetId = catalog.presetsForZone(zone.code).firstOrNull()?.id
                            zoneExpanded = false
                        }
                    )
                }
            }
        }

        // Metering resolution: 15 min vs 1 hour
        val activeResLabel = if (billingBucketSeconds == 3600) {
            stringResource(R.string.settings_resolution_1h)
        } else {
            stringResource(R.string.settings_resolution_15m)
        }
        ExposedDropdownMenuBox(expanded = resolutionExpanded, onExpandedChange = { resolutionExpanded = !resolutionExpanded }) {
            OutlinedTextField(
                value = activeResLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_billing_resolution)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = resolutionExpanded) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = resolutionExpanded, onDismissRequest = { resolutionExpanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_resolution_15m)) },
                    onClick = { billingBucketSeconds = 900; resolutionExpanded = false }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_resolution_1h)) },
                    onClick = { billingBucketSeconds = 3600; resolutionExpanded = false }
                )
            }
        }

        // Electricity pricing mode: Spot vs Fixed Flat vs Fixed Day/Night
        val activeModeLabel = when (energyMode) {
            EnergyPricingMode.SPOT -> stringResource(R.string.settings_energy_mode_spot)
            EnergyPricingMode.FIXED_FLAT -> stringResource(R.string.settings_energy_mode_fixed_flat)
            EnergyPricingMode.FIXED_DAY_NIGHT -> stringResource(R.string.settings_energy_mode_fixed_day_night)
        }
        ExposedDropdownMenuBox(expanded = modeExpanded, onExpandedChange = { modeExpanded = !modeExpanded }) {
            OutlinedTextField(
                value = activeModeLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_energy_pricing_mode)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modeExpanded) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = modeExpanded, onDismissRequest = { modeExpanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_energy_mode_spot)) },
                    onClick = { energyModeName = EnergyPricingMode.SPOT.name; modeExpanded = false }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_energy_mode_fixed_flat)) },
                    onClick = { energyModeName = EnergyPricingMode.FIXED_FLAT.name; modeExpanded = false }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_energy_mode_fixed_day_night)) },
                    onClick = { energyModeName = EnergyPricingMode.FIXED_DAY_NIGHT.name; modeExpanded = false }
                )
            }
        }

        when (energyMode) {
            EnergyPricingMode.SPOT -> {
                OutlinedTextField(
                    value = marginText,
                    onValueChange = { marginText = it },
                    label = { Text(stringResource(R.string.settings_supplier_margin)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            EnergyPricingMode.FIXED_FLAT -> {
                OutlinedTextField(
                    value = fixedFlatText,
                    onValueChange = { fixedFlatText = it },
                    label = { Text(stringResource(R.string.settings_fixed_energy_flat)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            EnergyPricingMode.FIXED_DAY_NIGHT -> {
                OutlinedTextField(
                    value = fixedDayText,
                    onValueChange = { fixedDayText = it },
                    label = { Text(stringResource(R.string.settings_fixed_energy_day)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = fixedNightText,
                    onValueChange = { fixedNightText = it },
                    label = { Text(stringResource(R.string.settings_fixed_energy_night)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = nightStartText,
                        onValueChange = { nightStartText = it },
                        label = { Text(stringResource(R.string.settings_night_start_hour)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = nightEndText,
                        onValueChange = { nightEndText = it },
                        label = { Text(stringResource(R.string.settings_night_end_hour)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Grid tariff package (country presets + Custom Grid Fees)
        val customGridOptionLabel = stringResource(R.string.settings_grid_custom_option)
        ExposedDropdownMenuBox(expanded = presetExpanded, onExpandedChange = { presetExpanded = !presetExpanded }) {
            val activeName = if (useCustomGrid) {
                customGridOptionLabel
            } else {
                presets.firstOrNull { it.id == presetId }?.name ?: presets.firstOrNull()?.name ?: customGridOptionLabel
            }
            OutlinedTextField(
                value = activeName,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_grid_tariff)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetExpanded) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = presetExpanded, onDismissRequest = { presetExpanded = false }) {
                presets.forEach { preset ->
                    DropdownMenuItem(
                        text = { Text(preset.name) },
                        onClick = {
                            useCustomGrid = false
                            presetId = preset.id
                            presetExpanded = false
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(customGridOptionLabel) },
                    onClick = {
                        useCustomGrid = true
                        presetExpanded = false
                    }
                )
            }
        }

        if (useCustomGrid) {
            OutlinedTextField(
                value = customGridDayText,
                onValueChange = { customGridDayText = it },
                label = { Text(stringResource(R.string.settings_custom_grid_day)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = customGridNightText,
                onValueChange = { customGridNightText = it },
                label = { Text(stringResource(R.string.settings_custom_grid_night)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        OutlinedTextField(
            value = fixedLabel,
            onValueChange = { fixedLabel = it },
            label = { Text(stringResource(R.string.settings_fixed_fee_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = fixedAmountText,
            onValueChange = { fixedAmountText = it },
            label = { Text(stringResource(R.string.settings_fixed_fee_amount)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Text(
            text = stringResource(R.string.settings_invoice_header_section),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        OutlinedTextField(
            value = senderName,
            onValueChange = { senderName = it },
            label = { Text(stringResource(R.string.settings_sender_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = senderIban,
            onValueChange = { senderIban = it },
            label = { Text(stringResource(R.string.settings_sender_iban)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = recipientName,
            onValueChange = { recipientName = it },
            label = { Text(stringResource(R.string.settings_recipient_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = paymentTermsText,
            onValueChange = { paymentTermsText = it },
            label = { Text(stringResource(R.string.settings_payment_terms)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings_shelly_cloud_section),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (cloudServerUrl.isNotBlank() || cloudAuthKey.isNotBlank()) {
                TextButton(
                    onClick = {
                        cloudServerUrl = ""
                        cloudAuthKey = ""
                    }
                ) {
                    Text(stringResource(R.string.action_clear))
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_shelly_cloud_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val cloudAnyEntered = cloudServerUrl.isNotBlank() || cloudAuthKey.isNotBlank()
        val cloudUrlInvalid = cloudAnyEntered &&
            runCatching { ShellyCloudAdapter.normalizeAndValidateServerUrl(cloudServerUrl) }.isFailure
        val cloudKeyInvalid = cloudAnyEntered &&
            runCatching { ShellyCloudAdapter.validateAuthKey(cloudAuthKey) }.isFailure
        OutlinedTextField(
            value = cloudServerUrl,
            onValueChange = { cloudServerUrl = it },
            label = { Text(stringResource(R.string.settings_shelly_cloud_server_url)) },
            placeholder = { Text("https://shelly-123-eu.shelly.cloud") },
            isError = cloudUrlInvalid,
            supportingText = if (cloudUrlInvalid) {
                { Text(stringResource(R.string.error_shelly_cloud_url_invalid)) }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = cloudAuthKey,
            onValueChange = { cloudAuthKey = it },
            label = { Text(stringResource(R.string.settings_shelly_cloud_auth_key)) },
            isError = cloudKeyInvalid,
            supportingText = if (cloudKeyInvalid) {
                { Text(stringResource(R.string.error_shelly_cloud_auth)) }
            } else {
                null
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                fun parseDec(s: String) = (s.replace(',', '.').toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                val days = (paymentTermsText.toIntOrNull() ?: 14).coerceIn(1, 90)
                val nStart = (nightStartText.toIntOrNull() ?: 22).coerceIn(0, 23)
                val nEnd = (nightEndText.toIntOrNull() ?: 7).coerceIn(0, 23)
                onSave(
                    zoneCode,
                    presetId,
                    billingBucketSeconds,
                    useCustomGrid,
                    parseDec(customGridDayText),
                    parseDec(customGridNightText),
                    energyMode,
                    parseDec(fixedFlatText),
                    parseDec(fixedDayText),
                    parseDec(fixedNightText),
                    nStart,
                    nEnd,
                    parseDec(marginText),
                    fixedLabel,
                    parseDec(fixedAmountText),
                    InvoiceHeaderInfo(
                        senderName = senderName,
                        senderIban = senderIban,
                        recipientName = recipientName,
                        paymentTermsDays = days
                    ),
                    cloudServerUrl,
                    cloudAuthKey
                )
            },
            enabled = !cloudUrlInvalid && !cloudKeyInvalid,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_save))
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        val context = LocalContext.current
        val versionLabel = remember(context) {
            try {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                val vName = info.versionName ?: ""
                val vCode = PackageInfoCompat.getLongVersionCode(info)
                "${context.getString(R.string.app_name)} $vName ($vCode)"
            } catch (_: Exception) {
                context.getString(R.string.app_name)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = versionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = { showAboutDialog = true }) {
                Text(stringResource(R.string.action_about_licenses))
            }
        }
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text(stringResource(R.string.action_about_licenses)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "GNU GPL-3.0-or-later\nhttps://github.com/bevonapp/vattar",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = stringResource(R.string.attribution_data_sources),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Open-source libraries: Kotlin, Coroutines, Serialization, Ktor, OkHttp, AndroidX Jetpack Compose (Apache-2.0 / MIT / BSD-3-Clause).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }
}

@Composable
private fun ManualIpDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var ip by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_add_manual_ip)) },
        text = {
            OutlinedTextField(
                value = ip,
                onValueChange = { ip = it },
                label = { Text(stringResource(R.string.settings_manual_ip_hint)) },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(ip) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditMeterDialog(
    initialName: String,
    initialRecipient: String,
    initialOverride: MeterPricingOverride?,
    defaultSettings: AppSettings?,
    catalog: GridTariffCatalog,
    onDismiss: () -> Unit,
    onConfirm: (String, String, MeterPricingOverride?) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var recipient by rememberSaveable { mutableStateOf(initialRecipient) }
    var useCustomPricing by rememberSaveable { mutableStateOf(initialOverride != null) }

    var zoneCode by rememberSaveable {
        mutableStateOf(initialOverride?.biddingZone ?: defaultSettings?.biddingZone ?: "EE")
    }
    val presets = remember(zoneCode) { catalog.presetsForZone(zoneCode) }
    var presetId by rememberSaveable(zoneCode) {
        mutableStateOf(
            presets.firstOrNull { it.id == (initialOverride?.tariffPresetId ?: defaultSettings?.tariffPresetId) }?.id
                ?: presets.firstOrNull()?.id
        )
    }
    var zoneExpanded by remember { mutableStateOf(false) }
    var presetExpanded by remember { mutableStateOf(false) }

    var modeName by rememberSaveable {
        mutableStateOf((initialOverride?.energyPricingMode ?: defaultSettings?.energyPricingMode ?: EnergyPricingMode.SPOT).name)
    }
    val mode = EnergyPricingMode.entries.firstOrNull { it.name == modeName } ?: EnergyPricingMode.SPOT
    var modeExpanded by remember { mutableStateOf(false) }

    var marginText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.supplierMarginCentsPerKwh ?: defaultSettings?.supplierMarginCentsPerKwh ?: 0.0, 2))
    }
    var flatText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.fixedEnergyFlatCentsPerKwh ?: defaultSettings?.fixedEnergyFlatCentsPerKwh ?: 0.0, 2))
    }
    var dayText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.fixedEnergyDayCentsPerKwh ?: defaultSettings?.fixedEnergyDayCentsPerKwh ?: 0.0, 2))
    }
    var nightText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.fixedEnergyNightCentsPerKwh ?: defaultSettings?.fixedEnergyNightCentsPerKwh ?: 0.0, 2))
    }
    var nightStartText by rememberSaveable {
        mutableStateOf((initialOverride?.fixedEnergyNightStartHour ?: defaultSettings?.fixedEnergyNightStartHour ?: 22).toString())
    }
    var nightEndText by rememberSaveable {
        mutableStateOf((initialOverride?.fixedEnergyNightEndHour ?: defaultSettings?.fixedEnergyNightEndHour ?: 7).toString())
    }

    var useCustomGrid by rememberSaveable {
        mutableStateOf(initialOverride?.useCustomGridFees ?: defaultSettings?.useCustomGridFees ?: false)
    }
    var gridDayText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.customDayGridFeeCents ?: defaultSettings?.customDayGridFeeCents ?: 0.0, 2))
    }
    var gridNightText by rememberSaveable {
        mutableStateOf(formatNum(initialOverride?.customNightGridFeeCents ?: defaultSettings?.customNightGridFeeCents ?: 0.0, 2))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_edit_meter_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.dialog_meter_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = recipient,
                    onValueChange = { recipient = it },
                    label = { Text(stringResource(R.string.dialog_meter_recipient_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.dialog_meter_custom_pricing),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Switch(checked = useCustomPricing, onCheckedChange = { useCustomPricing = it })
                }

                if (useCustomPricing) {
                    ExposedDropdownMenuBox(expanded = zoneExpanded, onExpandedChange = { zoneExpanded = !zoneExpanded }) {
                        OutlinedTextField(
                            value = EuropeanBiddingZones.findByCode(zoneCode).displayName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.settings_bidding_zone)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = zoneExpanded) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = zoneExpanded, onDismissRequest = { zoneExpanded = false }) {
                            EuropeanBiddingZones.all.forEach { zone ->
                                DropdownMenuItem(
                                    text = { Text(zone.displayName) },
                                    onClick = {
                                        zoneCode = zone.code
                                        presetId = catalog.presetsForZone(zone.code).firstOrNull()?.id
                                        zoneExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    val activeModeLabel = when (mode) {
                        EnergyPricingMode.SPOT -> stringResource(R.string.settings_energy_mode_spot)
                        EnergyPricingMode.FIXED_FLAT -> stringResource(R.string.settings_energy_mode_fixed_flat)
                        EnergyPricingMode.FIXED_DAY_NIGHT -> stringResource(R.string.settings_energy_mode_fixed_day_night)
                    }
                    ExposedDropdownMenuBox(expanded = modeExpanded, onExpandedChange = { modeExpanded = !modeExpanded }) {
                        OutlinedTextField(
                            value = activeModeLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.settings_energy_pricing_mode)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modeExpanded) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = modeExpanded, onDismissRequest = { modeExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_energy_mode_spot)) },
                                onClick = { modeName = EnergyPricingMode.SPOT.name; modeExpanded = false }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_energy_mode_fixed_flat)) },
                                onClick = { modeName = EnergyPricingMode.FIXED_FLAT.name; modeExpanded = false }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_energy_mode_fixed_day_night)) },
                                onClick = { modeName = EnergyPricingMode.FIXED_DAY_NIGHT.name; modeExpanded = false }
                            )
                        }
                    }

                    when (mode) {
                        EnergyPricingMode.SPOT -> {
                            OutlinedTextField(
                                value = marginText,
                                onValueChange = { marginText = it },
                                label = { Text(stringResource(R.string.settings_supplier_margin)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        EnergyPricingMode.FIXED_FLAT -> {
                            OutlinedTextField(
                                value = flatText,
                                onValueChange = { flatText = it },
                                label = { Text(stringResource(R.string.settings_fixed_energy_flat)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        EnergyPricingMode.FIXED_DAY_NIGHT -> {
                            OutlinedTextField(
                                value = dayText,
                                onValueChange = { dayText = it },
                                label = { Text(stringResource(R.string.settings_fixed_energy_day)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = nightText,
                                onValueChange = { nightText = it },
                                label = { Text(stringResource(R.string.settings_fixed_energy_night)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = nightStartText,
                                    onValueChange = { nightStartText = it },
                                    label = { Text(stringResource(R.string.settings_night_start_hour)) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = nightEndText,
                                    onValueChange = { nightEndText = it },
                                    label = { Text(stringResource(R.string.settings_night_end_hour)) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    val customGridLabel = stringResource(R.string.settings_grid_custom_option)
                    ExposedDropdownMenuBox(expanded = presetExpanded, onExpandedChange = { presetExpanded = !presetExpanded }) {
                        val activeGridName = if (useCustomGrid) {
                            customGridLabel
                        } else {
                            presets.firstOrNull { it.id == presetId }?.name ?: presets.firstOrNull()?.name ?: customGridLabel
                        }
                        OutlinedTextField(
                            value = activeGridName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.settings_grid_tariff)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetExpanded) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = presetExpanded, onDismissRequest = { presetExpanded = false }) {
                            presets.forEach { preset ->
                                DropdownMenuItem(
                                    text = { Text(preset.name) },
                                    onClick = {
                                        useCustomGrid = false
                                        presetId = preset.id
                                        presetExpanded = false
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(customGridLabel) },
                                onClick = {
                                    useCustomGrid = true
                                    presetExpanded = false
                                }
                            )
                        }
                    }

                    if (useCustomGrid) {
                        OutlinedTextField(
                            value = gridDayText,
                            onValueChange = { gridDayText = it },
                            label = { Text(stringResource(R.string.settings_custom_grid_day)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = gridNightText,
                            onValueChange = { gridNightText = it },
                            label = { Text(stringResource(R.string.settings_custom_grid_night)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    fun parseDec(s: String) = (s.replace(',', '.').toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
                    val override = if (useCustomPricing) {
                        MeterPricingOverride(
                            biddingZone = zoneCode,
                            tariffPresetId = if (useCustomGrid) null else presetId,
                            energyPricingMode = mode,
                            fixedEnergyFlatCentsPerKwh = parseDec(flatText),
                            fixedEnergyDayCentsPerKwh = parseDec(dayText),
                            fixedEnergyNightCentsPerKwh = parseDec(nightText),
                            fixedEnergyNightStartHour = (nightStartText.toIntOrNull() ?: 22).coerceIn(0, 23),
                            fixedEnergyNightEndHour = (nightEndText.toIntOrNull() ?: 7).coerceIn(0, 23),
                            supplierMarginCentsPerKwh = parseDec(marginText),
                            useCustomGridFees = useCustomGrid,
                            customDayGridFeeCents = parseDec(gridDayText),
                            customNightGridFeeCents = parseDec(gridNightText)
                        )
                    } else {
                        null
                    }
                    onConfirm(name, recipient, override)
                }
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun formatEur(value: Double): String = formatNum(value, 2)

private fun formatNum(value: Double, decimals: Int): String {
    val nf = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
        isGroupingUsed = false
    }
    return nf.format(value)
}
