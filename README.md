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

## Roadmap

- [x] Repository setup & architecture design
- [ ] Pure Kotlin `core` module (meter adapter interface, Shelly Pro 3EM client, European spot price & grid tariff engine, public holidays, invoice calculator)
- [ ] Android app (Jetpack Compose, automatic mDNS discovery, month-to-date dashboard, PDF invoice generator & Share Sheet, multi-language support)
- [ ] Additional energy meter adapters
- [ ] iOS app (SwiftUI sharing the Kotlin Multiplatform `core` module)

## License

[MIT](LICENSE)
