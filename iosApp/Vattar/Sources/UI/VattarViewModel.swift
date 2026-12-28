import Foundation
import os
import SwiftUI
import VattarCore

private let syncLog = Logger(subsystem: "app.bevon.vattar", category: "Sync")

struct MeterCardState: Identifiable {
    let meter: DiscoveredMeter
    let rawHardwareName: String
    var liveStatus: MeterLiveStatus? = nil
    var monthToDateSummary: InvoiceSummary? = nil
    var error: String? = nil

    var id: String { meter.id }
}

struct InvoicePreviewState: Identifiable {
    let id = UUID()
    let invoice: InvoiceSummary
    let header: InvoiceHeaderInfo
}

struct SharePdfItem: Identifiable {
    let id = UUID()
    let url: URL
    let subject: String
}

private final class ProgressTracker: @unchecked Sendable {
    private let lock = NSLock()
    private var meterProgress: [String: Float] = [:]
    private var spotDone: Bool
    private let meterCount: Int
    private let meterWeight: Float
    private let spotWeight: Float

    init(meterCount: Int, needsSpot: Bool) {
        self.meterCount = max(1, meterCount)
        self.spotDone = !needsSpot
        self.meterWeight = needsSpot ? 0.80 : 1.0
        self.spotWeight = needsSpot ? 0.20 : 0.0
    }

    func updateMeter(_ id: String, value: Float) -> Double {
        lock.lock()
        meterProgress[id] = max(0, min(1, value))
        let total = computeLocked()
        lock.unlock()
        return total
    }

    func markSpotDone() -> Double {
        lock.lock()
        spotDone = true
        let total = computeLocked()
        lock.unlock()
        return total
    }

    private func computeLocked() -> Double {
        let sum = meterProgress.values.reduce(Float(0), +)
        let mAvg = max(0, min(1, sum / Float(meterCount)))
        let sFrac: Float = spotDone ? 1.0 : 0.0
        return Double(max(0, min(0.99, mAvg * meterWeight + sFrac * spotWeight)))
    }
}

@MainActor
final class VattarViewModel: ObservableObject {
    let bridge = VattarCoreBridge()
    private let settingsStore: SettingsStore
    private let intervalCache: LocalIntervalCache
    private let discoveryService: MeterDiscoveryService

    @Published var isScanning = false
    @Published var isLoadingData = false
    @Published var loadingProgress: Double? = nil
    @Published var isLoadingPreview = false
    @Published var previewProgress: Double? = nil
    @Published var isGeneratingPdf = false
    @Published var meters: [MeterCardState] = []
    @Published var combinedMonthToDate: InvoiceSummary? = nil
    @Published var selectedMeterIds: Set<String> = []
    @Published var previousMonthLabel = ""
    @Published var invoicePreview: InvoicePreviewState? = nil
    @Published var shareItem: SharePdfItem? = nil
    @Published var errorMessage: String? = nil
    @Published var settings: AppSettings

    private var refreshTask: Task<Void, Never>?
    private var previewTask: Task<Void, Never>?

    init() {
        let store = SettingsStore(bridge: bridge)
        self.settingsStore = store
        self.intervalCache = LocalIntervalCache(bridge: bridge)
        self.discoveryService = MeterDiscoveryService(bridge: bridge)
        let loaded = store.load()
        self.settings = loaded
        self.previousMonthLabel = bridge.previousCalendarMonthPeriod(biddingZone: loaded.biddingZone).label

        Task.detached(priority: .utility) { [intervalCache, bridge] in
            _ = bridge.tariffCatalog
            InvoicePdfGenerator.purgeOldCachedPdfs()
            await intervalCache.pruneStaleFiles()
        }

        discoverAndRefresh()
    }

    deinit {
        refreshTask?.cancel()
        previewTask?.cancel()
        bridge.close()
    }

