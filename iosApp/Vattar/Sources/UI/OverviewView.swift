import SwiftUI
import VattarCore

struct OverviewView: View {
    @ObservedObject var viewModel: VattarViewModel
    let onAddManualIp: () -> Void
    let onEditMeter: (MeterCardState) -> Void

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 14) {
                if viewModel.isScanning || viewModel.isLoadingData {
                    StatusProgressCard(
                        isScanning: viewModel.isScanning,
                        progress: viewModel.isScanning ? nil : viewModel.loadingProgress
                    )
                }

                if let err = viewModel.errorMessage, !err.isEmpty {
                    ErrorBannerCard(message: err)
                }

                if !viewModel.isScanning && viewModel.meters.isEmpty {
                    EmptyMetersCard(
                        onScanAgain: { viewModel.discoverAndRefresh() },
                        onAddManualIp: onAddManualIp
                    )
                } else {
                    let isMultiMeter = viewModel.meters.count > 1

                    if isMultiMeter, let combined = viewModel.combinedMonthToDate {
                        CombinedSummaryCard(
                            summary: combined,
                            liveTotalWatts: viewModel.meters.reduce(0.0) { $0 + ($1.liveStatus?.totalPowerWatts ?? 0.0) },
                            selectedCount: viewModel.selectedMeterIds.count,
                            previousMonthLabel: viewModel.previousMonthLabel,
                            buttonsEnabled: !viewModel.isLoadingPreview && !viewModel.isGeneratingPdf,
                            onSendCombined: {
                                let selected = viewModel.meters
                                    .map(\.meter)
                                    .filter { viewModel.selectedMeterIds.contains($0.id) }
                                viewModel.openPreviousMonthInvoicePreview(metersToBill: selected)
                            }
                        )
                    }

                    ForEach(viewModel.meters) { cardState in
                        MeterSummaryCard(
                            cardState: cardState,
                            isMultiMeter: isMultiMeter,
                            isSelected: viewModel.selectedMeterIds.contains(cardState.meter.id),
                            previousMonthLabel: viewModel.previousMonthLabel,
                            buttonsEnabled: !viewModel.isLoadingPreview && !viewModel.isGeneratingPdf,
                            onToggleSelection: { viewModel.toggleMeterSelection(cardState.meter.id) },
                            onEditMeter: { onEditMeter(cardState) },
                            onSendInvoice: { viewModel.openPreviousMonthInvoicePreview(metersToBill: [cardState.meter]) }
                        )
                    }
                }
            }
            .padding(16)
        }
        .background(Color(.systemGroupedBackground))
        .refreshable {
            viewModel.discoverAndRefresh()
        }
    }
}

private struct StatusProgressCard: View {
    let isScanning: Bool
    let progress: Double?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                ProgressView()
                Text(statusText)
                    .font(.subheadline)
            }
            if let progress {
                ProgressView(value: progress)
                    .progressViewStyle(.linear)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }

    private var statusText: String {
        if isScanning { return L10n.str("status_scanning") }
        if let p = progress, p > 0 {
            return "\(L10n.str("status_loading_data")) (\(Int(p * 100))%)"
        }
        return L10n.str("status_loading_data")
    }
}

private struct ErrorBannerCard: View {
    let message: String

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.red)
            Text(message)
                .font(.subheadline)
                .foregroundStyle(.primary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(Color.red.opacity(0.12), in: RoundedRectangle(cornerRadius: 14))
    }
}

private struct EmptyMetersCard: View {
    let onScanAgain: () -> Void
    let onAddManualIp: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(L10n.str("empty_no_meters_title"))
                .font(.headline)
            Text(L10n.str("empty_no_meters_body"))
                .font(.subheadline)
                .foregroundStyle(.secondary)
            HStack(spacing: 10) {
                Button(L10n.str("action_scan_again"), action: onScanAgain)
                    .buttonStyle(.borderedProminent)
                Button(L10n.str("action_add_manual_ip"), action: onAddManualIp)
                    .buttonStyle(.bordered)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(20)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }
}

private struct CombinedSummaryCard: View {
    let summary: InvoiceSummary
    let liveTotalWatts: Double
    let selectedCount: Int
    let previousMonthLabel: String
    let buttonsEnabled: Bool
    let onSendCombined: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(L10n.fmt("card_combined_total", summary.period.label))
                .font(.subheadline)
                .fontWeight(.medium)
                .foregroundStyle(.secondary)

