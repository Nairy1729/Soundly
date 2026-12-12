# Verya · PhonePe Appstore

## Listing copy

**App name** Verya

**Short description** Extract audio, trim sound clips and share from your library.

**Full description**

Turn audio and video files into sound clips with Verya. Choose a file or share it from another Android app, then trim the audio and save it to your library. Search your clips, save favourites and group sounds into packs for quick access.

Share clips through Android’s share sheet or use the optional floating soundboard to find sounds in the apps you select. Switch between dark and light themes and export a backup of your library.

File processing and storage happen on your device. Verya supports Android 10 and later. Use audio and video you have permission to use.

## Review and signing

- Build the installable review APK with `./gradlew :app:assembleReview`. It uses resource shrinking, minification and the local Android debug key for testing. Keep the review APK for sideloading on test devices.
- Build the submission AAB with `./gradlew :app:bundleRelease`. Set `VERYA_SIGNING_STORE`, `VERYA_SIGNING_STORE_PASSWORD`, `VERYA_SIGNING_KEY_ALIAS` and `VERYA_SIGNING_KEY_PASSWORD` in the build environment before producing the signed bundle. Supply the existing signing key if this Android package has ever been published. Keep the signing key and credentials outside the repository.
- Package ID is `com.soundly.audiostickers`, version code 3, minimum SDK 29 and target SDK 37. Verify the production signature before uploading.
- For the first public release, upload `artifacts/Verya-v1.2.0-release.aab`. It is signed with the `verya-release` alias in `.verya-signing/verya-release.p12`. Keep this keystore for future updates.
- Host the privacy policy at a public HTTPS URL and add the publisher’s support contact. Use screenshots from the release-equivalent build with the built-in sounds or media you have permission to use.
- Save the store listing as a draft for approval before submission. See the [PhonePe Appstore developer console](https://developer.indusappstore.com/) and [developer onboarding guide](https://docstore.indusappstore.com/public/external/developerdashboard-static/DeveloperOnboardingKitv5.pdf).

### Reuse the release key on this Windows account

The protected password file in `.verya-signing` is encrypted for the Windows account that created it. Keep an encrypted recovery backup of the keystore and save its password in your password manager before changing computers or Windows accounts.

From the repository root, run the following in PowerShell to build with the same key without displaying the password.

```powershell
$signingDir = (Resolve-Path .verya-signing).Path
$securePassword = Get-Content (Join-Path $signingDir 'verya-release-password.dpapi') -Raw |
    ForEach-Object { ConvertTo-SecureString $_.Trim() }
$env:VERYA_SIGNING_STORE = Join-Path $signingDir 'verya-release.p12'
$env:VERYA_SIGNING_STORE_PASSWORD = [System.Net.NetworkCredential]::new('', $securePassword).Password
$env:VERYA_SIGNING_KEY_ALIAS = 'verya-release'
$env:VERYA_SIGNING_KEY_PASSWORD = $env:VERYA_SIGNING_STORE_PASSWORD
try {
    .\gradlew.bat :app:bundleRelease
} finally {
    Remove-Item Env:VERYA_SIGNING_STORE,Env:VERYA_SIGNING_STORE_PASSWORD,Env:VERYA_SIGNING_KEY_ALIAS,Env:VERYA_SIGNING_KEY_PASSWORD
}
```

## Reel import

Before uploading the Reel import update, deploy the updated backend to Render. The production hostname enables public Reel imports by default. Use `VERYA_PUBLIC_IMPORTS=0` to switch them off. Keep `SOUNDLY_TOKEN` on Render for operator routes. The public endpoint limits queue size and submissions, separates operator jobs, and uses unguessable public job IDs for status and downloads. The provider must support authorized public Instagram media. Verify a real public Reel from Android and publish the revised privacy policy before submitting the update.

After the live flow is verified, add this to the store description.

Share a public Reel from Instagram to Verya to save its audio in your library when the Reel is available for import.
