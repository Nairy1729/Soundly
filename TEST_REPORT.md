# Automatic Reel import verification

- Debug APK build passed. Artifact size: 42430124 bytes.
- APK SHA-256: E134BEF7B293B8E785F287AA6DAB02E24270C3A2E51113200711CF5B68758816
- Eight Android JVM unit tests passed, including canonical URL and naming cases.
- Android lint passed with zero errors and 16 warnings.
- Four backend tests passed, including FFmpeg extraction from synthetic MP4, provider response validation, duplicate submission, download failure, retry and temporary file cleanup.
- The Android end-to-end instrumentation test passed on the Pixel 7 Android 15 emulator and the CMF Phone 2 Pro (A001) running Android 16. It sent an Android share intent, queued WorkManager, used the live local FastAPI fixture backend, saved a playable M4A with a waveform and caption, and checked duplicate suppression and temporary file cleanup.
- The CMF APK was installed in place and launched after the tests. The fixture uses USB loopback. The live Instagram app share, a real Cobalt download, and manual notification actions remain pending.
- Docker Compose was authored, but Docker Desktop's Linux engine was unavailable for execution. The native Windows backend startup and health check passed.

# Soundly 1.0.0 test report

## Simplified Reel import build

The rebuilt APK was installed on the CMF Phone 2 Pro running Android 16. The main screen provides Choose video, and a simulated Instagram link displayed the import prompt. Screen recording and its Android permissions were removed. The debug build and all six JVM tests passed, and lint reported zero errors and 13 warnings. Five media integration tests passed on the phone. Four passed on the emulator, where the duplicate-save assertion failed on this run.

The current APK is 37,631,572 bytes. SHA-256: B03027AEDD203DCE14D37ED919361154BC635F0623CDF88CD6ADCFC4B4D8BC1D.

## Original build results

## Environment

Windows, JDK 17, Gradle 9.6.0, Android Gradle Plugin 9.5.0, and stable Android SDK 37. The test device was a Pixel 7 API 35 emulator. A subsequent USB smoke check used the CMF Phone 2 Pro (A001) running Android 16.

## Automated and smoke checks

| Check | Evidence |
| --- | --- |
| Gradle clean | Passed |
| Debug assembly | Passed |
| Debug signing | Verified with Android SDK apksigner, APK Signature Scheme v2 |
| JVM unit tests | 6 passed for duration formatting, trim validation, URL parsing, search, safe filenames, and backup versions |
| Android instrumentation | 5 passed on the Android 15 emulator |
| Android lint | Passed with 0 errors and 15 warnings |
| Startup | The delivered APK installed and cold-launched. Eight M4A starter files were created in private storage. |

A warm Android share intent containing an Instagram Reel URL displayed playback capture, video import, audio import, and reference options. The emulator received a synthetic share payload directly from Android, without launching Instagram.

Instrumentation exercises a generated 440 Hz PCM signal and a synthetic H.264/AAC MP4. Checks cover native video-to-audio extraction, trimming and AAC output, Room mutation and activity counts, Android FileProvider access and incoming multi-send URI deduplication, and repository import through a real content URI with duplicate rejection.

## Physical verification

The debug APK installed successfully over USB, cold-launched in 2.38 seconds as reported by ADB, displayed onboarding, and generated all eight starter files.

Use [DEVICE_TEST_CHECKLIST.md](DEVICE_TEST_CHECKLIST.md) for capture consent, permitted and blocked playback, Instagram, WhatsApp and WhatsApp Business, microphone behavior, offline usage, restart persistence, and local backup and restore. Phone performance and behavior across Android 10–17 still need device coverage.

## Debug APK

`artifacts/Soundly-v1.0.0-debug.apk` is 37,724,956 bytes (36.0 MiB).

SHA-256 `E9E1B4E0ED6DE253DC129C2D30BF016E31B249CE9B8191F5A7F43D4A95C38EB9`.


## Audio editing, packs and floating panel upgrade

- Debug APK assembly and signature verification passed. Android unit tests passed, and lint finished with zero errors and 24 warnings.
- Backend regression suite passed all four tests. The running laptop backend was restarted after removing the ten-minute FFmpeg cutoff.
- EditingPackTest passed on the Android 15 emulator and the CMF Phone 2 Pro running Android 16. It encoded real audio, saved a trimmed copy, replaced the original entry, restored the original bytes, checked ordering and favourites, and deleted a pack without deleting audio referenced by another pack.
- The CMF Phone 2 Pro upgraded in place to Room schema version 3. Both prior Reel entries and their audio files were verified after the upgrade and launch.
- On the emulator, the official overlay permission screen opened. The bubble appeared after permission was granted, moved to the opposite edge, expanded into a searchable panel, collapsed, and was removed on permission revocation.
- Physical overlay behavior, playback and WhatsApp recipient picker, launcher shortcut pinning, Quick Settings interaction, rotation and system background restrictions remain to be checked manually on the phone.

## Chat audio attachment

- CMF Phone 2 Pro controlled receiver instrumentation passed. It advertised audio/mp4, received a real FileProvider audio URI through commitContent in the test process, opened the media, and displayed a visible unsent attachment with the expected filename.
- The same test verified that the document URI returned the exact M4A bytes and rejected write access.
- The system audio picker launched on the phone, but its source menu was not observable in the UI capture. WhatsApp editor MIME advertisement, a native WhatsApp unsent attachment, clipboard audio paste, and WhatsApp picker visibility for MediaStore exports remain unverified.
- The controlled test verifies the receiving contract within the test process. Cross-app keyboard URI grant and WhatsApp composer behavior require the physical checklist.

## Smart Attach 1.1.0

- Debug and instrumentation APKs assembled. The APK signature verified. Android JVM tests and lint passed, with zero lint errors and 36 warnings.
- On the Android 15 emulator, AttachmentTest passed with synthetic M4A. Quick Attach listed one file, returned matching audio bytes, and rejected a new open after cancellation. The controlled receiver also displayed the fixture as an unsent attachment.
- In the designated CMF Phone 2 Pro WhatsApp test conversation, Android exposed the native composer and a clickable Attach control. USB disconnected before the menu check. The live service click, WhatsApp document picker, same-conversation unsent preview, draft preservation, MediaStore and Business remain unverified. No file was selected or sent in WhatsApp.
- Follow-up CMF WhatsApp test reached Attach → Document → Browse → Soundly. The system source was visible after scrolling its drawer, and Soundly displayed All audio, Favourites, and Recent. Automated navigation stopped before file selection because WhatsApp preview behavior was unverified.

## Glass-style UI refresh

Build, JVM tests and lint passed. The signed APK installed and launched on the CMF Phone 2 Pro. On the Android 15 emulator, the Home layout rendered with starter clips, and the floating panel opened over the allowed Clock app with populated audio tiles. Dragging the handle returned it to the same bubble position. The WhatsApp recipient handoff was not repeated in this visual check.
