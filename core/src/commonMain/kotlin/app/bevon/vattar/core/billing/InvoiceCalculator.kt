package app.bevon.vattar.core.billing

import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import app.bevon.vattar.core.pricing.EuropeanPublicHolidays
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.GridTariffEngine
import app.bevon.vattar.core.pricing.GridTariffPreset
import app.bevon.vattar.core.pricing.SpotPricePoint
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/**
 * Optional fixed monthly fee line item (net EUR, excluding VAT).
 */
@Serializable
data class FixedFeeItem(
    val label: String,
    val amountExclVatEur: Double
)

/**
 * Optional invoice header/party details for PDF generation.
 */
@Serializable
data class InvoiceHeaderInfo(
    val senderName: String = "",
    val senderIban: String = "",
    val recipientName: String = "",
    val paymentTermsDays: Int = 14,
    val note: String = ""
)

/**
 * User-configurable billing parameters.
 */
@Serializable
data class BillingConfig(
    val biddingZone: String = "EE",
    val tariffPresetId: String? = null,
    val customDayGridFeeCents: Double? = null,
    val customNightGridFeeCents: Double? = null,
    val supplierMarginEurPerKwh: Double = 0.0,
    val fixedMonthlyFees: List<FixedFeeItem> = emptyList(),
    val customExciseEurPerKwh: Double? = null,
    val customVatRate: Double? = null
)

/**
 * Time window for a billing summary or monthly invoice.
 */
@Serializable
data class BillingPeriod(
    val label: String,
    val startEpochSeconds: Long,
    val endEpochSeconds: Long,
    val isPartialMonth: Boolean
) {
    companion object {
        /**
         * Returns `[1st of current month 00:00 local, now)` in [timeZone].
         */
        fun currentMonthToDate(
            now: Instant = Clock.System.now(),
            timeZone: TimeZone
        ): BillingPeriod {
            val localNow = now.toLocalDateTime(timeZone)
            val startOfMonth = LocalDate(localNow.year, localNow.monthNumber, 1).atStartOfDayIn(timeZone)
            val label = "${localNow.year}-${localNow.monthNumber.toString().padStart(2, '0')}"
            return BillingPeriod(
                label = label,
                startEpochSeconds = startOfMonth.epochSeconds,
                endEpochSeconds = now.epochSeconds,
                isPartialMonth = true
            )
        }

        /**
         * Returns `[1st of previous month 00:00 local, 1st of current month 00:00 local)` in [timeZone].
         */
        fun previousCalendarMonth(
            now: Instant = Clock.System.now(),
            timeZone: TimeZone
        ): BillingPeriod {
            val localNow = now.toLocalDateTime(timeZone)
            val firstOfThisMonth = LocalDate(localNow.year, localNow.monthNumber, 1)
            val firstOfPrevMonth = firstOfThisMonth.minus(1, DateTimeUnit.MONTH)
            val label = "${firstOfPrevMonth.year}-${firstOfPrevMonth.monthNumber.toString().padStart(2, '0')}"
            return BillingPeriod(
                label = label,
                startEpochSeconds = firstOfPrevMonth.atStartOfDayIn(timeZone).epochSeconds,
                endEpochSeconds = firstOfThisMonth.atStartOfDayIn(timeZone).epochSeconds,
                isPartialMonth = false
            )
        }
    }
}

/**
 * Per-meter breakdown included in combined multi-meter invoices.
 */
@Serializable
data class MeterCostBreakdown(
    val meterId: String,
    val meterName: String,
    val totalKwh: Double,
    val dayKwh: Double,
    val nightKwh: Double,
    val spotEnergyCostEur: Double,
    val supplierMarginCostEur: Double,
    val gridFeeDayEur: Double,
    val gridFeeNightEur: Double,
    val stateLeviesEur: Double,
    val subtotalExclVatEur: Double,
    val totalInclVatEur: Double
)

/**
 * Complete transparent electricity invoice summary (supports 1 meter or N combined meters).
 */
@Serializable
data class InvoiceSummary(
    val period: BillingPeriod,
    val biddingZone: String,
    val tariffName: String,
    val meters: List<DiscoveredMeter>,
    val totalKwh: Double,
    val dayKwh: Double,
    val nightKwh: Double,
    val weightedAvgSpotEurPerKwh: Double,
    val spotEnergyCostEur: Double,
    val supplierMarginEurPerKwh: Double,
    val supplierMarginCostEur: Double,
    val gridFeeDayEur: Double,
    val gridFeeNightEur: Double,
    val gridFeeTotalEur: Double,
    val stateLeviesEur: Double,
    val fixedFees: List<FixedFeeItem>,
    val fixedFeesTotalEur: Double,
    val adValoremTaxEur: Double,
    val subtotalExclVatEur: Double,
    val vatRate: Double,
    val vatAmountEur: Double,
    val totalInclVatEur: Double,
    val perMeterBreakdown: List<MeterCostBreakdown>,
    val missingSpotIntervals: Int = 0
)

