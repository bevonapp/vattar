# Privacy Policy — Vattar

**Effective Date:** December 24, 2026

Vattar is an open-source, cloud-free electricity sub-metering and billing application. Your privacy is fundamental to how Vattar is designed.

## 1. No Data Collection
Vattar does **not** collect, store, track, sell, or transmit any personal data, usage analytics, crash telemetry, or billing history to any developer-controlled server.

## 2. Local-Only Storage
All optional settings you enter (such as your bidding zone, grid tariff package, supplier margin, optional fixed monthly fees, custom meter names, optional invoice header details like sender/recipient name and IBAN, or optional Shelly Cloud credentials) are stored **exclusively on your device** using Android's local Preferences DataStore (`android:allowBackup="false"`). Vattar does not keep an in-app history of your invoices.

## 3. Network Requests
Vattar only makes network requests directly from your device to:
- **Your local Wi-Fi network (LAN):** To discover and read energy consumption data from your local energy meters (e.g., Shelly Pro 3EM) over local HTTP / mDNS.
- **Public European electricity market APIs:** To fetch anonymous historical day-ahead electricity spot prices (`dashboard.elering.ee` and `api.energy-charts.info`). No personal or meter-identifying information is sent in these requests.
- **Your own Shelly Cloud server (strictly opt-in):** Disabled by default. Only if you explicitly enter your Shelly Cloud Server URL (`https://*.shelly.cloud`) and Authorization Cloud Key in Settings will Vattar connect directly from your phone to your Shelly Cloud server to read your meters while away from home. No intermediate or developer-controlled server is ever involved.

## 4. Sharing PDF Invoices
When you tap to generate and share a PDF invoice, Vattar creates the PDF locally in your device's temporary cache and hands it off to Android's native Share Sheet so you can choose which app (email, messaging, cloud drive) receives it.

## 5. Contact
Vattar is maintained as an open-source project at:
https://github.com/bevonapp/vattar

For questions or privacy inquiries, please open an issue at:
https://github.com/bevonapp/vattar/issues