    func discoverAndRefresh() {
        refreshTask?.cancel()
        refreshTask = Task { [weak self] in
            guard let self else { return }
            let currentSettings = self.settingsStore.load()
            self.settings = currentSettings
            self.previousMonthLabel = self.bridge.previousCalendarMonthPeriod(biddingZone: currentSettings.biddingZone).label
            self.isScanning = true
            self.isLoadingData = false
            self.loadingProgress = nil
            self.errorMessage = nil

            let localDiscovered = await self.discoveryService.discoverMeters(knownHosts: currentSettings.knownMeterHosts)
            if Task.isCancelled { return }

            if !localDiscovered.isEmpty {
                let hostSpecs = Set(localDiscovered.map { self.formatHostPort($0) })
                self.settingsStore.rememberMeterHosts(hostSpecs)
                self.settings = self.settingsStore.load()
            }

            var cloudError: String? = nil
            var cloudDiscovered: [DiscoveredMeter] = []
            if currentSettings.hasShellyCloudCredentials(bridge: self.bridge) {
                do {
                    cloudDiscovered = try await self.bridge.discoverCloudDevices(
                        serverUrl: currentSettings.shellyCloudServerUrl,
                        authKey: currentSettings.shellyCloudAuthKey
                    )
                } catch {
                    if Task.isCancelled { return }
                    if self.bridge.isCloudAuthError(errorMessage: error.localizedDescription) {
                        cloudError = L10n.str("error_shelly_cloud_auth")
                    } else if localDiscovered.isEmpty {
                        cloudError = error.localizedDescription
                    }
                }
            }
            if Task.isCancelled { return }

            // Local-first merge: keep LAN meter whenever same ID or hex MAC is reachable locally
            let localIds = Set(localDiscovered.map { $0.id.lowercased() })
            let localMacs = Set(localDiscovered.compactMap { extractHexDeviceSuffix($0.id) })
            let merged = localDiscovered + cloudDiscovered.filter { cloud in
                if localIds.contains(cloud.id.lowercased()) { return false }
                if let mac = extractHexDeviceSuffix(cloud.id), localMacs.contains(mac) { return false }
                return true
            }

            let cardPairs: [(DiscoveredMeter, String)] = merged.map { raw in
                let custom = currentSettings.customName(forMeterId: raw.id)
                let displayMeter: DiscoveredMeter
                if let custom, !custom.isEmpty {
                    displayMeter = DiscoveredMeter(
                        id: raw.id,
                        name: custom,
                        host: raw.host,
                        port: raw.port,
                        model: raw.model,
                        adapterType: raw.adapterType
                    )
                } else {
                    displayMeter = raw
                }
                return (displayMeter, raw.name)
            }.sorted { $0.0.name.lowercased() < $1.0.name.lowercased() }

            let ids = Set(cardPairs.map { $0.0.id })
            let retained = self.selectedMeterIds.intersection(ids)
            self.isScanning = false
            self.errorMessage = cloudError
            self.meters = cardPairs.map { MeterCardState(meter: $0.0, rawHardwareName: $0.1) }
            self.selectedMeterIds = retained.isEmpty ? ids : retained

            if !cardPairs.isEmpty {
                await self.refreshMonthToDateData(meterPairs: cardPairs, settings: currentSettings, preservedError: cloudError)
            } else {
                self.combinedMonthToDate = nil
            }
        }
    }

    func addMeterByIp(_ host: String) {
        let clean = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        refreshTask?.cancel()
        refreshTask = Task { [weak self] in
            guard let self else { return }
            self.isScanning = true
            self.isLoadingData = false
            self.loadingProgress = nil
            self.errorMessage = nil

            let rawMeter: DiscoveredMeter?
            do {
                rawMeter = try await self.discoveryService.probeSingleHost(clean)
            } catch {
                if Task.isCancelled { return }
                self.isScanning = false
                self.errorMessage = error.localizedDescription
                return
            }
            if Task.isCancelled { return }

            guard let rawMeter else {
                self.isScanning = false
                self.errorMessage = L10n.fmt("error_connect_meter", clean)
                return
            }

            self.settingsStore.rememberMeterHosts([self.formatHostPort(rawMeter)])
            let currentSettings = self.settingsStore.load()
            self.settings = currentSettings

            let newMac = extractHexDeviceSuffix(rawMeter.id)
            let existing: [(DiscoveredMeter, String)] = self.meters
                .filter { card in
                    if card.meter.id.lowercased() == rawMeter.id.lowercased() { return false }
                    if let newMac, extractHexDeviceSuffix(card.meter.id) == newMac { return false }
                    return true
                }
                .map { ($0.meter, $0.rawHardwareName) }

            let custom = currentSettings.customName(forMeterId: rawMeter.id)
            let displayNew: DiscoveredMeter
            if let custom, !custom.isEmpty {
                displayNew = DiscoveredMeter(
                    id: rawMeter.id,
                    name: custom,
                    host: rawMeter.host,
                    port: rawMeter.port,
                    model: rawMeter.model,
                    adapterType: rawMeter.adapterType
                )
            } else {
                displayNew = rawMeter
            }

            let updatedPairs = (existing + [(displayNew, rawMeter.name)])
                .sorted { $0.0.name.lowercased() < $1.0.name.lowercased() }

            self.isScanning = false
            self.meters = updatedPairs.map { MeterCardState(meter: $0.0, rawHardwareName: $0.1) }
            self.selectedMeterIds.insert(rawMeter.id)

            await self.refreshMonthToDateData(meterPairs: updatedPairs, settings: currentSettings)
        }
    }

