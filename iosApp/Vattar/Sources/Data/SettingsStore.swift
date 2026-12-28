import Foundation
import VattarCore

struct MeterPricingOverride: Codable, Equatable {
    var biddingZone: String? = nil
    var tariffPresetId: String? = nil
    var energyPricingModeName: String = EnergyPricingMode.spot.name
    var fixedEnergyFlatCentsPerKwh: Double = 0.0
    var fixedEnergyDayCentsPerKwh: Double = 0.0
    var fixedEnergyNightCentsPerKwh: Double = 0.0
    var fixedEnergyNightStartHour: Int = 22
    var fixedEnergyNightEndHour: Int = 7
    var supplierMarginCentsPerKwh: Double = 0.0
    var useCustomGridFees: Bool = false
    var customDayGridFeeCents: Double = 0.0
    var customNightGridFeeCents: Double = 0.0

    var energyPricingMode: EnergyPricingMode {
        switch energyPricingModeName {
        case EnergyPricingMode.fixedFlat.name: return .fixedFlat
        case EnergyPricingMode.fixedDayNight.name: return .fixedDayNight
        default: return .spot
        }
    }
}

struct InvoiceHeaderSettings: Codable, Equatable {
    var senderName: String = ""
    var senderIban: String = ""
    var recipientName: String = ""
    var paymentTermsDays: Int = 14

    func toCore() -> InvoiceHeaderInfo {
        InvoiceHeaderInfo(
            senderName: senderName,
            senderIban: senderIban,
            recipientName: recipientName,
            paymentTermsDays: Int32(max(1, min(90, paymentTermsDays))),
            note: ""
        )
    }
}

struct AppSettings: Equatable {
    var biddingZone: String
    var tariffPresetId: String?
    var billingBucketSeconds: Int = 900
    var useCustomGridFees: Bool = false
    var customDayGridFeeCents: Double = 0.0
    var customNightGridFeeCents: Double = 0.0
    var energyPricingModeName: String = EnergyPricingMode.spot.name
    var fixedEnergyFlatCentsPerKwh: Double = 0.0
    var fixedEnergyDayCentsPerKwh: Double = 0.0
    var fixedEnergyNightCentsPerKwh: Double = 0.0
    var fixedEnergyNightStartHour: Int = 22
    var fixedEnergyNightEndHour: Int = 7
    var supplierMarginCentsPerKwh: Double = 0.0
    var fixedFeeLabel: String = ""
    var fixedFeeAmountEur: Double = 0.0
    var headerInfo: InvoiceHeaderSettings = InvoiceHeaderSettings()
    var knownMeterHosts: Set<String> = []
    var meterCustomNames: [String: String] = [:]
    var meterRecipients: [String: String] = [:]
    var meterPricingOverrides: [String: MeterPricingOverride] = [:]
    var shellyCloudServerUrl: String = ""
    var shellyCloudAuthKey: String = ""

    var energyPricingMode: EnergyPricingMode {
        switch energyPricingModeName {
        case EnergyPricingMode.fixedFlat.name: return .fixedFlat
        case EnergyPricingMode.fixedDayNight.name: return .fixedDayNight
        default: return .spot
        }
    }

    func hasShellyCloudCredentials(bridge: VattarCoreBridge) -> Bool {
        bridge.isValidCloudConfiguration(serverUrl: shellyCloudServerUrl, authKey: shellyCloudAuthKey)
    }

    func customName(forMeterId meterId: String) -> String? {
        lookupByMeterIdOrMac(meterCustomNames, meterId: meterId)
    }

    func recipient(forMeterId meterId: String) -> String? {
        lookupByMeterIdOrMac(meterRecipients, meterId: meterId)
    }

    func pricingOverride(forMeterId meterId: String) -> MeterPricingOverride? {
        lookupByMeterIdOrMac(meterPricingOverrides, meterId: meterId)
    }

    func toBillingConfig(bridge: VattarCoreBridge, defaultFixedFeeLabel: String) -> BillingConfig {
        bridge.buildBillingConfig(
            biddingZone: biddingZone,
            tariffPresetId: tariffPresetId,
            useCustomGridFees: useCustomGridFees,
            customDayGridFeeCents: customDayGridFeeCents,
            customNightGridFeeCents: customNightGridFeeCents,
            energyPricingMode: energyPricingMode,
            fixedEnergyFlatCentsPerKwh: fixedEnergyFlatCentsPerKwh,
            fixedEnergyDayCentsPerKwh: fixedEnergyDayCentsPerKwh,
            fixedEnergyNightCentsPerKwh: fixedEnergyNightCentsPerKwh,
            fixedEnergyNightStartHour: Int32(fixedEnergyNightStartHour),
            fixedEnergyNightEndHour: Int32(fixedEnergyNightEndHour),
            supplierMarginCentsPerKwh: supplierMarginCentsPerKwh,
            fixedFeeLabel: fixedFeeLabel,
            fixedFeeAmountEur: fixedFeeAmountEur,
            defaultFixedFeeLabel: defaultFixedFeeLabel
        )
    }

