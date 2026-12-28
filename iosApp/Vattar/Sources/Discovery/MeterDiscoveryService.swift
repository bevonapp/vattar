import Darwin
import Foundation
import Network
import VattarCore

/// Zero-config local Wi-Fi meter discovery for iOS.
///
/// Discovery pipeline:
/// 1. Re-probes previously known local meter hosts (`host:port`) immediately.
/// 2. Runs Apple Bonjour / mDNS (`_shelly._tcp.`) via `NWBrowser` + `NetService` address resolution.
/// 3. If no meters were found via mDNS/cache, falls back to a bounded `/24` scan strictly on
///    the active Wi-Fi (`en0`) private IPv4 subnet (never scanning cellular or VPN interfaces).
final class MeterDiscoveryService {
    private static let shellyMdnsType = "_shelly._tcp"
    private let bridge: VattarCoreBridge

    init(bridge: VattarCoreBridge) {
        self.bridge = bridge
    }

    func discoverMeters(knownHosts: Set<String> = []) async -> [DiscoveredMeter] {
        var found: [String: DiscoveredMeter] = [:]

        async let knownResults = probeKnownHosts(knownHosts)
        async let mdnsResults = discoverAndProbeViaMdns(durationNanoseconds: 2_800_000_000)

        for meter in await knownResults {
            found[meter.id] = meter
        }
        for meter in await mdnsResults {
            found[meter.id] = meter
        }

        if found.isEmpty, let subnetPrefix = Self.detectWifiIpv4SubnetPrefix() {
            let scanned = await scanSubnet(prefix: subnetPrefix)
            for meter in scanned {
                found[meter.id] = meter
            }
        }

        return found.values.sorted { $0.name.lowercased() < $1.name.lowercased() }
    }

