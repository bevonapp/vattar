package app.bevon.vattar.core.pricing

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * Pure-Kotlin European national public holiday evaluator.
 * Handles fixed calendar holidays, country-specific Gregorian Easter holidays,
 * Nordic movable Saturday holidays, Spain's fixed-only CNMC 2.0TD rule, and
 * Orthodox Easter (GR, RO, BG, RS).
 */
object EuropeanPublicHolidays {

    private val fixedHolidaysByCountry: Map<String, Set<Pair<Int, Int>>> = mapOf(
        "EE" to setOf(1 to 1, 2 to 24, 5 to 1, 6 to 23, 6 to 24, 8 to 20, 12 to 24, 12 to 25, 12 to 26),
        "FI" to setOf(1 to 1, 1 to 6, 5 to 1, 12 to 6, 12 to 24, 12 to 25, 12 to 26),
        "LV" to setOf(1 to 1, 5 to 1, 5 to 4, 6 to 23, 6 to 24, 11 to 18, 12 to 24, 12 to 25, 12 to 26),
        "LT" to setOf(1 to 1, 2 to 16, 3 to 11, 5 to 1, 6 to 24, 7 to 6, 8 to 15, 11 to 1, 11 to 2, 12 to 24, 12 to 25, 12 to 26),
        "SE" to setOf(1 to 1, 1 to 6, 5 to 1, 6 to 6, 12 to 24, 12 to 25, 12 to 26, 12 to 31),
        "NO" to setOf(1 to 1, 5 to 1, 5 to 17, 12 to 25, 12 to 26),
        "DK" to setOf(1 to 1, 12 to 25, 12 to 26),
        "DE" to setOf(1 to 1, 5 to 1, 10 to 3, 12 to 25, 12 to 26),
        "AT" to setOf(1 to 1, 1 to 6, 5 to 1, 8 to 15, 10 to 26, 11 to 1, 12 to 8, 12 to 25, 12 to 26),
        "CH" to setOf(1 to 1, 8 to 1, 12 to 25, 12 to 26),
        "FR" to setOf(1 to 1, 5 to 1, 5 to 8, 7 to 14, 8 to 15, 11 to 1, 11 to 11, 12 to 25),
        "NL" to setOf(1 to 1, 4 to 27, 5 to 5, 12 to 25, 12 to 26),
        "BE" to setOf(1 to 1, 5 to 1, 7 to 21, 8 to 15, 11 to 1, 11 to 11, 12 to 25),
        "GB" to setOf(1 to 1, 12 to 25, 12 to 26),
        "IE" to setOf(1 to 1, 3 to 17, 12 to 25, 12 to 26),
        // Spain CNMC Circular 3/2020: only the 9 fixed non-replaceable national holidays count as 2.0TD P3
        "ES" to setOf(1 to 1, 1 to 6, 5 to 1, 8 to 15, 10 to 12, 11 to 1, 12 to 6, 12 to 8, 12 to 25),
        "PT" to setOf(1 to 1, 4 to 25, 5 to 1, 6 to 10, 8 to 15, 10 to 5, 11 to 1, 12 to 1, 12 to 8, 12 to 25),
        "IT" to setOf(1 to 1, 1 to 6, 4 to 25, 5 to 1, 6 to 2, 8 to 15, 11 to 1, 12 to 8, 12 to 25, 12 to 26),
        "PL" to setOf(1 to 1, 1 to 6, 5 to 1, 5 to 3, 8 to 15, 11 to 1, 11 to 11, 12 to 24, 12 to 25, 12 to 26),
        "CZ" to setOf(1 to 1, 5 to 1, 5 to 8, 7 to 5, 7 to 6, 9 to 28, 10 to 28, 11 to 17, 12 to 24, 12 to 25, 12 to 26),
        "SK" to setOf(1 to 1, 1 to 6, 5 to 1, 5 to 8, 7 to 5, 8 to 29, 11 to 1, 11 to 17, 12 to 24, 12 to 25, 12 to 26),
        "HU" to setOf(1 to 1, 3 to 15, 5 to 1, 8 to 20, 10 to 23, 11 to 1, 12 to 25, 12 to 26),
        "RO" to setOf(1 to 1, 1 to 2, 1 to 6, 1 to 7, 1 to 24, 5 to 1, 6 to 1, 8 to 15, 11 to 30, 12 to 1, 12 to 25, 12 to 26),
        "BG" to setOf(1 to 1, 3 to 3, 5 to 1, 5 to 6, 5 to 24, 9 to 6, 9 to 22, 12 to 24, 12 to 25, 12 to 26),
        "SI" to setOf(1 to 1, 1 to 2, 2 to 8, 4 to 27, 5 to 1, 5 to 2, 6 to 25, 8 to 15, 10 to 31, 11 to 1, 12 to 25, 12 to 26),
        "HR" to setOf(1 to 1, 1 to 6, 5 to 1, 5 to 30, 6 to 22, 8 to 5, 8 to 15, 11 to 1, 11 to 18, 12 to 25, 12 to 26),
        "GR" to setOf(1 to 1, 1 to 6, 3 to 25, 5 to 1, 8 to 15, 10 to 28, 12 to 25, 12 to 26),
        "RS" to setOf(1 to 1, 1 to 2, 1 to 7, 2 to 15, 2 to 16, 5 to 1, 5 to 2, 11 to 11)
    )

