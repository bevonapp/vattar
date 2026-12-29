package app.bevon.vattar.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.bevon.vattar.R
import app.bevon.vattar.core.billing.BillingConfig
import app.bevon.vattar.core.billing.EnergyPricingMode
import app.bevon.vattar.core.billing.FixedFeeItem
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.meter.ShellyCloudAdapter
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.vattarDataStore by preferencesDataStore(name = "vattar_settings")

@Serializable
data class MeterPricingOverride(
    val biddingZone: String? = null,
    val tariffPresetId: String? = null,
    val energyPricingMode: EnergyPricingMode = EnergyPricingMode.SPOT,
    val fixedEnergyFlatCentsPerKwh: Double = 0.0,
    val fixedEnergyDayCentsPerKwh: Double = 0.0,
    val fixedEnergyNightCentsPerKwh: Double = 0.0,
    val fixedEnergyNightStartHour: Int = 22,
    val fixedEnergyNightEndHour: Int = 7,
    val supplierMarginCentsPerKwh: Double = 0.0,
    val useCustomGridFees: Boolean = false,
    val customDayGridFeeCents: Double = 0.0,
    val customNightGridFeeCents: Double = 0.0
)

data class AppSettings(
    val biddingZone: String,
    val tariffPresetId: String?,
    val billingBucketSeconds: Int = 900,
    val useCustomGridFees: Boolean = false,
    val customDayGridFeeCents: Double = 0.0,
    val customNightGridFeeCents: Double = 0.0,
    val energyPricingMode: EnergyPricingMode = EnergyPricingMode.SPOT,
    val fixedEnergyFlatCentsPerKwh: Double = 0.0,
    val fixedEnergyDayCentsPerKwh: Double = 0.0,
    val fixedEnergyNightCentsPerKwh: Double = 0.0,
    val fixedEnergyNightStartHour: Int = 22,
    val fixedEnergyNightEndHour: Int = 7,
    val supplierMarginCentsPerKwh: Double,
    val fixedFeeLabel: String,
    val fixedFeeAmountEur: Double,
    val headerInfo: InvoiceHeaderInfo,
    val knownMeterHosts: Set<String>,
    val meterCustomNames: Map<String, String> = emptyMap(),
    val meterRecipients: Map<String, String> = emptyMap(),
    val meterPricingOverrides: Map<String, MeterPricingOverride> = emptyMap(),
    val shellyCloudServerUrl: String = "",
    val shellyCloudAuthKey: String = ""
) {
    val hasShellyCloudCredentials: Boolean
        get() = ShellyCloudAdapter.isValidConfiguration(shellyCloudServerUrl, shellyCloudAuthKey)

    fun customNameForMeter(meterId: String): String? =
        lookupByMeterIdOrMac(meterCustomNames, meterId)

    fun recipientForMeter(meterId: String): String? =
        lookupByMeterIdOrMac(meterRecipients, meterId)

    fun pricingOverrideForMeter(meterId: String): MeterPricingOverride? =
        lookupByMeterIdOrMac(meterPricingOverrides, meterId)

    fun billingConfigForMeter(meterId: String, defaultFixedFeeLabel: String): BillingConfig {
        val base = toBillingConfig(defaultFixedFeeLabel)
        val override = pricingOverrideForMeter(meterId) ?: return base
        val safeMargin = if (override.supplierMarginCentsPerKwh.isFinite() && override.supplierMarginCentsPerKwh >= 0.0) {
            override.supplierMarginCentsPerKwh / 100.0
        } else {
            0.0
        }
        return base.copy(
            biddingZone = override.biddingZone?.takeIf { it.isNotBlank() } ?: base.biddingZone,
            tariffPresetId = if (override.useCustomGridFees) null else (override.tariffPresetId ?: base.tariffPresetId),
            energyPricingMode = override.energyPricingMode,
            fixedEnergyFlatCentsPerKwh = override.fixedEnergyFlatCentsPerKwh,
            fixedEnergyDayCentsPerKwh = override.fixedEnergyDayCentsPerKwh,
            fixedEnergyNightCentsPerKwh = override.fixedEnergyNightCentsPerKwh,
            fixedEnergyNightStartHour = override.fixedEnergyNightStartHour.coerceIn(0, 23),
            fixedEnergyNightEndHour = override.fixedEnergyNightEndHour.coerceIn(0, 23),
            supplierMarginEurPerKwh = safeMargin,
            customDayGridFeeCents = if (override.useCustomGridFees) override.customDayGridFeeCents else null,
            customNightGridFeeCents = if (override.useCustomGridFees) override.customNightGridFeeCents else null
        )
    }
    fun toBillingConfig(defaultFixedFeeLabel: String): BillingConfig {
        val safeMargin = if (supplierMarginCentsPerKwh.isFinite() && supplierMarginCentsPerKwh >= 0.0) {
            supplierMarginCentsPerKwh / 100.0
        } else {
            0.0
        }
        val fixedFees = if (fixedFeeAmountEur.isFinite() && fixedFeeAmountEur > 0.0) {
            listOf(
                FixedFeeItem(
                    label = fixedFeeLabel.ifBlank { defaultFixedFeeLabel },
                    amountExclVatEur = fixedFeeAmountEur
                )
            )
        } else {
            emptyList()
        }
        return BillingConfig(
            biddingZone = biddingZone,
            tariffPresetId = tariffPresetId,
            customDayGridFeeCents = if (useCustomGridFees) customDayGridFeeCents else null,
            customNightGridFeeCents = if (useCustomGridFees) customNightGridFeeCents else null,
            energyPricingMode = energyPricingMode,
            fixedEnergyFlatCentsPerKwh = fixedEnergyFlatCentsPerKwh,
            fixedEnergyDayCentsPerKwh = fixedEnergyDayCentsPerKwh,
            fixedEnergyNightCentsPerKwh = fixedEnergyNightCentsPerKwh,
            fixedEnergyNightStartHour = fixedEnergyNightStartHour,
            fixedEnergyNightEndHour = fixedEnergyNightEndHour,
            supplierMarginEurPerKwh = safeMargin,
            fixedMonthlyFees = fixedFees
        )
    }
}