    func billingConfig(forMeterId meterId: String, bridge: VattarCoreBridge, defaultFixedFeeLabel: String) -> BillingConfig {
        guard let override = pricingOverride(forMeterId: meterId) else {
            return toBillingConfig(bridge: bridge, defaultFixedFeeLabel: defaultFixedFeeLabel)
        }
        let effectiveZone = (override.biddingZone?.isEmpty == false) ? override.biddingZone! : biddingZone
        let effectivePresetId = override.useCustomGridFees ? nil : (override.tariffPresetId ?? tariffPresetId)
        return bridge.buildBillingConfig(
            biddingZone: effectiveZone,
            tariffPresetId: effectivePresetId,
            useCustomGridFees: override.useCustomGridFees,
            customDayGridFeeCents: override.useCustomGridFees ? override.customDayGridFeeCents : 0.0,
            customNightGridFeeCents: override.useCustomGridFees ? override.customNightGridFeeCents : 0.0,
            energyPricingMode: override.energyPricingMode,
            fixedEnergyFlatCentsPerKwh: override.fixedEnergyFlatCentsPerKwh,
            fixedEnergyDayCentsPerKwh: override.fixedEnergyDayCentsPerKwh,
            fixedEnergyNightCentsPerKwh: override.fixedEnergyNightCentsPerKwh,
            fixedEnergyNightStartHour: Int32(override.fixedEnergyNightStartHour),
            fixedEnergyNightEndHour: Int32(override.fixedEnergyNightEndHour),
            supplierMarginCentsPerKwh: override.supplierMarginCentsPerKwh,
            fixedFeeLabel: fixedFeeLabel,
            fixedFeeAmountEur: fixedFeeAmountEur,
            defaultFixedFeeLabel: defaultFixedFeeLabel
        )
    }
}

/// Lightweight local-only preferences store (no billing history is retained, no iCloud sync).
final class SettingsStore {
    private let defaults: UserDefaults
    private let defaultZone: String
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    private enum Keys {
        static let biddingZone = "vattar.bidding_zone"
        static let tariffPreset = "vattar.tariff_preset"
        static let billingBucketSeconds = "vattar.billing_bucket_seconds"
        static let useCustomGrid = "vattar.use_custom_grid_fees"
        static let customGridDay = "vattar.custom_grid_day_cents"
        static let customGridNight = "vattar.custom_grid_night_cents"
        static let energyPricingMode = "vattar.energy_pricing_mode"
        static let fixedEnergyFlat = "vattar.fixed_energy_flat_cents"
        static let fixedEnergyDay = "vattar.fixed_energy_day_cents"
        static let fixedEnergyNight = "vattar.fixed_energy_night_cents"
        static let fixedNightStart = "vattar.fixed_energy_night_start"
        static let fixedNightEnd = "vattar.fixed_energy_night_end"
        static let marginCents = "vattar.margin_cents"
        static let fixedFeeLabel = "vattar.fixed_fee_label"
        static let fixedFeeAmount = "vattar.fixed_fee_amount"
        static let senderName = "vattar.sender_name"
        static let senderIban = "vattar.sender_iban"
        static let recipientName = "vattar.recipient_name"
        static let paymentTerms = "vattar.payment_terms_days"
        static let knownHosts = "vattar.known_meter_hosts"
        static let meterCustomNames = "vattar.meter_custom_names_json"
        static let meterRecipients = "vattar.meter_recipients_json"
        static let meterPricingOverrides = "vattar.meter_pricing_overrides_json"
        static let shellyCloudUrl = "vattar.shelly_cloud_server_url"
    }

    init(bridge: VattarCoreBridge, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.defaultZone = bridge.resolveDefaultBiddingZone(timezoneId: TimeZone.current.identifier)
    }

