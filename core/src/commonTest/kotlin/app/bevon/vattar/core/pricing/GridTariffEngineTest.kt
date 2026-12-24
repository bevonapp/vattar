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
    fun estonianPublicHolidaysIncludeFixedAndMovable() {
        // Fixed Estonian holidays
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 2, 24), "EE"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 6, 24), "EE"))
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 12, 24), "EE"))
        // Good Friday 2026 is April 3
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 4, 3), "EE"))
        // Regular Wednesday
        assertFalse(EuropeanPublicHolidays.isPublicHoliday(LocalDate(2026, 11, 11), "EE"))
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
    fun estonianHolidayOnWeekdayUsesNightTariffAllDay() {
        // 2026-02-24 is Tuesday (Estonian Independence Day)
        val independenceDay = LocalDate(2026, 2, 24)
        assertTrue(EuropeanPublicHolidays.isPublicHoliday(independenceDay, "EE"))

        val fees = GridTariffEngine.computeDailyGridFeeCents(
            preset = estoniaVork4,
            date = independenceDay,
            isWeekend = false,
            isPublicHoliday = true,
            timeZone = TimeZone.of("Europe/Tallinn")
        )
        assertTrue(fees.all { it == 2.10 })
    }

    @Test
    fun dateScheduledExciseAndVatResolveByEffectiveDate() {
        val catalog = GridTariffCatalog(
            exciseSchedules = mapOf(
                "EE" to listOf(
                    ExciseScheduleEntry("2027-01-01", 0.01469),
                    ExciseScheduleEntry("2026-01-01", 0.01808)
                )
            ),
            vatSchedules = mapOf(
                "EE" to listOf(
                    VatScheduleEntry("2025-07-01", 0.24)
                )
            )
        )
        assertEquals(0.01808, catalog.resolveExciseEurPerKwh("EE", LocalDate(2026, 11, 15)), 1e-6)
        assertEquals(0.01469, catalog.resolveExciseEurPerKwh("EE", LocalDate(2027, 2, 1)), 1e-6)
        assertEquals(0.24, catalog.resolveVatRate("EE", LocalDate(2026, 11, 15)), 1e-6)
    }
}
