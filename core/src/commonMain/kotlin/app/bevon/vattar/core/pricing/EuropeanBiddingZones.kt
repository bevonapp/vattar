package app.bevon.vattar.core.pricing

import kotlinx.serialization.Serializable

@Serializable
data class BiddingZoneInfo(
    val code: String,
    val countryCode: String,
    val displayName: String,
    val timezone: String,
    val exchange: String,
    val defaultVatRate: Double
)

/**
 * European electricity bidding zones supported for spot pricing and grid tariffs.
 */
object EuropeanBiddingZones {

    val all: List<BiddingZoneInfo> = listOf(
        BiddingZoneInfo("EE", "EE", "Estonia (EE)", "Europe/Tallinn", "Nord Pool", 0.24),
        BiddingZoneInfo("FI", "FI", "Finland (FI)", "Europe/Helsinki", "Nord Pool", 0.255),
        BiddingZoneInfo("LV", "LV", "Latvia (LV)", "Europe/Riga", "Nord Pool", 0.21),
        BiddingZoneInfo("LT", "LT", "Lithuania (LT)", "Europe/Vilnius", "Nord Pool", 0.21),
        BiddingZoneInfo("SE1", "SE", "Sweden — SE1 Luleå", "Europe/Stockholm", "Nord Pool", 0.25),
        BiddingZoneInfo("SE2", "SE", "Sweden — SE2 Sundsvall", "Europe/Stockholm", "Nord Pool", 0.25),
        BiddingZoneInfo("SE3", "SE", "Sweden — SE3 Stockholm", "Europe/Stockholm", "Nord Pool", 0.25),
        BiddingZoneInfo("SE4", "SE", "Sweden — SE4 Malmö", "Europe/Stockholm", "Nord Pool", 0.25),
        BiddingZoneInfo("NO1", "NO", "Norway — NO1 Oslo", "Europe/Oslo", "Nord Pool", 0.25),
        BiddingZoneInfo("NO2", "NO", "Norway — NO2 Kristiansand", "Europe/Oslo", "Nord Pool", 0.25),
        BiddingZoneInfo("NO3", "NO", "Norway — NO3 Trondheim", "Europe/Oslo", "Nord Pool", 0.25),
        BiddingZoneInfo("NO4", "NO", "Norway — NO4 Tromsø", "Europe/Oslo", "Nord Pool", 0.00),
        BiddingZoneInfo("NO5", "NO", "Norway — NO5 Bergen", "Europe/Oslo", "Nord Pool", 0.25),
        BiddingZoneInfo("DK1", "DK", "Denmark — DK1 West", "Europe/Copenhagen", "Nord Pool", 0.25),
        BiddingZoneInfo("DK2", "DK", "Denmark — DK2 East", "Europe/Copenhagen", "Nord Pool", 0.25),
        BiddingZoneInfo("DE-LU", "DE", "Germany / Luxembourg (DE-LU)", "Europe/Berlin", "EPEX SPOT", 0.19),
        BiddingZoneInfo("AT", "AT", "Austria (AT)", "Europe/Vienna", "EPEX SPOT", 0.20),
        BiddingZoneInfo("FR", "FR", "France (FR)", "Europe/Paris", "EPEX SPOT", 0.20),
        BiddingZoneInfo("NL", "NL", "Netherlands (NL)", "Europe/Amsterdam", "EPEX SPOT", 0.21),
        BiddingZoneInfo("BE", "BE", "Belgium (BE)", "Europe/Brussels", "EPEX SPOT", 0.06),
        BiddingZoneInfo("CH", "CH", "Switzerland (CH)", "Europe/Zurich", "EPEX SPOT", 0.081),
        BiddingZoneInfo("PL", "PL", "Poland (PL)", "Europe/Warsaw", "TGE", 0.23),
        BiddingZoneInfo("CZ", "CZ", "Czechia (CZ)", "Europe/Prague", "OTE", 0.21),
        BiddingZoneInfo("SK", "SK", "Slovakia (SK)", "Europe/Bratislava", "OKTE", 0.23),
        BiddingZoneInfo("HU", "HU", "Hungary (HU)", "Europe/Budapest", "HUPX", 0.27),
        BiddingZoneInfo("RO", "RO", "Romania (RO)", "Europe/Bucharest", "OPCOM", 0.19),
        BiddingZoneInfo("BG", "BG", "Bulgaria (BG)", "Europe/Sofia", "IBEX", 0.20),
        BiddingZoneInfo("SI", "SI", "Slovenia (SI)", "Europe/Ljubljana", "BSP SouthPool", 0.22),
        BiddingZoneInfo("HR", "HR", "Croatia (HR)", "Europe/Zagreb", "CROPEX", 0.13),
        BiddingZoneInfo("GR", "GR", "Greece (GR)", "Europe/Athens", "HEnEx", 0.06),
        BiddingZoneInfo("ES", "ES", "Spain (ES)", "Europe/Madrid", "OMIE", 0.21),
        BiddingZoneInfo("PT", "PT", "Portugal (PT)", "Europe/Lisbon", "OMIE", 0.23),
        BiddingZoneInfo("IT-NORTH", "IT", "Italy — North (IT-North)", "Europe/Rome", "GME", 0.10),
        BiddingZoneInfo("IT-CENTRE-NORTH", "IT", "Italy — Centre-North", "Europe/Rome", "GME", 0.10),
        BiddingZoneInfo("IT-CENTRE-SOUTH", "IT", "Italy — Centre-South", "Europe/Rome", "GME", 0.10),
        BiddingZoneInfo("IT-SOUTH", "IT", "Italy — South", "Europe/Rome", "GME", 0.10),
        BiddingZoneInfo("IT-SICILY", "IT", "Italy — Sicily", "Europe/Rome", "GME", 0.10),
        BiddingZoneInfo("IT-SARDINIA", "IT", "Italy — Sardinia", "Europe/Rome", "GME", 0.10)
    )

