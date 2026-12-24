package app.bevon.vattar.core.pricing

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * Pure-Kotlin European national public holiday evaluator.
 * Handles both fixed calendar holidays and movable Easter-derived holidays
 * so night/holiday grid tariffs apply accurately across Europe.
 */
object EuropeanPublicHolidays {

    private val fixedHolidaysByCountry: Map<String, Set<Pair<Int, Int>>> = mapOf(
        "EE" to setOf(
            1 to 1,   // New Year's Day
            2 to 24,  // Independence Day
            5 to 1,   // Spring Day
            6 to 23,  // Victory Day
            6 to 24,  // Midsummer Day
            8 to 20,  // Day of Restoration of Independence
            12 to 24, // Christmas Eve
            12 to 25, // Christmas Day
            12 to 26  // Boxing Day
        ),
        "FI" to setOf(
            1 to 1, 1 to 6, 5 to 1, 12 to 6, 12 to 24, 12 to 25, 12 to 26
        ),
        "LV" to setOf(
            1 to 1, 5 to 1, 5 to 4, 6 to 23, 6 to 24, 11 to 18, 12 to 24, 12 to 25, 12 to 26, 12 to 31
        ),
        "LT" to setOf(
            1 to 1, 2 to 16, 3 to 11, 5 to 1, 6 to 24, 7 to 6, 8 to 15, 11 to 1, 11 to 2, 12 to 24, 12 to 25, 12 to 26
        ),
        "SE" to setOf(
            1 to 1, 1 to 6, 5 to 1, 6 to 6, 12 to 24, 12 to 25, 12 to 26, 12 to 31
        ),
        "NO" to setOf(
            1 to 1, 5 to 1, 5 to 17, 12 to 25, 12 to 26
        ),
        "DK" to setOf(
            1 to 1, 6 to 5, 12 to 24, 12 to 25, 12 to 26
        ),
        "DE" to setOf(
            1 to 1, 5 to 1, 10 to 3, 12 to 25, 12 to 26
        ),
        "AT" to setOf(
            1 to 1, 1 to 6, 5 to 1, 8 to 15, 10 to 26, 11 to 1, 12 to 8, 12 to 25, 12 to 26
        ),
        "FR" to setOf(
            1 to 1, 5 to 1, 5 to 8, 7 to 14, 8 to 15, 11 to 1, 11 to 11, 12 to 25
        ),
        "NL" to setOf(
            1 to 1, 4 to 27, 5 to 5, 12 to 25, 12 to 26
        ),
        "BE" to setOf(
            1 to 1, 5 to 1, 7 to 21, 8 to 15, 11 to 1, 11 to 11, 12 to 25
        ),
        "CH" to setOf(
            1 to 1, 8 to 1, 12 to 25, 12 to 26
        ),
        "PL" to setOf(
            1 to 1, 1 to 6, 5 to 1, 5 to 3, 8 to 15, 11 to 1, 11 to 11, 12 to 24, 12 to 25, 12 to 26
        ),
        "ES" to setOf(
            1 to 1, 1 to 6, 5 to 1, 8 to 15, 10 to 12, 11 to 1, 12 to 6, 12 to 8, 12 to 25
        ),
        "PT" to setOf(
            1 to 1, 4 to 25, 5 to 1, 6 to 10, 8 to 15, 10 to 5, 11 to 1, 12 to 1, 12 to 8, 12 to 25
        )
    )

    private val defaultFixedHolidays: Set<Pair<Int, Int>> = setOf(
        1 to 1, 5 to 1, 12 to 25, 12 to 26
    )

    private val ascensionCountries = setOf("FI", "SE", "NO", "DK", "DE", "NL", "BE", "FR", "AT", "CH")
    private val pentecostSundayCountries = setOf("EE", "FI", "SE", "NO", "PL")
    private val whitMondayCountries = setOf("NO", "DK", "DE", "NL", "BE", "FR", "AT", "CH")

    /**
     * Anonymous Gregorian algorithm (Meeus/Jones/Butcher) for Easter Sunday.
     */
    fun computeEasterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = ((h + l - 7 * m + 114) % 31) + 1
        return LocalDate(year, month, day)
    }

    /**
     * Returns true if [date] is a national public holiday in [countryCode] (ISO-2 or bidding zone like "SE3").
     */
    fun isPublicHoliday(date: LocalDate, countryCode: String): Boolean {
        val cc = countryCode.uppercase().take(2)
        val monthDay = date.monthNumber to date.dayOfMonth
        val fixed = fixedHolidaysByCountry[cc] ?: defaultFixedHolidays
        if (monthDay in fixed) return true

        val easter = computeEasterSunday(date.year)
        val goodFriday = easter.plus(-2, DateTimeUnit.DAY)
        val easterMonday = easter.plus(1, DateTimeUnit.DAY)
        val ascensionDay = easter.plus(39, DateTimeUnit.DAY)
        val pentecostSunday = easter.plus(49, DateTimeUnit.DAY)
        val whitMonday = easter.plus(50, DateTimeUnit.DAY)

        return when (date) {
            goodFriday -> true
            easter -> true
            easterMonday -> cc != "EE"
            ascensionDay -> cc in ascensionCountries
            pentecostSunday -> cc in pentecostSundayCountries
            whitMonday -> cc in whitMondayCountries
            else -> false
        }
    }
}
