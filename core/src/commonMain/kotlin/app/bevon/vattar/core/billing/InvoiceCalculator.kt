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
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.sign

@Serializable
data class FixedFeeItem(
    val label: String,
    val amountExclVatEur: Double
)

@Serializable
data class InvoiceHeaderInfo(
    val senderName: String = "",
    val senderIban: String = "",
    val recipientName: String = "",
    val paymentTermsDays: Int = 14,
    val note: String = ""
)

@Serializable
enum class EnergyPricingMode {
    SPOT,
    FIXED_FLAT,
    FIXED_DAY_NIGHT
}

@Serializable
data class BillingConfig(
    val biddingZone: String = "EE",
    val tariffPresetId: String? = null,
    val customDayGridFeeCents: Double? = null,
    val customNightGridFeeCents: Double? = null,
    val energyPricingMode: EnergyPricingMode = EnergyPricingMode.SPOT,
    val fixedEnergyFlatCentsPerKwh: Double = 0.0,
    val fixedEnergyDayCentsPerKwh: Double = 0.0,
    val fixedEnergyNightCentsPerKwh: Double = 0.0,
    val fixedEnergyNightStartHour: Int = 22,
    val fixedEnergyNightEndHour: Int = 7,
    val fixedEnergyWeekendIsNight: Boolean = true,
    val fixedEnergyHolidaysAreNight: Boolean = true,
    val supplierMarginEurPerKwh: Double = 0.0,
    val fixedMonthlyFees: List<FixedFeeItem> = emptyList(),
    val customExciseEurPerKwh: Double? = null,
    val customVatRate: Double? = null
)

