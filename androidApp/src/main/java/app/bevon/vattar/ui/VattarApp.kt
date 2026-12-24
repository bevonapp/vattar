package app.bevon.vattar.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.billing.InvoiceSummary
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.data.AppSettings
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VattarApp(viewModel: VattarViewModel) {
    val state by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddIpDialog by remember { mutableStateOf(false) }
    var editingMeter by remember { mutableStateOf<app.bevon.vattar.core.meter.DiscoveredMeter?>(null) }

    MaterialTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                    actions = {
                        IconButton(onClick = { showAddIpDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_add_manual_ip))
                        }
                        IconButton(onClick = { viewModel.discoverAndRefresh() }) {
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
                        icon = { Icon(Icons.Default.Bolt, contentDescription = null) },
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
            ) {
                if (selectedTab == 0) {
                    OverviewScreen(
                        state = state,
                        onScanAgain = { viewModel.discoverAndRefresh() },
                        onAddManualIp = { showAddIpDialog = true },
                        onToggleSelection = { viewModel.toggleMeterSelection(it) },
                        onEditMeter = { meter -> editingMeter = meter },
                        onSendSingleInvoice = { meter -> viewModel.generatePreviousMonthInvoice(listOf(meter)) },
                        onSendCombinedInvoice = {
                            val selected = state.meters
                                .map { it.meter }
                                .filter { it.id in state.selectedMeterIds }
                            viewModel.generatePreviousMonthInvoice(selected)
                        }
                    )
                } else {
                    val settings = state.settings
                    if (settings != null) {
                        SettingsScreen(
                            settings = settings,
                            catalog = viewModel.tariffCatalog,
                            onSave = { zone, presetId, margin, feeLabel, feeAmount, header ->
                                viewModel.saveSettings(zone, presetId, margin, feeLabel, feeAmount, header)
                                selectedTab = 0
                            }
                        )
                    }
                }

                if (state.isGeneratingPdf) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)) {
                            Row(
                                modifier = Modifier.padding(20.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator()
                                Spacer(Modifier.width(16.dp))
                                Text(stringResource(R.string.status_generating_pdf))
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

        editingMeter?.let { meter ->
            EditMeterDialog(
                initialName = state.settings?.meterCustomNames?.get(meter.id) ?: meter.name,
                initialRecipient = state.settings?.meterRecipients?.get(meter.id) ?: "",
                onDismiss = { editingMeter = null },
                onConfirm = { newName, newRecipient ->
                    editingMeter = null
                    viewModel.updateMeterMetadata(meter.id, newName, newRecipient)
                }
            )
        }
    }
}

@Composable
private fun OverviewScreen(
    state: VattarUiState,
    onScanAgain: () -> Unit,
    onAddManualIp: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onEditMeter: (app.bevon.vattar.core.meter.DiscoveredMeter) -> Unit,
    onSendSingleInvoice: (app.bevon.vattar.core.meter.DiscoveredMeter) -> Unit,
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
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.height(22.dp).width(22.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = if (state.isScanning) {
                                stringResource(R.string.status_scanning)
                            } else {
                                stringResource(R.string.status_loading_data)
                            }
                        )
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

        // Combined summary banner when 2+ meters exist
        if (isMultiMeter && state.combinedMonthToDate != null) {
            item {
                CombinedSummaryCard(
                    summary = state.combinedMonthToDate,
                    liveTotalWatts = state.meters.sumOf { it.liveStatus?.totalPowerWatts ?: 0.0 },
                    selectedCount = state.selectedMeterIds.size,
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
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_send_combined_invoice, selectedCount))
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
    onToggleSelection: () -> Unit,
    onEditMeter: () -> Unit,
    onSendInvoice: () -> Unit
) {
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
                    Text(
                        text = "${cardState.meter.model} · #$shortId · ${cardState.meter.host}",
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
                    Checkbox(checked = isSelected, onCheckedChange = { onToggleSelection() })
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
                    Text(
                        text = stringResource(R.string.label_avg_spot, formatNum(summary.weightedAvgSpotEurPerKwh * 100.0, 2)),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            } else if (cardState.error != null) {
                Text(cardState.error, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(4.dp))
            if (isMultiMeter) {
                FilledTonalButton(
                    onClick = onSendInvoice,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("${stringResource(R.string.action_send_meter_invoice)} ($previousMonthLabel)")
                }
            } else {
                Button(
                    onClick = onSendInvoice,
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
    onSave: (String, String?, Double, String, Double, InvoiceHeaderInfo) -> Unit
) {
    var zoneCode by remember(settings) { mutableStateOf(settings.biddingZone) }
    val presets = remember(zoneCode) { catalog.presetsForZone(zoneCode) }
    var presetId by remember(settings, zoneCode) {
        mutableStateOf(
            presets.firstOrNull { it.id == settings.tariffPresetId }?.id
                ?: presets.firstOrNull()?.id
        )
    }
    var marginText by remember(settings) { mutableStateOf(formatNum(settings.supplierMarginCentsPerKwh, 2)) }
    var fixedLabel by remember(settings) { mutableStateOf(settings.fixedFeeLabel) }
    var fixedAmountText by remember(settings) {
        mutableStateOf(if (settings.fixedFeeAmountEur > 0.0) formatNum(settings.fixedFeeAmountEur, 2) else "")
    }
    var senderName by remember(settings) { mutableStateOf(settings.headerInfo.senderName) }
    var senderIban by remember(settings) { mutableStateOf(settings.headerInfo.senderIban) }
    var recipientName by remember(settings) { mutableStateOf(settings.headerInfo.recipientName) }
    var paymentTermsText by remember(settings) { mutableStateOf(settings.headerInfo.paymentTermsDays.toString()) }

    var zoneExpanded by remember { mutableStateOf(false) }
    var presetExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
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
                modifier = Modifier.menuAnchor().fillMaxWidth()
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

        if (presets.isNotEmpty()) {
            ExposedDropdownMenuBox(expanded = presetExpanded, onExpandedChange = { presetExpanded = !presetExpanded }) {
                val activeName = presets.firstOrNull { it.id == presetId }?.name ?: presets.first().name
                OutlinedTextField(
                    value = activeName,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.settings_grid_tariff)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetExpanded) },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = presetExpanded, onDismissRequest = { presetExpanded = false }) {
                    presets.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(preset.name) },
                            onClick = {
                                presetId = preset.id
                                presetExpanded = false
                            }
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = marginText,
            onValueChange = { marginText = it },
            label = { Text(stringResource(R.string.settings_supplier_margin)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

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

        Button(
            onClick = {
                val margin = marginText.replace(',', '.').toDoubleOrNull() ?: 0.0
                val fixedAmt = fixedAmountText.replace(',', '.').toDoubleOrNull() ?: 0.0
                val days = paymentTermsText.toIntOrNull() ?: 14
                onSave(
                    zoneCode,
                    presetId,
                    margin,
                    fixedLabel,
                    fixedAmt,
                    InvoiceHeaderInfo(
                        senderName = senderName,
                        senderIban = senderIban,
                        recipientName = recipientName,
                        paymentTermsDays = days
                    )
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_save))
        }
    }
}

@Composable
private fun ManualIpDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var ip by remember { mutableStateOf("") }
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

@Composable
private fun EditMeterDialog(
    initialName: String,
    initialRecipient: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var recipient by remember { mutableStateOf(initialRecipient) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_edit_meter_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, recipient) }) {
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

private fun formatEur(value: Double): String = String.format(Locale.US, "%.2f", value)
private fun formatNum(value: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", value)