    func toggleMeterSelection(_ meterId: String) {
        if selectedMeterIds.contains(meterId) {
            selectedMeterIds.remove(meterId)
        } else {
            selectedMeterIds.insert(meterId)
        }
    }

    func updateMeterMetadata(
        meterId: String,
        customName: String,
        recipientName: String,
        pricingOverride: MeterPricingOverride?
    ) {
        settingsStore.saveMeterMetadata(
            meterId: meterId,
            customName: customName,
            recipientName: recipientName,
            pricingOverride: pricingOverride
        )
        let updatedSettings = settingsStore.load()
        self.settings = updatedSettings

        let updatedPairs: [(DiscoveredMeter, String)] = meters.map { card in
            let custom = updatedSettings.customName(forMeterId: card.meter.id)
            let effectiveName = (custom?.isEmpty == false) ? custom! : card.rawHardwareName
            let m = DiscoveredMeter(
                id: card.meter.id,
                name: effectiveName,
                host: card.meter.host,
                port: card.meter.port,
                model: card.meter.model,
                adapterType: card.meter.adapterType
            )
            return (m, card.rawHardwareName)
        }
        self.meters = updatedPairs.map { pair in
            let old = self.meters.first { $0.meter.id == pair.0.id }
            return MeterCardState(
                meter: pair.0,
                rawHardwareName: pair.1,
                liveStatus: old?.liveStatus,
                monthToDateSummary: old?.monthToDateSummary,
                error: old?.error
            )
        }

        if !updatedPairs.isEmpty {
            refreshTask?.cancel()
            refreshTask = Task { [weak self] in
                guard let self else { return }
                await self.refreshMonthToDateData(meterPairs: updatedPairs, settings: updatedSettings)
            }
        }
    }

