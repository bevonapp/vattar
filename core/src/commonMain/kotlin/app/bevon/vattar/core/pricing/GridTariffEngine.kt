package app.bevon.vattar.core.pricing

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.min
import kotlin.math.round

@Serializable
data class GridTariffCatalog(
    val schemaVersion: String = "1.1.0",
    val lastUpdated: String = "",
    val adValoremTaxRates: Map<String, Double> = emptyMap(),
    val exciseSchedules: Map<String, List<ExciseScheduleEntry>> = emptyMap(),
    val vatSchedules: Map<String, List<VatScheduleEntry>> = emptyMap(),
    val zonePresets: Map<String, List<GridTariffPreset>> = emptyMap()
) {
    private val normalizedAdValorem: Map<String, Double> by lazy {
        adValoremTaxRates.mapKeys { it.key.uppercase() }
    }
    private val normalizedExcise: Map<String, List<ExciseScheduleEntry>> by lazy {
        exciseSchedules.mapKeys { it.key.uppercase() }
    }
    private val normalizedVat: Map<String, List<VatScheduleEntry>> by lazy {
        vatSchedules.mapKeys { it.key.uppercase() }
    }
    private val normalizedPresets: Map<String, List<GridTariffPreset>> by lazy {
        zonePresets.mapKeys { it.key.uppercase() }
    }

    fun presetsForZone(zoneCode: String): List<GridTariffPreset> =
        normalizedPresets[zoneCode.trim().uppercase()] ?: emptyList()

    fun findPreset(zoneCode: String, presetId: String?): GridTariffPreset? {
        val presets = presetsForZone(zoneCode)
        if (presets.isEmpty()) return null
        if (presetId.isNullOrBlank()) return presets.first()
        return presets.firstOrNull { it.id == presetId } ?: presets.first()
    }

    fun resolveExciseEurPerKwh(zoneCode: String, date: LocalDate): Double {
        val entries = normalizedExcise[zoneCode.trim().uppercase()].orEmpty()
        val matching = entries
            .mapNotNull { entry ->
                parseIsoDateOrNull(entry.effectiveFrom)?.let { eff -> eff to entry.exciseAndTaxEurPerKwh }
            }
            .sortedByDescending { it.first }
        return matching.firstOrNull { it.first <= date }?.second
            ?: matching.lastOrNull()?.second
            ?: 0.0
    }

    fun resolveVatRate(zoneCode: String, date: LocalDate): Double {
        val entries = normalizedVat[zoneCode.trim().uppercase()].orEmpty()
        val matching = entries
            .mapNotNull { entry ->
                parseIsoDateOrNull(entry.effectiveFrom)?.let { eff -> eff to entry.vatRate }
            }
            .sortedByDescending { it.first }
        return matching.firstOrNull { it.first <= date }?.second
            ?: matching.lastOrNull()?.second
            ?: EuropeanBiddingZones.findByCode(zoneCode).defaultVatRate
    }

    fun resolveAdValoremTaxRate(zoneCode: String): Double =
        normalizedAdValorem[zoneCode.trim().uppercase()] ?: 0.0

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun fromJson(rawJson: String): GridTariffCatalog =
            json.decodeFromString(serializer(), rawJson)

        internal fun parseIsoDateOrNull(value: String): LocalDate? {
            return try {
                LocalDate.parse(value.take(10))
            } catch (_: Exception) {
                null
            }
        }
    }
}

@Serializable
data class ExciseScheduleEntry(
    val effectiveFrom: String,
    val exciseAndTaxEurPerKwh: Double,
    val notes: String? = null
)

@Serializable
data class VatScheduleEntry(
    val effectiveFrom: String,
    val vatRate: Double,
    val notes: String? = null
)

@Serializable
data class GridTariffPreset(
    val id: String,
    val name: String,
    val dayFeeCents: Double = 0.0,
    val nightFeeCents: Double = dayFeeCents,
    val nightStartHour: Int = 22,
    val nightEndHour: Int = 7,
    val weekendIsNight: Boolean = false,
    val holidaysAreNight: Boolean = false,
    val scheduleRules: List<TariffScheduleRule> = emptyList()
)

@Serializable
data class TariffScheduleRule(
    val months: List<Int> = emptyList(),
    val dayTypes: List<String> = emptyList(),
    val daysOfWeek: List<Int> = emptyList(),
    val dst: String? = null,
    val hours: List<List<Int>> = emptyList(),
    val feeCents: Double,
    val tier: String? = null
)

/**
 * Combined grid tariff evaluation result for a single interval.
 */
data class TariffEvaluation(
    val feeCents: Double,
    val isOffPeak: Boolean,
    val tier: String? = null
)

/**
 * Declarative European grid tariff evaluator.
 * Evaluates optional priority-ordered [TariffScheduleRule] entries first,
 * then falls back to day/night/weekend/holiday tariff windows.
 */
object GridTariffEngine {

    fun isWeekend(date: LocalDate): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    fun toJsDayOfWeek(dayOfWeek: DayOfWeek): Int = when (dayOfWeek) {
        DayOfWeek.SUNDAY -> 0
        DayOfWeek.MONDAY -> 1
        DayOfWeek.TUESDAY -> 2
        DayOfWeek.WEDNESDAY -> 3
        DayOfWeek.THURSDAY -> 4
        DayOfWeek.FRIDAY -> 5
        DayOfWeek.SATURDAY -> 6
    }

