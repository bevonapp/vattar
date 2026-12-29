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

private struct PersistedSettingsPayload: Codable {
    var schemaVersion: Int = 1
    var biddingZone: String? = nil
    var tariffPresetId: String? = nil
    var billingBucketSeconds: Int? = nil
    var useCustomGridFees: Bool? = nil
    var customDayGridFeeCents: Double? = nil
    var customNightGridFeeCents: Double? = nil
    var energyPricingModeName: String? = nil
    var fixedEnergyFlatCentsPerKwh: Double? = nil
    var fixedEnergyDayCentsPerKwh: Double? = nil
    var fixedEnergyNightCentsPerKwh: Double? = nil
    var fixedEnergyNightStartHour: Int? = nil
    var fixedEnergyNightEndHour: Int? = nil
    var supplierMarginCentsPerKwh: Double? = nil
    var fixedFeeLabel: String? = nil
    var fixedFeeAmountEur: Double? = nil
    var senderName: String? = nil
    var senderIban: String? = nil
    var recipientName: String? = nil
    var paymentTermsDays: Int? = nil
    var knownMeterHosts: [String]? = nil
    var meterCustomNames: [String: String]? = nil
    var meterRecipients: [String: String]? = nil
    var meterPricingOverrides: [String: MeterPricingOverride]? = nil
    var shellyCloudServerUrl: String? = nil
}

/// Lightweight local-only preferences store backed by an `Application Support` JSON file
/// explicitly excluded from iCloud/Finder backups (`isExcludedFromBackup = true`),
/// matching Android's `android:allowBackup="false"` privacy guarantee.
final class SettingsStore {
    private let lock = NSLock()
    private let storageDir: URL
    private let settingsFileUrl: URL
    private let defaultZone: String
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    private enum LegacyKeys {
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

        static let all: [String] = [
            biddingZone, tariffPreset, billingBucketSeconds,
            useCustomGrid, customGridDay, customGridNight,
            energyPricingMode, fixedEnergyFlat, fixedEnergyDay, fixedEnergyNight,
            fixedNightStart, fixedNightEnd, marginCents,
            fixedFeeLabel, fixedFeeAmount,
            senderName, senderIban, recipientName, paymentTerms,
            knownHosts, meterCustomNames, meterRecipients, meterPricingOverrides,
            shellyCloudUrl
        ]
    }

    init(bridge: VattarCoreBridge, legacyDefaults: UserDefaults = .standard) {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        self.storageDir = appSupport.appendingPathComponent("app.bevon.vattar", isDirectory: true)
        self.settingsFileUrl = storageDir.appendingPathComponent("vattar_settings.json")
        self.defaultZone = bridge.resolveDefaultBiddingZone(timezoneId: TimeZone.current.identifier)
        migrateLegacyUserDefaultsIfNeeded(legacyDefaults)
    }

    func load() -> AppSettings {
        let payload = lock.withLock { readPayloadLocked() }

        func cleanPos(_ v: Double?) -> Double {
            guard let v, v.isFinite, v >= 0.0 else { return 0.0 }
            return v
        }

        return AppSettings(
            biddingZone: payload.biddingZone ?? defaultZone,
            tariffPresetId: payload.tariffPresetId,
            billingBucketSeconds: payload.billingBucketSeconds == 3600 ? 3600 : 900,
            useCustomGridFees: payload.useCustomGridFees ?? false,
            customDayGridFeeCents: cleanPos(payload.customDayGridFeeCents),
            customNightGridFeeCents: cleanPos(payload.customNightGridFeeCents),
            energyPricingModeName: payload.energyPricingModeName ?? EnergyPricingMode.spot.name,
            fixedEnergyFlatCentsPerKwh: cleanPos(payload.fixedEnergyFlatCentsPerKwh),
            fixedEnergyDayCentsPerKwh: cleanPos(payload.fixedEnergyDayCentsPerKwh),
            fixedEnergyNightCentsPerKwh: cleanPos(payload.fixedEnergyNightCentsPerKwh),
            fixedEnergyNightStartHour: max(0, min(23, payload.fixedEnergyNightStartHour ?? 22)),
            fixedEnergyNightEndHour: max(0, min(23, payload.fixedEnergyNightEndHour ?? 7)),
            supplierMarginCentsPerKwh: cleanPos(payload.supplierMarginCentsPerKwh),
            fixedFeeLabel: payload.fixedFeeLabel ?? "",
            fixedFeeAmountEur: cleanPos(payload.fixedFeeAmountEur),
            headerInfo: InvoiceHeaderSettings(
                senderName: payload.senderName ?? "",
                senderIban: payload.senderIban ?? "",
                recipientName: payload.recipientName ?? "",
                paymentTermsDays: max(1, min(90, payload.paymentTermsDays ?? 14))
            ),
            knownMeterHosts: Set(payload.knownMeterHosts ?? []),
            meterCustomNames: payload.meterCustomNames ?? [:],
            meterRecipients: payload.meterRecipients ?? [:],
            meterPricingOverrides: payload.meterPricingOverrides ?? [:],
            shellyCloudServerUrl: payload.shellyCloudServerUrl ?? "",
            shellyCloudAuthKey: KeychainStore.loadShellyCloudAuthKey()
        )
    }

