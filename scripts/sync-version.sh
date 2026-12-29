#!/bin/sh
set -eu

# Single-source-of-truth version synchronizer for Vattar (Android + iOS).
#
# Canonical version lives in androidApp/build.gradle.kts (required as static literals
# by F-Droid's UpdateCheckMode: Tags scanner):
#   versionCode = 20
#   versionName = "0.5.0"
#
# Usage:
#   ./scripts/sync-version.sh                  # Sync iosApp from androidApp/build.gradle.kts
#   ./scripts/sync-version.sh --check          # Verify Android & iOS versions match (for CI)
#   ./scripts/sync-version.sh <verName> <code> # Bump version in Android + iOS in one step

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

GRADLE_FILE="$REPO_ROOT/androidApp/build.gradle.kts"
PROJECT_YML="$REPO_ROOT/iosApp/project.yml"
PBXPROJ_FILE="$REPO_ROOT/iosApp/Vattar.xcodeproj/project.pbxproj"
INFO_PLIST="$REPO_ROOT/iosApp/Vattar/Info.plist"

MODE="sync"
if [ "${1:-}" = "--check" ]; then
  MODE="check"
elif [ "$#" -eq 2 ]; then
  NEW_NAME="$1"
  NEW_CODE="$2"
  if ! printf '%s\n' "$NEW_NAME" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$'; then
    echo "ERROR: Invalid versionName '$NEW_NAME' (expected semver like 0.5.0)" >&2
    exit 1
  fi
  if ! printf '%s\n' "$NEW_CODE" | grep -Eq '^[1-9][0-9]*$'; then
    echo "ERROR: Invalid versionCode '$NEW_CODE' (expected positive integer)" >&2
    exit 1
  fi
  TMP_GRADLE="$GRADLE_FILE.tmp.$$"
  sed -E \
    -e "s/(versionCode[[:space:]]*=[[:space:]]*)[0-9]+/\1${NEW_CODE}/" \
    -e "s/(versionName[[:space:]]*=[[:space:]]*\")[^\"]+(\")/\1${NEW_NAME}\2/" \
    "$GRADLE_FILE" > "$TMP_GRADLE"
  mv "$TMP_GRADLE" "$GRADLE_FILE"
elif [ "$#" -ne 0 ]; then
  echo "Usage: $0 [--check | <versionName> <versionCode>]" >&2
  exit 1
fi