@Serializable
data class BillingPeriod(
    val label: String,
    val startEpochSeconds: Long,
    val endEpochSeconds: Long,
    val isPartialMonth: Boolean
) {
    companion object {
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

@Serializable
data class InvoiceSummary(
    val period: BillingPeriod,
    val biddingZone: String,
    val tariffName: String,
    val energyPricingMode: EnergyPricingMode = EnergyPricingMode.SPOT,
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
    val missingSpotIntervals: Int = 0,
    val unpricedKwh: Double = 0.0
)

/**
 * Interval-by-interval electricity billing calculator.
 *
 * - Supports 15-minute or 1-hour meter intervals matched with overlap-weighted spot prices.
 * - Evaluates time-of-use grid tariffs (including seasonal rules, DST, weekends & public holidays).
 * - Applies cent-level HALF_UP rounding to line items before summing subtotal & VAT so
 *   `sum(line items) == subtotal` and `subtotal + VAT == total` always reconcile exactly.
 */
object InvoiceCalculator {

    fun roundCents(amount: Double): Double {
        if (!amount.isFinite()) return 0.0
        val scaled = amount * 100.0
        val rounded = if (scaled >= 0.0) floor(scaled + 0.5 + 1e-9) else -floor(-scaled + 0.5 + 1e-9)
        val result = rounded / 100.0
        return if (result == 0.0) 0.0 else result * (if (amount < 0.0 && result > 0.0) -1.0 else 1.0)
    }

    fun calculate(
        period: BillingPeriod,
        meterSeries: List<MeterReadingSeries>,
        spotPrices: List<SpotPricePoint>,
        config: BillingConfig,
        tariffCatalog: GridTariffCatalog
    ): InvoiceSummary = calculatePerMeter(
        period = period,
        meterConfigs = meterSeries.map { it to config },
        spotPrices = spotPrices,
        defaultConfig = config,
        tariffCatalog = tariffCatalog
    )

    /**
     * Calculates a single-meter or combined multi-meter invoice where each meter can have
     * its own [BillingConfig] (e.g. Meter A on Spot price, Meter B on Fixed Day/Night tariff).
     */
    fun calculatePerMeter(
        period: BillingPeriod,
        meterConfigs: List<Pair<MeterReadingSeries, BillingConfig>>,
        spotPrices: List<SpotPricePoint>,
        defaultConfig: BillingConfig,
        tariffCatalog: GridTariffCatalog,
        spotPricesByZone: Map<String, List<SpotPricePoint>> = emptyMap()
    ): InvoiceSummary {
        val distinctZones = meterConfigs.map { it.second.biddingZone.trim().uppercase() }.distinct()
        val primaryConfig = when {
            meterConfigs.size == 1 -> meterConfigs.first().second
            distinctZones.size == 1 -> defaultConfig.copy(biddingZone = distinctZones.first())
            else -> defaultConfig
        }
        val zoneInfo = EuropeanBiddingZones.findByCode(primaryConfig.biddingZone)
        val timeZone = TimeZone.of(zoneInfo.timezone)
        val defaultSpotLookup = SpotPriceLookup(spotPrices)
        val spotLookupsByZone = spotPricesByZone.mapKeys { it.key.trim().uppercase() }
            .mapValues { SpotPriceLookup(it.value) }
        val refEpochSeconds = period.startEpochSeconds + (period.endEpochSeconds - period.startEpochSeconds) / 2
        val periodReferenceDate = Instant.fromEpochSeconds(refEpochSeconds)
            .toLocalDateTime(timeZone).date
        val vatRate = primaryConfig.customVatRate ?: tariffCatalog.resolveVatRate(zoneInfo.code, periodReferenceDate)
        val adValoremRate = tariffCatalog.resolveAdValoremTaxRate(zoneInfo.code)

        var missingSpotCount = 0
        var totalPricedKwh = 0.0
        var totalSpotModeKwh = 0.0
        var totalUnpricedKwh = 0.0
        var rawTotalSpotCost = 0.0
        var rawTotalMarginCost = 0.0
        var rawTotalGridDay = 0.0
        var rawTotalGridNight = 0.0
        var rawTotalLevies = 0.0

        val breakdowns = meterConfigs.map { (series, config) ->
            val meterZone = EuropeanBiddingZones.findByCode(config.biddingZone)
            val meterTz = TimeZone.of(meterZone.timezone)
            val spotLookup = spotLookupsByZone[meterZone.code] ?: defaultSpotLookup
            val basePreset = tariffCatalog.findPreset(meterZone.code, config.tariffPresetId)
                ?: GridTariffPreset(
                    id = "${meterZone.code}_CUSTOM",
                    name = "${meterZone.displayName} Grid",
                    dayFeeCents = 0.0,
                    nightFeeCents = 0.0
                )

            val hasCustomGridOverride = config.customDayGridFeeCents != null || config.customNightGridFeeCents != null
            val effectivePreset = basePreset.copy(
                name = if (hasCustomGridOverride) "Custom Grid Tariff" else basePreset.name,
                dayFeeCents = config.customDayGridFeeCents ?: basePreset.dayFeeCents,
                nightFeeCents = config.customNightGridFeeCents ?: basePreset.nightFeeCents,
                scheduleRules = if (hasCustomGridOverride) emptyList() else basePreset.scheduleRules
            )

            val fixedEnergyPreset = GridTariffPreset(
                id = "FIXED_ENERGY",
                name = "Fixed Energy",
                dayFeeCents = config.fixedEnergyDayCentsPerKwh,
                nightFeeCents = config.fixedEnergyNightCentsPerKwh,
                nightStartHour = config.fixedEnergyNightStartHour,
                nightEndHour = config.fixedEnergyNightEndHour,
                weekendIsNight = config.fixedEnergyWeekendIsNight,
                holidaysAreNight = config.fixedEnergyHolidaysAreNight
            )

            val safeMargin = if (config.energyPricingMode == EnergyPricingMode.SPOT && config.supplierMarginEurPerKwh.isFinite()) {
                config.supplierMarginEurPerKwh
            } else {
                0.0
            }

            var dayKwh = 0.0
            var nightKwh = 0.0
            var spotCost = 0.0
            var marginCost = 0.0
            var gridDayCost = 0.0
            var gridNightCost = 0.0
            var leviesCost = 0.0

            val dateMetaCache = HashMap<LocalDate, DateMeta>()

            for (interval in series.intervals) {
                if (interval.startEpochSeconds < period.startEpochSeconds ||
                    interval.startEpochSeconds >= period.endEpochSeconds
                ) continue

                val kwh = interval.activeEnergyKwh
                if (!kwh.isFinite() || kwh <= 0.0) continue

                val instant = Instant.fromEpochSeconds(interval.startEpochSeconds)
                val localDt: LocalDateTime = instant.toLocalDateTime(meterTz)
                val date = localDt.date
                val meta = dateMetaCache.getOrPut(date) {
                    DateMeta(
                        isWeekend = GridTariffEngine.isWeekend(date),
                        isPublicHoliday = EuropeanPublicHolidays.isPublicHoliday(date, meterZone.countryCode),
                        exciseEurPerKwh = config.customExciseEurPerKwh
                            ?: tariffCatalog.resolveExciseEurPerKwh(meterZone.code, date)
                    )
                }

                val effectiveSpot = when (config.energyPricingMode) {
                    EnergyPricingMode.FIXED_FLAT -> {
                        totalPricedKwh += kwh
                        (if (config.fixedEnergyFlatCentsPerKwh.isFinite()) config.fixedEnergyFlatCentsPerKwh else 0.0) / 100.0
                    }
                    EnergyPricingMode.FIXED_DAY_NIGHT -> {
                        totalPricedKwh += kwh
                        val isNightEnergy = GridTariffEngine.isNightPeriod(
                            preset = fixedEnergyPreset,
                            localHour = localDt.hour,
                            isWeekend = meta.isWeekend,
                            isPublicHoliday = meta.isPublicHoliday
                        )
                        val cents = if (isNightEnergy) config.fixedEnergyNightCentsPerKwh else config.fixedEnergyDayCentsPerKwh
                        (if (cents.isFinite()) cents else 0.0) / 100.0
                    }
                    EnergyPricingMode.SPOT -> {
                        // For intervals straddling period.endEpochSeconds (e.g. live MTD partial hour),
                        // require spot coverage only up to period.endEpochSeconds.
                        val rawDur = interval.durationSeconds.coerceAtLeast(1)
                        val clampedEnd = minOf(interval.startEpochSeconds + rawDur.toLong(), period.endEpochSeconds)
                        val effectiveDuration = (clampedEnd - interval.startEpochSeconds).coerceAtLeast(1L).toInt()
                        val spotResult = spotLookup.overlapWeightedPrice(
                            startEpochSeconds = interval.startEpochSeconds,
                            durationSeconds = effectiveDuration
                        )
                        if (spotResult != null && spotResult.eurPerKwh.isFinite()) {
                            totalPricedKwh += kwh
                            if (!spotResult.isFullyCovered) {
                                missingSpotCount++
                            }
                            spotResult.eurPerKwh
                        } else {
                            missingSpotCount++
                            totalUnpricedKwh += kwh
                            0.0
                        }
                    }
                }

                val isDst = GridTariffEngine.isInstantInDst(instant, date.year, meterTz)
                val evaluation = GridTariffEngine.evaluateInterval(
                    preset = effectivePreset,
                    date = date,
                    localHour = localDt.hour,
                    isWeekend = meta.isWeekend,
                    isPublicHoliday = meta.isPublicHoliday,
                    isDst = isDst
                )
                val gridFeeEurPerKwh = evaluation.feeCents / 100.0

                if (evaluation.isOffPeak) {
                    nightKwh += kwh
                    gridNightCost += kwh * gridFeeEurPerKwh
                } else {
                    dayKwh += kwh
                    gridDayCost += kwh * gridFeeEurPerKwh
                }

                spotCost += kwh * effectiveSpot
                marginCost += kwh * safeMargin
                leviesCost += kwh * meta.exciseEurPerKwh
            }

            if (meterConfig.energyPricingMode == EnergyPricingMode.SPOT) {
                totalSpotModeKwh += (dayKwh + nightKwh)
            }
            rawTotalSpotCost += spotCost
            rawTotalMarginCost += marginCost
            rawTotalGridDay += gridDayCost
            rawTotalGridNight += gridNightCost
            rawTotalLevies += leviesCost

            val rSpot = roundCents(spotCost)
            val rMargin = roundCents(marginCost)
            val rGridDay = roundCents(gridDayCost)
            val rGridNight = roundCents(gridNightCost)
            val rLevies = roundCents(leviesCost)
            val variableBase = rSpot + rMargin + rGridDay + rGridNight + rLevies
            val meterRefDate = Instant.fromEpochSeconds(refEpochSeconds).toLocalDateTime(meterTz).date
            val meterAdValoremRate = tariffCatalog.resolveAdValoremTaxRate(meterZone.code)
            val meterVatRate = meterConfig.customVatRate ?: tariffCatalog.resolveVatRate(meterZone.code, meterRefDate)
            val meterAdValorem = roundCents(variableBase.coerceAtLeast(0.0) * meterAdValoremRate)
            val meterSubtotal = roundCents(variableBase + meterAdValorem)
            val meterVat = roundCents(meterSubtotal * meterVatRate)
            val meterTotalInclVat = roundCents(meterSubtotal + meterVat)

            MeterCostBreakdown(
                meterId = series.meter.id,
                meterName = series.meter.name,
                totalKwh = dayKwh + nightKwh,
                dayKwh = dayKwh,
                nightKwh = nightKwh,
                spotEnergyCostEur = rSpot,
                supplierMarginCostEur = rMargin,
                gridFeeDayEur = rGridDay,
                gridFeeNightEur = rGridNight,
                stateLeviesEur = rLevies,
                subtotalExclVatEur = meterSubtotal,
                totalInclVatEur = meterTotalInclVat
            )
        }

        val totalDayKwh = breakdowns.sumOf { it.dayKwh }
        val totalNightKwh = breakdowns.sumOf { it.nightKwh }
        val totalKwh = totalDayKwh + totalNightKwh

        val roundedSpotCost = roundCents(rawTotalSpotCost)
        val roundedMarginCost = roundCents(rawTotalMarginCost)
        val roundedGridDay = roundCents(rawTotalGridDay)
        val roundedGridNight = roundCents(rawTotalGridNight)
        val roundedGridTotal = roundCents(roundedGridDay + roundedGridNight)
        val roundedLevies = roundCents(rawTotalLevies)

        val appliedFixedFees = if (period.isPartialMonth) {
            emptyList()
        } else {
            defaultConfig.fixedMonthlyFees
                .filter { it.amountExclVatEur.isFinite() && it.amountExclVatEur >= 0.0 }
                .map { it.copy(amountExclVatEur = roundCents(it.amountExclVatEur)) }
        }
        val fixedFeesTotal = roundCents(appliedFixedFees.sumOf { it.amountExclVatEur })

        val baseBeforeAdValorem = roundCents(
            roundedSpotCost + roundedMarginCost + roundedGridTotal + roundedLevies + fixedFeesTotal
        )
        val adValoremTaxEur = roundCents(baseBeforeAdValorem.coerceAtLeast(0.0) * adValoremRate)
        val subtotalExclVat = roundCents(baseBeforeAdValorem + adValoremTaxEur)
        val vatAmount = roundCents(subtotalExclVat * vatRate)
        val totalInclVat = roundCents(subtotalExclVat + vatAmount)

        val weightedAvgSpot = if (totalPricedKwh > 0.0) rawTotalSpotCost / totalPricedKwh else 0.0
        val defaultPresetName = tariffCatalog.findPreset(zoneInfo.code, defaultConfig.tariffPresetId)?.name
            ?: "${zoneInfo.displayName} Grid"
        val resolvedTariffNames = meterConfigs.map { (_, cfg) ->
            val mZone = EuropeanBiddingZones.findByCode(cfg.biddingZone)
            if (cfg.customDayGridFeeCents != null || cfg.customNightGridFeeCents != null) {
                "Custom Grid Tariff"
            } else {
                tariffCatalog.findPreset(mZone.code, cfg.tariffPresetId)?.name ?: "${mZone.displayName} Grid"
            }
        }.distinct()
        val effectiveTariffName = when (resolvedTariffNames.size) {
            0 -> defaultPresetName
            1 -> resolvedTariffNames.first()
            else -> "Mixed Tariffs"
        }

        val summaryMode = if (meterConfigs.all { it.second.energyPricingMode != EnergyPricingMode.SPOT }) {
            meterConfigs.firstOrNull()?.second?.energyPricingMode ?: defaultConfig.energyPricingMode
        } else {
            EnergyPricingMode.SPOT
        }
        val effectiveMargin = if (meterConfigs.size == 1) {
            val c = meterConfigs.first().second
            if (c.energyPricingMode == EnergyPricingMode.SPOT && c.supplierMarginEurPerKwh.isFinite()) c.supplierMarginEurPerKwh else 0.0
        } else if (totalSpotModeKwh > 0.0) {
            rawTotalMarginCost / totalSpotModeKwh
        } else {
            if (defaultConfig.energyPricingMode == EnergyPricingMode.SPOT && defaultConfig.supplierMarginEurPerKwh.isFinite()) defaultConfig.supplierMarginEurPerKwh else 0.0
        }

        return InvoiceSummary(
            period = period,
            biddingZone = zoneInfo.code,
            tariffName = effectiveTariffName,
            energyPricingMode = summaryMode,
            meters = meterConfigs.map { it.first.meter },
            totalKwh = totalKwh,
            dayKwh = totalDayKwh,
            nightKwh = totalNightKwh,
            weightedAvgSpotEurPerKwh = weightedAvgSpot,
            spotEnergyCostEur = roundedSpotCost,
            supplierMarginEurPerKwh = effectiveMargin,
            supplierMarginCostEur = roundedMarginCost,
            gridFeeDayEur = roundedGridDay,
            gridFeeNightEur = roundedGridNight,
            gridFeeTotalEur = roundedGridTotal,
            stateLeviesEur = roundedLevies,
            fixedFees = appliedFixedFees,
            fixedFeesTotalEur = fixedFeesTotal,
            adValoremTaxEur = adValoremTaxEur,
            subtotalExclVatEur = subtotalExclVat,
            vatRate = vatRate,
            vatAmountEur = vatAmount,
            totalInclVatEur = totalInclVat,
            perMeterBreakdown = breakdowns,
            missingSpotIntervals = missingSpotCount,
            unpricedKwh = totalUnpricedKwh
        )
    }

    private data class DateMeta(
        val isWeekend: Boolean,
        val isPublicHoliday: Boolean,
        val exciseEurPerKwh: Double
    )

    private data class OverlapPriceResult(
        val eurPerKwh: Double,
        val isFullyCovered: Boolean
    )

    private class SpotPriceLookup(points: List<SpotPricePoint>) {
        private val sorted = points.sortedBy { it.startEpochSeconds }

        fun overlapWeightedPrice(startEpochSeconds: Long, durationSeconds: Int): OverlapPriceResult? {
            if (sorted.isEmpty()) return null
            val endEpochSeconds = startEpochSeconds + durationSeconds

            // Find first point that could overlap [startEpochSeconds, endEpochSeconds)
            var lo = 0
            var hi = sorted.lastIndex
            var startIdx = sorted.size
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val pEnd = sorted[mid].startEpochSeconds + sorted[mid].durationSeconds
                if (pEnd > startEpochSeconds) {
                    startIdx = mid
                    hi = mid - 1
                } else {
                    lo = mid + 1
                }
            }

            var coveredSeconds = 0L
            var weightedSum = 0.0
            var idx = startIdx
            while (idx < sorted.size && sorted[idx].startEpochSeconds < endEpochSeconds) {
                val p = sorted[idx]
                val overlapStart = maxOf(startEpochSeconds, p.startEpochSeconds)
                val overlapEnd = minOf(endEpochSeconds, p.startEpochSeconds + p.durationSeconds)
                val overlap = overlapEnd - overlapStart
                if (overlap > 0L) {
                    coveredSeconds += overlap
                    weightedSum += overlap.toDouble() * p.eurPerKwh
                }
                idx++
            }

            if (coveredSeconds <= 0L) return null
            return OverlapPriceResult(
                eurPerKwh = weightedSum / coveredSeconds.toDouble(),
                isFullyCovered = coveredSeconds >= durationSeconds.toLong()
            )
        }
    }
}
