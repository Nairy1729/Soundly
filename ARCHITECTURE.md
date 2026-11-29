# Architecture

The Android application uses Kotlin, Jetpack Compose Material 3, Room, coroutines, and Media3. The application owns one repository and one player. The activity coordinates import, navigation, and transient editing state. Lightweight application-owned dependencies and SharedPreferences keep the project single-module.

- **Library** stores metadata in Room and AAC audio in app-private storage. A mutex serializes file mutations, a database transaction groups metadata operations, and startup removes orphaned owned files. Real starter clips are synthesized and encoded using the same pipeline.
- **AudioEngine** selects the first supported audio track with MediaExtractor, decodes to bounded on-disk PCM, scans real sample peaks, applies edits, then encodes AAC-LC with MediaCodec and muxes M4A with MediaMuxer. Work runs off the UI thread and checks coroutine cancellation.
- **Playback** owns one ExoPlayer and its focus, play state, and seeking.
- **Capture** requests Android consent in a dedicated activity, records within a typed foreground service, and exposes one live state for the UI and tile. Microphone sessions are explicit and independent.
- **Sharing** validates Android content URIs, presents URL references locally, and grants temporary FileProvider read access to outgoing audio.
- **Backup** uses the Storage Access Framework, a versioned JSON manifest, constrained ZIP entries, an expanded-size budget, and SHA-256 integrity checks.
