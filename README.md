# Verya

Verya saves sound clips on Android 10 or newer. Share an audio or video file to Verya, or tap **Choose a file**. Verya processes the file on your device and saves the audio in your library.

If Instagram shares a Reel link, use Instagram’s **Download** option when it is available. Open Verya and select the downloaded video. Verya also supports direct public Reel imports when the hosted service is available.

## Install

Build the review APK with `./gradlew :app:assembleReview`. Install it with `adb install -r app/build/outputs/apk/review/app-review.apk`. See [PhonePe Appstore release notes](PHONEPE_RELEASE.md) for production signing and listing preparation.

## Build

Use JDK 17, Android SDK 37, and the included Gradle wrapper. Set `ANDROID_HOME` or `sdk.dir` in `local.properties`.

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```


## Automatic Reel import

See [Windows backend setup](backend/README.md), [resolver evaluation](backend/RESOLVERS.md), and [physical-device checks](backend/DEVICE_CHECKLIST.md). Configure the backend through Import settings before sharing a Reel link.

## Editing and sticker packs

Open a saved clip's menu and choose **Edit Audio**. The editor opens with the full waveform selected. Drag either handle, preview and scrub, then adjust volume or fades. **Save as new audio** creates a separate playable file. **Replace existing audio** keeps the library entry and its pack memberships. Use **Restore original** in the clip menu to recover the first saved audio.

Long-press a clip to select it, then use **Add to pack**. Open **Packs** to switch between packs, reorder or remove sounds, and pin a pack after enabling quick access. Use **Pin audio shortcut** on a clip for direct playback from a compatible launcher.

To show the floating soundboard, open **Settings** and tap **Enable floating panel**. Grant Android's display-over-other-apps permission, then return and tap Enable again. Drag the bubble to move it, tap to open the panel, and choose a sound to preview or share. Drag the panel down by its handle to return to the bubble. Use **Disable** in the foreground notification to stop the service. Add **Verya Soundboard** from the system Quick Settings editor to open the in-app soundboard.

### Floating panel app selection

Open **Settings → Allowed apps** and select the apps where you want to see the bubble. Enabling the panel opens Android's overlay and Usage Access settings as needed. Return to Verya and enable the panel after granting the permissions. Verya checks the active app on the device. The bubble stays hidden on the lock screen and outside the selected apps.

Tap **Use audio**, then confirm. Verya hands the file to the selected app if it accepts audio shares, or opens the Android share sheet. The receiving app controls the recipient and send buttons.

### Share from the floating panel

Tap a clip once to preview it. Double-tap the clip to open WhatsApp and choose a recipient. For screen readers, each clip has a **Share with WhatsApp** accessibility action.
