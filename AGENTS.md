# Repository Agent Guidelines

## Build and Verification

Run the same Gradle verification commands used by `.github/workflows/build.yml`:

- **Debug verification**:
  ```shell
  ./gradlew testDebugUnitTest lintDebug assembleDebug
  python3 tools/verify_xposed_apk.py app/build/outputs/apk/debug/app-debug.apk
  ```
- **Release verification** (covers R8 minification, resource shrinking, and ProGuard rules):
  ```shell
  ./gradlew testReleaseUnitTest lintVitalRelease assembleRelease
  ```
  Then verify the built release APK (`app/build/outputs/apk/release/app-release.apk` or `app/build/outputs/apk/release/app-release-unsigned.apk`) with `tools/verify_xposed_apk.py`.

## Environment

- JDK 21
- Android SDK 37 (`compileSdk = 37`, `targetSdk = 36`, `minSdk = 29`)
