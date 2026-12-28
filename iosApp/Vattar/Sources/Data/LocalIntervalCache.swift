import CryptoKit
import Foundation
import VattarCore

private let cacheSchemaVersion = 3

private struct CachedRangeRecord: Codable {
    let startEpochSeconds: Int64
    let endEpochSeconds: Int64
}

private struct EnergyIntervalRecord: Codable {
    let startEpochSeconds: Int64
    let durationSeconds: Int32
    let activeEnergyWh: Double
}

private struct SpotPriceRecord: Codable {
    let startEpochSeconds: Int64
    let durationSeconds: Int32
    let eurPerKwh: Double
}

private struct MeterCachePayload: Codable {
    var schemaVersion: Int = cacheSchemaVersion
    var coveredRanges: [CachedRangeRecord] = []
    var intervals: [EnergyIntervalRecord] = []
}

private struct SpotCachePayload: Codable {
    var schemaVersion: Int = cacheSchemaVersion
    var coveredRanges: [CachedRangeRecord] = []
    var prices: [SpotPriceRecord] = []
}

/// Ephemeral on-device cache in `Caches/vattar_interval_cache` (excluded from iCloud backups).
///
/// - Automatically prunes entries older than 75 days (keeps current + previous month only).
/// - Keeps the trailing 15 minutes (LAN) or 2 hours (Shelly Cloud) uncached so in-progress
///   intervals are always fetched fresh.
actor LocalIntervalCache {
    private static let finalizationBufferSeconds: Int64 = 900
    private static let cloudFinalizationBufferSeconds: Int64 = 7_200
    private static let retentionSeconds: Int64 = 75 * 86_400

    private let bridge: VattarCoreBridge
    private let cacheRoot: URL
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    init(bridge: VattarCoreBridge) {
        self.bridge = bridge
        let cachesDir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        self.cacheRoot = cachesDir.appendingPathComponent("vattar_interval_cache", isDirectory: true)
    }

    func getOrFetchMeterIntervals(
        meterId: String,
        adapterType: String,
        fromEpochSeconds: Int64,
        toEpochSeconds: Int64,
        bucketSeconds: Int = 900,
        onProgress: (@Sendable (Float) -> Void)? = nil,
        fetcher: (_ missFrom: Int64, _ missTo: Int64, _ subProgress: @escaping @Sendable (Float) -> Void) async throws -> [EnergyInterval]
    ) async throws -> [EnergyInterval] {
        if toEpochSeconds <= fromEpochSeconds {
            onProgress?(1.0)
            return []
        }

        let isCloud = adapterType == ShellyCloudAdapter.companion.ADAPTER_TYPE
        let effectiveBucket = isCloud ? 3600 : max(900, bucketSeconds)
        let fileKey = "meter_\(isCloud ? "cloud_" : "lan_")\(sha256Prefix("\(adapterType):\(effectiveBucket):\(meterId)"))"
        let fileUrl = cacheRoot.appendingPathComponent("\(fileKey).json")

        let nowSec = Int64(Date().timeIntervalSince1970)
        let finalizationBuffer = isCloud ? Self.cloudFinalizationBufferSeconds : Self.finalizationBufferSeconds
        let bucketAlignSec = Int64(effectiveBucket)
        let safeCacheCeiling = ((nowSec - finalizationBuffer) / bucketAlignSec) * bucketAlignSec
        let pruneBefore = ((nowSec - Self.retentionSeconds) / bucketAlignSec) * bucketAlignSec

        let existing = readMeterCache(fileUrl)
        let validCovered: [CachedTimeRange] = existing.coveredRanges.compactMap { r in
            let cappedEnd = (min(r.endEpochSeconds, safeCacheCeiling) / bucketAlignSec) * bucketAlignSec
            return cappedEnd > r.startEpochSeconds
                ? CachedTimeRange(startEpochSeconds: r.startEpochSeconds, endEpochSeconds: cappedEnd)
                : nil
        }

        let missingRanges = bridge.computeMissingRanges(
            fromEpochSeconds: fromEpochSeconds,
            toEpochSeconds: toEpochSeconds,
            coveredRanges: validCovered
        )

        if missingRanges.isEmpty {
            onProgress?(1.0)
            return existing.intervals
                .filter { $0.startEpochSeconds >= fromEpochSeconds && $0.startEpochSeconds < toEpochSeconds }
                .sorted { $0.startEpochSeconds < $1.startEpochSeconds }
                .map { EnergyInterval(startEpochSeconds: $0.startEpochSeconds, durationSeconds: $0.durationSeconds, activeEnergyWh: $0.activeEnergyWh) }
        }

        let totalMissingSeconds = Double(missingRanges.reduce(Int64(0)) { $0 + max(1, $1.endEpochSeconds - $1.startEpochSeconds) })
        var completedMissingSeconds = 0.0
        var fetchedIntervals: [EnergyInterval] = []
        var newlyCovered: [CachedTimeRange] = []

        for miss in missingRanges {
            let alignedMissStart = (miss.startEpochSeconds / bucketAlignSec) * bucketAlignSec
            let missSpan = Double(max(1, miss.endEpochSeconds - alignedMissStart))
            let completedSnapshot = completedMissingSeconds
            let chunk = try await fetcher(alignedMissStart, miss.endEpochSeconds) { sub in
                let clamped = max(0.0, min(1.0, Double(sub)))
                let overall = Float(max(0.0, min(0.99, (completedSnapshot + clamped * missSpan) / totalMissingSeconds)))
                onProgress?(overall)
            }
            fetchedIntervals.append(contentsOf: chunk)

            let maxReturnedEnd = chunk.map { $0.startEpochSeconds + Int64($0.durationSeconds) }.max()
            let effectiveEnd: Int64
            if isCloud {
                if let maxEnd = maxReturnedEnd {
                    effectiveEnd = min(miss.endEpochSeconds, min(maxEnd, safeCacheCeiling))
                } else {
                    effectiveEnd = Int64.min
                }
            } else {
                effectiveEnd = min(miss.endEpochSeconds, safeCacheCeiling)
            }

            let cacheableEnd = effectiveEnd > alignedMissStart
                ? (effectiveEnd / bucketAlignSec) * bucketAlignSec
                : Int64.min
            if cacheableEnd > alignedMissStart {
                newlyCovered.append(CachedTimeRange(startEpochSeconds: alignedMissStart, endEpochSeconds: cacheableEnd))
            }
            completedMissingSeconds += missSpan
        }

        let latest = readMeterCache(fileUrl)
        var byTs: [Int64: EnergyIntervalRecord] = [:]
        for iv in latest.intervals where iv.startEpochSeconds >= pruneBefore {
            byTs[iv.startEpochSeconds] = iv
        }
        for iv in fetchedIntervals where iv.startEpochSeconds >= pruneBefore {
            byTs[iv.startEpochSeconds] = EnergyIntervalRecord(
                startEpochSeconds: iv.startEpochSeconds,
                durationSeconds: iv.durationSeconds,
                activeEnergyWh: iv.activeEnergyWh
            )
        }

        let combinedCovered = latest.coveredRanges.map {
            CachedTimeRange(startEpochSeconds: $0.startEpochSeconds, endEpochSeconds: $0.endEpochSeconds)
        } + newlyCovered
        let updatedCovered = bridge.pruneRangesBefore(ranges: combinedCovered, minStartEpochSeconds: pruneBefore)
        let sortedAll = byTs.values.sorted { $0.startEpochSeconds < $1.startEpochSeconds }

        writeMeterCache(
            fileUrl,
            payload: MeterCachePayload(
                coveredRanges: updatedCovered.map { CachedRangeRecord(startEpochSeconds: $0.startEpochSeconds, endEpochSeconds: $0.endEpochSeconds) },
                intervals: sortedAll
            )
        )

        onProgress?(1.0)
        return sortedAll
            .filter { $0.startEpochSeconds >= fromEpochSeconds && $0.startEpochSeconds < toEpochSeconds }
            .map { EnergyInterval(startEpochSeconds: $0.startEpochSeconds, durationSeconds: $0.durationSeconds, activeEnergyWh: $0.activeEnergyWh) }
    }

    func getOrFetchSpotPrices(
        biddingZone: String,
        fromEpochSeconds: Int64,
        toEpochSeconds: Int64,
        fetcher: (_ missFrom: Int64, _ missTo: Int64) async throws -> [SpotPricePoint]
    ) async throws -> [SpotPricePoint] {
        if toEpochSeconds <= fromEpochSeconds { return [] }

        let cleanZone = biddingZone.trimmingCharacters(in: .whitespacesAndNewlines)
            .uppercased()
            .filter { $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" }
        let fileKey = "spot_\(cleanZone)"
        let fileUrl = cacheRoot.appendingPathComponent("\(fileKey).json")
        let nowSec = Int64(Date().timeIntervalSince1970)
        let pruneBefore = ((nowSec - Self.retentionSeconds) / 3600) * 3600

        let existing = readSpotCache(fileUrl)
        let existingCovered = existing.coveredRanges.map {
            CachedTimeRange(startEpochSeconds: $0.startEpochSeconds, endEpochSeconds: $0.endEpochSeconds)
        }
        let missingRanges = bridge.computeMissingRanges(
            fromEpochSeconds: fromEpochSeconds,
            toEpochSeconds: toEpochSeconds,
            coveredRanges: existingCovered
        )

        if missingRanges.isEmpty {
            return existing.prices
                .filter { ($0.startEpochSeconds + Int64($0.durationSeconds)) > fromEpochSeconds && $0.startEpochSeconds < toEpochSeconds }
                .sorted { $0.startEpochSeconds < $1.startEpochSeconds }
                .map { SpotPricePoint(startEpochSeconds: $0.startEpochSeconds, durationSeconds: $0.durationSeconds, eurPerKwh: $0.eurPerKwh) }
        }

        var fetchedPrices: [SpotPricePoint] = []
        var newlyCovered: [CachedTimeRange] = []

        for miss in missingRanges {
            let chunk = try await fetcher(miss.startEpochSeconds, miss.endEpochSeconds)
            fetchedPrices.append(contentsOf: chunk)
            if !chunk.isEmpty {
                let sortedChunk = chunk.sorted { $0.startEpochSeconds < $1.startEpochSeconds }
                var spanStart = max(miss.startEpochSeconds, sortedChunk[0].startEpochSeconds)
                var spanEnd = sortedChunk[0].startEpochSeconds + Int64(sortedChunk[0].durationSeconds)
                for pt in sortedChunk.dropFirst() {
                    if pt.startEpochSeconds <= spanEnd {
                        spanEnd = max(spanEnd, pt.startEpochSeconds + Int64(pt.durationSeconds))
                    } else {
                        if spanEnd > spanStart {
                            newlyCovered.append(CachedTimeRange(startEpochSeconds: spanStart, endEpochSeconds: spanEnd))
                        }
                        spanStart = pt.startEpochSeconds
                        spanEnd = pt.startEpochSeconds + Int64(pt.durationSeconds)
                    }
                }
                if spanEnd > spanStart {
                    newlyCovered.append(CachedTimeRange(startEpochSeconds: spanStart, endEpochSeconds: spanEnd))
                }
            }
        }

        let latest = readSpotCache(fileUrl)
        var byTs: [Int64: SpotPriceRecord] = [:]
        for p in latest.prices where p.startEpochSeconds >= pruneBefore {
            byTs[p.startEpochSeconds] = p
        }
        for p in fetchedPrices where p.startEpochSeconds >= pruneBefore {
            byTs[p.startEpochSeconds] = SpotPriceRecord(
                startEpochSeconds: p.startEpochSeconds,
                durationSeconds: p.durationSeconds,
                eurPerKwh: p.eurPerKwh
            )
        }

        let combinedCovered = latest.coveredRanges.map {
            CachedTimeRange(startEpochSeconds: $0.startEpochSeconds, endEpochSeconds: $0.endEpochSeconds)
        } + newlyCovered
        let updatedCovered = bridge.pruneRangesBefore(ranges: combinedCovered, minStartEpochSeconds: pruneBefore)
        let sortedAll = byTs.values.sorted { $0.startEpochSeconds < $1.startEpochSeconds }

        writeSpotCache(
            fileUrl,
            payload: SpotCachePayload(
                coveredRanges: updatedCovered.map { CachedRangeRecord(startEpochSeconds: $0.startEpochSeconds, endEpochSeconds: $0.endEpochSeconds) },
                prices: sortedAll
            )
        )

        return sortedAll
            .filter { ($0.startEpochSeconds + Int64($0.durationSeconds)) > fromEpochSeconds && $0.startEpochSeconds < toEpochSeconds }
            .map { SpotPricePoint(startEpochSeconds: $0.startEpochSeconds, durationSeconds: $0.durationSeconds, eurPerKwh: $0.eurPerKwh) }
    }

    func clearCloudCache() {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: cacheRoot, includingPropertiesForKeys: nil) else { return }
        for url in files where url.lastPathComponent.hasPrefix("meter_cloud_") {
            try? fm.removeItem(at: url)
        }
    }

    func pruneStaleFiles() {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: cacheRoot, includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        let cutoff = Date().addingTimeInterval(-Double(Self.retentionSeconds))
        for url in files {
            if url.pathExtension == "tmp" {
                try? fm.removeItem(at: url)
                continue
            }
            if let values = try? url.resourceValues(forKeys: [.contentModificationDateKey]),
               let modDate = values.contentModificationDate,
               modDate < cutoff {
                try? fm.removeItem(at: url)
            }
        }
    }

    private func ensureCacheDir() {
        let fm = FileManager.default
        if !fm.fileExists(atPath: cacheRoot.path) {
            try? fm.createDirectory(at: cacheRoot, withIntermediateDirectories: true)
        }
        var dirUrl = cacheRoot
        var resourceValues = URLResourceValues()
        resourceValues.isExcludedFromBackup = true
        try? dirUrl.setResourceValues(resourceValues)
    }

    private func readMeterCache(_ url: URL) -> MeterCachePayload {
        guard let data = try? Data(contentsOf: url),
              let parsed = try? decoder.decode(MeterCachePayload.self, from: data),
              parsed.schemaVersion == cacheSchemaVersion else {
            return MeterCachePayload()
        }
        return parsed
    }

    private func writeMeterCache(_ url: URL, payload: MeterCachePayload) {
        ensureCacheDir()
        guard let data = try? encoder.encode(payload) else { return }
        try? data.write(to: url, options: .atomic)
    }

    private func readSpotCache(_ url: URL) -> SpotCachePayload {
        guard let data = try? Data(contentsOf: url),
              let parsed = try? decoder.decode(SpotCachePayload.self, from: data),
              parsed.schemaVersion == cacheSchemaVersion else {
            return SpotCachePayload()
        }
        return parsed
    }

    private func writeSpotCache(_ url: URL, payload: SpotCachePayload) {
        ensureCacheDir()
        guard let data = try? encoder.encode(payload) else { return }
        try? data.write(to: url, options: .atomic)
    }

    private func sha256Prefix(_ input: String) -> String {
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}
