# Vattar iOS — Xcode Cloud & App Store Connect Setup

The repository is pre-configured for **Xcode Cloud** with Kotlin Multiplatform (`:core`) and automatic delivery to **TestFlight** and **App Store Connect**.

## What is already configured in git

- `iosApp/Vattar.xcodeproj` + shared scheme `Vattar` (`ArchiveAction` = `Release`) so Xcode Cloud discovers the project immediately upon connecting the repository.
- `iosApp/ci_scripts/ci_post_clone.sh` — automatically installs `openjdk@17` and `xcodegen` via Homebrew on Xcode Cloud macOS runners and regenerates `Vattar.xcodeproj` from `iosApp/project.yml`.
- `iosApp/project.yml` — automatic `JAVA_HOME` discovery for `:core:embedAndSignAppleFrameworkForXcode`, `CODE_SIGN_STYLE = Automatic`, `ENABLE_USER_SCRIPT_SANDBOXING = NO`, and `ITSAppUsesNonExemptEncryption = false` (skips manual Export Compliance prompts).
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

### Workflow 1 — Automatic TestFlight on every `main` push
- **Start Condition:** Branch Changes → `main`
- **Actions:** **Archive — iOS**
  - Scheme: `Vattar`
  - Deployment Preparation: **TestFlight (Internal Testing Only)** or **TestFlight and App Store**
- **Post-Actions:** **TestFlight Internal Testing** → add your internal tester group (e.g. *App Store Connect Users*).
- Result: every push to `main` automatically compiles `:core` (`iosArm64`), archives `Vattar.app`, signs it with Apple Cloud signing, and pushes a new build straight to TestFlight!

### Workflow 2 — Automatic App Store Connect Release on `v*` tags
- **Start Condition:** Tag Changes → Tags matching `v*` (e.g. `v0.5.0`)
- **Actions:** **Archive — iOS**
  - Scheme: `Vattar`
  - Deployment Preparation: **TestFlight and App Store**
- **Post-Actions:**
  - **TestFlight External Testing** (optional) and/or ready for **App Store** submission in App Store Connect (builds appear directly under the version's *Build* selector in App Store Connect with Export Compliance already answered).

## Notes on Build Numbers

- Xcode Cloud automatically increments `CURRENT_PROJECT_VERSION` (`CFBundleVersion`) using its managed **Next Build Number** counter in App Store Connect → Xcode Cloud → Settings → Build Number.
- When bumping the user-facing version (e.g. `0.5.0` → `0.6.0`), update `MARKETING_VERSION` in `iosApp/project.yml` (and `versionName` in `androidApp/build.gradle.kts`).
