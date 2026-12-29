package app.bevon.vattar.core.pricing

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

/**
 * Lazily loads and caches the bundled European grid tariff catalog (`gridTariffs.json`) on iOS.
 */
object BundledTariffLoader {
    @kotlin.concurrent.Volatile
    private var cachedCatalog: GridTariffCatalog? = null

    @OptIn(ExperimentalForeignApi::class)
    fun loadCatalog(): GridTariffCatalog {
        cachedCatalog?.let { return it }
        val path = NSBundle.mainBundle.pathForResource(name = "gridTariffs", ofType = "json")
            ?: throw IllegalStateException("Bundled gridTariffs.json resource not found in main bundle")
        val raw = NSString.stringWithContentsOfFile(
            path = path,
            encoding = NSUTF8StringEncoding,
            error = null
        ) ?: throw IllegalStateException("Failed to read bundled gridTariffs.json")
        return GridTariffCatalog.fromJson(raw).also { cachedCatalog = it }
    }

    fun loadCatalogFromJson(rawJson: String): GridTariffCatalog =
        GridTariffCatalog.fromJson(rawJson).also { cachedCatalog = it }
}
