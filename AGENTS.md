# Vattar — Contributor & Agent Guidelines

## Pre-Release Quality Gate (Mandatory)

Before creating and pushing any new `v*` release tag (e.g., `v0.4.0`):
1. Run a **thorough, conservative independent code review and analysis** (using **Claude Opus / Sonnet** or **Gemini Carbon (High)**) covering:
   - Core billing math, rounding, timezone/DST/holiday correctness, and meter protocol edge cases
   - Android API 36 compatibility, discovery reliability, Compose state, R8 ProGuard rules, and PDF layout
   - Open-source hygiene (zero proprietary references or secrets), privacy compliance (`allowBackup=false`), and security
   - All 24 European locales (`strings.xml`, `<plurals>`, Fastlane changelogs)
2. Fix all CRITICAL and HIGH findings and expand unit tests before tagging.
3. Verify `androidApp/build.gradle.kts` (`versionCode` / `versionName`), `docs/fdroid-metadata.yml`, and `fastlane/metadata/android/*/changelogs/<versionCode>.txt` are synchronized with the release tag.
4. Push `main` and verify **Android CI** (`:core:jvmTest` + `:androidApp:assembleDebug`) passes before tagging `vX.Y.Z`.

## Open-Source & Privacy Rules

- This repository is strictly **GPL-3.0-or-later open source** — never commit proprietary business logic, private keys, or credentials.
- Vattar is **cloud-free and stateless** — never add analytics, telemetry, or cloud backups of user settings (`android:allowBackup="false"`).
- Keep `:core` 100% pure Kotlin (KMP-ready, zero Android dependencies) so future iOS support can share it directly.
