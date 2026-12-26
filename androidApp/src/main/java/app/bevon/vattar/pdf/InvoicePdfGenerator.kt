package app.bevon.vattar.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.EnergyPricingMode
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.billing.InvoiceSummary
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.util.Locale

/**
 * Generates a clean, multi-page A4 PDF invoice using Android's native [PdfDocument]
 * and returns a [FileProvider] URI ready for Android's Share Sheet.
 */
object InvoicePdfGenerator {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 44f
    private const val FOOTER_Y = PAGE_HEIGHT - 32f
    private const val CONTENT_BOTTOM_Y = PAGE_HEIGHT - 64f
    private const val MAX_CACHE_AGE_MS = 24L * 60L * 60L * 1000L

    fun purgeOldCachedPdfs(context: Context) {
        val dir = File(context.cacheDir, "invoices")
        if (!dir.exists()) return
        val cutoff = System.currentTimeMillis() - MAX_CACHE_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    fun generateAndGetShareUri(
        context: Context,
        invoice: InvoiceSummary,
        header: InvoiceHeaderInfo
    ): Uri {
        purgeOldCachedPdfs(context)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val sectionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1F2937")
            textSize = 11.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#374151")
            textSize = 10f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val mutedPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6B7280")
            textSize = 9f
        }
        val warnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B45309")
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val linePaint = Paint().apply {
            color = Color.parseColor("#D1D5DB")
            strokeWidth = 0.8f
        }
        val totalLinePaint = Paint().apply {
            color = Color.parseColor("#111827")
            strokeWidth = 1.4f
        }

        val rightX = PAGE_WIDTH - MARGIN
        val qtyRightX = PAGE_WIDTH - 150f
        val maxDescWidth = (qtyRightX - 75f) - MARGIN
        val fullContentWidth = rightX - MARGIN

        val document = PdfDocument()
        try {
            var pageNum = 1
            var page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNum).create())
            var canvas = page.canvas
            var y = 54f

            fun drawFooter(c: Canvas, currentPage: Int) {
                val footer = context.getString(R.string.pdf_footer)
                c.drawText(ellipsize(footer, mutedPaint, fullContentWidth - 40f), MARGIN, FOOTER_Y, mutedPaint)
                drawRightAligned(c, "#$currentPage", rightX, FOOTER_Y, mutedPaint)
            }

