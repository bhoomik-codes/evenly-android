# Evenly for Android

A native client for [Evenly](https://evenly-expenses.onrender.com/), written in Kotlin with Java ledger calculations. Android 8.0 (API 26) and newer.

## Install the preview

Open the repository’s **Releases** page and download `evenly-android.apk` from the newest Android preview. Open the download on Android and allow installs from that source if prompted. This APK is not on Google Play.

An unsigned-by-the-maintainer preview uses the runner’s Android debug certificate. If Android refuses an update because its signature changed, uninstall the older preview before installing the new APK. Synced expenses and groups stay in Evenly; you will sign in again. The stable build uses a different app ID and may coexist with the preview.

## Shared accounts and data

Sign in with the same email and password you use on the website. Android sends group, expense, and chat actions to the same protected Supabase RPCs. There is no separate Android database. Active screens refresh automatically while the app is open. Offline writes are not supported in this preview. Account signup and password reset use the existing website.

The repository contains only the client-side publishable Supabase key, not service or admin credentials. Sessions are stored privately on the device with Android Keystore encryption.

## Invite by QR and chat

- On the group owner’s ledger, tap **Invite QR**. Share the existing invite as a QR image or link. The same invitation works on the website.
- In Android, open **Join / scan QR → Scan invite QR** on your overview. Point the rear camera at an Evenly invite or paste the invite link or code. The camera decodes on-device; joining the group requires internet and your confirmation.
- Open a group and tap **Group chat**. Messages sync with the website while the conversation is open. Use a message’s options menu to delete it; clearing a chat only clears it for you. Chat has no background push notifications or end-to-end encryption.

## Build and publish

Use JDK 17, Android SDK Platform 36, and Build Tools 35.0.0:

```sh
./gradlew :app:assembleDebug
```

GitHub Actions builds a signed preview on pushes to main, publishes the APK and SHA-256 checksum to Releases, and uses read-only permissions for pull-request builds. Enable signing continuity for maintained releases with repository Actions secrets `EVENLY_KEYSTORE_B64`, `EVENLY_KEYSTORE_PASSWORD`, `EVENLY_KEY_ALIAS`, and `EVENLY_KEY_PASSWORD`. Keep the original signing key safe and never put it in git.

## Android App Links

New QR invitations use the website's `/join/` route. Android verifies the installed package and its signing certificate against `https://evenly-expenses.onrender.com/.well-known/assetlinks.json`. The website serves the same invite if the app is not installed. Old root QR URLs still work in the app's own scanner and in the browser.

The release publishes `evenly-android-app-links.txt` with the signed package ID and SHA-256 certificate. Keep the website association matched to the APK offered on the site and configure a private distribution signing key to keep this association across updates.
