import SwiftUI
import VattarCore

struct EditMeterSheet: View {
    let initialName: String
    let initialRecipient: String
    let initialOverride: MeterPricingOverride?
    let onSave: (String, String, MeterPricingOverride?) -> Void
    let onCancel: () -> Void

    @State private var name: String
    @State private var recipient: String
    @State private var useCustomPricing: Bool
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
        onSave: @escaping (String, String, MeterPricingOverride?) -> Void,
        onCancel: @escaping () -> Void
    ) {
        self.initialName = initialName
        self.initialRecipient = initialRecipient
        self.initialOverride = initialOverride
        self.onSave = onSave
        self.onCancel = onCancel

        _name = State(initialValue: initialName)
        _recipient = State(initialValue: initialRecipient)
        _useCustomPricing = State(initialValue: initialOverride != nil)
        _modeName = State(initialValue: initialOverride?.energyPricingModeName ?? EnergyPricingMode.spot.name)
        _marginText = State(initialValue: Formatters.num(initialOverride?.supplierMarginCentsPerKwh ?? 0.0, decimals: 2))
        _flatText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyFlatCentsPerKwh ?? 0.0, decimals: 2))
        _dayText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyDayCentsPerKwh ?? 0.0, decimals: 2))
        _nightText = State(initialValue: Formatters.num(initialOverride?.fixedEnergyNightCentsPerKwh ?? 0.0, decimals: 2))
        _nightStartText = State(initialValue: String(initialOverride?.fixedEnergyNightStartHour ?? 22))
        _nightEndText = State(initialValue: String(initialOverride?.fixedEnergyNightEndHour ?? 7))
        _useCustomGrid = State(initialValue: initialOverride?.useCustomGridFees ?? false)
        _gridDayText = State(initialValue: Formatters.num(initialOverride?.customDayGridFeeCents ?? 0.0, decimals: 2))
        _gridNightText = State(initialValue: Formatters.num(initialOverride?.customNightGridFeeCents ?? 0.0, decimals: 2))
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

                        Toggle(L10n.str("settings_grid_custom_option"), isOn: $useCustomGrid)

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