    func savePricingAndHeader(_ settings: AppSettings) {
        func cleanPos(_ v: Double) -> Double {
            (v.isFinite && v >= 0.0) ? v : 0.0
        }

        let cleanUrl = String(settings.shellyCloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).prefix(128))
        let filteredKeyScalars = settings.shellyCloudAuthKey
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .unicodeScalars
            .filter { !CharacterSet.whitespacesAndNewlines.contains($0) && !CharacterSet.controlCharacters.contains($0) }
        let cleanKey = String(String(String.UnicodeScalarView(filteredKeyScalars)).prefix(512))

        lock.withLock {
            var payload = readPayloadLocked()
            payload.biddingZone = settings.biddingZone
            if let preset = settings.tariffPresetId, !preset.isEmpty {
                payload.tariffPresetId = preset
            } else {
                payload.tariffPresetId = nil
            }
            payload.billingBucketSeconds = settings.billingBucketSeconds == 3600 ? 3600 : 900
            payload.useCustomGridFees = settings.useCustomGridFees
            payload.customDayGridFeeCents = cleanPos(settings.customDayGridFeeCents)
            payload.customNightGridFeeCents = cleanPos(settings.customNightGridFeeCents)
            payload.energyPricingModeName = settings.energyPricingModeName
            payload.fixedEnergyFlatCentsPerKwh = cleanPos(settings.fixedEnergyFlatCentsPerKwh)
            payload.fixedEnergyDayCentsPerKwh = cleanPos(settings.fixedEnergyDayCentsPerKwh)
            payload.fixedEnergyNightCentsPerKwh = cleanPos(settings.fixedEnergyNightCentsPerKwh)
            payload.fixedEnergyNightStartHour = max(0, min(23, settings.fixedEnergyNightStartHour))
            payload.fixedEnergyNightEndHour = max(0, min(23, settings.fixedEnergyNightEndHour))
            payload.supplierMarginCentsPerKwh = cleanPos(settings.supplierMarginCentsPerKwh)
            payload.fixedFeeLabel = Formatters.sanitizeText(settings.fixedFeeLabel)
            payload.fixedFeeAmountEur = cleanPos(settings.fixedFeeAmountEur)
            payload.senderName = Formatters.sanitizeText(settings.headerInfo.senderName)
            payload.senderIban = Formatters.sanitizeText(settings.headerInfo.senderIban)
            payload.recipientName = Formatters.sanitizeText(settings.headerInfo.recipientName)
            payload.paymentTermsDays = max(1, min(90, settings.headerInfo.paymentTermsDays))

            if cleanUrl.isEmpty && cleanKey.isEmpty {
                payload.shellyCloudServerUrl = nil
                KeychainStore.deleteShellyCloudAuthKey()
            } else {
                payload.shellyCloudServerUrl = cleanUrl
                KeychainStore.saveShellyCloudAuthKey(cleanKey)
            }
            writePayloadLocked(payload)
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

        lock.withLock {
            var payload = readPayloadLocked()

            var names = payload.meterCustomNames ?? [:]
            removeMatching(&names)
            let cleanName = Formatters.sanitizeText(customName)
            if !cleanName.isEmpty { names[meterId] = cleanName }
            payload.meterCustomNames = names

            var recipients = payload.meterRecipients ?? [:]
            removeMatching(&recipients)
            let cleanRecipient = Formatters.sanitizeText(recipientName)
            if !cleanRecipient.isEmpty { recipients[meterId] = cleanRecipient }
            payload.meterRecipients = recipients

            var overrides = payload.meterPricingOverrides ?? [:]
            removeMatching(&overrides)
            if let override = pricingOverride {
                overrides[meterId] = override
            }
            payload.meterPricingOverrides = overrides

            writePayloadLocked(payload)
        }
    }

    func rememberMeterHosts(_ hostSpecs: Set<String>) {
        guard !hostSpecs.isEmpty else { return }
        lock.withLock {
            var payload = readPayloadLocked()
            let current = Set(payload.knownMeterHosts ?? [])
            payload.knownMeterHosts = Array(current.union(hostSpecs).prefix(20))
            writePayloadLocked(payload)
        }
    }