    func saveSettings(_ newSettings: AppSettings) {
        let prev = settings
        let cloudChanged = prev.shellyCloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines)
            != newSettings.shellyCloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines)
            || prev.shellyCloudAuthKey.trimmingCharacters(in: .whitespacesAndNewlines)
            != newSettings.shellyCloudAuthKey.trimmingCharacters(in: .whitespacesAndNewlines)

        settingsStore.savePricingAndHeader(newSettings)
        let loaded = settingsStore.load()
        self.settings = loaded
        self.previousMonthLabel = bridge.previousCalendarMonthPeriod(biddingZone: loaded.biddingZone).label

        refreshTask?.cancel()
        refreshTask = Task { [weak self] in
            guard let self else { return }
            if cloudChanged {
                try? await self.bridge.clearCachedCloudAdapter()
                if loaded.shellyCloudServerUrl.isEmpty && loaded.shellyCloudAuthKey.isEmpty {
                    await self.intervalCache.clearCloudCache()
                }
                self.discoverAndRefresh()
            } else {
                let currentPairs = self.meters.map { ($0.meter, $0.rawHardwareName) }
                if !currentPairs.isEmpty {
                    await self.refreshMonthToDateData(meterPairs: currentPairs, settings: loaded)
                }
            }
        }
    }

    func openPreviousMonthInvoicePreview(metersToBill: [DiscoveredMeter]) {
        guard !metersToBill.isEmpty, !isLoadingPreview, !isGeneratingPdf else { return }
        previewTask?.cancel()
        previewTask = Task { [weak self] in
            guard let self else { return }
            let currentSettings = self.settingsStore.load()
            let defaultFixedLabel = L10n.str("default_fixed_fee_label")
            let perMeterConfigs = Dictionary(uniqueKeysWithValues: metersToBill.map {
                ($0.id, currentSettings.billingConfig(forMeterId: $0.id, bridge: self.bridge, defaultFixedFeeLabel: defaultFixedLabel))
            })
            let primaryZoneCode: String
            if metersToBill.count == 1, let singleCfg = perMeterConfigs[metersToBill[0].id] {
                primaryZoneCode = singleCfg.biddingZone
            } else {
                primaryZoneCode = currentSettings.biddingZone
            }
            let zoneInfo = self.bridge.findBiddingZone(code: primaryZoneCode)
            let period = self.bridge.previousCalendarMonthPeriod(biddingZone: zoneInfo.code)

            self.isLoadingPreview = true
            self.previewProgress = 0.0
            self.errorMessage = nil

            do {
                let defaultConfig = currentSettings.toBillingConfig(bridge: self.bridge, defaultFixedFeeLabel: defaultFixedLabel)
                let neededZones = Set(
                    perMeterConfigs.values
                        .filter { $0.energyPricingMode == .spot }
                        .map { self.bridge.findBiddingZone(code: $0.biddingZone).code }
                )
                let needsSpot = !neededZones.isEmpty
                let tracker = ProgressTracker(meterCount: metersToBill.count, needsSpot: needsSpot)

                async let spotPricesByZoneTask = self.fetchSpotPricesByZoneIfNeeded(
                    neededZones: neededZones,
                    fromEpochSeconds: period.startEpochSeconds,
                    toEpochSeconds: period.endEpochSeconds,
                    tracker: tracker,
                    isPreview: true
                )

                let seriesList: [MeterReadingSeries] = try await withThrowingTaskGroup(of: (Int, MeterReadingSeries).self) { group in
                    for (idx, meter) in metersToBill.enumerated() {
                        group.addTask {
                            let intervals = try await self.intervalCache.getOrFetchMeterIntervals(
                                meterId: meter.id,
                                adapterType: meter.adapterType,
                                fromEpochSeconds: period.startEpochSeconds,
                                toEpochSeconds: period.endEpochSeconds,
                                bucketSeconds: currentSettings.billingBucketSeconds,
                                onProgress: { p in
                                    let overall = tracker.updateMeter(meter.id, value: p)
                                    Task { @MainActor in self.previewProgress = overall }
                                }
                            ) { missFrom, missTo, subProgress in
                                try await self.bridge.fetchEnergyIntervals(
                                    meter: meter,
                                    fromEpochSeconds: missFrom,
                                    toEpochSeconds: missTo,
                                    bucketSeconds: Int32(currentSettings.billingBucketSeconds),
                                    cloudServerUrl: currentSettings.shellyCloudServerUrl,
                                    cloudAuthKey: currentSettings.shellyCloudAuthKey,
                                    onProgress: { kFloat in subProgress(kFloat.floatValue) }
                                )
                            }
                            return (idx, MeterReadingSeries(meter: meter, intervals: intervals))
                        }
                    }
                    var indexed: [(Int, MeterReadingSeries)] = []
                    for try await item in group { indexed.append(item) }
                    return indexed.sorted { $0.0 < $1.0 }.map(\.1)
                }

                let spotPricesByZone = try await spotPricesByZoneTask
                if Task.isCancelled { return }

                let billingInputs = seriesList.map { series in
                    MeterBillingInput(series: series, config: perMeterConfigs[series.meter.id] ?? defaultConfig)
                }
                let invoice = self.bridge.calculateInvoice(
                    period: period,
                    inputs: billingInputs,
                    spotPrices: spotPricesByZone[zoneInfo.code] ?? [],
                    defaultConfig: defaultConfig,
                    spotPricesByZone: spotPricesByZone
                )

                var headerSettings = currentSettings.headerInfo
                if metersToBill.count == 1,
                   let overrideRecipient = currentSettings.recipient(forMeterId: metersToBill[0].id),
                   !overrideRecipient.isEmpty {
                    headerSettings.recipientName = overrideRecipient
                }

                self.isLoadingPreview = false
                self.previewProgress = nil
                self.invoicePreview = InvoicePreviewState(invoice: invoice, header: headerSettings.toCore())
            } catch {
                if Task.isCancelled { return }
                self.isLoadingPreview = false
                self.previewProgress = nil
                self.errorMessage = error.localizedDescription.isEmpty
                    ? L10n.str("error_generate_pdf")
                    : error.localizedDescription
            }
        }
    }

    func cancelInvoicePreview() {
        previewTask?.cancel()
        previewTask = nil
        isLoadingPreview = false
        previewProgress = nil
    }

    func dismissInvoicePreview() {
        invoicePreview = nil
        errorMessage = nil
    }

    func shareCurrentPreviewPdf() {
        guard let preview = invoicePreview, !isGeneratingPdf else { return }
        isGeneratingPdf = true
        errorMessage = nil
        Task { [weak self] in
            guard let self else { return }
            do {
                let url = try InvoicePdfGenerator.generatePdfUrl(
                    invoice: preview.invoice,
                    header: preview.header,
                    bridge: self.bridge
                )
                let meterTitle = preview.invoice.meters.map(\.name).joined(separator: ", ")
                let subject = L10n.fmt("share_invoice_subject", preview.invoice.period.label, meterTitle)
                self.isGeneratingPdf = false
                self.shareItem = SharePdfItem(url: url, subject: subject)
            } catch {
                self.isGeneratingPdf = false
                self.errorMessage = error.localizedDescription.isEmpty
                    ? L10n.str("error_generate_pdf")
                    : error.localizedDescription
            }
        }
    }

    // MARK: - Month-to-date Refresh

    private func refreshMonthToDateData(
        meterPairs: [(DiscoveredMeter, String)],
        settings: AppSettings,
        preservedError: String? = nil
    ) async {
        let zoneInfo = bridge.findBiddingZone(code: settings.biddingZone)
        let period = bridge.currentMonthToDatePeriod(biddingZone: zoneInfo.code)

        isLoadingData = true
        loadingProgress = 0.0
        errorMessage = preservedError

        do {
            let defaultFixedLabel = L10n.str("default_fixed_fee_label")
            let defaultConfig = settings.toBillingConfig(bridge: bridge, defaultFixedFeeLabel: defaultFixedLabel)
            let perMeterConfigs = Dictionary(uniqueKeysWithValues: meterPairs.map { pair in
                (pair.0.id, settings.billingConfig(forMeterId: pair.0.id, bridge: bridge, defaultFixedFeeLabel: defaultFixedLabel))
            })
            let neededZones = Set(
                perMeterConfigs.values
                    .filter { $0.energyPricingMode == .spot }
                    .map { bridge.findBiddingZone(code: $0.biddingZone).code }
            )
            let needsSpot = !neededZones.isEmpty
            let tracker = ProgressTracker(meterCount: meterPairs.count, needsSpot: needsSpot)

            async let spotPricesByZoneTask = self.fetchSpotPricesByZoneIfNeeded(
                neededZones: neededZones,
                fromEpochSeconds: period.startEpochSeconds,
                toEpochSeconds: period.endEpochSeconds,
                tracker: tracker,
                isPreview: false
            )

            struct MeterFetchResult {
                let index: Int
                let meter: DiscoveredMeter
                let rawName: String
                let live: MeterLiveStatus?
                let intervals: [EnergyInterval]?
            }

            let fetchedResults: [MeterFetchResult] = await withTaskGroup(of: MeterFetchResult.self) { group in
                for (idx, pair) in meterPairs.enumerated() {
                    let (meter, rawName) = pair
                    let bridge = self.bridge
                    let cache = self.intervalCache
                    let cloudUrl = settings.shellyCloudServerUrl
                    let cloudKey = settings.shellyCloudAuthKey
                    let bucketSec = settings.billingBucketSeconds
                    let startSec = period.startEpochSeconds
                    let endSec = period.endEpochSeconds
                    group.addTask {
                        syncLog.info("Fetching live status for \(meter.model, privacy: .public) (\(meter.adapterType, privacy: .public))")
                        let live: MeterLiveStatus?
                        do {
                            live = try await bridge.fetchLiveStatus(
                                meter: meter,
                                cloudServerUrl: cloudUrl,
                                cloudAuthKey: cloudKey
                            )
                            syncLog.info("Live status OK: \(live?.totalPowerWatts ?? 0, privacy: .public) W")
                        } catch {
                            syncLog.warning("Live status failed: \(error.localizedDescription, privacy: .public)")
                            live = nil
                        }
                        let intervals: [EnergyInterval]?
                        do {
                            intervals = try await cache.getOrFetchMeterIntervals(
                                meterId: meter.id,
                                adapterType: meter.adapterType,
                                fromEpochSeconds: startSec,
                                toEpochSeconds: endSec,
                                bucketSeconds: bucketSec,
                                onProgress: { p in
                                    let overall = tracker.updateMeter(meter.id, value: p)
                                    Task { @MainActor in self.loadingProgress = overall }
                                }
                            ) { missFrom, missTo, subProgress in
                                syncLog.info("Fetching intervals \(missFrom)..\(missTo) (bucket=\(bucketSec)s)")
                                return try await bridge.fetchEnergyIntervals(
                                    meter: meter,
                                    fromEpochSeconds: missFrom,
                                    toEpochSeconds: missTo,
                                    bucketSeconds: Int32(bucketSec),
                                    cloudServerUrl: cloudUrl,
                                    cloudAuthKey: cloudKey,
                                    onProgress: { kFloat in subProgress(kFloat.floatValue) }
                                )
                            }
                            syncLog.info("Intervals OK: \(intervals?.count ?? 0) buckets")
                        } catch {
                            syncLog.error("Intervals failed: \(error.localizedDescription, privacy: .public)")
                            intervals = nil
                        }
                        return MeterFetchResult(index: idx, meter: meter, rawName: rawName, live: live, intervals: intervals)
                    }
                }
                var all: [MeterFetchResult] = []
                for await r in group { all.append(r) }
                return all.sorted { $0.index < $1.index }
            }

            let spotPricesByZone = try await spotPricesByZoneTask
            if Task.isCancelled { return }

            var validInputs: [MeterBillingInput] = []
            let cardStates: [MeterCardState] = fetchedResults.map { res in
                if let intervals = res.intervals {
                    let series = MeterReadingSeries(meter: res.meter, intervals: intervals)
                    let cfg = perMeterConfigs[res.meter.id] ?? defaultConfig
                    let input = MeterBillingInput(series: series, config: cfg)
                    validInputs.append(input)
                    let meterZoneCode = bridge.findBiddingZone(code: cfg.biddingZone).code
                    let summary = bridge.calculateInvoice(
                        period: period,
                        inputs: [input],
                        spotPrices: spotPricesByZone[meterZoneCode] ?? [],
                        defaultConfig: cfg,
                        spotPricesByZone: spotPricesByZone
                    )
                    return MeterCardState(
                        meter: res.meter,
                        rawHardwareName: res.rawName,
                        liveStatus: res.live,
                        monthToDateSummary: summary
                    )
                } else {
                    return MeterCardState(
                        meter: res.meter,
                        rawHardwareName: res.rawName,
                        liveStatus: res.live,
                        error: L10n.str("error_meter_unreachable")
                    )
                }
            }

            let combined: InvoiceSummary?
            if validInputs.count > 1 {
                combined = bridge.calculateInvoice(
                    period: period,
                    inputs: validInputs,
                    spotPrices: spotPricesByZone[zoneInfo.code] ?? [],
                    defaultConfig: defaultConfig,
                    spotPricesByZone: spotPricesByZone
                )
            } else {
                combined = nil
            }

            self.isLoadingData = false
            self.loadingProgress = nil
            self.meters = cardStates
            self.combinedMonthToDate = combined
        } catch {
            if Task.isCancelled { return }
            self.isLoadingData = false
            self.loadingProgress = nil
            self.errorMessage = error.localizedDescription.isEmpty
                ? L10n.str("error_load_mtd")
                : error.localizedDescription
        }
    }

    private func fetchSpotPricesByZoneIfNeeded(
        neededZones: Set<String>,
        fromEpochSeconds: Int64,
        toEpochSeconds: Int64,
        tracker: ProgressTracker,
        isPreview: Bool
    ) async throws -> [String: [SpotPricePoint]] {
        guard !neededZones.isEmpty else { return [:] }
        let cache = self.intervalCache
        let bridge = self.bridge
        let result: [String: [SpotPricePoint]] = try await withThrowingTaskGroup(of: (String, [SpotPricePoint]).self) { group in
            for zCode in neededZones {
                group.addTask {
                    let prices = try await cache.getOrFetchSpotPrices(
                        biddingZone: zCode,
                        fromEpochSeconds: fromEpochSeconds,
                        toEpochSeconds: toEpochSeconds
                    ) { missFrom, missTo in
                        try await bridge.fetchSpotPrices(
                            biddingZone: zCode,
                            fromEpochSeconds: missFrom,
                            toEpochSeconds: missTo
                        )
                    }
                    return (zCode, prices)
                }
            }
            var map: [String: [SpotPricePoint]] = [:]
            for try await (zCode, prices) in group {
                map[zCode] = prices
            }
            return map
        }
        let progress = tracker.markSpotDone()
        if isPreview {
            self.previewProgress = progress
        } else {
            self.loadingProgress = progress
        }
        return result
    }

    private func formatHostPort(_ meter: DiscoveredMeter) -> String {
        meter.port == 80 ? meter.host : "\(meter.host):\(meter.port)"
    }
}
