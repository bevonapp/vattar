import SwiftUI
import VattarCore

struct SettingsView: View {
    let settings: AppSettings
    let bridge: VattarCoreBridge
    let onSave: (AppSettings) -> Void

    @State private var zoneCode: String = "EE"
    @State private var billingBucketSeconds: Int = 900
    @State private var useCustomGrid: Bool = false
    @State private var presetId: String? = nil
    @State private var customGridDayText: String = "0"
    @State private var customGridNightText: String = "0"

    @State private var energyModeName: String = EnergyPricingMode.spot.name
    @State private var fixedFlatText: String = "0"
    @State private var fixedDayText: String = "0"
    @State private var fixedNightText: String = "0"
    @State private var nightStartText: String = "22"
    @State private var nightEndText: String = "7"
    @State private var marginText: String = "0"

    @State private var fixedLabel: String = ""
    @State private var fixedAmountText: String = ""

    @State private var senderName: String = ""
    @State private var senderIban: String = ""
    @State private var recipientName: String = ""
    @State private var paymentTermsText: String = "14"

    @State private var cloudServerUrl: String = ""
    @State private var cloudAuthKey: String = ""

    @State private var showAboutSheet = false
    @State private var didInitialize = false

    private var zones: [BiddingZoneInfo] {
        bridge.allBiddingZones()
    }

    private var presets: [GridTariffPreset] {
        bridge.presetsForZone(zoneCode: zoneCode)
    }

