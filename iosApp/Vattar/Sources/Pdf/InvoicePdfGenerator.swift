import Foundation
import UIKit
import VattarCore

/// Generates a clean, multi-page A4 PDF invoice using Apple's native `UIGraphicsPDFRenderer`
/// and writes it to `Caches/invoices/` (excluded from iCloud backups) ready for the iOS Share Sheet.
enum InvoicePdfGenerator {
    private static let pageWidth: CGFloat = 595
    private static let pageHeight: CGFloat = 842
    private static let margin: CGFloat = 44
    private static let footerY: CGFloat = pageHeight - 36
    private static let contentBottomY: CGFloat = pageHeight - 64
    private static let maxCacheAgeSeconds: TimeInterval = 24 * 60 * 60

    static func purgeOldCachedPdfs() {
        let dir = invoicesDirectory()
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.contentModificationDateKey]) else {
            return
        }
        let cutoff = Date().addingTimeInterval(-maxCacheAgeSeconds)
        for url in files {
            if let values = try? url.resourceValues(forKeys: [.contentModificationDateKey]),
               let modDate = values.contentModificationDate,
               modDate < cutoff {
                try? fm.removeItem(at: url)
            }
        }
    }

    static func generatePdfUrl(
        invoice: InvoiceSummary,
        header: InvoiceHeaderInfo,
        bridge: VattarCoreBridge
    ) throws -> URL {
        purgeOldCachedPdfs()

        let titleAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 20, weight: .bold),
            .foregroundColor: UIColor(hex: 0x111827)
        ]
        let sectionAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 11.5, weight: .bold),
            .foregroundColor: UIColor(hex: 0x1F2937)
        ]
        let bodyAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 10, weight: .regular),
            .foregroundColor: UIColor(hex: 0x374151)
        ]
        let boldAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 10.5, weight: .bold),
            .foregroundColor: UIColor(hex: 0x111827)
        ]
        let totalAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 13, weight: .bold),
            .foregroundColor: UIColor(hex: 0x111827)
        ]
        let mutedAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 9, weight: .regular),
            .foregroundColor: UIColor(hex: 0x6B7280)
        ]
        let warnAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 9.5, weight: .bold),
            .foregroundColor: UIColor(hex: 0xB45309)
        ]

        let lineColor = UIColor(hex: 0xD1D5DB)
        let totalLineColor = UIColor(hex: 0x111827)

        let rightX = pageWidth - margin
        let qtyRightX = pageWidth - 150
        let maxDescWidth = (qtyRightX - 75) - margin
        let fullContentWidth = rightX - margin

        let bounds = CGRect(x: 0, y: 0, width: pageWidth, height: pageHeight)
        let renderer = UIGraphicsPDFRenderer(bounds: bounds)

        let pdfData = renderer.pdfData { ctx in
            var pageNum = 1
            var y: CGFloat = 40

            func drawLine(at lineY: CGFloat, color: UIColor, width: CGFloat) {
                let cg = ctx.cgContext
                cg.saveGState()
                cg.setStrokeColor(color.cgColor)
                cg.setLineWidth(width)
                cg.move(to: CGPoint(x: margin, y: lineY))
                cg.addLine(to: CGPoint(x: rightX, y: lineY))
                cg.strokePath()
                cg.restoreGState()
            }

            func drawText(_ text: String, x: CGFloat, y: CGFloat, maxWidth: CGFloat, attrs: [NSAttributedString.Key: Any]) {
                let paragraph = NSMutableParagraphStyle()
                paragraph.lineBreakMode = .byTruncatingTail
                var merged = attrs
                merged[.paragraphStyle] = paragraph
                let rect = CGRect(x: x, y: y, width: max(40, maxWidth), height: 26)
                NSString(string: text).draw(in: rect, withAttributes: merged)
            }

            func drawRightAligned(_ text: String, rightX: CGFloat, y: CGFloat, attrs: [NSAttributedString.Key: Any]) {
                let size = NSString(string: text).size(withAttributes: attrs)
                NSString(string: text).draw(at: CGPoint(x: rightX - size.width, y: y), withAttributes: attrs)
            }

            func drawFooter(currentPage: Int) {
                drawText(L10n.str("pdf_footer"), x: margin, y: footerY, maxWidth: fullContentWidth - 40, attrs: mutedAttrs)
                drawRightAligned("#\(currentPage)", rightX: rightX, y: footerY, attrs: mutedAttrs)
            }

            func beginNewPage() {
                ctx.beginPage()
                y = 40
            }

            func ensureSpace(_ needed: CGFloat) {
                if y + needed > contentBottomY {
                    drawFooter(currentPage: pageNum)
                    pageNum += 1
                    beginNewPage()
                }
            }

            func drawRow(desc: String, qty: String, amountEur: Double, attrs: [NSAttributedString.Key: Any] = bodyAttrs) {
                ensureSpace(20)
                drawText(desc, x: margin, y: y, maxWidth: maxDescWidth, attrs: attrs)
                if !qty.isEmpty {
                    drawRightAligned(qty, rightX: qtyRightX, y: y, attrs: attrs)
                }
                drawRightAligned(Formatters.eur(amountEur), rightX: rightX, y: y, attrs: attrs)
                y += 17
            }

            beginNewPage()

            // Title
            drawText(L10n.str("pdf_title"), x: margin, y: y, maxWidth: fullContentWidth, attrs: titleAttrs)
            y += 28

            // Dates computed in bidding zone timezone
            let dates = bridge.invoiceDates(biddingZone: invoice.biddingZone, paymentTermsDays: header.paymentTermsDays)

            drawText("\(L10n.str("pdf_period")): \(invoice.period.label)", x: margin, y: y, maxWidth: fullContentWidth - 150, attrs: boldAttrs)
            drawRightAligned("\(L10n.str("pdf_issue_date")): \(dates.issueDate)", rightX: rightX, y: y, attrs: bodyAttrs)
            y += 16

            let hasHeaderInfo = !header.senderName.isEmpty || !header.senderIban.isEmpty || !header.recipientName.isEmpty
            var dueReserve: CGFloat = 0
            if hasHeaderInfo {
                let dueText = "\(L10n.str("pdf_due_date")): \(dates.dueDate)"
                drawRightAligned(dueText, rightX: rightX, y: y, attrs: bodyAttrs)
                dueReserve = NSString(string: dueText).size(withAttributes: bodyAttrs).width + 12
            }
            let tariffLine = Formatters.sanitizeText("\(L10n.str("pdf_tariff")): \(invoice.tariffName) (\(invoice.biddingZone))", maxLength: 200)
            drawText(tariffLine, x: margin, y: y, maxWidth: fullContentWidth - dueReserve, attrs: mutedAttrs)
            y += 16

            let meterNames = invoice.meters.map { Formatters.sanitizeText($0.name) }.joined(separator: ", ")
            drawText("\(L10n.str("pdf_meters")): \(meterNames)", x: margin, y: y, maxWidth: fullContentWidth, attrs: bodyAttrs)
            y += 18

            if invoice.missingSpotIntervals > 0 {
                let warnText = L10n.fmt("warning_missing_spot_prices", Int(invoice.missingSpotIntervals))
                drawText(warnText, x: margin, y: y, maxWidth: fullContentWidth, attrs: warnAttrs)
                y += 16
            }

            if hasHeaderInfo {
                drawLine(at: y, color: lineColor, width: 0.8)
                y += 10
                if !header.senderName.isEmpty {
                    drawText("\(L10n.str("pdf_from")): \(header.senderName)", x: margin, y: y, maxWidth: fullContentWidth, attrs: bodyAttrs)
                    y += 14
                }
                if !header.senderIban.isEmpty {
                    drawText("\(L10n.str("pdf_iban")): \(header.senderIban)", x: margin, y: y, maxWidth: fullContentWidth, attrs: bodyAttrs)
                    y += 14
                }
                if !header.recipientName.isEmpty {
                    drawText("\(L10n.str("pdf_to")): \(header.recipientName)", x: margin, y: y, maxWidth: fullContentWidth, attrs: bodyAttrs)
                    y += 14
                }
                y += 6
            }

            // Table header
            drawLine(at: y, color: totalLineColor, width: 1.4)
            y += 8
            drawText(L10n.str("pdf_col_description"), x: margin, y: y, maxWidth: maxDescWidth, attrs: sectionAttrs)
            drawRightAligned(L10n.str("pdf_col_quantity"), rightX: qtyRightX, y: y, attrs: sectionAttrs)
            drawRightAligned(L10n.str("pdf_col_amount"), rightX: rightX, y: y, attrs: sectionAttrs)
            y += 16
            drawLine(at: y, color: lineColor, width: 0.8)
            y += 10

            let avgEnergyCents = Formatters.num(invoice.weightedAvgSpotEurPerKwh * 100.0, decimals: 2)
            let energyRowLabel = invoice.energyPricingMode == .spot
                ? L10n.fmt("pdf_row_spot_energy", avgEnergyCents)
                : L10n.fmt("pdf_row_fixed_energy", avgEnergyCents)
            drawRow(desc: energyRowLabel, qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh", amountEur: invoice.spotEnergyCostEur)

            if invoice.supplierMarginCostEur > 0.0001 {
                let marginCents = Formatters.num(invoice.supplierMarginEurPerKwh * 100.0, decimals: 2)
                drawRow(
                    desc: L10n.fmt("pdf_row_margin", marginCents),
                    qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh",
                    amountEur: invoice.supplierMarginCostEur
                )
            }

            drawRow(desc: L10n.str("pdf_row_grid_day"), qty: "\(Formatters.num(invoice.dayKwh, decimals: 2)) kWh", amountEur: invoice.gridFeeDayEur)
            drawRow(desc: L10n.str("pdf_row_grid_night"), qty: "\(Formatters.num(invoice.nightKwh, decimals: 2)) kWh", amountEur: invoice.gridFeeNightEur)
            drawRow(desc: L10n.str("pdf_row_state_levies"), qty: "\(Formatters.num(invoice.totalKwh, decimals: 2)) kWh", amountEur: invoice.stateLeviesEur)

            for fixed in invoice.fixedFees {
                drawRow(desc: fixed.label, qty: "1", amountEur: fixed.amountExclVatEur)
            }

            if invoice.adValoremTaxEur > 0.0001 {
                drawRow(desc: L10n.str("pdf_row_ad_valorem"), qty: "", amountEur: invoice.adValoremTaxEur)
            }

            ensureSpace(86)
            y += 4
            drawLine(at: y, color: lineColor, width: 0.8)
            y += 10

            drawRow(desc: L10n.str("pdf_row_subtotal"), qty: "", amountEur: invoice.subtotalExclVatEur, attrs: boldAttrs)
            let vatPctValue = invoice.vatRate * 100.0
            let vatPct = Formatters.num(vatPctValue, decimals: vatPctValue.truncatingRemainder(dividingBy: 1.0) == 0 ? 0 : 1)
            drawRow(desc: L10n.fmt("pdf_row_vat", vatPct), qty: "", amountEur: invoice.vatAmountEur, attrs: bodyAttrs)

            y += 4
            drawLine(at: y, color: totalLineColor, width: 1.4)
            y += 10

            drawText(L10n.str("pdf_row_total"), x: margin, y: y, maxWidth: maxDescWidth, attrs: totalAttrs)
            drawRightAligned("\(Formatters.eur(invoice.totalInclVatEur)) €", rightX: rightX, y: y, attrs: totalAttrs)
            y += 30

            // Per-meter breakdown with full pagination support
            if invoice.perMeterBreakdown.count > 1 {
                ensureSpace(46)
                drawText(L10n.str("pdf_breakdown_title"), x: margin, y: y, maxWidth: fullContentWidth, attrs: sectionAttrs)
                y += 16
                drawLine(at: y, color: lineColor, width: 0.8)
                y += 10

                for m in invoice.perMeterBreakdown {
                    let split = L10n.fmt(
                        "label_day_night_kwh",
                        Formatters.num(m.dayKwh, decimals: 1),
                        Formatters.num(m.nightKwh, decimals: 1)
                    )
                    drawRow(
                        desc: "\(Formatters.sanitizeText(m.meterName)) (\(split))",
                        qty: "\(Formatters.num(m.totalKwh, decimals: 2)) kWh",
                        amountEur: m.totalInclVatEur,
                        attrs: bodyAttrs
                    )
                }
            }

            drawFooter(currentPage: pageNum)
        }

        let dir = invoicesDirectory()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var dirUrl = dir
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? dirUrl.setResourceValues(rv)

        let periodSlug = sanitizeSlug(invoice.period.label, fallback: "period")
        let nameSlug = sanitizeSlug(invoice.meters.map(\.name).joined(separator: "-").lowercased(), fallback: "meter")
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        let fileUrl = dir.appendingPathComponent("vattar-\(periodSlug)-\(nameSlug)-\(ts).pdf")
        try pdfData.write(to: fileUrl, options: .atomic)
        return fileUrl
    }

    private static func invoicesDirectory() -> URL {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return caches.appendingPathComponent("invoices", isDirectory: true)
    }

    private static func sanitizeSlug(_ input: String, fallback: String) -> String {
        let allowed = CharacterSet.alphanumerics
        let mapped = input.unicodeScalars.map { allowed.contains($0) ? Character($0) : "-" }
        let collapsed = String(mapped)
            .replacingOccurrences(of: "-+", with: "-", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        let trimmed = String(collapsed.prefix(24))
        return trimmed.isEmpty ? fallback : trimmed
    }
}

private extension UIColor {
    convenience init(hex: UInt32) {
        self.init(
            red: CGFloat((hex >> 16) & 0xFF) / 255.0,
            green: CGFloat((hex >> 8) & 0xFF) / 255.0,
            blue: CGFloat(hex & 0xFF) / 255.0,
            alpha: 1.0
        )
    }
}