            fun ensureSpace(neededHeight: Float) {
                if (y + neededHeight > CONTENT_BOTTOM_Y) {
                    drawFooter(canvas, pageNum)
                    document.finishPage(page)
                    pageNum++
                    page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNum).create())
                    canvas = page.canvas
                    y = 54f
                }
            }

            fun drawRow(desc: String, qty: String, amountEur: Double, paint: TextPaint = bodyPaint) {
                ensureSpace(20f)
                val safeDesc = ellipsize(desc, paint, maxDescWidth)
                canvas.drawText(safeDesc, MARGIN, y, paint)
                if (qty.isNotBlank()) {
                    drawRightAligned(canvas, qty, qtyRightX, y, paint)
                }
                drawRightAligned(canvas, formatEur(amountEur), rightX, y, paint)
                y += 17f
            }

            // Title
            canvas.drawText(context.getString(R.string.pdf_title), MARGIN, y, titlePaint)
            y += 24f

            // Dates computed in bidding zone timezone
            val zoneTz = TimeZone.of(EuropeanBiddingZones.findByCode(invoice.biddingZone).timezone)
            val today = Clock.System.now().toLocalDateTime(zoneTz).date
            val dueDate = today.plus(header.paymentTermsDays.coerceAtLeast(1), DateTimeUnit.DAY)

            canvas.drawText("${context.getString(R.string.pdf_period)}: ${invoice.period.label}", MARGIN, y, boldPaint)
            drawRightAligned(canvas, "${context.getString(R.string.pdf_issue_date)}: $today", rightX, y, bodyPaint)
            y += 15f

            val hasDueDate = header.senderName.isNotBlank() || header.senderIban.isNotBlank() || header.recipientName.isNotBlank()
            val dueText = if (hasDueDate) "${context.getString(R.string.pdf_due_date)}: $dueDate" else ""
            val dueReserve = if (dueText.isNotEmpty()) {
                drawRightAligned(canvas, dueText, rightX, y, bodyPaint)
                bodyPaint.measureText(dueText) + 12f
            } else {
                0f
            }
            val tariffLine = sanitizePdfText("${context.getString(R.string.pdf_tariff)}: ${invoice.tariffName} (${invoice.biddingZone})")
            canvas.drawText(ellipsize(tariffLine, mutedPaint, fullContentWidth - dueReserve), MARGIN, y, mutedPaint)
            y += 15f

            // Meters on its own dedicated line so it never collides with Due Date
            val meterNames = invoice.meters.joinToString(", ") { sanitizePdfText(it.name) }
            val metersLine = "${context.getString(R.string.pdf_meters)}: $meterNames"
            canvas.drawText(ellipsize(metersLine, bodyPaint, fullContentWidth), MARGIN, y, bodyPaint)
            y += 18f

            if (invoice.missingSpotIntervals > 0) {
                val warnText = context.getString(R.string.warning_missing_spot_prices, invoice.missingSpotIntervals)
                canvas.drawText(ellipsize(warnText, warnPaint, fullContentWidth), MARGIN, y, warnPaint)
                y += 16f
            }

            // Optional sender / recipient block
            val hasHeaderInfo = header.senderName.isNotBlank() ||
                header.senderIban.isNotBlank() ||
                header.recipientName.isNotBlank()
            if (hasHeaderInfo) {
                canvas.drawLine(MARGIN, y, rightX, y, linePaint)
                y += 16f
                if (header.senderName.isNotBlank()) {
                    canvas.drawText(ellipsize("${context.getString(R.string.pdf_from)}: ${header.senderName}", bodyPaint, fullContentWidth), MARGIN, y, bodyPaint)
                    y += 14f
                }
                if (header.senderIban.isNotBlank()) {
                    canvas.drawText(ellipsize("${context.getString(R.string.pdf_iban)}: ${header.senderIban}", bodyPaint, fullContentWidth), MARGIN, y, bodyPaint)
                    y += 14f
                }
                if (header.recipientName.isNotBlank()) {
                    canvas.drawText(ellipsize("${context.getString(R.string.pdf_to)}: ${header.recipientName}", bodyPaint, fullContentWidth), MARGIN, y, bodyPaint)
                    y += 14f
                }
                y += 6f
            }

            // Table header
            canvas.drawLine(MARGIN, y, rightX, y, totalLinePaint)
            y += 16f
            canvas.drawText(context.getString(R.string.pdf_col_description), MARGIN, y, sectionPaint)
            drawRightAligned(canvas, context.getString(R.string.pdf_col_quantity), qtyRightX, y, sectionPaint)
            drawRightAligned(canvas, context.getString(R.string.pdf_col_amount), rightX, y, sectionPaint)
            y += 8f
            canvas.drawLine(MARGIN, y, rightX, y, linePaint)
            y += 18f

            val avgEnergyCents = formatNum(invoice.weightedAvgSpotEurPerKwh * 100.0, 2)
            val energyRowLabel = if (invoice.energyPricingMode == EnergyPricingMode.SPOT) {
                context.getString(R.string.pdf_row_spot_energy, avgEnergyCents)
            } else {
                context.getString(R.string.pdf_row_fixed_energy, avgEnergyCents)
            }
            drawRow(
                energyRowLabel,
                "${formatNum(invoice.totalKwh, 2)} kWh",
                invoice.spotEnergyCostEur
            )

            if (invoice.supplierMarginCostEur > 0.0001) {
                val marginCents = formatNum(invoice.supplierMarginEurPerKwh * 100.0, 2)
                drawRow(
                    context.getString(R.string.pdf_row_margin, marginCents),
                    "${formatNum(invoice.totalKwh, 2)} kWh",
                    invoice.supplierMarginCostEur
                )
            }

            drawRow(
                context.getString(R.string.pdf_row_grid_day),
                "${formatNum(invoice.dayKwh, 2)} kWh",
                invoice.gridFeeDayEur
            )
            drawRow(
                context.getString(R.string.pdf_row_grid_night),
                "${formatNum(invoice.nightKwh, 2)} kWh",
                invoice.gridFeeNightEur
            )
            drawRow(
                context.getString(R.string.pdf_row_state_levies),
                "${formatNum(invoice.totalKwh, 2)} kWh",
                invoice.stateLeviesEur
            )

            for (fixed in invoice.fixedFees) {
                drawRow(fixed.label, "1", fixed.amountExclVatEur)
            }

            if (invoice.adValoremTaxEur > 0.0001) {
                drawRow(context.getString(R.string.pdf_row_ad_valorem), "", invoice.adValoremTaxEur)
            }

            ensureSpace(86f)
            y += 4f
            canvas.drawLine(MARGIN, y, rightX, y, linePaint)
            y += 18f

            drawRow(context.getString(R.string.pdf_row_subtotal), "", invoice.subtotalExclVatEur, boldPaint)
            val vatPercent = formatNum(invoice.vatRate * 100.0, if ((invoice.vatRate * 100.0) % 1.0 == 0.0) 0 else 1)
            drawRow(context.getString(R.string.pdf_row_vat, vatPercent), "", invoice.vatAmountEur, bodyPaint)

            y += 4f
            canvas.drawLine(MARGIN, y, rightX, y, totalLinePaint)
            y += 20f

            val totalPaint = TextPaint(boldPaint).apply { textSize = 13f }
            canvas.drawText(context.getString(R.string.pdf_row_total), MARGIN, y, totalPaint)
            drawRightAligned(canvas, "${formatEur(invoice.totalInclVatEur)} €", rightX, y, totalPaint)
            y += 30f

            // Per-meter breakdown table with full pagination support
            if (invoice.perMeterBreakdown.size > 1) {
                ensureSpace(46f)
                canvas.drawText(context.getString(R.string.pdf_breakdown_title), MARGIN, y, sectionPaint)
                y += 10f
                canvas.drawLine(MARGIN, y, rightX, y, linePaint)
                y += 16f

                for (m in invoice.perMeterBreakdown) {
                    val split = context.getString(
                        R.string.label_day_night_kwh,
                        formatNum(m.dayKwh, 1),
                        formatNum(m.nightKwh, 1)
                    )
                    drawRow("${sanitizePdfText(m.meterName)} ($split)", "${formatNum(m.totalKwh, 2)} kWh", m.totalInclVatEur, bodyPaint)
                }
            }

            drawFooter(canvas, pageNum)
            document.finishPage(page)

            val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
            val meterHash = invoice.meters.joinToString("-") { it.id }.hashCode().toUInt().toString(16)
            val periodSlug = invoice.period.label
                .replace(Regex("[^0-9A-Za-z_-]+"), "-")
                .trim('-')
                .take(24)
                .ifBlank { "period" }
            val slug = invoice.meters.joinToString("-") { it.name }
                .lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{Nd}]+"), "-")
                .trim('-')
                .take(24)
                .ifBlank { "meter" }
            val ts = System.currentTimeMillis()
            val file = File(dir, "vattar-$periodSlug-$slug-$meterHash-$ts.pdf")
            FileOutputStream(file).use { out ->
                document.writeTo(out)
            }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } finally {
            document.close()
        }
    }

    private fun sanitizePdfText(input: String): String =
        input.filterNot { ch ->
            ch.isISOControl() ||
                ch == '\u200E' || ch == '\u200F' || ch == '\u061C' ||
                ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
        }.trim()

    private fun ellipsize(text: String, paint: TextPaint, maxWidth: Float): String =
        TextUtils.ellipsize(text, paint, maxWidth.coerceAtLeast(40f), TextUtils.TruncateAt.END).toString()

    private fun drawRightAligned(canvas: Canvas, text: String, rightX: Float, y: Float, paint: Paint) {
        val width = paint.measureText(text)
        canvas.drawText(text, rightX - width, y, paint)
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
}