    // MARK: - Local Backup-Excluded File Storage & One-Time Migration

    private func migrateLegacyUserDefaultsIfNeeded(_ defaults: UserDefaults) {
        lock.withLock {
            let hasLegacyKeys = LegacyKeys.all.contains { defaults.object(forKey: $0) != nil }
            guard hasLegacyKeys else { return }

            if !FileManager.default.fileExists(atPath: settingsFileUrl.path) {
                func legacyDouble(_ key: String) -> Double? {
                    guard defaults.object(forKey: key) != nil else { return nil }
                    let v = defaults.double(forKey: key)
                    return (v.isFinite && v >= 0.0) ? v : 0.0
                }
                let migrated = PersistedSettingsPayload(
                    biddingZone: defaults.string(forKey: LegacyKeys.biddingZone),
                    tariffPresetId: defaults.string(forKey: LegacyKeys.tariffPreset),
                    billingBucketSeconds: defaults.object(forKey: LegacyKeys.billingBucketSeconds) as? Int,
                    useCustomGridFees: defaults.object(forKey: LegacyKeys.useCustomGrid) as? Bool,
                    customDayGridFeeCents: legacyDouble(LegacyKeys.customGridDay),
                    customNightGridFeeCents: legacyDouble(LegacyKeys.customGridNight),
                    energyPricingModeName: defaults.string(forKey: LegacyKeys.energyPricingMode),
                    fixedEnergyFlatCentsPerKwh: legacyDouble(LegacyKeys.fixedEnergyFlat),
                    fixedEnergyDayCentsPerKwh: legacyDouble(LegacyKeys.fixedEnergyDay),
                    fixedEnergyNightCentsPerKwh: legacyDouble(LegacyKeys.fixedEnergyNight),
                    fixedEnergyNightStartHour: defaults.object(forKey: LegacyKeys.fixedNightStart) as? Int,
                    fixedEnergyNightEndHour: defaults.object(forKey: LegacyKeys.fixedNightEnd) as? Int,
                    supplierMarginCentsPerKwh: legacyDouble(LegacyKeys.marginCents),
                    fixedFeeLabel: defaults.string(forKey: LegacyKeys.fixedFeeLabel),
                    fixedFeeAmountEur: legacyDouble(LegacyKeys.fixedFeeAmount),
                    senderName: defaults.string(forKey: LegacyKeys.senderName),
                    senderIban: defaults.string(forKey: LegacyKeys.senderIban),
                    recipientName: defaults.string(forKey: LegacyKeys.recipientName),
                    paymentTermsDays: defaults.object(forKey: LegacyKeys.paymentTerms) as? Int,
                    knownMeterHosts: defaults.stringArray(forKey: LegacyKeys.knownHosts),
                    meterCustomNames: decodeLegacyMap(defaults.data(forKey: LegacyKeys.meterCustomNames)),
                    meterRecipients: decodeLegacyMap(defaults.data(forKey: LegacyKeys.meterRecipients)),
                    meterPricingOverrides: decodeLegacyMap(defaults.data(forKey: LegacyKeys.meterPricingOverrides)),
                    shellyCloudServerUrl: defaults.string(forKey: LegacyKeys.shellyCloudUrl)
                )
                writePayloadLocked(migrated)
            }

            if FileManager.default.fileExists(atPath: settingsFileUrl.path) {
                for key in LegacyKeys.all {
                    defaults.removeObject(forKey: key)
                }
            }
        }
    }

    private func ensureStorageDirLocked() {
        let fm = FileManager.default
        if !fm.fileExists(atPath: storageDir.path) {
            try? fm.createDirectory(at: storageDir, withIntermediateDirectories: true)
        }
        excludeFromBackup(storageDir)
    }

    private func readPayloadLocked() -> PersistedSettingsPayload {
        guard let data = try? Data(contentsOf: settingsFileUrl),
              let parsed = try? decoder.decode(PersistedSettingsPayload.self, from: data) else {
            return PersistedSettingsPayload()
        }
        return parsed
    }

    private func writePayloadLocked(_ payload: PersistedSettingsPayload) {
        ensureStorageDirLocked()
        guard let data = try? encoder.encode(payload) else { return }
        try? data.write(
            to: settingsFileUrl,
            options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
        )
        excludeFromBackup(settingsFileUrl)
    }

    private func excludeFromBackup(_ url: URL) {
        var mutableUrl = url
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? mutableUrl.setResourceValues(rv)
    }

    private func decodeLegacyMap<T: Decodable>(_ data: Data?) -> [String: T]? {
        guard let data else { return nil }
        return try? decoder.decode([String: T].self, from: data)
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
