package app.bevon.vattar.core.pricing

import kotlin.test.Test
import kotlin.test.assertTrue

class BundledTariffLoaderTest {

    @Test
    fun bundledGridTariffsCoversEverySupportedEuropeanBiddingZone() {
        val catalog = BundledTariffLoader.loadCatalog()
        for (zone in EuropeanBiddingZones.all) {
            val presets = catalog.presetsForZone(zone.code)
            assertTrue(
                presets.isNotEmpty(),
                "Expected at least one grid tariff preset in gridTariffs.json for zone ${zone.code}"
            )
        }
    }
}
