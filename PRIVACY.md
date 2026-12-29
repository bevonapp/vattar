# Privacy Policy — Vattar

**Effective Date:** December 28, 2026

Vattar is an open-source, cloud-free electricity sub-metering and billing application for Android and iOS. Your privacy is fundamental to how Vattar is designed.

## 1. No Data Collection
Vattar does **not** collect, store, track, sell, or transmit any personal data, usage analytics, crash telemetry, or billing history to any developer-controlled server.

## 2. Local-Only Storage & Ephemeral Cache
All optional settings you enter (such as your bidding zone, grid tariff package, supplier margin, optional fixed monthly fees, custom meter names, per-meter pricing overrides, optional invoice header details like sender/recipient name and IBAN, or optional Shelly Cloud credentials) are stored **exclusively on your device** with cloud backup disabled:
- **Android:** Stored in local Preferences DataStore (`android:allowBackup="false"`), with any optional Shelly Cloud Authorization Key encrypted at rest via Android Keystore (`AES-256-GCM`).
- **iOS:** Stored in local application storage excluded from iCloud and Finder/iTunes backups (`isExcludedFromBackup = true`), with any optional Shelly Cloud Authorization Key stored in the device-only iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, never synced to iCloud Keychain).

To keep repeat launches fast without querying hundreds of pages from your meter on every open, Vattar also keeps:
- **Remembered local meter addresses:** Up to 20 discovered local LAN `host:port` endpoints stored locally on your device (excluded from cloud backup).
- **Ephemeral interval cache (`cacheDir` on Android / `Caches` on iOS):** Completed energy intervals and historical spot prices are cached in your device's temporary cache directory (excluded from cloud backup) and automatically pruned after 75 days (cloud cache files are deleted immediately if you clear Shelly Cloud credentials).
- **Temporary PDF cache (`cacheDir/invoices` on Android / `Caches/invoices` on iOS):** Generated PDF files are automatically pruned after 24 hours.

Vattar does not keep a permanent in-app billing history database and never backs up your data to the cloud.

## 3. Network Requests
Vattar only makes network requests directly from your device to:
- **Your local Wi-Fi network (LAN):** To discover and read energy consumption data from your local energy meters (e.g., Shelly Pro 3EM) over local HTTP and mDNS / Bonjour (`_shelly._tcp`), with a Wi-Fi-only `/24` fallback scan if mDNS finds no meters.
- **Public European electricity market APIs:** To fetch anonymous historical day-ahead electricity spot prices from `dashboard.elering.ee` (EE, FI, LV, LT), `api.energidataservice.dk` (DK1, DK2, NO2, SE3, SE4), `api.awattar.de` / `api.awattar.at` (DE-LU, AT fallback), and `api.energy-charts.info` (all 38 European zones, Fraunhofer ISE, CC BY 4.0). No personal or meter-identifying information is sent in these requests.
- **Your own Shelly Cloud server (strictly opt-in):** Disabled by default. Only if you explicitly enter your Shelly Cloud Server URL (`https://*.shelly.cloud`) and Authorization Cloud Key in Settings will Vattar connect directly from your phone to your Shelly Cloud server to read your meters while away from home. No intermediate or developer-controlled server is ever involved.

## 4. Sharing PDF Invoices
When you tap to generate and share a PDF invoice, Vattar creates the PDF locally in your device's temporary cache and hands it off to your operating system's native Share Sheet (Android or iOS) so you can choose which app (email, messaging, cloud drive) receives it.

## 5. Contact
Vattar is maintained as an open-source project at:
https://github.com/bevonapp/vattar

For questions or privacy inquiries, please open an issue at:
https://github.com/bevonapp/vattar/issues
