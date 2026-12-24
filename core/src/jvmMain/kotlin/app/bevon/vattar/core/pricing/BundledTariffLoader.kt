package app.bevon.vattar.core.pricing

/**
 * Loads the bundled European grid tariff catalog (`vattar/gridTariffs.json`) on JVM / Android.
 */
object BundledTariffLoader {
    fun loadCatalog(): GridTariffCatalog {
        val stream = BundledTariffLoader::class.java.classLoader
            ?.getResourceAsStream("vattar/gridTariffs.json")
            ?: throw IllegalStateException("Bundled vattar/gridTariffs.json resource not found")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return GridTariffCatalog.fromJson(raw)
    }
}