            Text("\(Formatters.eur(summary.totalInclVatEur)) €")
                .font(.largeTitle)
                .fontWeight(.bold)

            Text("\(Formatters.num(summary.totalKwh, decimals: 1)) kWh · \(L10n.fmt("label_live_power", Formatters.num(liveTotalWatts, decimals: 0)))")
                .font(.subheadline)
                .foregroundStyle(.secondary)

            if selectedCount >= 2 {
                Button(action: onSendCombined) {
                    Label(
                        "\(L10n.plural("action_send_combined_invoice", count: selectedCount)) (\(previousMonthLabel))",
                        systemImage: "square.and.arrow.up"
                    )
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(!buttonsEnabled)
                .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .background(Color.accentColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 16))
    }
}

private struct MeterSummaryCard: View {
    let cardState: MeterCardState
    let isMultiMeter: Bool
    let isSelected: Bool
    let previousMonthLabel: String
    let buttonsEnabled: Bool
    let onToggleSelection: () -> Void
    let onEditMeter: () -> Void
    let onSendInvoice: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .center, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(cardState.meter.name)
                        .font(.headline)
                    Text(subtitleLine)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button(action: onEditMeter) {
                    Image(systemName: "pencil")
                        .padding(6)
                }
                .accessibilityLabel(L10n.str("action_edit_meter"))

                if isMultiMeter {
                    Button(action: onToggleSelection) {
                        Image(systemName: isSelected ? "checkmark.square.fill" : "square")
                            .font(.title3)
                            .foregroundStyle(isSelected ? Color.accentColor : Color.secondary)
                    }
                    .accessibilityLabel(L10n.str("label_select_to_combine"))
                }
            }

            if let summary = cardState.monthToDateSummary {
                Text(L10n.fmt("card_this_month", summary.period.label))
                    .font(.caption)
                    .foregroundStyle(.secondary)

                Text("\(Formatters.eur(summary.totalInclVatEur)) €")
                    .font(.title)
                    .fontWeight(.bold)

                let dayNight = L10n.fmt(
                    "label_day_night_kwh",
                    Formatters.num(summary.dayKwh, decimals: 1),
                    Formatters.num(summary.nightKwh, decimals: 1)
                )
                Text("\(Formatters.num(summary.totalKwh, decimals: 1)) kWh · \(dayNight)")
                    .font(.subheadline)

                HStack(spacing: 12) {
                    if let live = cardState.liveStatus {
                        Text(L10n.fmt("label_live_power", Formatters.num(live.totalPowerWatts, decimals: 0)))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    if summary.energyPricingMode == .spot {
                        Text(L10n.fmt("label_avg_spot", Formatters.num(summary.weightedAvgSpotEurPerKwh * 100.0, decimals: 2)))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                if summary.missingSpotIntervals > 0 {
                    Text(L10n.fmt("warning_missing_spot_prices", Int(summary.missingSpotIntervals)))
                        .font(.caption)
                        .foregroundStyle(.red)
                }
            } else if let err = cardState.error {
                Text(err)
                    .font(.subheadline)
                    .foregroundStyle(.red)
            }

            if isMultiMeter {
                Button(action: onSendInvoice) {
                    Label("\(L10n.str("action_send_meter_invoice")) (\(previousMonthLabel))", systemImage: "square.and.arrow.up")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .disabled(!buttonsEnabled)
                .padding(.top, 4)
            } else {
                Button(action: onSendInvoice) {
                    Label(L10n.fmt("action_send_last_month_invoice", previousMonthLabel), systemImage: "square.and.arrow.up")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(!buttonsEnabled)
                .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16))
    }

    private var subtitleLine: String {
        let shortId = String(cardState.meter.id.suffix(6))
        let isCloud = cardState.meter.adapterType == ShellyCloudAdapter.companion.ADAPTER_TYPE
        let sourceLabel = isCloud
            ? L10n.str("badge_connection_cloud")
            : "\(L10n.str("badge_connection_wifi")) · \(cardState.meter.host)"
        return "\(cardState.meter.model) · #\(shortId) · \(sourceLabel)"
    }
}
