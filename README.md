# Evenly for Android

A native client for [Evenly](https://evenly-expenses.onrender.com/), written in Kotlin with Java ledger calculations. Android 8.0 (API 26) and newer.

## Install or update

Open the repository’s **Releases** page and download `evenly-android.apk` from the latest stable release once available. Open the download on Android and allow installs from that source if prompted. This APK is not on Google Play.

Old previews used temporary runner certificates and cannot be upgraded in place with a different key. Install the stable app once and sign in with the same account, then remove your old preview when ready. Synced expenses and groups stay in Evenly. The stable app uses the permanent app ID `com.evenly.app`; previously published previews used `com.evenly.app.preview`. Keep Android’s security protection enabled.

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

GitHub Actions tests Android builds but only publishes a GitHub Release when the stable distribution key is configured and the actual signature matches the pinned certificate. Releases use the same application ID and increasing Android version codes. Unsigned development builds never go to Releases.

### One-time signing setup

If an Evenly production signing key already exists, reuse it. Only create a new key for the **first stable release**:

```sh
bash scripts/create-release-signing.sh /private/path/evenly-key-backup
gh secret set EVENLY_SIGNING_BUNDLE --repo bhoomik-codes/evenly-android < /private/path/evenly-key-backup/actions-secret.json
gh variable set EVENLY_EXPECTED_SIGNER --repo bhoomik-codes/evenly-android --body "$(cat /private/path/evenly-key-backup/certificate-sha256.txt)"
```

An owner can also set the repository secret and variable in GitHub Settings → Secrets and variables → Actions. The legacy four signing secrets are still supported alongside the same expected public fingerprint variable. Keep an encrypted backup of the original private key and password. Never commit or message these secrets. After configuring signing, run **Android APK** on `main` from Actions. Verify the first stable release, then update the website APK link and certificate association.

## Android App Links

New QR invitations use the website's `/join/` route. Android verifies the installed package and its signing certificate against `https://evenly-expenses.onrender.com/.well-known/assetlinks.json`. The website serves the same invite if the app is not installed. Old root QR URLs still work in the app's own scanner and in the browser.

The release publishes `evenly-android-app-links.txt` with the signed package ID and SHA-256 certificate. Keep the website association matched to the APK offered on the site and configure a private distribution signing key to keep this association across updates.
