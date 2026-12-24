package app.bevon.vattar.core.pricing

/**
 * Lazily loads and caches the bundled European grid tariff catalog (`vattar/gridTariffs.json`) on JVM / Android.
 */
object BundledTariffLoader {
    private val cachedCatalog: GridTariffCatalog by lazy {
        val stream = BundledTariffLoader::class.java.classLoader
            ?.getResourceAsStream("vattar/gridTariffs.json")
            ?: throw IllegalStateException("Bundled vattar/gridTariffs.json resource not found")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        GridTariffCatalog.fromJson(raw)
    }

    fun loadCatalog(): GridTariffCatalog = cachedCatalog
}
