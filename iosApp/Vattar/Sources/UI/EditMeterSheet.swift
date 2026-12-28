import SwiftUI
import VattarCore

struct EditMeterSheet: View {
    let initialName: String
    let initialRecipient: String
    let initialOverride: MeterPricingOverride?
    let defaultSettings: AppSettings
    let bridge: VattarCoreBridge
    let onSave: (String, String, MeterPricingOverride?) -> Void
    let onCancel: () -> Void

    @State private var name: String
    @State private var recipient: String
    @State private var useCustomPricing: Bool
    @State private var zoneCode: String
    @State private var presetId: String?
    @State private var modeName: String
    @State private var marginText: String
    @State private var flatText: String
    @State private var dayText: String
    @State private var nightText: String
    @State private var nightStartText: String
    @State private var nightEndText: String
    @State private var useCustomGrid: Bool
    @State private var gridDayText: String
    @State private var gridNightText: String

    init(
        initialName: String,
        initialRecipient: String,
        initialOverride: MeterPricingOverride?,
        defaultSettings: AppSettings,
        bridge: VattarCoreBridge,
        onSave: @escaping (String, String, MeterPricingOverride?) -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.initialName = initialName
        self.initialRecipient = initialRecipient
        self.initialOverride = initialOverride
        self.defaultSettings = defaultSettings
        self.bridge = bridge
        self.onSave = onSave
        self.onCancel = onCancel

        let resolvedZone = (initialOverride?.biddingZone?.isEmpty == false)
            ? initialOverride!.biddingZone!
            : defaultSettings.biddingZone
        let availablePresets = bridge.presetsForZone(zoneCode: resolvedZone)
        let preferredPreset = initialOverride?.tariffPresetId ?? defaultSettings.tariffPresetId
        let resolvedPreset = availablePresets.first(where: { $0.id == preferredPreset })?.id
            ?? availablePresets.first?.id

        _name = State(initialValue: initialName)
        _recipient = State(initialValue: initialRecipient)
        _useCustomPricing = State(initialValue: initialOverride != nil)
        _zoneCode = State(initialValue: resolvedZone)
        _presetId = State(initialValue: resolvedPreset)
        _modeName = State(initialValue: initialOverride?.energyPricingModeName ?? defaultSettings.energyPricingModeName)
        _marginText = State(initialValue: Formatters.num(initialOverride?.supplierMarginCentsPerKwh ?? defaultSettings.supplierMarginCentsPerKwh, decimals: 2))
        _flatText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyFlatCentsPerKwh ?? defaultSettings.fixedEnergyFlatCentsPerKwh, decimals: 2))
        _dayText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyDayCentsPerKwh ?? defaultSettings.fixedEnergyDayCentsPerKwh, decimals: 2))
        _nightText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyNightCentsPerKwh ?? defaultSettings.fixedEnergyNightCentsPerKwh, decimals: 2))
        _nightStartText = State(initialValue: String(initialOverride?.fixedEnergyNightStartHour ?? defaultSettings.fixedEnergyNightStartHour))
        _nightEndText = State(initialValue: String(initialOverride?.fixedEnergyNightEndHour ?? defaultSettings.fixedEnergyNightEndHour))
        _useCustomGrid = State(initialValue: initialOverride?.useCustomGridFees ?? defaultSettings.useCustomGridFees)
        _gridDayText = State(initialValue: Formatters.num(initialOverride?.customDayGridFeeCents ?? defaultSettings.customDayGridFeeCents, decimals: 2))
        _gridNightText = State(initialValue: Formatters.num(initialOverride?.customNightGridFeeCents ?? defaultSettings.customNightGridFeeCents, decimals: 2))
    }

    private var zones: [BiddingZoneInfo] {
        bridge.allBiddingZones()
    }

    private var presets: [GridTariffPreset] {
        bridge.presetsForZone(zoneCode: zoneCode)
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

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledTextField(label: L10n.str("dialog_meter_name_label"), text: $name)
                    LabeledTextField(label: L10n.str("dialog_meter_recipient_label"), text: $recipient)
                }

                Section {
                    Toggle(L10n.str("dialog_meter_custom_pricing"), isOn: $useCustomPricing)

                    if useCustomPricing {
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

                        Picker(L10n.str("settings_energy_pricing_mode"), selection: $modeName) {
                            Text(L10n.str("settings_energy_mode_spot")).tag(EnergyPricingMode.spot.name)
                            Text(L10n.str("settings_energy_mode_fixed_flat")).tag(EnergyPricingMode.fixedFlat.name)
                            Text(L10n.str("settings_energy_mode_fixed_day_night")).tag(EnergyPricingMode.fixedDayNight.name)
                        }

                        if modeName == EnergyPricingMode.spot.name {
                            LabeledDecimalField(label: L10n.str("settings_supplier_margin"), text: $marginText)
                        } else if modeName == EnergyPricingMode.fixedFlat.name {
                            LabeledDecimalField(label: L10n.str("settings_fixed_energy_flat"), text: $flatText)
                        } else {
                            LabeledDecimalField(label: L10n.str("settings_fixed_energy_day"), text: $dayText)
                            LabeledDecimalField(label: L10n.str("settings_fixed_energy_night"), text: $nightText)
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
                            LabeledDecimalField(label: L10n.str("settings_custom_grid_day"), text: $gridDayText)
                            LabeledDecimalField(label: L10n.str("settings_custom_grid_night"), text: $gridNightText)
                        }
                    }
                }
            }
            .navigationTitle(L10n.str("dialog_edit_meter_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button(L10n.str("action_cancel"), action: onCancel)
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button(L10n.str("action_save")) {
                        let override: MeterPricingOverride? = useCustomPricing
                            ? MeterPricingOverride(
                                biddingZone: zoneCode,
                                tariffPresetId: useCustomGrid ? nil : presetId,
                                energyPricingModeName: modeName,
                                fixedEnergyFlatCentsPerKwh: Formatters.parseDecimal(flatText),
                                fixedEnergyDayCentsPerKwh: Formatters.parseDecimal(dayText),
                                fixedEnergyNightCentsPerKwh: Formatters.parseDecimal(nightText),
                                fixedEnergyNightStartHour: max(0, min(23, Int(nightStartText) ?? 22)),
                                fixedEnergyNightEndHour: max(0, min(23, Int(nightEndText) ?? 7)),
                                supplierMarginCentsPerKwh: Formatters.parseDecimal(marginText),
                                useCustomGridFees: useCustomGrid,
                                customDayGridFeeCents: Formatters.parseDecimal(gridDayText),
                                customNightGridFeeCents: Formatters.parseDecimal(gridNightText)
                            )
                            : nil
                        onSave(name, recipient, override)
                    }
                    .fontWeight(.semibold)
                }
            }
        }
    }
}
