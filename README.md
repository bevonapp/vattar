# Vattar

Open-source, cloud-free mobile app for electricity sub-metering and transparent monthly utility billing.

## Overview

Vattar connects directly to a local energy meter over your home Wi-Fi (no cloud account, no 24/7 server) and combines interval consumption data with real historical electricity spot prices, time-of-use grid tariffs, public holidays, state levies, and VAT.

### Key Features
- **Zero-config local discovery:** Automatically discovers all compatible meters on your home Wi-Fi (mDNS / LAN discovery), starting with **Shelly Pro 3EM**.
- **Multi-meter & combined billing:** Supports multiple meters on the same network — send separate invoices per meter (each with its own optional recipient details) or combine selected meters into a single itemized PDF invoice.
- **On-demand & stateless:** Reads directly from each meter's onboard 60-day memory — no server or local history database required.
- **Month-to-date live view:** Open the app on Wi-Fi to immediately see current month consumption and cost so far per meter and combined (plus live power draw).
- **One-tap monthly PDF invoice:** Generate a clear, transparent PDF invoice for the previous calendar month and share it via email, chat apps, or cloud storage using the native share sheet.
- **European spot & grid tariffs:** Supports European bidding zones (Nord Pool / Elering / Energy-Charts), day/night/weekend/holiday grid tariffs, state levies, VAT, supplier margin, and optional fixed monthly fees.
- **Device-agnostic architecture:** Adapter-based meter layer and a pure Kotlin core module designed for Android first (Jetpack Compose) and future iOS support (Kotlin Multiplatform).

## Website & Privacy

- Website: https://bevonapp.github.io/vattar/
- Privacy Policy: https://bevonapp.github.io/vattar/privacy.html

## Data Sources & Attribution

- European day-ahead electricity spot prices (all 38 bidding zones): [Energy-Charts.info by Fraunhofer ISE](https://api.energy-charts.info/) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)), [Elering Live](https://dashboard.elering.ee/) (EE, FI, LV, LT), [Energinet Energi Data Service](https://www.energidataservice.dk/) (DK1, DK2, NO2, SE3, SE4), and [aWATTar](https://www.awattar.com/) (DE-LU, AT failover)

## Roadmap

- [x] Repository setup & architecture design
- [x] Pure Kotlin `core` module (meter adapter interface, Shelly Pro 3EM client, 38 European bidding zones & grid tariff engine, public holidays, cent-reconciled multi-meter invoice calculator)
- [x] Android app (Jetpack Compose, automatic mDNS discovery, month-to-date dashboard, in-app invoice preview, multi-page PDF generator & Share Sheet, 24 European languages)
- [x] Optional Shelly Cloud remote adapter
- [ ] Additional energy meter adapters
- [x] iOS app (SwiftUI sharing the Kotlin Multiplatform `core` module, Bonjour mDNS discovery, native A4 PDF generator & Share Sheet, 24 European languages)

## License

[GNU GPL v3.0 or later](LICENSE)
