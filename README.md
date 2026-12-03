# Evenly for Android

A native client for [Evenly](https://evenly-expenses.onrender.com/), written in Kotlin with Java ledger calculations. Android 8.0 (API 26) and newer.

## Install the preview

Open the repository’s **Releases** page and download `evenly-android.apk` from the newest Android preview. Open the download on Android and allow installs from that source if prompted. This APK is not on Google Play.

An unsigned-by-the-maintainer preview uses the runner’s Android debug certificate. If Android refuses an update because its signature changed, uninstall the older preview before installing the new APK. Synced expenses and groups stay in Evenly; you will sign in again. The stable build uses a different app ID and may coexist with the preview.

## Shared accounts and data

Sign in with the same email and password you use on the website. Android sends group and expense actions to the same protected Supabase RPCs. There is no separate Android database for groups or balances. Refresh the screen to see external changes; offline writes are not advertised in this preview. Account signup and password reset use the existing website.

The repository contains only the client-side publishable Supabase key, not service or admin credentials. Sessions are stored privately on the device with Android Keystore encryption.

## Build and publish

Use JDK 17, Android SDK Platform 36, and Build Tools 35.0.0:

```sh
./gradlew :app:assembleDebug
```

GitHub Actions builds a signed preview on pushes to main, publishes the APK and SHA-256 checksum to Releases, and uses read-only permissions for pull-request builds. Enable signing continuity for maintained releases with repository Actions secrets `EVENLY_KEYSTORE_B64`, `EVENLY_KEYSTORE_PASSWORD`, `EVENLY_KEY_ALIAS`, and `EVENLY_KEY_PASSWORD`. Keep the original signing key safe and never put it in git.