    private var cloudAnyEntered: Bool {
        !cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || !cloudAuthKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var cloudUrlInvalid: Bool {
        cloudAnyEntered && !bridge.isValidCloudServerUrl(serverUrl: cloudServerUrl)
    }

    private var cloudKeyInvalid: Bool {
        cloudAnyEntered && !bridge.isValidCloudAuthKey(authKey: cloudAuthKey)
    }

    var body: some View {
        Form {
            Section(L10n.str("settings_pricing_section")) {
                Picker(L10n.str("settings_bidding_zone"), selection: $zoneCode) {
                    ForEach(zones, id: \.code) { zone in
                        Text(zone.displayName).tag(zone.code)
                    }
                }
                .onChange(of: zoneCode) { newZone in
                    let available = bridge.presetsForZone(zoneCode: newZone)
                    if !available.contains(where: { $0.id == presetId }) {
                        presetId = available.first?.id
                    }
                }

                Picker(L10n.str("settings_billing_resolution"), selection: $billingBucketSeconds) {
                    Text(L10n.str("settings_resolution_15m")).tag(900)
                    Text(L10n.str("settings_resolution_1h")).tag(3600)
                }

                Picker(L10n.str("settings_energy_pricing_mode"), selection: $energyModeName) {
                    Text(L10n.str("settings_energy_mode_spot")).tag(EnergyPricingMode.spot.name)
                    Text(L10n.str("settings_energy_mode_fixed_flat")).tag(EnergyPricingMode.fixedFlat.name)
                    Text(L10n.str("settings_energy_mode_fixed_day_night")).tag(EnergyPricingMode.fixedDayNight.name)
                }

                if energyModeName == EnergyPricingMode.spot.name {
                    LabeledDecimalField(label: L10n.str("settings_supplier_margin"), text: $marginText)
                } else if energyModeName == EnergyPricingMode.fixedFlat.name {
                    LabeledDecimalField(label: L10n.str("settings_fixed_energy_flat"), text: $fixedFlatText)
                } else {
                    LabeledDecimalField(label: L10n.str("settings_fixed_energy_day"), text: $fixedDayText)
                    LabeledDecimalField(label: L10n.str("settings_fixed_energy_night"), text: $fixedNightText)
                    LabeledIntegerField(label: L10n.str("settings_night_start_hour"), text: $nightStartText)
                    LabeledIntegerField(label: L10n.str("settings_night_end_hour"), text: $nightEndText)
                }

                Picker(L10n.str("settings_grid_tariff"), selection: gridSelectionBinding) {
                    ForEach(presets, id: \.id) { preset in
                        Text(preset.name).tag(preset.id)
                    }
                    Text(L10n.str("settings_grid_custom_option")).tag("__CUSTOM__")
                }

                if useCustomGrid {
                    LabeledDecimalField(label: L10n.str("settings_custom_grid_day"), text: $customGridDayText)
                    LabeledDecimalField(label: L10n.str("settings_custom_grid_night"), text: $customGridNightText)
                }

                LabeledTextField(label: L10n.str("settings_fixed_fee_label"), text: $fixedLabel)
                LabeledDecimalField(label: L10n.str("settings_fixed_fee_amount"), text: $fixedAmountText)
            }

            Section(L10n.str("settings_invoice_header_section")) {
                LabeledTextField(label: L10n.str("settings_sender_name"), text: $senderName)
                LabeledTextField(label: L10n.str("settings_sender_iban"), text: $senderIban)
                LabeledTextField(label: L10n.str("settings_recipient_name"), text: $recipientName)
                LabeledIntegerField(label: L10n.str("settings_payment_terms"), text: $paymentTermsText)
            }

            Section {
                Text(L10n.str("settings_shelly_cloud_hint"))
                    .font(.caption)
                    .foregroundStyle(.secondary)

                VStack(alignment: .leading, spacing: 4) {
                    Text(L10n.str("settings_shelly_cloud_server_url"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    TextField("https://shelly-123-eu.shelly.cloud", text: $cloudServerUrl)
                        .keyboardType(.URL)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                    if cloudUrlInvalid {
                        Text(L10n.str("error_shelly_cloud_url_invalid"))
                            .font(.caption2)
                            .foregroundStyle(.red)
                    }
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(L10n.str("settings_shelly_cloud_auth_key"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    SecureField("", text: $cloudAuthKey)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                    if cloudKeyInvalid {
                        Text(L10n.str("error_shelly_cloud_auth"))
                            .font(.caption2)
                            .foregroundStyle(.red)
                    }
                }

                if cloudAnyEntered {
                    Button(L10n.str("action_clear"), role: .destructive) {
                        cloudServerUrl = ""
                        cloudAuthKey = ""
                    }
                }
            } header: {
                Text(L10n.str("settings_shelly_cloud_section"))
            }

            Section {
                Button {
                    save()
                } label: {
                    Text(L10n.str("action_save"))
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity)
                }
                .disabled(cloudUrlInvalid || cloudKeyInvalid)
            }

            Section {
                HStack {
                    Text(versionLabel)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button(L10n.str("action_about_licenses")) {
                        showAboutSheet = true
                    }
                    .font(.caption)
                }
            }
        }
        .onAppear {
            if !didInitialize {
                syncFromSettings(settings)
                didInitialize = true
            }
        }
        .sheet(isPresented: $showAboutSheet) {
            NavigationStack {
                List {
                    Section {
                        Text("GNU GPL-3.0-or-later\nhttps://github.com/bevonapp/vattar")
                            .font(.footnote)
                        Text(L10n.str("attribution_data_sources"))
                            .font(.footnote)
                        Text("Open-source libraries: Kotlin Multiplatform, Coroutines, Serialization, Ktor, SwiftUI (Apache-2.0 / MIT / BSD-3-Clause).")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
                .navigationTitle(L10n.str("action_about_licenses"))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button(L10n.str("action_close")) { showAboutSheet = false }
                    }
                }
            }
        }
    }

    private var gridSelectionBinding: Binding<String> {
        Binding<String>(
            get: {
                if useCustomGrid { return "__CUSTOM__" }
                return presetId ?? presets.first?.id ?? "__CUSTOM__"
            },
            set: { newVal in
                if newVal == "__CUSTOM__" {
                    useCustomGrid = true
                } else {
                    useCustomGrid = false
                    presetId = newVal
                }
            }
        )
    }

    private var versionLabel: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? ""
        let build = info?["CFBundleVersion"] as? String ?? ""
        return "\(L10n.str("app_name")) \(version) (\(build))"
    }

    private func syncFromSettings(_ s: AppSettings) {
        zoneCode = s.biddingZone
        billingBucketSeconds = s.billingBucketSeconds
        useCustomGrid = s.useCustomGridFees
        let available = bridge.presetsForZone(zoneCode: s.biddingZone)
        presetId = available.first(where: { $0.id == s.tariffPresetId })?.id ?? available.first?.id
        customGridDayText = Formatters.num(s.customDayGridFeeCents, decimals: 2)
        customGridNightText = Formatters.num(s.customNightGridFeeCents, decimals: 2)
        energyModeName = s.energyPricingModeName
        fixedFlatText = Formatters.num(s.fixedEnergyFlatCentsPerKwh, decimals: 2)
        fixedDayText = Formatters.num(s.fixedEnergyDayCentsPerKwh, decimals: 2)
        fixedNightText = Formatters.num(s.fixedEnergyNightCentsPerKwh, decimals: 2)
        nightStartText = String(s.fixedEnergyNightStartHour)
        nightEndText = String(s.fixedEnergyNightEndHour)
        marginText = Formatters.num(s.supplierMarginCentsPerKwh, decimals: 2)
        fixedLabel = s.fixedFeeLabel
        fixedAmountText = s.fixedFeeAmountEur > 0 ? Formatters.num(s.fixedFeeAmountEur, decimals: 2) : ""
        senderName = s.headerInfo.senderName
        senderIban = s.headerInfo.senderIban
        recipientName = s.headerInfo.recipientName
        paymentTermsText = String(s.headerInfo.paymentTermsDays)
        cloudServerUrl = s.shellyCloudServerUrl
        cloudAuthKey = s.shellyCloudAuthKey
    }

    private func save() {
        var updated = settings
        updated.biddingZone = zoneCode
        updated.tariffPresetId = presetId
        updated.billingBucketSeconds = billingBucketSeconds
        updated.useCustomGridFees = useCustomGrid
        updated.customDayGridFeeCents = Formatters.parseDecimal(customGridDayText)
        updated.customNightGridFeeCents = Formatters.parseDecimal(customGridNightText)
        updated.energyPricingModeName = energyModeName
        updated.fixedEnergyFlatCentsPerKwh = Formatters.parseDecimal(fixedFlatText)
        updated.fixedEnergyDayCentsPerKwh = Formatters.parseDecimal(fixedDayText)
        updated.fixedEnergyNightCentsPerKwh = Formatters.parseDecimal(fixedNightText)
        updated.fixedEnergyNightStartHour = max(0, min(23, Int(nightStartText) ?? 22))
        updated.fixedEnergyNightEndHour = max(0, min(23, Int(nightEndText) ?? 7))
        updated.supplierMarginCentsPerKwh = Formatters.parseDecimal(marginText)
        updated.fixedFeeLabel = fixedLabel
        updated.fixedFeeAmountEur = Formatters.parseDecimal(fixedAmountText)
        updated.headerInfo = InvoiceHeaderSettings(
            senderName: senderName,
            senderIban: senderIban,
            recipientName: recipientName,
            paymentTermsDays: max(1, min(90, Int(paymentTermsText) ?? 14))
        )
        updated.shellyCloudServerUrl = cloudServerUrl
        updated.shellyCloudAuthKey = cloudAuthKey
        onSave(updated)
    }
}

struct LabeledTextField: View {
    let label: String
    @Binding var text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption)
                .foregroundStyle(.secondary)
            TextField("", text: $text)
        }
    }
}

struct LabeledDecimalField: View {
    let label: String
    @Binding var text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption)
                .foregroundStyle(.secondary)
            TextField("0", text: $text)
                .keyboardType(.decimalPad)
        }
    }
}

struct LabeledIntegerField: View {
    let label: String
    @Binding var text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption)
                .foregroundStyle(.secondary)
            TextField("0", text: $text)
                .keyboardType(.numberPad)
        }
    }
}
