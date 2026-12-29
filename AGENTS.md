# Vattar — Contributor & Agent Guidelines

## Pre-Release Quality Gate (Mandatory)

Before creating and pushing any new `v*` release tag (e.g., `v0.4.0`):
1. **Test on real device first without tagging:** Trigger `.github/workflows/release.yml` via `workflow_dispatch` (`upload_to_play_store=true`, `play_track=internal`, `release_status=completed`) to push test builds directly to Google Play **Internal Testing** without creating a public git `v*` tag or GitHub Release.
2. Run a **thorough, conservative independent code review and analysis** (using **Claude Opus / Sonnet** or **Gemini Carbon (High)**) covering:
   - Core billing math, rounding, timezone/DST/holiday correctness, and meter protocol edge cases
   - Android API 36 compatibility, discovery reliability, Compose state, R8 ProGuard rules, and PDF layout
   - Open-source hygiene (zero proprietary references or secrets), privacy compliance (`allowBackup=false`), and security
   - All 24 European locales (`strings.xml`, `<plurals>`, Fastlane changelogs)
3. Fix all CRITICAL and HIGH findings and expand unit tests before tagging.
4. Verify `androidApp/build.gradle.kts` (`versionCode` / `versionName`), iOS project version parity (`./scripts/sync-version.sh --check`), `docs/fdroid-metadata.yml`, and `fastlane/metadata/android/*/changelogs/<versionCode>.txt` are synchronized with the release tag.
5. Push `main` and verify **Android CI** (`:core:jvmTest` + `:androidApp:assembleDebug`) passes before tagging `vX.Y.Z`.

## Open-Source & Privacy Rules

- This repository is strictly **GPL-3.0-or-later open source** — never commit proprietary business logic, private keys, or credentials.
- Vattar is **cloud-free and stateless** — never add analytics, telemetry, or cloud backups of user settings (`android:allowBackup="false"`).
- Keep `:core` 100% pure Kotlin (KMP-ready, zero Android dependencies) so future iOS support can share it directly.
