package app.bevon.vattar.core.billing

import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyInterval
import app.bevon.vattar.core.meter.MeterReadingSeries
import app.bevon.vattar.core.pricing.ExciseScheduleEntry
import app.bevon.vattar.core.pricing.GridTariffCatalog
import app.bevon.vattar.core.pricing.GridTariffPreset
import app.bevon.vattar.core.pricing.SpotPricePoint
import app.bevon.vattar.core.pricing.VatScheduleEntry
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun calculatesCombinedMultiMeterInvoiceWithDayNightAndVat() {
        // 2026-11-11 (Wednesday)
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
                    EnergyInterval(daySlot, 3600, 2000.0),   // 2 kWh day
                    EnergyInterval(nightSlot, 3600, 3000.0)  // 3 kWh night
                )
            ),
            MeterReadingSeries(
                meter = sauna,
                intervals = listOf(
                    EnergyInterval(daySlot, 3600, 5000.0)    // 5 kWh day
                )
            )
        )

        val spotPrices = listOf(
            SpotPricePoint(daySlot, 3600, 0.10),   // 10 c/kWh
            SpotPricePoint(nightSlot, 3600, 0.05)  // 5 c/kWh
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

        // Spot: 7 * 0.10 + 3 * 0.05 = 0.85 EUR
        assertEquals(0.85, invoice.spotEnergyCostEur, 1e-6)
        assertEquals(0.085, invoice.weightedAvgSpotEurPerKwh, 1e-6)
        // Margin: 10 * 0.005 = 0.05 EUR
        assertEquals(0.05, invoice.supplierMarginCostEur, 1e-6)
        // Grid: 7 * 0.0369 + 3 * 0.0210 = 0.2583 + 0.0630 = 0.3213 EUR
        assertEquals(0.2583, invoice.gridFeeDayEur, 1e-6)
        assertEquals(0.0630, invoice.gridFeeNightEur, 1e-6)
        // State levies: 10 * 0.01808 = 0.1808 EUR
        assertEquals(0.1808, invoice.stateLeviesEur, 1e-6)
        // Fixed fees: 5.00 EUR
        assertEquals(5.00, invoice.fixedFeesTotalEur, 1e-6)

        val expectedSubtotal = 0.85 + 0.05 + 0.3213 + 0.1808 + 5.00
        assertEquals(expectedSubtotal, invoice.subtotalExclVatEur, 1e-6)
        assertEquals(expectedSubtotal * 0.24, invoice.vatAmountEur, 1e-6)
        assertEquals(expectedSubtotal * 1.24, invoice.totalInclVatEur, 1e-6)
    }
}