    func probeSingleHost(_ hostInput: String) async throws -> DiscoveredMeter? {
        let (host, port) = Self.parseHostPort(hostInput)
        guard Self.isValidLocalHost(host) else {
            throw NSError(
                domain: "VattarDiscovery",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "Only local LAN IP addresses or .local hostnames are allowed"]
            )
        }
        return await probeWithTimeout(host: host, port: port, timeoutSeconds: 2.5)
    }

    private func probeKnownHosts(_ hosts: Set<String>) async -> [DiscoveredMeter] {
        await withTaskGroup(of: DiscoveredMeter?.self) { group in
            for spec in hosts {
                let (host, port) = Self.parseHostPort(spec)
                guard Self.isValidLocalHost(host) else { continue }
                group.addTask {
                    await self.probeWithTimeout(host: host, port: port, timeoutSeconds: 1.8)
                }
            }
            var results: [DiscoveredMeter] = []
            for await meter in group {
                if let meter { results.append(meter) }
            }
            return results
        }
    }

    private func discoverAndProbeViaMdns(durationNanoseconds: UInt64) async -> [DiscoveredMeter] {
        let candidates = await browseMdnsCandidates(durationNanoseconds: durationNanoseconds)
        guard !candidates.isEmpty else { return [] }

        return await withTaskGroup(of: DiscoveredMeter?.self) { group in
            for (host, port) in candidates {
                guard Self.isValidLocalHost(host) else { continue }
                group.addTask {
                    await self.probeWithTimeout(host: host, port: port, timeoutSeconds: 1.8)
                }
            }
            var results: [DiscoveredMeter] = []
            for await meter in group {
                if let meter { results.append(meter) }
            }
            return results
        }
    }

    private func browseMdnsCandidates(durationNanoseconds: UInt64) async -> [(String, Int)] {
        let collector = MdnsCandidateCollector()
        let params = NWParameters()
        params.includePeerToPeer = false
        let browser = NWBrowser(for: .bonjour(type: Self.shellyMdnsType, domain: "local."), using: params)
        let queue = DispatchQueue(label: "app.bevon.vattar.mdns")

        browser.browseResultsChangedHandler = { results, _ in
            for result in results {
                if case let .service(name, type, domain, _) = result.endpoint {
                    collector.addService(name: name, type: type, domain: domain)
                }
            }
        }
        browser.start(queue: queue)
        try? await Task.sleep(nanoseconds: durationNanoseconds)
        browser.cancel()

        return await collector.resolveAll()
    }

    private func scanSubnet(prefix: String) async -> [DiscoveredMeter] {
        let octets = Array(1...254)
        let batchSize = 32
        var found: [DiscoveredMeter] = []

        var idx = 0
        while idx < octets.count {
            if Task.isCancelled { break }
            let end = min(idx + batchSize, octets.count)
            let slice = octets[idx..<end]
            let batchResults = await withTaskGroup(of: DiscoveredMeter?.self) { group in
                for octet in slice {
                    let ip = "\(prefix).\(octet)"
                    group.addTask {
                        await self.probeWithTimeout(host: ip, port: 80, timeoutSeconds: 0.75)
                    }
                }
                var res: [DiscoveredMeter] = []
                for await meter in group {
                    if let meter { res.append(meter) }
                }
                return res
            }
            found.append(contentsOf: batchResults)
            idx = end
        }
        return found
    }

    private func probeWithTimeout(host: String, port: Int, timeoutSeconds: Double) async -> DiscoveredMeter? {
        await withTaskGroup(of: DiscoveredMeter?.self) { group in
            group.addTask {
                try? await self.bridge.probeLocalDevice(host: host, port: Int32(port))
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(timeoutSeconds * 1_000_000_000))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    // MARK: - Host parsing & validation

    static func parseHostPort(_ raw: String) -> (String, Int) {
        var cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.lowercased().hasPrefix("http://") {
            cleaned = String(cleaned.dropFirst(7))
        } else if cleaned.lowercased().hasPrefix("https://") {
            cleaned = String(cleaned.dropFirst(8))
        }
        while cleaned.hasSuffix("/") { cleaned.removeLast() }

        if cleaned.hasPrefix("["), let closeIdx = cleaned.firstIndex(of: "]") {
            let h = String(cleaned[cleaned.index(after: cleaned.startIndex)..<closeIdx])
            let rest = String(cleaned[cleaned.index(after: closeIdx)...])
            if rest.isEmpty { return (h, 80) }
            if rest.hasPrefix(":"), let p = Int(rest.dropFirst()), (1...65535).contains(p) {
                return (h, p)
            }
            return ("", 80)
        }

        let colonCount = cleaned.filter { $0 == ":" }.count
        if colonCount == 1, let idx = cleaned.firstIndex(of: ":") {
            let h = String(cleaned[..<idx])
            let portStr = String(cleaned[cleaned.index(after: idx)...])
            if let p = Int(portStr), (1...65535).contains(p) {
                return (h, p)
            }
            return (h, 80)
        }
        return (cleaned, 80)
    }

    static func isValidLocalHost(_ host: String) -> Bool {
        guard !host.isEmpty else { return false }
        if host.contains(where: { $0 == "/" || $0 == "?" || $0 == "#" || $0 == "@" || $0.isWhitespace }) {
            return false
        }
        let lower = host.lowercased()
        if lower.hasSuffix(".local") {
            let label = lower.dropLast(6)
            return !label.isEmpty && label.allSatisfy { ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-" }
        }
        // IPv4 literal check (strictly RFC 1918 private or link-local 169.254.0.0/16)
        var addr4 = in_addr()
        if inet_pton(AF_INET, host, &addr4) == 1 {
            let ip = UInt32(bigEndian: addr4.s_addr)
            let b0 = (ip >> 24) & 0xFF
            let b1 = (ip >> 16) & 0xFF
            if b0 == 127 { return false } // loopback
            if b0 == 10 { return true } // 10.0.0.0/8
            if b0 == 172 && (16...31).contains(b1) { return true } // 172.16.0.0/12
            if b0 == 192 && b1 == 168 { return true } // 192.168.0.0/16
            if b0 == 169 && b1 == 254 { return true } // link-local
            return false
        }
        // IPv6 literal check (link-local fe80::/10 or ULA fc00::/7)
        let bareV6 = host.split(separator: "%").first.map(String.init) ?? host
        var addr6 = in6_addr()
        if inet_pton(AF_INET6, bareV6, &addr6) == 1 {
            let bytes = withUnsafeBytes(of: &addr6) { Array($0) }
            guard bytes.count == 16 else { return false }
            let isLoopback = bytes.prefix(15).allSatisfy { $0 == 0 } && bytes[15] == 1
            if isLoopback { return false }
            let isLinkLocal = bytes[0] == 0xFE && (bytes[1] & 0xC0) == 0x80
            let isUla = (bytes[0] & 0xFE) == 0xFC
            return isLinkLocal || isUla
        }
        return false
    }

    static func detectWifiIpv4SubnetPrefix() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = ptr {
            let interface = current.pointee
            let name = String(cString: interface.ifa_name)
            let flags = Int32(interface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0 && (flags & IFF_RUNNING) != 0 && (flags & IFF_LOOPBACK) == 0
            if name == "en0", isUp, let sa = interface.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: hostname)
                    if isValidLocalHost(ip) {
                        let parts = ip.split(separator: ".")
                        if parts.count == 4 {
                            return "\(parts[0]).\(parts[1]).\(parts[2])"
                        }
                    }
                }
            }
            ptr = interface.ifa_next
        }
        return nil
    }
}