/**
 * Lightweight stateless preferences store (no billing history is retained in the app).
 */
class SettingsRepository(private val context: Context) {

    private val defaultZone = EuropeanBiddingZones.resolveDefaultFromTimezone(
        TimeZone.currentSystemDefault().id
    ).code

    val settingsFlow: Flow<AppSettings> = context.vattarDataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            val modeName = prefs[KEY_ENERGY_PRICING_MODE]
            val mode = EnergyPricingMode.entries.firstOrNull { it.name == modeName } ?: EnergyPricingMode.SPOT
            AppSettings(
                biddingZone = prefs[KEY_BIDDING_ZONE] ?: defaultZone,
                tariffPresetId = prefs[KEY_TARIFF_PRESET],
                billingBucketSeconds = if (prefs[KEY_BILLING_BUCKET_SECONDS] == 3600) 3600 else 900,
                useCustomGridFees = prefs[KEY_USE_CUSTOM_GRID] ?: false,
                customDayGridFeeCents = prefs[KEY_CUSTOM_GRID_DAY]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                customNightGridFeeCents = prefs[KEY_CUSTOM_GRID_NIGHT]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                energyPricingMode = mode,
                fixedEnergyFlatCentsPerKwh = prefs[KEY_FIXED_ENERGY_FLAT]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                fixedEnergyDayCentsPerKwh = prefs[KEY_FIXED_ENERGY_DAY]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                fixedEnergyNightCentsPerKwh = prefs[KEY_FIXED_ENERGY_NIGHT]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                fixedEnergyNightStartHour = (prefs[KEY_FIXED_NIGHT_START] ?: 22).coerceIn(0, 23),
                fixedEnergyNightEndHour = (prefs[KEY_FIXED_NIGHT_END] ?: 7).coerceIn(0, 23),
                supplierMarginCentsPerKwh = prefs[KEY_MARGIN_CENTS]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                fixedFeeLabel = prefs[KEY_FIXED_FEE_LABEL] ?: "",
                fixedFeeAmountEur = prefs[KEY_FIXED_FEE_AMOUNT]?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                headerInfo = InvoiceHeaderInfo(
                    senderName = prefs[KEY_SENDER_NAME] ?: "",
                    senderIban = prefs[KEY_SENDER_IBAN] ?: "",
                    recipientName = prefs[KEY_RECIPIENT_NAME] ?: "",
                    paymentTermsDays = (prefs[KEY_PAYMENT_TERMS] ?: 14).coerceIn(1, 90)
                ),
                knownMeterHosts = prefs[KEY_KNOWN_HOSTS] ?: emptySet(),
                meterCustomNames = decodeStringMap(prefs[KEY_METER_CUSTOM_NAMES]),
                meterRecipients = decodeStringMap(prefs[KEY_METER_RECIPIENTS]),
                meterPricingOverrides = decodePricingOverrides(prefs[KEY_METER_PRICING_OVERRIDES]),
                shellyCloudServerUrl = prefs[KEY_SHELLY_CLOUD_URL] ?: "",
                shellyCloudAuthKey = SecretBox.decrypt(prefs[KEY_SHELLY_CLOUD_KEY] ?: "")
            )
        }

    fun defaultFixedFeeLabel(): String = context.getString(R.string.default_fixed_fee_label)

    suspend fun saveMeterMetadata(
        meterId: String,
        customName: String,
        recipientName: String,
        pricingOverride: MeterPricingOverride? = null
    ) {
        val hexSuffix = extractHexDeviceSuffix(meterId)
        fun <T> MutableMap<String, T>.removeMatchingIds() {
            remove(meterId)
            if (hexSuffix != null) {
                keys.filter { extractHexDeviceSuffix(it) == hexSuffix }.forEach { remove(it) }
            }
        }
        context.vattarDataStore.edit { prefs ->
            val names = decodeStringMap(prefs[KEY_METER_CUSTOM_NAMES]).toMutableMap()
            names.removeMatchingIds()
            val cleanName = sanitizeText(customName)
            if (cleanName.isNotBlank()) names[meterId] = cleanName
            prefs[KEY_METER_CUSTOM_NAMES] = json.encodeToString(names)

            val recipients = decodeStringMap(prefs[KEY_METER_RECIPIENTS]).toMutableMap()
            recipients.removeMatchingIds()
            val cleanRecipient = sanitizeText(recipientName)
            if (cleanRecipient.isNotBlank()) recipients[meterId] = cleanRecipient
            prefs[KEY_METER_RECIPIENTS] = json.encodeToString(recipients)

            val overrides = decodePricingOverrides(prefs[KEY_METER_PRICING_OVERRIDES]).toMutableMap()
            overrides.removeMatchingIds()
            if (pricingOverride != null) {
                overrides[meterId] = pricingOverride
            }
            prefs[KEY_METER_PRICING_OVERRIDES] = json.encodeToString(overrides)
        }
    }

    suspend fun savePricingAndHeader(
        biddingZone: String,
        tariffPresetId: String?,
        billingBucketSeconds: Int = 900,
        useCustomGridFees: Boolean,
        customDayGridFeeCents: Double,
        customNightGridFeeCents: Double,
        energyPricingMode: EnergyPricingMode,
        fixedEnergyFlatCentsPerKwh: Double,
        fixedEnergyDayCentsPerKwh: Double,
        fixedEnergyNightCentsPerKwh: Double,
        fixedEnergyNightStartHour: Int,
        fixedEnergyNightEndHour: Int,
        supplierMarginCentsPerKwh: Double,
        fixedFeeLabel: String,
        fixedFeeAmountEur: Double,
        headerInfo: InvoiceHeaderInfo,
        shellyCloudServerUrl: String = "",
        shellyCloudAuthKey: String = ""
    ) {
        fun cleanPos(v: Double) = if (v.isFinite() && v >= 0.0) v else 0.0
        context.vattarDataStore.edit { prefs ->
            prefs[KEY_BIDDING_ZONE] = biddingZone
            if (tariffPresetId.isNullOrBlank()) {
                prefs.remove(KEY_TARIFF_PRESET)
            } else {
                prefs[KEY_TARIFF_PRESET] = tariffPresetId
            }
            prefs[KEY_BILLING_BUCKET_SECONDS] = if (billingBucketSeconds == 3600) 3600 else 900
            prefs[KEY_USE_CUSTOM_GRID] = useCustomGridFees
            prefs[KEY_CUSTOM_GRID_DAY] = cleanPos(customDayGridFeeCents)
            prefs[KEY_CUSTOM_GRID_NIGHT] = cleanPos(customNightGridFeeCents)
            prefs[KEY_ENERGY_PRICING_MODE] = energyPricingMode.name
            prefs[KEY_FIXED_ENERGY_FLAT] = cleanPos(fixedEnergyFlatCentsPerKwh)
            prefs[KEY_FIXED_ENERGY_DAY] = cleanPos(fixedEnergyDayCentsPerKwh)
            prefs[KEY_FIXED_ENERGY_NIGHT] = cleanPos(fixedEnergyNightCentsPerKwh)
            prefs[KEY_FIXED_NIGHT_START] = fixedEnergyNightStartHour.coerceIn(0, 23)
            prefs[KEY_FIXED_NIGHT_END] = fixedEnergyNightEndHour.coerceIn(0, 23)
            prefs[KEY_MARGIN_CENTS] = cleanPos(supplierMarginCentsPerKwh)
            prefs[KEY_FIXED_FEE_LABEL] = sanitizeText(fixedFeeLabel)
            prefs[KEY_FIXED_FEE_AMOUNT] = cleanPos(fixedFeeAmountEur)
            prefs[KEY_SENDER_NAME] = sanitizeText(headerInfo.senderName)
            prefs[KEY_SENDER_IBAN] = sanitizeText(headerInfo.senderIban)
            prefs[KEY_RECIPIENT_NAME] = sanitizeText(headerInfo.recipientName)
            prefs[KEY_PAYMENT_TERMS] = headerInfo.paymentTermsDays.coerceIn(1, 90)

            val cleanUrl = shellyCloudServerUrl.trim().take(128)
            val cleanKey = shellyCloudAuthKey.trim().filterNot { it.isWhitespace() || it.isISOControl() }.take(512)
            if (cleanUrl.isBlank() && cleanKey.isBlank()) {
                prefs.remove(KEY_SHELLY_CLOUD_URL)
                prefs.remove(KEY_SHELLY_CLOUD_KEY)
            } else {
                prefs[KEY_SHELLY_CLOUD_URL] = cleanUrl
                val encryptedKey = SecretBox.encrypt(cleanKey)
                if (encryptedKey.isBlank()) {
                    prefs.remove(KEY_SHELLY_CLOUD_KEY)
                } else {
                    prefs[KEY_SHELLY_CLOUD_KEY] = encryptedKey
                }
            }
        }
    }

    suspend fun rememberMeterHosts(hostSpecs: Set<String>) {
        if (hostSpecs.isEmpty()) return
        context.vattarDataStore.edit { prefs ->
            val current = prefs[KEY_KNOWN_HOSTS] ?: emptySet()
            prefs[KEY_KNOWN_HOSTS] = (current + hostSpecs).take(20).toSet()
        }
    }

    private fun decodeStringMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            json.decodeFromString<Map<String, String>>(raw)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun decodePricingOverrides(raw: String?): Map<String, MeterPricingOverride> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            json.decodeFromString<Map<String, MeterPricingOverride>>(raw)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun sanitizeText(input: String): String {
        // Strip control chars and BiDi override/isolate/mark characters
        return input
            .filterNot { ch ->
                ch.isISOControl() ||
                    ch == '\u200E' || ch == '\u200F' || ch == '\u061C' ||
                    ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
            }
            .trim()
            .take(120)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val KEY_BIDDING_ZONE = stringPreferencesKey("bidding_zone")
        private val KEY_TARIFF_PRESET = stringPreferencesKey("tariff_preset")
        private val KEY_BILLING_BUCKET_SECONDS = intPreferencesKey("billing_bucket_seconds")
        private val KEY_USE_CUSTOM_GRID = booleanPreferencesKey("use_custom_grid_fees")
        private val KEY_CUSTOM_GRID_DAY = doublePreferencesKey("custom_grid_day_cents")
        private val KEY_CUSTOM_GRID_NIGHT = doublePreferencesKey("custom_grid_night_cents")
        private val KEY_ENERGY_PRICING_MODE = stringPreferencesKey("energy_pricing_mode")
        private val KEY_FIXED_ENERGY_FLAT = doublePreferencesKey("fixed_energy_flat_cents")
        private val KEY_FIXED_ENERGY_DAY = doublePreferencesKey("fixed_energy_day_cents")
        private val KEY_FIXED_ENERGY_NIGHT = doublePreferencesKey("fixed_energy_night_cents")
        private val KEY_FIXED_NIGHT_START = intPreferencesKey("fixed_energy_night_start")
        private val KEY_FIXED_NIGHT_END = intPreferencesKey("fixed_energy_night_end")
        private val KEY_MARGIN_CENTS = doublePreferencesKey("margin_cents")
        private val KEY_FIXED_FEE_LABEL = stringPreferencesKey("fixed_fee_label")
        private val KEY_FIXED_FEE_AMOUNT = doublePreferencesKey("fixed_fee_amount")
        private val KEY_SENDER_NAME = stringPreferencesKey("sender_name")
        private val KEY_SENDER_IBAN = stringPreferencesKey("sender_iban")
        private val KEY_RECIPIENT_NAME = stringPreferencesKey("recipient_name")
        private val KEY_PAYMENT_TERMS = intPreferencesKey("payment_terms_days")
        private val KEY_KNOWN_HOSTS = stringSetPreferencesKey("known_meter_hosts")
        private val KEY_METER_CUSTOM_NAMES = stringPreferencesKey("meter_custom_names_json")
        private val KEY_METER_RECIPIENTS = stringPreferencesKey("meter_recipients_json")
        private val KEY_METER_PRICING_OVERRIDES = stringPreferencesKey("meter_pricing_overrides_json")
        private val KEY_SHELLY_CLOUD_URL = stringPreferencesKey("shelly_cloud_server_url")
        private val KEY_SHELLY_CLOUD_KEY = stringPreferencesKey("shelly_cloud_auth_key")
    }
}

internal fun extractHexDeviceSuffix(meterId: String): String? {
    val suffix = meterId.substringAfterLast('-').trim().lowercase()
    return if (suffix.length in 6..16 && suffix.all { it in '0'..'9' || it in 'a'..'f' }) {
        suffix
    } else {
        null
    }
}

private fun <T> lookupByMeterIdOrMac(map: Map<String, T>, meterId: String): T? {
    map[meterId]?.let { return it }
    val hexSuffix = extractHexDeviceSuffix(meterId) ?: return null
    return map.entries.firstOrNull { (k, _) ->
        extractHexDeviceSuffix(k) == hexSuffix
    }?.value
}
