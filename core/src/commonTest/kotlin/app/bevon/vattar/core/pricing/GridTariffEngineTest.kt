package app.bevon.vattar.core.pricing

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GridTariffEngineTest {

    private val estoniaVork4 = GridTariffPreset(
        id = "EE_VORK4",
        name = "Elektrilevi Võrk 4",
        dayFeeCents = 3.69,
        nightFeeCents = 2.10,
        nightStartHour = 22,
        nightEndHour = 7,
        weekendIsNight = true,
        holidaysAreNight = true
    )

    @Test
    fun europeanPublicHolidaysRespectCountrySpecificRules() {
        // Estonia: fixed & Good Friday 2026 (April 3)
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 2, 24), "EE"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 3), "EE"))
        assertFalse(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 11, 11), "EE"))

        // Spain 2.0TD excludes Good Friday and Easter Monday (fixed holidays only)
        assertFalse(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 3), "ES"))
        assertFalse(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 6), "ES"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 10, 12), "ES"))

        // Poland excludes Good Friday, includes Corpus Christi (2026-06-04)
        assertFalse(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 3), "PL"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 6, 4), "PL"))

        // Norway includes Maundy Thursday (2026-04-02)
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 2), "NO1"))

        // Finland includes All Saints' Day (Sat 2026-10-31)
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 10, 31), "FI"))

        // Greece Orthodox Easter 2026 is April 12 -> Orthodox Good Friday April 10
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 10), "GR"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 12), "GR"))
    }

    @Test
    fun weekdayDayAndNightHoursUseCorrectTariff() {
        val wednesday = LocalDate(2026, 11, 11)
        val fees = GridTariffEngine.computeDailyGridFeeCents(
            preset = estoniaVork4,
            date = wednesday,
            isWeekend = false,
            isPublicHoliday = false,
            timeZone = TimeZone.of("Europe/Tallinn")
        )
        assertEquals(24, fees.size)
        assertEquals(2.10, fees[0], 0.001)
        assertEquals(2.10, fees[6], 0.001)
        assertEquals(3.69, fees[7], 0.001)
        assertEquals(3.69, fees[21], 0.001)
        assertEquals(2.10, fees[22], 0.001)
        assertEquals(2.10, fees[23], 0.001)
    }

    @Test
    fun scheduleRuleBucketClassificationFollowsRuleNotFallback() {
        val summerShiftPreset = GridTariffPreset(
            id = "EE_IMATRA",
            name = "Imatra",
            dayFeeCents = 4.0,
            nightFeeCents = 2.0,
            nightStartHour = 22,
            nightEndHour = 7,
            scheduleRules = listOf(
                TariffScheduleRule(dst = "summer", hours = listOf(listOf(0, 8), listOf(23, 24)), feeCents = 2.0, tier = "summer_night"),
                TariffScheduleRule(dst = "summer", hours = listOf(listOf(8, 23)), feeCents = 4.0, tier = "summer_day")
            )
        )
        val summerDate = LocalDate(2026, 7, 15)
        val h7 = GridTariffEngine.evaluateInterval(summerShiftPreset, summerDate, 7, false, false, isDst = true)
        val h22 = GridTariffEngine.evaluateInterval(summerShiftPreset, summerDate, 22, false, false, isDst = true)
        assertTrue(h7.isOffPeak)
        assertEquals(2.0, h7.feeCents, 0.001)
        assertFalse(h22.isOffPeak)
        assertEquals(4.0, h22.feeCents, 0.001)
    }

    @Test
    fun dateScheduledExciseAndVatResolveByEffectiveDateCaseInsensitively() {
        val catalog = GridTariffCatalog(
            exciseSchedules = mapOf(
                "EE" to listOf(
                    ExciseScheduleEntry("2027-01-01", 0.01469),
                    ExciseScheduleEntry("2026-01-01", 0.01808)
                )
            ),
            vatSchedules = mapOf(
                "EE" to listOf(VatScheduleEntry("2025-07-01", 0.24))
            ),
            zonePresets = mapOf(
                "IT-North" to listOf(GridTariffPreset("IT_ARERA", "ARERA"))
            )
        )
        assertEquals(0.01808, catalog.resolveExciseEurPerKwh("EE", LocalDate(2026, 11, 15)), 1e-6)
        assertEquals(0.01469, catalog.resolveExciseEurPerKwh("EE", LocalDate(2027, 2, 1)), 1e-6)
        assertEquals(0.24, catalog.resolveVatRate("EE", LocalDate(2026, 11, 15)), 1e-6)
        assertEquals(1, catalog.presetsForZone("IT-NORTH").size)
    }
}
