# Known limitations

- Playback capture is subject to source policy, DRM, Android user-profile boundaries, device constraints, and the scope selected in the Android consent dialog. A silent session cannot identify which specific policy blocked the source.
- Instagram links are saved locally. Actual playable audio comes from permitted playback or an authorized media file.
- WhatsApp receives a standard audio attachment. Soundly tracks share launches. Native voice-note presentation, recipient playback, and delivery require device checks.
- Input decoding depends on the deviceâ€™s codecs. The engine handles mono and stereo PCM16 and uses AAC encoding for edits and remuxes full-length AAC-LC inputs when sample rate and bitrate match. It has no resampling path. Import is capped at 512 MiB of input and 512 MiB of decoded samples. Recording and saved clips are capped by the configured limit.
- Capture and editor drafts are temporary. A process stop can discard an unsaved session. Aged working files are removed during initialization.
- Backup restore deduplicates audio by file hash and source references by URL. Deliberate identical duplicates can collapse on restore.
- The optional second Quick Settings tile is omitted. The launcher shortcut opens Soundboard directly.



## Sticker pack and floating panel upgrade

The current portable backup format exports the current playable audio and Library data. Pack memberships and retained pre-edit versions stay on the device. Unsaved editor sessions must be reopened after process death.

Notification visibility depends on Android notification permissions. The bubble service starts from the foreground and stays disabled after the user stops it or Android kills the process. Its size, opacity and edge position persist. Other apps or system screens may hide overlays. Launcher pinning depends on the device launcher.

The WhatsApp action opens a real audio share. WhatsApp handles recipient selection and sending.

The floating panel uses Android Usage Access to recognize the foreground app. Soundly hides the panel when foreground detection is unavailable. Some devices and split-screen configurations report foreground activity differently. Supported audio shares pass a file to the selected app, which controls the recipient picker and chat composer.

Trim-only preview streams the original clip directly. Previews with effects and saved edits still perform audio processing.