/**
 * Interval-by-interval electricity billing calculator.
 * Combines 15-minute (or 1-hour) meter readings with historical spot prices,
 * time-of-use grid tariffs (including weekends & European public holidays),
 * state levies, optional fixed monthly fees, and VAT.
 */
object InvoiceCalculator {

    fun calculate(
        period: BillingPeriod,
        meterSeries: List<MeterReadingSeries>,
        spotPrices: List<SpotPricePoint>,
        config: BillingConfig,
        tariffCatalog: GridTariffCatalog
    ): InvoiceSummary {
        val zoneInfo = EuropeanBiddingZones.findByCode(config.biddingZone)
        val timeZone = TimeZone.of(zoneInfo.timezone)
        val basePreset = tariffCatalog.findPreset(zoneInfo.code, config.tariffPresetId)
            ?: GridTariffPreset(
                id = "${zoneInfo.code}_CUSTOM",
                name = "${zoneInfo.displayName} Grid",
                dayFeeCents = 0.0,
                nightFeeCents = 0.0
            )

        val effectivePreset = basePreset.copy(
            dayFeeCents = config.customDayGridFeeCents ?: basePreset.dayFeeCents,
            nightFeeCents = config.customNightGridFeeCents ?: basePreset.nightFeeCents
        )

        val spotLookup = SpotPriceLookup(spotPrices)
        val periodReferenceDate = Instant.fromEpochSeconds(period.startEpochSeconds)
            .toLocalDateTime(timeZone).date
        val vatRate = config.customVatRate ?: tariffCatalog.resolveVatRate(zoneInfo.code, periodReferenceDate)
        val adValoremRate = tariffCatalog.resolveAdValoremTaxRate(zoneInfo.code)

        var missingSpotCount = 0
        val breakdowns = meterSeries.map { series ->
            var dayKwh = 0.0
            var nightKwh = 0.0
            var spotCost = 0.0
            var marginCost = 0.0
            var gridDayCost = 0.0
            var gridNightCost = 0.0
            var leviesCost = 0.0

            // Cache holiday & DST lookups per calendar date for speed
            val dateMetaCache = HashMap<LocalDate, DateMeta>()

            for (interval in series.intervals) {
                if (interval.startEpochSeconds < period.startEpochSeconds ||
                    interval.startEpochSeconds >= period.endEpochSeconds
                ) continue

                val kwh = interval.activeEnergyKwh
                if (kwh <= 0.0) continue

                val spotEurPerKwh = spotLookup.priceAt(interval.startEpochSeconds)
                if (spotEurPerKwh == null) {
                    missingSpotCount++
                }
                val effectiveSpot = spotEurPerKwh ?: 0.0

                val localDt: LocalDateTime = Instant.fromEpochSeconds(interval.startEpochSeconds)
                    .toLocalDateTime(timeZone)
                val date = localDt.date
                val meta = dateMetaCache.getOrPut(date) {
                    DateMeta(
                        isWeekend = GridTariffEngine.isWeekend(date),
                        isPublicHoliday = EuropeanPublicHolidays.isPublicHoliday(date, zoneInfo.countryCode),
                        isDst = GridTariffEngine.isDateInDst(date, timeZone),
                        exciseEurPerKwh = config.customExciseEurPerKwh
                            ?: tariffCatalog.resolveExciseEurPerKwh(zoneInfo.code, date)
                    )
                }

                val isNight = GridTariffEngine.isNightPeriod(
                    preset = effectivePreset,
                    localHour = localDt.hour,
                    isWeekend = meta.isWeekend,
                    isPublicHoliday = meta.isPublicHoliday
                )
                val gridFeeEurPerKwh = GridTariffEngine.computeHourlyGridFeeCents(
                    preset = effectivePreset,
                    date = date,
                    localHour = localDt.hour,
                    isWeekend = meta.isWeekend,
                    isPublicHoliday = meta.isPublicHoliday,
                    isDst = meta.isDst
                ) / 100.0

                if (isNight) {
                    nightKwh += kwh
                    gridNightCost += kwh * gridFeeEurPerKwh
                } else {
                    dayKwh += kwh
                    gridDayCost += kwh * gridFeeEurPerKwh
                }

                spotCost += kwh * effectiveSpot
                marginCost += kwh * config.supplierMarginEurPerKwh
                leviesCost += kwh * meta.exciseEurPerKwh
            }

            val totalKwh = dayKwh + nightKwh
            val variableSubtotal = spotCost + marginCost + gridDayCost + gridNightCost + leviesCost
            val meterAdValorem = variableSubtotal * adValoremRate
            val meterSubtotal = variableSubtotal + meterAdValorem
            val meterTotalInclVat = meterSubtotal * (1.0 + vatRate)

            MeterCostBreakdown(
                meterId = series.meter.id,
                meterName = series.meter.name,
                totalKwh = totalKwh,
                dayKwh = dayKwh,
                nightKwh = nightKwh,
                spotEnergyCostEur = spotCost,
                supplierMarginCostEur = marginCost,
                gridFeeDayEur = gridDayCost,
                gridFeeNightEur = gridNightCost,
                stateLeviesEur = leviesCost,
                subtotalExclVatEur = meterSubtotal,
                totalInclVatEur = meterTotalInclVat
            )
        }

        val totalDayKwh = breakdowns.sumOf { it.dayKwh }
        val totalNightKwh = breakdowns.sumOf { it.nightKwh }
        val totalKwh = totalDayKwh + totalNightKwh
        val totalSpotCost = breakdowns.sumOf { it.spotEnergyCostEur }
        val totalMarginCost = breakdowns.sumOf { it.supplierMarginCostEur }
        val totalGridDay = breakdowns.sumOf { it.gridFeeDayEur }
        val totalGridNight = breakdowns.sumOf { it.gridFeeNightEur }
        val totalGrid = totalGridDay + totalGridNight
        val totalLevies = breakdowns.sumOf { it.stateLeviesEur }

        val appliedFixedFees = if (period.isPartialMonth) emptyList() else config.fixedMonthlyFees
        val fixedFeesTotal = appliedFixedFees.sumOf { it.amountExclVatEur }

        val baseBeforeAdValorem = totalSpotCost + totalMarginCost + totalGrid + totalLevies + fixedFeesTotal
        val adValoremTaxEur = baseBeforeAdValorem * adValoremRate
        val subtotalExclVat = baseBeforeAdValorem + adValoremTaxEur
        val vatAmount = subtotalExclVat * vatRate
        val totalInclVat = subtotalExclVat + vatAmount

        val weightedAvgSpot = if (totalKwh > 0.0) totalSpotCost / totalKwh else 0.0

        return InvoiceSummary(
            period = period,
            biddingZone = zoneInfo.code,
            tariffName = effectivePreset.name,
            meters = meterSeries.map { it.meter },
            totalKwh = totalKwh,
            dayKwh = totalDayKwh,
            nightKwh = totalNightKwh,
            weightedAvgSpotEurPerKwh = weightedAvgSpot,
            spotEnergyCostEur = totalSpotCost,
            supplierMarginEurPerKwh = config.supplierMarginEurPerKwh,
            supplierMarginCostEur = totalMarginCost,
            gridFeeDayEur = totalGridDay,
            gridFeeNightEur = totalGridNight,
            gridFeeTotalEur = totalGrid,
            stateLeviesEur = totalLevies,
            fixedFees = appliedFixedFees,
            fixedFeesTotalEur = fixedFeesTotal,
            adValoremTaxEur = adValoremTaxEur,
            subtotalExclVatEur = subtotalExclVat,
            vatRate = vatRate,
            vatAmountEur = vatAmount,
            totalInclVatEur = totalInclVat,
            perMeterBreakdown = breakdowns,
            missingSpotIntervals = missingSpotCount
        )
    }

    private data class DateMeta(
        val isWeekend: Boolean,
        val isPublicHoliday: Boolean,
        val isDst: Boolean,
        val exciseEurPerKwh: Double
    )

    private class SpotPriceLookup(points: List<SpotPricePoint>) {
        private val sorted = points.sortedBy { it.startEpochSeconds }

        fun priceAt(epochSeconds: Long): Double? {
            if (sorted.isEmpty()) return null
            var lo = 0
            var hi = sorted.lastIndex
            var candidateIdx = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid].startEpochSeconds <= epochSeconds) {
                    candidateIdx = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (candidateIdx < 0) return null
            val point = sorted[candidateIdx]
            return if (epochSeconds < point.startEpochSeconds + point.durationSeconds) {
                point.eurPerKwh
            } else {
                null
            }
        }
    }
}