    private val defaultFixedHolidays: Set<Pair<Int, Int>> = setOf(1 to 1, 5 to 1, 12 to 25, 12 to 26)

    private val maundyThursdayCountries = setOf("NO", "DK")
    private val goodFridayCountries = setOf("EE", "FI", "LV", "SE", "NO", "DK", "DE", "CH", "NL", "GB", "PT", "CZ", "SK", "HU")
    private val easterMondayCountries = setOf("FI", "LV", "LT", "SE", "NO", "DK", "DE", "AT", "CH", "FR", "NL", "BE", "GB", "IE", "IT", "PL", "CZ", "SK", "HU", "SI", "HR")
    private val ascensionCountries = setOf("FI", "SE", "NO", "DK", "DE", "NL", "BE", "FR", "AT", "CH")
    private val pentecostSundayCountries = setOf("EE", "FI", "SE", "NO", "PL")
    private val whitMondayCountries = setOf("NO", "DK", "DE", "NL", "BE", "FR", "AT", "CH")
    private val corpusChristiCountries = setOf("PL", "PT", "AT", "HR")
    private val orthodoxEasterCountries = setOf("GR", "RO", "BG", "RS")

    /**
     * Anonymous Gregorian algorithm (Meeus/Jones/Butcher) for Western Easter Sunday.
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
        val k = c % 100 % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = ((h + l - 7 * m + 114) % 31) + 1
        return LocalDate(year, month, day)
    }

    /**
     * Meeus Julian algorithm converted to Gregorian calendar for Orthodox Easter Sunday (1900..2099).
     */
    fun computeOrthodoxEasterSunday(year: Int): LocalDate {
        val a = year % 4
        val b = year % 7
        val c = year % 19
        val d = (19 * c + 15) % 30
        val e = (2 * a + 4 * b - d + 34) % 7
        val month = (d + e + 114) / 31
        val day = ((d + e + 114) % 31) + 1
        val julianDate = LocalDate(year, month, day)
        // Julian-to-Gregorian offset is 13 days for 1900..2099
        return julianDate.plus(13, DateTimeUnit.DAY)
    }

    fun resolveCountryCode(zoneOrCountry: String): String {
        val upper = zoneOrCountry.trim().uppercase()
        return when {
            upper.startsWith("SE") -> "SE"
            upper.startsWith("NO") -> "NO"
            upper.startsWith("DK") -> "DK"
            upper.startsWith("IT-") -> "IT"
            upper == "DE-LU" -> "DE"
            upper == "IE-SEM" -> "IE"
            else -> upper.take(2)
        }
    }

    fun isPublicHoliday(date: LocalDate, countryOrZoneCode: String): Boolean {
        val cc = resolveCountryCode(countryOrZoneCode)
        val monthDay = date.monthNumber to date.dayOfMonth
        val fixed = fixedHolidaysByCountry[cc] ?: defaultFixedHolidays
        if (monthDay in fixed) return true

        // Spain 2.0TD counts ONLY the 9 fixed national holidays (no Good Friday / Easter Monday)
        if (cc == "ES") return false

        // Nordic movable Saturday holidays: All Saints' Day (Sat Oct 31..Nov 6) & Midsummer (Sat Jun 20..26)
        if (cc == "FI" || cc == "SE") {
            if (date.dayOfWeek == DayOfWeek.SATURDAY) {
                val isAllSaints = (date.monthNumber == 10 && date.dayOfMonth == 31) ||
                    (date.monthNumber == 11 && date.dayOfMonth in 1..6)
                val isMidsummer = date.monthNumber == 6 && date.dayOfMonth in 20..26
                if (isAllSaints || isMidsummer) return true
            }
        }

        if (cc in orthodoxEasterCountries) {
            val orthoEaster = computeOrthodoxEasterSunday(date.year)
            return when (date) {
                orthoEaster.plus(-2, DateTimeUnit.DAY) -> true // Orthodox Good Friday
                orthoEaster -> true
                orthoEaster.plus(1, DateTimeUnit.DAY) -> true  // Orthodox Easter Monday
                orthoEaster.plus(49, DateTimeUnit.DAY) -> cc == "RO" || cc == "GR"
                orthoEaster.plus(50, DateTimeUnit.DAY) -> cc == "RO" || cc == "GR"
                else -> false
            }
        }

        val easter = computeEasterSunday(date.year)
        return when (date) {
            easter.plus(-3, DateTimeUnit.DAY) -> cc in maundyThursdayCountries
            easter.plus(-2, DateTimeUnit.DAY) -> cc in goodFridayCountries
            easter -> true
            easter.plus(1, DateTimeUnit.DAY) -> cc in easterMondayCountries
            easter.plus(39, DateTimeUnit.DAY) -> cc in ascensionCountries
            easter.plus(49, DateTimeUnit.DAY) -> cc in pentecostSundayCountries
            easter.plus(50, DateTimeUnit.DAY) -> cc in whitMondayCountries
            easter.plus(60, DateTimeUnit.DAY) -> cc in corpusChristiCountries
            else -> false
        }
    }
}
