package app.bevon.vattar.data

import android.content.Context
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.bevon.vattar.core.billing.BillingConfig
import app.bevon.vattar.core.billing.FixedFeeItem
import app.bevon.vattar.core.billing.InvoiceHeaderInfo
import app.bevon.vattar.core.pricing.EuropeanBiddingZones
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.vattarDataStore by preferencesDataStore(name = "vattar_settings")

data class AppSettings(
    val biddingZone: String,
    val tariffPresetId: String?,
    val supplierMarginCentsPerKwh: Double,
    val fixedFeeLabel: String,
    val fixedFeeAmountEur: Double,
    val headerInfo: InvoiceHeaderInfo,
    val knownMeterHosts: Set<String>,
    val meterCustomNames: Map<String, String> = emptyMap(),
    val meterRecipients: Map<String, String> = emptyMap()
) {
    fun toBillingConfig(): BillingConfig {
        val fixedFees = if (fixedFeeAmountEur > 0.0) {
            listOf(
                FixedFeeItem(
                    label = fixedFeeLabel.ifBlank { "Fixed monthly fee" },
                    amountExclVatEur = fixedFeeAmountEur
                )
            )
        } else {
            emptyList()
        }
        return BillingConfig(
            biddingZone = biddingZone,
            tariffPresetId = tariffPresetId,
            supplierMarginEurPerKwh = supplierMarginCentsPerKwh / 100.0,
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

    val settingsFlow: Flow<AppSettings> = context.vattarDataStore.data.map { prefs ->
        AppSettings(
            biddingZone = prefs[KEY_BIDDING_ZONE] ?: defaultZone,
            tariffPresetId = prefs[KEY_TARIFF_PRESET],
            supplierMarginCentsPerKwh = prefs[KEY_MARGIN_CENTS] ?: 0.0,
            fixedFeeLabel = prefs[KEY_FIXED_FEE_LABEL] ?: "",
            fixedFeeAmountEur = prefs[KEY_FIXED_FEE_AMOUNT] ?: 0.0,
            headerInfo = InvoiceHeaderInfo(
                senderName = prefs[KEY_SENDER_NAME] ?: "",
                senderIban = prefs[KEY_SENDER_IBAN] ?: "",
                recipientName = prefs[KEY_RECIPIENT_NAME] ?: "",
                paymentTermsDays = prefs[KEY_PAYMENT_TERMS] ?: 14
            ),
            knownMeterHosts = prefs[KEY_KNOWN_HOSTS] ?: emptySet(),
            meterCustomNames = decodeStringMap(prefs[KEY_METER_CUSTOM_NAMES]),
            meterRecipients = decodeStringMap(prefs[KEY_METER_RECIPIENTS])
        )
    }

    suspend fun saveMeterMetadata(meterId: String, customName: String, recipientName: String) {
        context.vattarDataStore.edit { prefs ->
            val names = decodeStringMap(prefs[KEY_METER_CUSTOM_NAMES]).toMutableMap()
            val cleanName = customName.trim()
            if (cleanName.isBlank()) names.remove(meterId) else names[meterId] = cleanName
            prefs[KEY_METER_CUSTOM_NAMES] = json.encodeToString(names)

            val recipients = decodeStringMap(prefs[KEY_METER_RECIPIENTS]).toMutableMap()
            val cleanRecipient = recipientName.trim()
            if (cleanRecipient.isBlank()) recipients.remove(meterId) else recipients[meterId] = cleanRecipient
            prefs[KEY_METER_RECIPIENTS] = json.encodeToString(recipients)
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

    suspend fun savePricingAndHeader(
        biddingZone: String,
        tariffPresetId: String?,
        supplierMarginCentsPerKwh: Double,
        fixedFeeLabel: String,
        fixedFeeAmountEur: Double,
        headerInfo: InvoiceHeaderInfo
    ) {
        context.vattarDataStore.edit { prefs ->
            prefs[KEY_BIDDING_ZONE] = biddingZone
            if (tariffPresetId.isNullOrBlank()) {
                prefs.remove(KEY_TARIFF_PRESET)
            } else {
                prefs[KEY_TARIFF_PRESET] = tariffPresetId
            }
            prefs[KEY_MARGIN_CENTS] = supplierMarginCentsPerKwh
            prefs[KEY_FIXED_FEE_LABEL] = fixedFeeLabel.trim()
            prefs[KEY_FIXED_FEE_AMOUNT] = fixedFeeAmountEur
            prefs[KEY_SENDER_NAME] = headerInfo.senderName.trim()
            prefs[KEY_SENDER_IBAN] = headerInfo.senderIban.trim()
            prefs[KEY_RECIPIENT_NAME] = headerInfo.recipientName.trim()
            prefs[KEY_PAYMENT_TERMS] = headerInfo.paymentTermsDays.coerceIn(1, 90)
        }
    }

    suspend fun rememberMeterHosts(hosts: Set<String>) {
        if (hosts.isEmpty()) return
        context.vattarDataStore.edit { prefs ->
            val current = prefs[KEY_KNOWN_HOSTS] ?: emptySet()
            prefs[KEY_KNOWN_HOSTS] = current + hosts
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val KEY_BIDDING_ZONE = stringPreferencesKey("bidding_zone")
        private val KEY_TARIFF_PRESET = stringPreferencesKey("tariff_preset")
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
    }
}
