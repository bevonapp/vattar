# Publishing Vattar (GitHub Releases, Google Play & F-Droid)

Vattar ships with 24 European languages in both the Android app (`androidApp/src/main/res/values-*`) and store listings (`fastlane/metadata/android/*`), plus a zero-tracking privacy policy (`PRIVACY.md`).

## 1. GitHub Releases (Signed APK)
1. Generate a release keystore once locally:
   ```bash
   keytool -genkeypair -v -keystore vattar-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias vattar
   base64 -w0 vattar-release.jks
   ```
2. Add these repository secrets under **GitHub → Settings → Secrets and variables → Actions**:
   - `ANDROID_KEYSTORE_BASE64`
   - `KEYSTORE_PASSWORD`
   - `KEY_ALIAS` (`vattar`)
   - `KEY_PASSWORD`
3. Push a version tag:
   ```bash
   git tag v0.1.0
   git push origin v0.1.0
   ```
   GitHub Actions (`release.yml`) automatically builds and attaches the signed `.apk` and `.aab` to the GitHub Release.

## 2. Google Play Store
1. Create a new app in Google Play Console with package name `app.bevon.vattar`.
2. Set the Privacy Policy URL to `https://github.com/bevonapp/vattar/blob/main/PRIVACY.md` (Data Safety: no user data collected or shared).
3. Upload the first signed `.aab` (from GitHub Release or Actions artifact) manually to the **Internal testing** track.
4. Store metadata for all 24 European languages is ready in `fastlane/metadata/android/`.
5. For automatic future uploads, add the `PLAY_STORE_JSON_KEY` secret to GitHub Actions and trigger `release.yml` with `upload_to_play_store = true`.

## 3. F-Droid
1. Tag `v0.1.0` on GitHub.
2. Open a Merge Request against `https://gitlab.com/fdroid/fdroiddata` adding `docs/fdroid-metadata.yml` as `metadata/app.bevon.vattar.yml`.
3. F-Droid automatically reads the 24-language descriptions and changelogs from `fastlane/metadata/android/` and builds new releases from `v*` tags.
