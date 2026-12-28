import SwiftUI
import UIKit
import VattarCore

struct InvoicePreviewView: View {
    let preview: InvoicePreviewState
    let isGeneratingPdf: Bool
    let errorMessage: String?
    @Binding var shareItem: SharePdfItem?
    let onBack: () -> Void
    let onSharePdf: () -> Void

    var body: some View {
        let invoice = preview.invoice
        let header = preview.header

        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if let err = errorMessage, !err.isEmpty {
                        HStack(alignment: .top, spacing: 10) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.red)
                            Text(err)
                                .font(.subheadline)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(14)
                        .background(Color.red.opacity(0.12), in: RoundedRectangle(cornerRadius: 14))
                    }

                    if invoice.missingSpotIntervals > 0 {
                        HStack(alignment: .top, spacing: 10) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.orange)
                            Text(L10n.fmt("warning_missing_spot_prices", Int(invoice.missingSpotIntervals)))
                                .font(.subheadline)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(14)
                        .background(Color.orange.opacity(0.14), in: RoundedRectangle(cornerRadius: 14))
                    }

                    VStack(alignment: .leading, spacing: 10) {
                        Text("\(L10n.str("pdf_meters")): \(invoice.meters.map(\.name).joined(separator: ", "))")
                            .font(.headline)

                        Text("\(invoice.tariffName) (\(invoice.biddingZone))")
                            .font(.caption)
                            .foregroundStyle(.secondary)

                        if !header.recipientName.isEmpty {
                            Text("\(L10n.str("pdf_to")): \(header.recipientName)")
                                .font(.caption)
                        }

                        Divider()

                        let avgCents = Formatters.num(invoice.weightedAvgSpotEurPerKwh * 100.0, decimals: 2)
                        let energyLabel = invoice.energyPricingMode == .spot
                            ? L10n.fmt("pdf_row_spot_energy", avgCents)
                            : L10n.fmt("pdf_row_fixed_energy", avgCents)
                        PreviewLineRow(
                            label: energyLabel,
                            qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh",
                            amount: "\(Formatters.eur(invoice.spotEnergyCostEur)) €"
                        )

                        if invoice.supplierMarginCostEur > 0.0001 {
                            PreviewLineRow(
                                label: L10n.fmt("pdf_row_margin", Formatters.num(invoice.supplierMarginEurPerKwh * 100.0, decimals: 2)),
                                qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh",
                                amount: "\(Formatters.eur(invoice.supplierMarginCostEur)) €"
                            )
                        }

                        PreviewLineRow(
                            label: L10n.str("pdf_row_grid_day"),
                            qty: "\(Formatters.num(invoice.dayKwh, decimals: 2)) kWh",
                            amount: "\(Formatters.eur(invoice.gridFeeDayEur)) €"
                        )

                        PreviewLineRow(
                            label: L10n.str("pdf_row_grid_night"),
                            qty: "\(Formatters.num(invoice.nightKwh, decimals: 2)) kWh",
                            amount: "\(Formatters.eur(invoice.gridFeeNightEur)) €"
                        )

                        PreviewLineRow(
                            label: L10n.str("pdf_row_state_levies"),
                            qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh",
                            amount: "\(Formatters.eur(invoice.stateLeviesEur)) €"
                        )

                        ForEach(Array(invoice.fixedFees.enumerated()), id: \.offset) { _, fixed in
                            PreviewLineRow(
                                label: fixed.label,
                                qty: "1",
                                amount: "\(Formatters.eur(fixed.amountExclVatEur)) €"
                            )
                        }

                        if invoice.adValoremTaxEur > 0.0001 {
                            PreviewLineRow(
                                label: L10n.str("pdf_row_ad_valorem"),
                                qty: "",
                                amount: "\(Formatters.eur(invoice.adValoremTaxEur)) €"
                            )
                        }

                        Divider()

                        PreviewLineRow(
                            label: L10n.str("pdf_row_subtotal"),
                            qty: "",
                            amount: "\(Formatters.eur(invoice.subtotalExclVatEur)) €",
                            bold: true
                        )

                        let vatPctVal = invoice.vatRate * 100.0
                        let vatPct = Formatters.num(vatPctVal, decimals: vatPctVal.truncatingRemainder(dividingBy: 1.0) == 0 ? 0 : 1)
                        PreviewLineRow(
                            label: L10n.fmt("pdf_row_vat", vatPct),
                            qty: "",
                            amount: "\(Formatters.eur(invoice.vatAmountEur)) €"
                        )

                        Divider()

                        HStack {
                            Text(L10n.str("pdf_row_total"))
                                .font(.headline)
                            Spacer()
                            Text("\(Formatters.eur(invoice.totalInclVatEur)) €")
                                .font(.title2)
                                .fontWeight(.bold)
                                .foregroundStyle(Color.accentColor)
                        }
                    }
                    .padding(18)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16))

                    if invoice.perMeterBreakdown.count > 1 {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(L10n.str("pdf_breakdown_title"))
                                .font(.subheadline)
                                .fontWeight(.bold)
                            ForEach(invoice.perMeterBreakdown, id: \.meterId) { m in
                                PreviewLineRow(
                                    label: m.meterName,
                                    qty: "\(Formatters.num(m.totalKwh, decimals: 2)) kWh",
                                    amount: "\(Formatters.eur(m.totalInclVatEur)) €"
                                )
                            }
                        }
                        .padding(16)
                        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16))
                    }

                    Button(action: onSharePdf) {
                        Label(L10n.str("share_invoice_chooser"), systemImage: "square.and.arrow.up")
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 4)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(isGeneratingPdf)
                }
                .padding(16)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("\(L10n.str("pdf_title")) (\(invoice.period.label))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button(L10n.str("action_close"), action: onBack)
                }
            }
            .sheet(item: $shareItem) { item in
                ActivityViewController(activityItems: [item.url], subject: item.subject)
            }
        }
    }
}

private struct PreviewLineRow: View {
    let label: String
    let qty: String
    let amount: String
    var bold: Bool = false

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            VStack(alignment: .leading, spacing: 2) {
                Text(label)
                    .font(.subheadline)
                    .fontWeight(bold ? .bold : .regular)
                if !qty.isEmpty {
                    Text(qty)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 8)
            Text(amount)
                .font(.subheadline)
                .fontWeight(bold ? .bold : .regular)
        }
    }
}

private struct ActivityViewController: UIViewControllerRepresentable {
    let activityItems: [Any]
    let subject: String

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let vc = UIActivityViewController(activityItems: activityItems, applicationActivities: nil)
        vc.setValue(subject, forKey: "subject")
        return vc
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