VER_NAME="$(grep -E 'versionName[[:space:]]*=' "$GRADLE_FILE" | head -n 1 | sed -E 's/.*"([^"]+)".*/\1/')"
VER_CODE="$(grep -E 'versionCode[[:space:]]*=' "$GRADLE_FILE" | head -n 1 | sed -E 's/.*=[[:space:]]*([0-9]+).*/\1/')"

if ! printf '%s\n' "$VER_NAME" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$'; then
  echo "ERROR: Could not parse valid versionName from $GRADLE_FILE (got '$VER_NAME')" >&2
  exit 1
fi
if ! printf '%s\n' "$VER_CODE" | grep -Eq '^[1-9][0-9]*$'; then
  echo "ERROR: Could not parse valid versionCode from $GRADLE_FILE (got '$VER_CODE')" >&2
  exit 1
fi

if [ "$MODE" = "check" ]; then
  YML_VER="$(grep -E '^[[:space:]]*MARKETING_VERSION:' "$PROJECT_YML" | head -n 1 | sed -E 's/.*:[[:space:]]*"?([^"[:space:]]+)"?.*/\1/')"
  YML_CUR="$(grep -E '^[[:space:]]*CURRENT_PROJECT_VERSION:' "$PROJECT_YML" | head -n 1 | sed -E 's/.*:[[:space:]]*"?([^"[:space:]]+)"?.*/\1/')"
  YML_BLD="$(grep -E '^[[:space:]]*VATTAR_BUILD_NUMBER:' "$PROJECT_YML" | head -n 1 | sed -E 's/.*:[[:space:]]*"?([^"[:space:]]+)"?.*/\1/')"

  if [ "$YML_VER" != "$VER_NAME" ] || [ "$YML_CUR" != "$VER_CODE" ] || [ "$YML_BLD" != "$VER_CODE" ]; then
    echo "ERROR: iosApp/project.yml version ($YML_VER / $YML_CUR / $YML_BLD) does not match androidApp/build.gradle.kts ($VER_NAME / $VER_CODE)." >&2
    echo "Run ./scripts/sync-version.sh to synchronize Android and iOS versions." >&2
    exit 1
  fi

  if ! grep -Eq 'CFBundleVersion:[[:space:]]*\$\(VATTAR_BUILD_NUMBER\)' "$PROJECT_YML"; then
    echo "ERROR: iosApp/project.yml must set CFBundleVersion: \$(VATTAR_BUILD_NUMBER) to prevent Xcode Cloud CI_BUILD_NUMBER drift." >&2
    exit 1
  fi

  if [ -f "$INFO_PLIST" ] && ! grep -Eq '<string>\$\(VATTAR_BUILD_NUMBER\)</string>' "$INFO_PLIST"; then
    echo "ERROR: iosApp/Vattar/Info.plist CFBundleVersion must use \$(VATTAR_BUILD_NUMBER)." >&2
    exit 1
  fi

  if [ -f "$PBXPROJ_FILE" ]; then
    BAD_PBX_VER="$(grep -E 'MARKETING_VERSION[[:space:]]*=' "$PBXPROJ_FILE" | sed -E 's/.*=[[:space:]]*"?([^";[:space:]]+)"?;.*/\1/' | grep -vx "$VER_NAME" || true)"
    BAD_PBX_CUR="$(grep -E 'CURRENT_PROJECT_VERSION[[:space:]]*=' "$PBXPROJ_FILE" | sed -E 's/.*=[[:space:]]*"?([^";[:space:]]+)"?;.*/\1/' | grep -vx "$VER_CODE" || true)"
    BAD_PBX_BLD="$(grep -E 'VATTAR_BUILD_NUMBER[[:space:]]*=' "$PBXPROJ_FILE" | sed -E 's/.*=[[:space:]]*"?([^";[:space:]]+)"?;.*/\1/' | grep -vx "$VER_CODE" || true)"
    HAS_PBX_BLD="$(grep -cE 'VATTAR_BUILD_NUMBER[[:space:]]*=' "$PBXPROJ_FILE" || true)"
    if [ -n "$BAD_PBX_VER" ] || [ -n "$BAD_PBX_CUR" ] || [ -n "$BAD_PBX_BLD" ] || [ "$HAS_PBX_BLD" -eq 0 ]; then
      echo "ERROR: iosApp/Vattar.xcodeproj/project.pbxproj version settings are out of sync with $VER_NAME ($VER_CODE)." >&2
      echo "Run ./scripts/sync-version.sh to synchronize Android and iOS versions." >&2
      exit 1
    fi
  fi

  echo "Version parity OK: Android & iOS are both at $VER_NAME (build $VER_CODE)."
  exit 0
fi

TMP_YML="$PROJECT_YML.tmp.$$"
sed -E \
  -e "s/^([[:space:]]*MARKETING_VERSION:[[:space:]]*).*/\1\"${VER_NAME}\"/" \
  -e "s/^([[:space:]]*CURRENT_PROJECT_VERSION:[[:space:]]*).*/\1\"${VER_CODE}\"/" \
  -e "s/^([[:space:]]*VATTAR_BUILD_NUMBER:[[:space:]]*).*/\1\"${VER_CODE}\"/" \
  "$PROJECT_YML" > "$TMP_YML"
mv "$TMP_YML" "$PROJECT_YML"

if [ -f "$PBXPROJ_FILE" ]; then
  TMP_PBX="$PBXPROJ_FILE.tmp.$$"
  sed -E \
    -e "s/(MARKETING_VERSION[[:space:]]*=[[:space:]]*)[^;]+;/\1${VER_NAME};/" \
    -e "s/(CURRENT_PROJECT_VERSION[[:space:]]*=[[:space:]]*)[^;]+;/\1${VER_CODE};/" \
    -e "s/(VATTAR_BUILD_NUMBER[[:space:]]*=[[:space:]]*)[^;]+;/\1${VER_CODE};/" \
    "$PBXPROJ_FILE" > "$TMP_PBX"
  mv "$TMP_PBX" "$PBXPROJ_FILE"
fi

echo "Synced Android & iOS version to $VER_NAME (build $VER_CODE)."
