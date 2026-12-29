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

# Synchronize iOS MARKETING_VERSION & VATTAR_BUILD_NUMBER directly from androidApp/build.gradle.kts
# so Android and iOS builds produced from the same commit always carry the exact same store version & build number.
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
IOS_APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$IOS_APP_DIR/.." && pwd)"

echo "[Vattar Xcode Cloud] Synchronizing version from androidApp/build.gradle.kts..."
"$REPO_ROOT/scripts/sync-version.sh"

# If triggered by a v* release tag in Xcode Cloud, enforce tag == versionName parity (matching Android release.yml)
if [ -n "${CI_TAG:-}" ]; then
  VER_NAME="$(grep -E 'versionName[[:space:]]*=' "$REPO_ROOT/androidApp/build.gradle.kts" | head -n 1 | sed -E 's/.*"([^"]+)".*/\1/')"
  case "$CI_TAG" in
    v*)
      if [ "$CI_TAG" != "v${VER_NAME}" ]; then
        echo "ERROR: Git tag $CI_TAG does not match versionName ($VER_NAME) in androidApp/build.gradle.kts" >&2
        exit 1
      fi
      ;;
  esac
fi

# Regenerate Vattar.xcodeproj from project.yml so all sources, 24 locales, version, and build scripts are in sync
cd "$IOS_APP_DIR"

echo "[Vattar Xcode Cloud] Generating Vattar.xcodeproj via XcodeGen..."
xcodegen generate

echo "[Vattar Xcode Cloud] Post-clone setup complete."
