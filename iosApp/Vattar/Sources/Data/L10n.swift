import Foundation

enum L10n {
    static func str(_ key: String) -> String {
        NSLocalizedString(key, comment: "")
    }

    static func fmt(_ key: String, _ args: CVarArg...) -> String {
        let format = NSLocalizedString(key, comment: "")
        return String(format: format, locale: Locale.current, arguments: args)
    }

    static func plural(_ key: String, count: Int) -> String {
        let format = NSLocalizedString(key, comment: "")
        return String.localizedStringWithFormat(format, count)
    }
}

enum Formatters {
    static func eur(_ value: Double) -> String {
        num(value, decimals: 2)
    }

    static func num(_ value: Double, decimals: Int) -> String {
        let nf = NumberFormatter()
        nf.locale = Locale.current
        nf.numberStyle = .decimal
        nf.minimumFractionDigits = decimals
        nf.maximumFractionDigits = decimals
        nf.usesGroupingSeparator = false
        return nf.string(from: NSNumber(value: value)) ?? String(format: "%.\(decimals)f", value)
    }

    static func parseDecimal(_ raw: String) -> Double {
        let normalized = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: ",", with: ".")
        guard let value = Double(normalized), value.isFinite, value >= 0.0 else {
            return 0.0
        }
        return value
    }

    static func sanitizeText(_ input: String, maxLength: Int = 120) -> String {
        let filtered = input.unicodeScalars.filter { scalar in
            if CharacterSet.controlCharacters.contains(scalar) { return false }
            let v = scalar.value
            // Strip BiDi override/isolate/mark characters
            if v == 0x200E || v == 0x200F || v == 0x061C { return false }
            if (0x202A...0x202E).contains(v) || (0x2066...0x2069).contains(v) { return false }
            return true
        }
        let trimmed = String(String.UnicodeScalarView(filtered))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return String(trimmed.prefix(maxLength))
    }
}