    func load() -> AppSettings {
        let bucket = defaults.object(forKey: Keys.billingBucketSeconds) as? Int
        let terms = defaults.object(forKey: Keys.paymentTerms) as? Int
        let nightStart = defaults.object(forKey: Keys.fixedNightStart) as? Int
        let nightEnd = defaults.object(forKey: Keys.fixedNightEnd) as? Int

        func cleanPos(_ key: String) -> Double {
            let v = defaults.double(forKey: key)
            return (v.isFinite && v >= 0.0) ? v : 0.0
        }

        return AppSettings(
            biddingZone: defaults.string(forKey: Keys.biddingZone) ?? defaultZone,
            tariffPresetId: defaults.string(forKey: Keys.tariffPreset),
            billingBucketSeconds: bucket == 3600 ? 3600 : 900,
            useCustomGridFees: defaults.bool(forKey: Keys.useCustomGrid),
            customDayGridFeeCents: cleanPos(Keys.customGridDay),
            customNightGridFeeCents: cleanPos(Keys.customGridNight),
            energyPricingModeName: defaults.string(forKey: Keys.energyPricingMode) ?? EnergyPricingMode.spot.name,
            fixedEnergyFlatCentsPerKwh: cleanPos(Keys.fixedEnergyFlat),
            fixedEnergyDayCentsPerKwh: cleanPos(Keys.fixedEnergyDay),
            fixedEnergyNightCentsPerKwh: cleanPos(Keys.fixedEnergyNight),
            fixedEnergyNightStartHour: max(0, min(23, nightStart ?? 22)),
            fixedEnergyNightEndHour: max(0, min(23, nightEnd ?? 7)),
            supplierMarginCentsPerKwh: cleanPos(Keys.marginCents),
            fixedFeeLabel: defaults.string(forKey: Keys.fixedFeeLabel) ?? "",
            fixedFeeAmountEur: cleanPos(Keys.fixedFeeAmount),
            headerInfo: InvoiceHeaderSettings(
                senderName: defaults.string(forKey: Keys.senderName) ?? "",
                senderIban: defaults.string(forKey: Keys.senderIban) ?? "",
                recipientName: defaults.string(forKey: Keys.recipientName) ?? "",
                paymentTermsDays: max(1, min(90, terms ?? 14))
            ),
            knownMeterHosts: Set(defaults.stringArray(forKey: Keys.knownHosts) ?? []),
            meterCustomNames: decodeMap(defaults.data(forKey: Keys.meterCustomNames)),
            meterRecipients: decodeMap(defaults.data(forKey: Keys.meterRecipients)),
            meterPricingOverrides: decodeMap(defaults.data(forKey: Keys.meterPricingOverrides)),
            shellyCloudServerUrl: defaults.string(forKey: Keys.shellyCloudUrl) ?? "",
            shellyCloudAuthKey: KeychainStore.loadShellyCloudAuthKey()
        )
    }

