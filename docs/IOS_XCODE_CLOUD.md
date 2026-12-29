# Vattar iOS — Xcode Cloud & App Store Connect Setup

The repository is pre-configured for **Xcode Cloud** with Kotlin Multiplatform (`:core`) and automatic delivery to **TestFlight** and **App Store Connect**.

## What is already configured in git

- `iosApp/Vattar.xcodeproj` + shared scheme `Vattar` (`ArchiveAction` = `Release`) so Xcode Cloud discovers the project immediately upon connecting the repository.
- `scripts/sync-version.sh` — single-source-of-truth version synchronizer reading `versionName` and `versionCode` from `androidApp/build.gradle.kts` so Android and iOS builds from the same commit always carry the exact same store version and build number.
- `iosApp/ci_scripts/ci_post_clone.sh` — automatically installs `openjdk@17` and `xcodegen` via Homebrew on Xcode Cloud macOS runners, runs `scripts/sync-version.sh` (and verifies `v*` tag parity), and regenerates `Vattar.xcodeproj` from `iosApp/project.yml`.
- `iosApp/project.yml` — automatic `JAVA_HOME` discovery for `:core:embedAndSignAppleFrameworkForXcode`, `CFBundleVersion = $(VATTAR_BUILD_NUMBER)` (preventing Xcode Cloud's `CI_BUILD_NUMBER` from drifting out of sync with Android's `versionCode`), `CODE_SIGN_STYLE = Automatic`, `ENABLE_USER_SCRIPT_SANDBOXING = NO`, and `ITSAppUsesNonExemptEncryption = false` (skips manual Export Compliance prompts).
- `iosApp/Vattar/PrivacyInfo.xcprivacy` — Apple Privacy Manifest declaring zero tracking and zero data collection.
- `iosApp/TestFlight/WhatToTest.en-US.txt` & `WhatToTest.et.txt` — automatic TestFlight release notes picked up by Xcode Cloud.

## Step 1: Create the App Record in App Store Connect

1. Open **App Store Connect → Apps → + New App**.
2. Platform: **iOS**
3. Name: **Vattar**
4. Primary Language: **English (U.S.)** (or Estonian)
5. Bundle ID: **`app.bevon.vattar`** (register it in Apple Developer Portal if not already registered)
6. SKU: `app.bevon.vattar`

## Step 2: Connect Xcode Cloud & Auto-Push to TestFlight / App Store

In **Xcode** (after `cd iosApp && xcodegen generate && open Vattar.xcodeproj` and selecting your Team under **Signing & Capabilities**):
Go to **Integrate → Xcode Cloud → Create Workflow** (or configure directly in **App Store Connect → Xcode Cloud**):

### Workflow 1 — Automatic TestFlight on `play-internal` branch (aligned with Google Play Internal)
- **Start Condition:** Branch Changes → `play-internal`
- **Actions:** **Archive — iOS**
  - Scheme: `Vattar`
  - Deployment Preparation: **TestFlight (Internal Testing Only)** or **TestFlight and App Store**
- **Post-Actions:** **TestFlight Internal Testing** → add your internal tester group (e.g. *App Store Connect Users*).
- Result: pushing a commit (with an incremented `versionCode`) to `play-internal` simultaneously builds and uploads the **exact same `versionName (versionCode)`** to both **Google Play Internal Testing** (via GitHub Actions `release.yml`) and **Apple TestFlight** (via Xcode Cloud).

### Workflow 2 — Automatic App Store Connect Release on `v*` tags (aligned with Google Play & GitHub Releases)
- **Start Condition:** Tag Changes → Tags matching `v*` (e.g. `v0.5.0`)
- **Actions:** **Archive — iOS**
  - Scheme: `Vattar`
  - Deployment Preparation: **TestFlight and App Store**
- **Post-Actions:**
  - **TestFlight External Testing** (optional) and/or ready for **App Store** submission in App Store Connect (builds appear directly under the version's *Build* selector in App Store Connect with Export Compliance already answered).

## Unified Android & iOS Versioning

- **Single source of truth:** `androidApp/build.gradle.kts` (`versionName` and `versionCode`).
- **One-command bump for both platforms:**
  ```bash
  ./scripts/sync-version.sh 0.5.1 21
  ```
  (Or edit `androidApp/build.gradle.kts` and run `./scripts/sync-version.sh`.)
- Because `CFBundleVersion` uses `$(VATTAR_BUILD_NUMBER)` (synced from `versionCode`) rather than Xcode Cloud's `$(CURRENT_PROJECT_VERSION)`, both Google Play and Apple App Store / TestFlight always display the exact same version and build number (e.g. `0.5.0 (20)`) for builds created from the same commit.
- Note: Both Google Play and App Store Connect require every uploaded build to have a strictly higher build number (`versionCode`) than previously uploaded builds. Always increment `versionCode` before pushing a new store/TestFlight build.
