# Vattar for iOS

Native SwiftUI iOS app sharing the Kotlin Multiplatform `:core` module (`VattarCore.framework`).

## Requirements

- macOS with Xcode 16+ (iOS 16.0+ deployment target)
- JDK 17 (for Gradle / Kotlin Multiplatform)
- [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`)

## Building & Running

1. Generate the Xcode project from `project.yml`:
   ```bash
   cd iosApp
   xcodegen generate
   ```
2. Open `iosApp/Vattar.xcodeproj` in Xcode, select your Team under **Signing & Capabilities**, and press **Run** (Xcode automatically compiles `:core:embedAndSignAppleFrameworkForXcode` during the pre-build phase).

## Xcode Cloud & App Store Connect

See [docs/IOS_XCODE_CLOUD.md](../docs/IOS_XCODE_CLOUD.md) for the pre-configured `ci_scripts/ci_post_clone.sh`, automatic TestFlight notes, and workflow setup for automatic TestFlight & App Store Connect pushes.

## Local-Only & Privacy

- Zero analytics, zero telemetry, zero iCloud sync of settings or cached data.
- `NSAllowsLocalNetworking` permits cleartext HTTP strictly to local LAN / `.local` meters while keeping HTTPS mandatory for all internet requests.
- Shelly Cloud Authorization Key (optional) is stored in the device-only iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`).
- Ephemeral interval cache and temporary invoice PDFs live in `Caches/` with `isExcludedFromBackup = true` and auto-prune.
