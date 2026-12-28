#!/bin/sh
set -euo pipefail

# Xcode Cloud post-clone script for Vattar (Kotlin Multiplatform + SwiftUI).
# Runs on macOS before xcodebuild archives or tests the iOS app.

export HOMEBREW_NO_AUTO_UPDATE=1
export HOMEBREW_NO_INSTALL_CLEANUP=1
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

echo "[Vattar Xcode Cloud] Ensuring OpenJDK 17 is installed for Kotlin Multiplatform..."
if ! brew list --versions openjdk@17 >/dev/null 2>&1; then
  brew install openjdk@17
fi

echo "[Vattar Xcode Cloud] Ensuring XcodeGen is installed..."
if ! command -v xcodegen >/dev/null 2>&1; then
  brew install xcodegen
fi

# Regenerate Vattar.xcodeproj from project.yml so all sources, 24 locales, and build scripts are in sync
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
IOS_APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$IOS_APP_DIR"

echo "[Vattar Xcode Cloud] Generating Vattar.xcodeproj via XcodeGen..."
xcodegen generate

echo "[Vattar Xcode Cloud] Post-clone setup complete."