/// Collects Bonjour service discoveries and resolves them to IPv4/host candidates.
private final class MdnsCandidateCollector: @unchecked Sendable {
    private let lock = NSLock()
    private var serviceSpecs: Set<String> = []
    private var entries: [(name: String, type: String, domain: String)] = []

    func addService(name: String, type: String, domain: String) {
        let key = "\(name)|\(type)|\(domain)"
        lock.withLock {
            if !serviceSpecs.contains(key) {
                serviceSpecs.insert(key)
                entries.append((name, type, domain))
            }
        }
    }

    private func snapshotEntries() -> [(name: String, type: String, domain: String)] {
        lock.withLock { entries }
    }

    func resolveAll() async -> [(String, Int)] {
        let snapshot = snapshotEntries()
        guard !snapshot.isEmpty else { return [] }

        return await withTaskGroup(of: (String, Int)?.self) { group in
            for spec in snapshot {
                group.addTask {
                    await SingleNetServiceResolver.resolve(name: spec.name, type: spec.type, domain: spec.domain)
                }
            }
            var resolved: [String: Int] = [:]
            for await item in group {
                if let (host, port) = item {
                    resolved[host] = port
                }
            }
            return resolved.map { ($0.key, $0.value) }
        }
    }
}

private final class SingleNetServiceResolver: NSObject, NetServiceDelegate, @unchecked Sendable {
    private var continuation: CheckedContinuation<(String, Int)?, Never>?
    private var service: NetService?
    private var selfRetain: SingleNetServiceResolver?

    @MainActor
    static func resolve(name: String, type: String, domain: String) async -> (String, Int)? {
        await withCheckedContinuation { cont in
            let resolver = SingleNetServiceResolver()
            resolver.continuation = cont
            resolver.selfRetain = resolver
            let svc = NetService(domain: domain, type: type, name: name)
            resolver.service = svc
            svc.delegate = resolver
            svc.resolve(withTimeout: 1.5)
        }
    }

    private func finish(_ result: (String, Int)?) {
        guard let cont = continuation else { return }
        continuation = nil
        service?.stop()
        service?.delegate = nil
        service = nil
        selfRetain = nil
        cont.resume(returning: result)
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        let port = sender.port > 0 ? sender.port : 80
        if let ip = extractPreferredIp(from: sender.addresses ?? []) {
            finish((ip, port))
        } else if let hostName = sender.hostName?.trimmingCharacters(in: CharacterSet(charactersIn: ".")) {
            finish((hostName, port))
        } else {
            finish(nil)
        }
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        finish(nil)
    }

    func netServiceDidStop(_ sender: NetService) {
        finish(nil)
    }

    private func extractPreferredIp(from addresses: [Data]) -> String? {
        var ipv6Fallback: String?
        for data in addresses {
            let ip: String? = data.withUnsafeBytes { rawBuf in
                guard let sa = rawBuf.baseAddress?.assumingMemoryBound(to: sockaddr.self) else { return nil }
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                let family = Int32(sa.pointee.sa_family)
                if family == AF_INET || family == AF_INET6 {
                    if getnameinfo(sa, socklen_t(data.count), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let str = String(cString: host)
                        return family == AF_INET ? "4:\(str)" : "6:\(str)"
                    }
                }
                return nil
            }
            if let ip {
                if ip.hasPrefix("4:") {
                    return String(ip.dropFirst(2))
                } else if ipv6Fallback == nil && ip.hasPrefix("6:") {
                    ipv6Fallback = String(ip.dropFirst(2)).split(separator: "%").first.map(String.init)
                }
            }
        }
        return ipv6Fallback
    }
}