    fun isInstantInDst(instant: Instant, year: Int, timeZone: TimeZone): Boolean {
        val targetOffset = timeZone.offsetAt(instant).totalSeconds
        val janOffset = timeZone.offsetAt(LocalDateTime(year, 1, 15, 12, 0).toInstant(timeZone)).totalSeconds
        val julOffset = timeZone.offsetAt(LocalDateTime(year, 7, 15, 12, 0).toInstant(timeZone)).totalSeconds
        val stdOffset = min(janOffset, julOffset)
        return targetOffset > stdOffset
    }

    fun isDateInDst(date: LocalDate, timeZone: TimeZone): Boolean {
        val noon = LocalDateTime(date.year, date.monthNumber, date.dayOfMonth, 12, 0).toInstant(timeZone)
        return isInstantInDst(noon, date.year, timeZone)
    }

    fun isHourInHalfOpenInterval(hour: Int, startHour: Int, endHour: Int): Boolean {
        if (hour !in 0..23) return false
        if (startHour == 0 && endHour == 24) return true
        val start = ((startHour % 24) + 24) % 24
        val end = ((endHour % 24) + 24) % 24
        if (start == end) return false
        return if (start > end) {
            hour >= start || hour < end
        } else {
            hour in start until end
        }
    }

    fun isNightPeriod(
        preset: GridTariffPreset,
        localHour: Int,
        isWeekend: Boolean,
        isPublicHoliday: Boolean
    ): Boolean {
        if (isPublicHoliday && preset.holidaysAreNight) return true
        if (isWeekend && preset.weekendIsNight) return true
        return isHourInHalfOpenInterval(localHour, preset.nightStartHour, preset.nightEndHour)
    }

    /**
     * Evaluates both the exact net grid fee (EUR cents/kWh) and whether the interval
     * belongs to the off-peak / night tariff bucket (respecting `scheduleRules` & `isDst`).
     */
    fun evaluateInterval(
        preset: GridTariffPreset,
        date: LocalDate,
        localHour: Int,
        isWeekend: Boolean,
        isPublicHoliday: Boolean,
        isDst: Boolean
    ): TariffEvaluation {
        val dayType = when {
            isPublicHoliday -> "holiday"
            isWeekend -> "weekend"
            else -> "weekday"
        }
        val jsDow = toJsDayOfWeek(date.dayOfWeek)

        for (rule in preset.scheduleRules) {
            if (matchesRule(rule, date.monthNumber, dayType, localHour, jsDow, isDst)) {
                val rounded = roundFeeCents(rule.feeCents)
                val tierLower = rule.tier?.lowercase().orEmpty()
                val tokens = tierLower.split('_', '-', ' ').filter { it.isNotEmpty() }.toSet()
                val isForaVazio = tierLower.contains("fora_vazio") || tierLower.contains("fora-vazio")
                val isSeasonPrefixed = tierLower.startsWith("low_season") || tierLower.startsWith("high_season")
                val offPeak = when {
                    isForaVazio -> false
                    tierLower.contains("off_peak") || "offpeak" in tokens ||
                        "night" in tokens || "valle" in tokens ||
                        "vazio" in tokens || "hc" in tokens ||
                        (!isSeasonPrefixed && "low" in tokens) -> true
                    "peak" in tokens || "day" in tokens ||
                        "punta" in tokens || "hp" in tokens ||
                        (!isSeasonPrefixed && "high" in tokens) -> false
                    preset.dayFeeCents > preset.nightFeeCents -> rounded <= roundFeeCents(preset.nightFeeCents)
                    else -> isNightPeriod(preset, localHour, isWeekend, isPublicHoliday)
                }
                return TariffEvaluation(feeCents = rounded, isOffPeak = offPeak, tier = rule.tier)
            }
        }

        val isNight = isNightPeriod(preset, localHour, isWeekend, isPublicHoliday)
        return TariffEvaluation(
            feeCents = roundFeeCents(if (isNight) preset.nightFeeCents else preset.dayFeeCents),
            isOffPeak = isNight,
            tier = if (isNight) "night" else "day"
        )
    }

    fun computeHourlyGridFeeCents(
        preset: GridTariffPreset,
        date: LocalDate,
        localHour: Int,
        isWeekend: Boolean,
        isPublicHoliday: Boolean,
        isDst: Boolean
    ): Double = evaluateInterval(preset, date, localHour, isWeekend, isPublicHoliday, isDst).feeCents

    fun computeDailyGridFeeCents(
        preset: GridTariffPreset,
        date: LocalDate,
        isWeekend: Boolean,
        isPublicHoliday: Boolean,
        timeZone: TimeZone? = null
    ): List<Double> {
        val isDst = timeZone?.let { isDateInDst(date, it) } ?: false
        return (0..23).map { hour ->
            computeHourlyGridFeeCents(preset, date, hour, isWeekend, isPublicHoliday, isDst)
        }
    }

    private fun matchesRule(
        rule: TariffScheduleRule,
        month: Int,
        dayType: String,
        hour: Int,
        jsDayOfWeek: Int,
        isDst: Boolean
    ): Boolean {
        if (rule.dst == "summer" && !isDst) return false
        if (rule.dst == "winter" && isDst) return false
        if (rule.months.isNotEmpty() && month !in rule.months) return false
        if (rule.daysOfWeek.isNotEmpty() && jsDayOfWeek !in rule.daysOfWeek) return false
        if (rule.dayTypes.isNotEmpty() && "all" !in rule.dayTypes && dayType !in rule.dayTypes) return false
        if (rule.hours.isNotEmpty()) {
            val matchedHour = rule.hours.any { interval ->
                interval.size >= 2 && isHourInHalfOpenInterval(hour, interval[0], interval[1])
            }
            if (!matchedHour) return false
        }
        return true
    }

    private fun roundFeeCents(value: Double): Double = round(value * 1000.0) / 1000.0
}