    private val byCode: Map<String, BiddingZoneInfo> = all.associateBy { it.code.uppercase() }

    fun findByCodeOrNull(code: String): BiddingZoneInfo? =
        byCode[code.trim().uppercase()]

    fun findByCode(code: String): BiddingZoneInfo =
        findByCodeOrNull(code) ?: byCode.getValue("EE")

    /**
     * Infers a sensible default bidding zone from the device's IANA timezone ID.
     */
    fun resolveDefaultFromTimezone(timezoneId: String): BiddingZoneInfo {
        return when (timezoneId) {
            "Europe/Tallinn" -> findByCode("EE")
            "Europe/Helsinki" -> findByCode("FI")
            "Europe/Riga" -> findByCode("LV")
            "Europe/Vilnius" -> findByCode("LT")
            "Europe/Stockholm" -> findByCode("SE3")
            "Europe/Oslo" -> findByCode("NO1")
            "Europe/Copenhagen" -> findByCode("DK2")
            "Europe/Berlin", "Europe/Luxembourg" -> findByCode("DE-LU")
            "Europe/Vienna" -> findByCode("AT")
            "Europe/Paris" -> findByCode("FR")
            "Europe/Amsterdam" -> findByCode("NL")
            "Europe/Brussels" -> findByCode("BE")
            "Europe/Zurich" -> findByCode("CH")
            "Europe/Warsaw" -> findByCode("PL")
            "Europe/Prague" -> findByCode("CZ")
            "Europe/Bratislava" -> findByCode("SK")
            "Europe/Budapest" -> findByCode("HU")
            "Europe/Bucharest" -> findByCode("RO")
            "Europe/Sofia" -> findByCode("BG")
            "Europe/Ljubljana" -> findByCode("SI")
            "Europe/Zagreb" -> findByCode("HR")
            "Europe/Athens" -> findByCode("GR")
            "Europe/Madrid" -> findByCode("ES")
            "Europe/Lisbon" -> findByCode("PT")
            "Europe/Rome" -> findByCode("IT-NORTH")
            else -> findByCode("EE")
        }
    }
}