    func savePricingAndHeader(_ settings: AppSettings) {
        func cleanPos(_ v: Double) -> Double {
            (v.isFinite && v >= 0.0) ? v : 0.0
        }

        defaults.set(settings.biddingZone, forKey: Keys.biddingZone)
        if let preset = settings.tariffPresetId, !preset.isEmpty {
            defaults.set(preset, forKey: Keys.tariffPreset)
        } else {
            defaults.removeObject(forKey: Keys.tariffPreset)
        }
        defaults.set(settings.billingBucketSeconds == 3600 ? 3600 : 900, forKey: Keys.billingBucketSeconds)
        defaults.set(settings.useCustomGridFees, forKey: Keys.useCustomGrid)
        defaults.set(cleanPos(settings.customDayGridFeeCents), forKey: Keys.customGridDay)
        defaults.set(cleanPos(settings.customNightGridFeeCents), forKey: Keys.customGridNight)
        defaults.set(settings.energyPricingModeName, forKey: Keys.energyPricingMode)
        defaults.set(cleanPos(settings.fixedEnergyFlatCentsPerKwh), forKey: Keys.fixedEnergyFlat)
        defaults.set(cleanPos(settings.fixedEnergyDayCentsPerKwh), forKey: Keys.fixedEnergyDay)
        defaults.set(cleanPos(settings.fixedEnergyNightCentsPerKwh), forKey: Keys.fixedEnergyNight)
        defaults.set(max(0, min(23, settings.fixedEnergyNightStartHour)), forKey: Keys.fixedNightStart)
        defaults.set(max(0, min(23, settings.fixedEnergyNightEndHour)), forKey: Keys.fixedNightEnd)
        defaults.set(cleanPos(settings.supplierMarginCentsPerKwh), forKey: Keys.marginCents)
        defaults.set(Formatters.sanitizeText(settings.fixedFeeLabel), forKey: Keys.fixedFeeLabel)
        defaults.set(cleanPos(settings.fixedFeeAmountEur), forKey: Keys.fixedFeeAmount)
        defaults.set(Formatters.sanitizeText(settings.headerInfo.senderName), forKey: Keys.senderName)
        defaults.set(Formatters.sanitizeText(settings.headerInfo.senderIban), forKey: Keys.senderIban)
        defaults.set(Formatters.sanitizeText(settings.headerInfo.recipientName), forKey: Keys.recipientName)
        defaults.set(max(1, min(90, settings.headerInfo.paymentTermsDays)), forKey: Keys.paymentTerms)

        let cleanUrl = String(settings.shellyCloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).prefix(128))
        let filteredKeyScalars = settings.shellyCloudAuthKey
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .unicodeScalars
            .filter { !CharacterSet.whitespacesAndNewlines.contains($0) && !CharacterSet.controlCharacters.contains($0) }
        let cleanKey = String(String(String.UnicodeScalarView(filteredKeyScalars)).prefix(512))
        if cleanUrl.isEmpty && cleanKey.isEmpty {
            defaults.removeObject(forKey: Keys.shellyCloudUrl)
            KeychainStore.deleteShellyCloudAuthKey()
        } else {
            defaults.set(cleanUrl, forKey: Keys.shellyCloudUrl)
            KeychainStore.saveShellyCloudAuthKey(cleanKey)
        }
    }

    func saveMeterMetadata(
        meterId: String,
        customName: String,
        recipientName: String,
        pricingOverride: MeterPricingOverride?
    ) {
        let hexSuffix = extractHexDeviceSuffix(meterId)

        func removeMatching<T>(_ dict: inout [String: T]) {
            dict.removeValue(forKey: meterId)
            if let suffix = hexSuffix {
                for key in dict.keys where extractHexDeviceSuffix(key) == suffix {
                    dict.removeValue(forKey: key)
                }
            }
        }

        var names: [String: String] = decodeMap(defaults.data(forKey: Keys.meterCustomNames))
        removeMatching(&names)
        let cleanName = Formatters.sanitizeText(customName)
        if !cleanName.isEmpty { names[meterId] = cleanName }
        if let data = try? encoder.encode(names) {
            defaults.set(data, forKey: Keys.meterCustomNames)
        }

        var recipients: [String: String] = decodeMap(defaults.data(forKey: Keys.meterRecipients))
        removeMatching(&recipients)
        let cleanRecipient = Formatters.sanitizeText(recipientName)
        if !cleanRecipient.isEmpty { recipients[meterId] = cleanRecipient }
        if let data = try? encoder.encode(recipients) {
            defaults.set(data, forKey: Keys.meterRecipients)
        }

        var overrides: [String: MeterPricingOverride] = decodeMap(defaults.data(forKey: Keys.meterPricingOverrides))
        removeMatching(&overrides)
        if let override = pricingOverride {
            overrides[meterId] = override
        }
        if let data = try? encoder.encode(overrides) {
            defaults.set(data, forKey: Keys.meterPricingOverrides)
        }
    }

    func rememberMeterHosts(_ hostSpecs: Set<String>) {
        guard !hostSpecs.isEmpty else { return }
        let current = Set(defaults.stringArray(forKey: Keys.knownHosts) ?? [])
        let merged = Array(current.union(hostSpecs).prefix(20))
        defaults.set(merged, forKey: Keys.knownHosts)
    }

    private func decodeMap<T: Decodable>(_ data: Data?) -> [String: T] {
        guard let data else { return [:] }
        return (try? decoder.decode([String: T].self, from: data)) ?? [:]
    }
}

func extractHexDeviceSuffix(_ meterId: String) -> String? {
    let suffix = (meterId.split(separator: "-").last.map(String.init) ?? meterId)
        .trimmingCharacters(in: .whitespacesAndNewlines)
        .lowercased()
    guard (6...16).contains(suffix.count),
          suffix.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) else {
        return nil
    }
    return suffix
}

private func lookupByMeterIdOrMac<T>(_ map: [String: T], meterId: String) -> T? {
    if let direct = map[meterId] { return direct }
    guard let hexSuffix = extractHexDeviceSuffix(meterId) else { return nil }
    return map.first { extractHexDeviceSuffix($0.key) == hexSuffix }?.value
}
