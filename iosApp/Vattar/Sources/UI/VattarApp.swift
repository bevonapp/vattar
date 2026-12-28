import SwiftUI
import VattarCore

@main
struct VattarApp: App {
    @StateObject private var viewModel = VattarViewModel()

    var body: some Scene {
        WindowGroup {
            RootContentView(viewModel: viewModel)
        }
    }
}

private struct RootContentView: View {
    @ObservedObject var viewModel: VattarViewModel
    @State private var selectedTab = 0
    @State private var showAddIpAlert = false
    @State private var manualIpInput = ""
    @State private var editingMeterCard: MeterCardState? = nil

    var body: some View {
        ZStack {
            TabView(selection: $selectedTab) {
                NavigationStack {
                    OverviewView(
                        viewModel: viewModel,
                        onAddManualIp: {
                            manualIpInput = ""
                            showAddIpAlert = true
                        },
                        onEditMeter: { card in
                            editingMeterCard = card
                        }
                    )
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .principal) {
                            HStack(spacing: 8) {
                                Image("VattarLogo")
                                    .resizable()
                                    .scaledToFit()
                                    .frame(width: 28, height: 28)
                                    .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                                Text(L10n.str("app_name"))
                                    .font(.headline)
                                    .fontWeight(.bold)
                                    .fixedSize()
                            }
                        }
                        ToolbarItemGroup(placement: .navigationBarTrailing) {
                            Button {
                                manualIpInput = ""
                                showAddIpAlert = true
                            } label: {
                                Image(systemName: "plus")
                            }
                            .accessibilityLabel(L10n.str("action_add_manual_ip"))

                            Button {
                                viewModel.discoverAndRefresh()
                            } label: {
                                Image(systemName: "arrow.clockwise")
                            }
                            .disabled(viewModel.isScanning || viewModel.isLoadingData)
                            .accessibilityLabel(L10n.str("action_refresh"))
                        }
                    }
                }
                .tabItem {
                    Label(L10n.str("nav_home"), systemImage: "house.fill")
                }
                .tag(0)

                NavigationStack {
                    SettingsView(
                        settings: viewModel.settings,
                        bridge: viewModel.bridge,
                        onSave: { updated in
                            viewModel.saveSettings(updated)
                            selectedTab = 0
                        }
                    )
                    .navigationTitle(L10n.str("nav_settings"))
                    .navigationBarTitleDisplayMode(.inline)
                }
                .tabItem {
                    Label(L10n.str("nav_settings"), systemImage: "gearshape.fill")
                }
                .tag(1)
            }

            if viewModel.isLoadingPreview || viewModel.isGeneratingPdf {
                Color.black.opacity(0.35)
                    .ignoresSafeArea()
                VStack(spacing: 14) {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text(loadingModalMessage)
                            .font(.subheadline)
                            .multilineTextAlignment(.leading)
                    }
                    if !viewModel.isGeneratingPdf, let progress = viewModel.previewProgress {
                        ProgressView(value: progress)
                            .progressViewStyle(.linear)
                    }
                    if !viewModel.isGeneratingPdf {
                        HStack {
                            Spacer()
                            Button(L10n.str("action_cancel")) {
                                viewModel.cancelInvoicePreview()
                            }
                        }
                    }
                }
                .padding(20)
                .frame(maxWidth: 320)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                .shadow(radius: 12)
                .padding(.horizontal, 24)
            }
        }
        .alert(L10n.str("action_add_manual_ip"), isPresented: $showAddIpAlert) {
            TextField(L10n.str("settings_manual_ip_hint"), text: $manualIpInput)
                .keyboardType(.URL)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
            Button(L10n.str("action_save")) {
                viewModel.addMeterByIp(manualIpInput)
            }
            Button(L10n.str("action_cancel"), role: .cancel) {}
        }
        .sheet(item: $editingMeterCard) { card in
            EditMeterSheet(
                initialName: viewModel.settings.customName(forMeterId: card.meter.id) ?? card.meter.name,
                initialRecipient: viewModel.settings.recipient(forMeterId: card.meter.id) ?? "",
                initialOverride: viewModel.settings.pricingOverride(forMeterId: card.meter.id),
                defaultSettings: viewModel.settings,
                bridge: viewModel.bridge,
                onSave: { newName, newRecipient, override in
                    viewModel.updateMeterMetadata(
                        meterId: card.meter.id,
                        customName: newName,
                        recipientName: newRecipient,
                        pricingOverride: override
                    )
                    editingMeterCard = nil
                },
                onCancel: {
                    editingMeterCard = nil
                }
            )
        }
        .fullScreenCover(item: $viewModel.invoicePreview) { preview in
            InvoicePreviewView(
                preview: preview,
                isGeneratingPdf: viewModel.isGeneratingPdf,
                errorMessage: viewModel.errorMessage,
                shareItem: $viewModel.shareItem,
                onBack: { viewModel.dismissInvoicePreview() },
                onSharePdf: { viewModel.shareCurrentPreviewPdf() }
            )
        }
    }

    private var loadingModalMessage: String {
        if viewModel.isGeneratingPdf {
            return L10n.str("status_generating_pdf")
        }
        if let p = viewModel.previewProgress, p > 0 {
            return "\(L10n.str("status_loading_data")) (\(Int(p * 100))%)"
        }
        return L10n.str("status_loading_data")
    }
}
