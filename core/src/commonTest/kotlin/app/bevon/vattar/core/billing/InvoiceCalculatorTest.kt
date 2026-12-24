package app.bevon.vattar.core.billing

import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyInterval
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.pricing.ExciseScheduleEntry
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.GridTariffPreset
import app.bevon.vattar.core.pricing.SpotPricePoint
import app.bevon.vattar.core.pricing.TariffScheduleRule
import app.bevon.vattar.core.pricing.VatScheduleEntry
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InvoiceCalculatorTest {

    private val tallinn = TimeZone.of("Europe/Tallinn")

    private val catalog = GridTariffCatalog(
        exciseSchedules = mapOf(
            "EE" to listOf(ExciseScheduleEntry("2026-01-01", 0.01808))
        ),
        vatSchedules = mapOf(
            "EE" to listOf(VatScheduleEntry("2025-07-01", 0.24))
        ),
        zonePresets = mapOf(
            "EE" to listOf(
                GridTariffPreset(
                    id = "EE_VORK4",
                    name = "Elektrilevi Võrk 4",
                    dayFeeCents = 3.69,
                    nightFeeCents = 2.10,
                    nightStartHour = 22,
                    nightEndHour = 7,
                    weekendIsNight = true,
                    holidaysAreNight = true
                )
            )
        )
    )

    @Test
    fun calculatesCombinedMultiMeterInvoiceWithExactCentReconciliation() {
        val daySlot = LocalDateTime(2026, 11, 11, 10, 0).toInstant(tallinn).epochSeconds
        val nightSlot = LocalDateTime(2026, 11, 11, 23, 0).toInstant(tallinn).epochSeconds
        val periodStart = LocalDateTime(2026, 11, 1, 0, 0).toInstant(tallinn).epochSeconds
        val periodEnd = LocalDateTime(2026, 12, 1, 0, 0).toInstant(tallinn).epochSeconds

        val guesthouse = DiscoveredMeter("m1", "Guesthouse", "192.168.1.50")
        val sauna = DiscoveredMeter("m2", "Sauna", "192.168.1.51")

        val series = listOf(
            MeterReadingSeries(
                meter = guesthouse,
                intervals = listOf(
                    EnergyInterval(daySlot, 3600, 2000.0),
                    EnergyInterval(nightSlot, 3600, 3000.0)
                )
            ),
            MeterReadingSeries(
                meter = sauna,
                intervals = listOf(
                    EnergyInterval(daySlot, 3600, 5000.0)
                )
            )
        )

        val spotPrices = listOf(
            SpotPricePoint(daySlot, 3600, 0.10),
            SpotPricePoint(nightSlot, 3600, 0.05)
        )

        val config = BillingConfig(
            biddingZone = "EE",
            tariffPresetId = "EE_VORK4",
            supplierMarginEurPerKwh = 0.005,
            fixedMonthlyFees = listOf(FixedFeeItem("Grid monthly share", 5.00))
        )

        val invoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = false),
            meterSeries = series,
            spotPrices = spotPrices,
            config = config,
            tariffCatalog = catalog
        )

        assertEquals(10.0, invoice.totalKwh, 1e-6)
        assertEquals(7.0, invoice.dayKwh, 1e-6)
        assertEquals(3.0, invoice.nightKwh, 1e-6)
        assertEquals(2, invoice.perMeterBreakdown.size)
        assertEquals(0, invoice.missingSpotIntervals)

        // Exact cent-reconciled sums: line items sum to subtotal, subtotal + VAT == total
        val sumOfRows = InvoiceCalculator.roundCents(
            invoice.spotEnergyCostEur +
                invoice.supplierMarginCostEur +
                invoice.gridFeeDayEur +
                invoice.gridFeeNightEur +
                invoice.stateLeviesEur +
                invoice.fixedFeesTotalEur +
                invoice.adValoremTaxEur
        )
        assertEquals(invoice.subtotalExclVatEur, sumOfRows, 1e-6)
        assertEquals(
            invoice.totalInclVatEur,
            InvoiceCalculator.roundCents(invoice.subtotalExclVatEur + invoice.vatAmountEur),
            1e-6
        )
    }

    @Test
    fun hourlyMeterIntervalUsesOverlapWeighted15MinSpotPrices() {
        val hourStart = LocalDateTime(2026, 11, 11, 10, 0).toInstant(tallinn).epochSeconds
        val periodStart = LocalDateTime(2026, 11, 1, 0, 0).toInstant(tallinn).epochSeconds
        val periodEnd = LocalDateTime(2026, 12, 1, 0, 0).toInstant(tallinn).epochSeconds

        val meter = DiscoveredMeter("m1", "Main", "192.168.1.50")
        val series = listOf(
            MeterReadingSeries(meter, listOf(EnergyInterval(hourStart, 3600, 4000.0))) // 4 kWh
        )
        // 4 x 15-min slots: 0.10, 0.20, 0.30, 0.40 -> avg 0.25 EUR/kWh -> 4 * 0.25 = 1.00 EUR
        val spotPrices = listOf(
            SpotPricePoint(hourStart, 900, 0.10),
            SpotPricePoint(hourStart + 900, 900, 0.20),
            SpotPricePoint(hourStart + 1800, 900, 0.30),
            SpotPricePoint(hourStart + 2700, 900, 0.40)
        )

        val invoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = true),
            meterSeries = series,
            spotPrices = spotPrices,
            config = BillingConfig(biddingZone = "EE", tariffPresetId = "EE_VORK4"),
            tariffCatalog = catalog
        )

        assertEquals(0, invoice.missingSpotIntervals)
        assertEquals(0.25, invoice.weightedAvgSpotEurPerKwh, 1e-6)
        assertEquals(1.00, invoice.spotEnergyCostEur, 1e-6)
    }

    @Test
    fun flagsMissingSpotIntervalsWithoutDilutingWeightedAverageAndHandlesNegativePrices() {
        val slot1 = LocalDateTime(2026, 11, 11, 10, 0).toInstant(tallinn).epochSeconds
        val slot2 = LocalDateTime(2026, 11, 11, 11, 0).toInstant(tallinn).epochSeconds
        val periodStart = LocalDateTime(2026, 11, 1, 0, 0).toInstant(tallinn).epochSeconds
        val periodEnd = LocalDateTime(2026, 12, 1, 0, 0).toInstant(tallinn).epochSeconds

        val meter = DiscoveredMeter("m1", "Main", "192.168.1.50")
        val series = listOf(
            MeterReadingSeries(
                meter,
                listOf(
                    EnergyInterval(slot1, 3600, 2000.0), // priced at -0.05 EUR/kWh
                    EnergyInterval(slot2, 3600, 3000.0), // missing spot price
                    EnergyInterval(slot2 + 3600, 3600, Double.NaN) // ignored NaN
                )
            )
        )
        val spotPrices = listOf(SpotPricePoint(slot1, 3600, -0.05))

        val invoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = false),
            meterSeries = series,
            spotPrices = spotPrices,
            config = BillingConfig(biddingZone = "EE", tariffPresetId = "EE_VORK4"),
            tariffCatalog = catalog
        )

        assertEquals(1, invoice.missingSpotIntervals)
        assertEquals(3.0, invoice.unpricedKwh, 1e-6)
        assertEquals(-0.05, invoice.weightedAvgSpotEurPerKwh, 1e-6)
        assertEquals(-0.10, invoice.spotEnergyCostEur, 1e-6)
        assertTrue(invoice.totalInclVatEur.isFinite())
    }

    @Test
    fun customGridOverrideClearsScheduleRules() {
        val presetWithRules = GridTariffPreset(
            id = "TEST_PEAK",
            name = "Peak",
            dayFeeCents = 5.0,
            nightFeeCents = 2.0,
            scheduleRules = listOf(TariffScheduleRule(hours = listOf(listOf(0, 24)), feeCents = 9.99))
        )
        val customCatalog = catalog.copy(zonePresets = mapOf("EE" to listOf(presetWithRules)))
        val slot = LocalDateTime(2026, 11, 11, 12, 0).toInstant(tallinn).epochSeconds
        val periodStart = LocalDateTime(2026, 11, 1, 0, 0).toInstant(tallinn).epochSeconds
        val periodEnd = LocalDateTime(2026, 12, 1, 0, 0).toInstant(tallinn).epochSeconds

        val invoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = true),
            meterSeries = listOf(MeterReadingSeries(DiscoveredMeter("m1", "M", "192.168.1.50"), listOf(EnergyInterval(slot, 3600, 10_000.0)))),
            spotPrices = listOf(SpotPricePoint(slot, 3600, 0.10)),
            config = BillingConfig(biddingZone = "EE", tariffPresetId = "TEST_PEAK", customDayGridFeeCents = 4.0),
            tariffCatalog = customCatalog
        )
        assertEquals(0.40, invoice.gridFeeDayEur, 1e-6)
    }

    @Test
    fun supportsFixedFlatAndFixedDayNightEnergyTariffsWithoutSpotPrices() {
        val daySlot = LocalDateTime(2026, 11, 11, 12, 0).toInstant(tallinn).epochSeconds
        val nightSlot = LocalDateTime(2026, 11, 11, 23, 0).toInstant(tallinn).epochSeconds
        val periodStart = LocalDateTime(2026, 11, 1, 0, 0).toInstant(tallinn).epochSeconds
        val periodEnd = LocalDateTime(2026, 12, 1, 0, 0).toInstant(tallinn).epochSeconds
        val meter = DiscoveredMeter("m1", "Home", "192.168.1.50")
        val series = listOf(
            MeterReadingSeries(
                meter,
                listOf(
                    EnergyInterval(daySlot, 3600, 4000.0),  // 4 kWh day
                    EnergyInterval(nightSlot, 3600, 6000.0) // 6 kWh night
                )
            )
        )

        // 1. Flat fixed tariff: 12.0 c/kWh -> 10 kWh = 1.20 EUR, 0 missing spot intervals
        val flatInvoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = false),
            meterSeries = series,
            spotPrices = emptyList(),
            config = BillingConfig(
                biddingZone = "EE",
                tariffPresetId = "EE_VORK4",
                energyPricingMode = EnergyPricingMode.FIXED_FLAT,
                fixedEnergyFlatCentsPerKwh = 12.0
            ),
            tariffCatalog = catalog
        )
        assertEquals(0, flatInvoice.missingSpotIntervals)
        assertEquals(1.20, flatInvoice.spotEnergyCostEur, 1e-6)
        assertEquals(0.12, flatInvoice.weightedAvgSpotEurPerKwh, 1e-6)

        // 2. Day/Night fixed tariff: 15.0 c/kWh day, 8.0 c/kWh night -> 4*0.15 + 6*0.08 = 1.08 EUR
        val dnInvoice = InvoiceCalculator.calculate(
            period = BillingPeriod("2026-11", periodStart, periodEnd, isPartialMonth = false),
            meterSeries = series,
            spotPrices = emptyList(),
            config = BillingConfig(
                biddingZone = "EE",
                tariffPresetId = "EE_VORK4",
                energyPricingMode = EnergyPricingMode.FIXED_DAY_NIGHT,
                fixedEnergyDayCentsPerKwh = 15.0,
                fixedEnergyNightCentsPerKwh = 8.0,
                fixedEnergyNightStartHour = 22,
                fixedEnergyNightEndHour = 7
            ),
            tariffCatalog = catalog
        )
        assertEquals(0, dnInvoice.missingSpotIntervals)
        assertEquals(1.08, dnInvoice.spotEnergyCostEur, 1e-6)
        assertEquals(0.108, dnInvoice.weightedAvgSpotEurPerKwh, 1e-6)
    }
}
