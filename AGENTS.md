# Agent & Contributor Guide

This repository is an Android / modern Xposed (API 102) module (`:app`) built with Gradle 9.5.1, AGP 9.1.1, Kotlin 2.3, Jetpack Compose, and JDK 21.

## Environment

- **JDK**: 21 (Temurin in CI)
- **Android SDK**: `compileSdk = 37`, `targetSdk = 36`, `minSdk = 29`
- **Gradle**: Use the repository wrapper (`./gradlew`, pinned to Gradle 9.5.1)

## Formatting & Verification Commands

Run these commands from the repository root to match `.github/workflows/build.yml`:

### Kotlin Formatting (Spotless + ktlint)

Spotless enforces official Kotlin code style (`ktlint_official`, matching `kotlin.code.style=official` in `gradle.properties`) using `ratchetFrom` so only modified or newly added Kotlin files are checked and formatted.

- Auto-format modified/new Kotlin files:
  ```shell
  ./gradlew spotlessApply
  ```
- Verify Kotlin formatting (strict; fails with non-zero exit code on violations):
  ```shell
  ./gradlew spotlessCheck
  ```

### Debug / PR Checks (CI `debug` job)

- Run formatting check, debug & release unit tests, Android Lint, and Debug APK build:
  ```shell
  ./gradlew spotlessCheck testDebugUnitTest testReleaseUnitTest lintDebug assembleDebug --stacktrace
  ```
- Verify modern Xposed packaging in the Debug APK:
  ```shell
  python3 tools/verify_xposed_apk.py app/build/outputs/apk/debug/app-debug.apk
  ```

### Release Checks (CI `release` job)

- Both signed (when `SIGNING_KEY_STORE` is set) and unsigned builds run `testReleaseUnitTest`, `lintVitalRelease`, and `assembleRelease`:
  ```shell
  ./gradlew testReleaseUnitTest lintVitalRelease assembleRelease
  ```
- Verify modern Xposed packaging after R8:
  - Signed release APK: `python3 tools/verify_xposed_apk.py app/build/outputs/apk/release/app-release.apk`
  - Unsigned release APK: `python3 tools/verify_xposed_apk.py app/build/outputs/apk/release/app-release-unsigned.apk`

## Guidelines

- Run `./gradlew spotlessApply` before committing Kotlin edits, then verify with `./gradlew spotlessCheck testDebugUnitTest testReleaseUnitTest lintDebug assembleDebug --stacktrace`.
- Do not bypass or disable formatting, lint, or Xposed APK verification checks.
