package app.bevon.vattar.pdf

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.billing.InvoiceSummary
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Generates a clean, print-ready A4 PDF invoice using Android's native [PdfDocument]
 * and returns a [FileProvider] URI ready for Android's Share Sheet.
 */
object InvoicePdfGenerator {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 44f

    fun generateAndGetShareUri(
        context: Context,
        invoice: InvoiceSummary,
        header: InvoiceHeaderInfo
    ): Uri {
        val document = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1F2937")
            textSize = 11.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#374151")
            textSize = 10f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6B7280")
            textSize = 9f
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
        var y = 54f

        // Title
        canvas.drawText(context.getString(R.string.pdf_title), MARGIN, y, titlePaint)
        y += 24f

        // Dates & metadata
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val dueDate = today.plus(header.paymentTermsDays.coerceAtLeast(1), DateTimeUnit.DAY)

        canvas.drawText("${context.getString(R.string.pdf_period)}: ${invoice.period.label}", MARGIN, y, boldPaint)
        drawRightAligned(canvas, "${context.getString(R.string.pdf_issue_date)}: $today", rightX, y, bodyPaint)
        y += 15f

        val meterNames = invoice.meters.joinToString(", ") { it.name }
        canvas.drawText("${context.getString(R.string.pdf_meters)}: $meterNames", MARGIN, y, bodyPaint)
        if (header.senderName.isNotBlank() || header.senderIban.isNotBlank()) {
            drawRightAligned(canvas, "${context.getString(R.string.pdf_due_date)}: $dueDate", rightX, y, bodyPaint)
        }
        y += 15f
        canvas.drawText("${context.getString(R.string.pdf_tariff)}: ${invoice.tariffName} (${invoice.biddingZone})", MARGIN, y, mutedPaint)
        y += 18f

        // Optional sender / recipient block
        val hasHeaderInfo = header.senderName.isNotBlank() ||
            header.senderIban.isNotBlank() ||
            header.recipientName.isNotBlank()
        if (hasHeaderInfo) {
            canvas.drawLine(MARGIN, y, rightX, y, linePaint)
            y += 16f
            if (header.senderName.isNotBlank()) {
                canvas.drawText("${context.getString(R.string.pdf_from)}: ${header.senderName}", MARGIN, y, bodyPaint)
                y += 14f
            }
            if (header.senderIban.isNotBlank()) {
                canvas.drawText("${context.getString(R.string.pdf_iban)}: ${header.senderIban}", MARGIN, y, bodyPaint)
                y += 14f
            }
            if (header.recipientName.isNotBlank()) {
                canvas.drawText("${context.getString(R.string.pdf_to)}: ${header.recipientName}", MARGIN, y, bodyPaint)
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

        fun drawRow(desc: String, qty: String, amountEur: Double, paint: Paint = bodyPaint) {
            canvas.drawText(desc, MARGIN, y, paint)
            if (qty.isNotBlank()) {
                drawRightAligned(canvas, qty, qtyRightX, y, paint)
            }
            drawRightAligned(canvas, formatEur(amountEur), rightX, y, paint)
            y += 17f
        }

        // Line items
        val avgSpotCents = formatNum(invoice.weightedAvgSpotEurPerKwh * 100.0, 2)
        drawRow(
            context.getString(R.string.pdf_row_spot_energy, avgSpotCents),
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

        y += 4f
        canvas.drawLine(MARGIN, y, rightX, y, linePaint)
        y += 18f

        drawRow(context.getString(R.string.pdf_row_subtotal), "", invoice.subtotalExclVatEur, boldPaint)
        val vatPercent = formatNum(invoice.vatRate * 100.0, if ((invoice.vatRate * 100.0) % 1.0 == 0.0) 0 else 1)
        drawRow(context.getString(R.string.pdf_row_vat, vatPercent), "", invoice.vatAmountEur, bodyPaint)

        y += 4f
        canvas.drawLine(MARGIN, y, rightX, y, totalLinePaint)
        y += 20f

        val totalPaint = Paint(boldPaint).apply { textSize = 13f }
        canvas.drawText(context.getString(R.string.pdf_row_total), MARGIN, y, totalPaint)
        drawRightAligned(canvas, "${formatEur(invoice.totalInclVatEur)} €", rightX, y, totalPaint)
        y += 30f

        // Per-meter breakdown table when 2+ meters are combined
        if (invoice.perMeterBreakdown.size > 1) {
            canvas.drawText(context.getString(R.string.pdf_breakdown_title), MARGIN, y, sectionPaint)
            y += 10f
            canvas.drawLine(MARGIN, y, rightX, y, linePaint)
            y += 16f

            for (m in invoice.perMeterBreakdown) {
                val detail = "${m.meterName} (${formatNum(m.dayKwh, 1)} / ${formatNum(m.nightKwh, 1)} kWh)"
                drawRow(detail, "${formatNum(m.totalKwh, 2)} kWh", m.totalInclVatEur, bodyPaint)
            }
        }

        // Footer
        canvas.drawText(context.getString(R.string.pdf_footer), MARGIN, PAGE_HEIGHT - 32f, mutedPaint)

        document.finishPage(page)

        val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
        val slug = invoice.meters.joinToString("-") { it.name }
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(32)
            .ifBlank { "meter" }
        val file = File(dir, "vattar-${invoice.period.label}-$slug.pdf")
        FileOutputStream(file).use { out ->
            document.writeTo(out)
        }
        document.close()

        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun drawRightAligned(canvas: android.graphics.Canvas, text: String, rightX: Float, y: Float, paint: Paint) {
        val width = paint.measureText(text)
        canvas.drawText(text, rightX - width, y, paint)
    }

    private fun formatEur(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun formatNum(value: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", value)
}
