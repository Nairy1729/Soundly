# CMF Phone 2 Pro manual checklist

All cases are pending physical-device execution. Record Nothing OS/Android build, APK version, date, and WhatsApp client version with results.

## 1. Install APK

- **Prerequisites** — Android 10+ with APK copied locally
- **Steps** — Open the APK and approve installation for the originating app if prompted.
- **Expected** — Soundly installs and appears in the launcher.
- **Actual** — Pending ____________________

## 2. First launch and onboarding

- **Prerequisites** — Fresh installation
- **Steps** — Open Soundly. Step through onboarding, then check each starter clip.
- **Expected** — Onboarding explains permissions and sources. Clips play real audio. Relaunch keeps onboarding dismissed.
- **Actual** — Pending ____________________

## 3. Add Quick Settings tile

- **Prerequisites** — Soundly open
- **Steps** — Use Settings → Add Capture Sound tile. Repeat with Android’s tile editor if needed.
- **Expected** — The tile appears and reports Ready when idle.
- **Actual** — Pending ____________________

## 4. Permitted playback capture

- **Prerequisites** — An app that allows playback capture and a known audible clip
- **Steps** — Tap Capture Sound. Approve capture, play the clip, and tap the tile again. Open the result.
- **Expected** — Timer and stop controls appear. Preview contains the played clip.
- **Actual** — Pending ____________________

## 5. Instagram playback

- **Prerequisites** — Instagram installed and permission to use a Reel’s audio
- **Steps** — Start the tile while browsing, grant consent, play the Reel, stop, then preview.
- **Expected** — If permitted by Instagram and Android, the clip plays. Otherwise Soundly reports silence and offers import.
- **Actual** — Pending ____________________

## 6. Blocked or silent playback

- **Prerequisites** — A source that blocks capture or a silent playback interval
- **Steps** — Start playback capture, leave the source silent or blocked, then stop.
- **Expected** — Soundly explains that no playback was detected and offers authorized import.
- **Actual** — Pending ____________________

## 7. Instagram URL share

- **Prerequisites** — Instagram Reel or audio page
- **Steps** — Share externally to Soundly, then save the reference.
- **Expected** — The entry is visibly identified as a source reference and offers capture and import options.
- **Actual** — Pending ____________________

## 8. Import a Reel video

- **Prerequisites** — Authorized local MP4 with audible audio
- **Steps** — Open Import media, choose the MP4, drag both handles, preview, and save.
- **Expected** — The selected segment plays and remains available in the library.
- **Actual** — Pending ____________________

## 9. Local audio and microphone

- **Prerequisites** — Authorized local WAV and microphone access
- **Steps** — Import WAV and save. Record a different sound using Record microphone and save it.
- **Expected** — Both clips can be played offline and reflect their actual recordings.
- **Actual** — Pending ____________________

## 10. WhatsApp attachment

- **Prerequisites** — WhatsApp installed and a consenting recipient with a second device
- **Steps** — Tap WhatsApp, choose the recipient, send manually, and play the received file on the second device.
- **Expected** — The recipient can play the attachment without Soundly. Diagnostics and activity report share launch only.
- **Actual** — Pending ____________________

## 11. WhatsApp Business

- **Prerequisites** — WhatsApp Business installed
- **Steps** — Tap WhatsApp with one or both clients installed. Choose Business and send manually.
- **Expected** — Business displays the attachment and contact selection. Received file plays.
- **Actual** — Pending ____________________

## 12. Fallback share

- **Prerequisites** — No WhatsApp client installed
- **Steps** — Tap WhatsApp on a playable sound.
- **Expected** — Android’s Sharesheet opens and includes the clip.
- **Actual** — Pending ____________________

## 13. Offline operation

- **Prerequisites** — Starter audio and a local media fixture
- **Steps** — Enable airplane mode. Play, edit, import, search and favourite.
- **Expected** — All local operations work and there are no network prompts.
- **Actual** — Pending ____________________

## 14. Restart and reboot

- **Prerequisites** — Saved and favourited clip
- **Steps** — Force-stop and reopen. Reboot, reopen, and check the tile.
- **Expected** — Saved audio, category, tags and favourites persist. The tile returns to an idle state.
- **Actual** — Pending ____________________

## 15. Permission denial

- **Prerequisites** — Fresh permission state
- **Steps** — Decline recording permission. Grant it later and decline MediaProjection.
- **Expected** — Each denial returns to a usable capture screen. Import remains available.
- **Actual** — Pending ____________________

## 16. Low storage

- **Prerequisites** — A test device with carefully reduced free storage
- **Steps** — Start a bounded video import and attempt backup restore.
- **Expected** — Operations surface an actionable storage error. Existing audio remains readable.
- **Actual** — Pending ____________________

## 17. Long imports and cancellation

- **Prerequisites** — Local media longer than five minutes
- **Steps** — Import, cancel, then retry and select a segment late in the audio.
- **Expected** — The app stays responsive, cancels safely, and allows selections within configured file and clip limits.
- **Actual** — Pending ____________________

## 18. Rapid repeated capture attempts

- **Prerequisites** — Tile and permissions available
- **Steps** — Tap to start, then tap again repeatedly during permission and recording transitions.
- **Expected** — At most one session records. A tap during active capture stops the current session.
- **Actual** — Pending ____________________

## 19. Recording interruption

- **Prerequisites** — Playback capture underway
- **Steps** — Stop screen sharing via the Android system controls, or revoke recording permission from Settings.
- **Expected** — Recording ends safely. No successful audio file is created for a revoked session.
- **Actual** — Pending ____________________

## 20. Backup and restore

- **Prerequisites** — Tagged favourites, a saved reference, and a second installation
- **Steps** — Export ZIP, restore on the second install, then restore again. Attempt to restore a corrupt file.
- **Expected** — Audio and metadata restore, duplicates are skipped on repeat, and corruption is rejected.
- **Actual** — Pending ____________________


## Floating soundboard and packs

1. Long-press two saved clips, create a pack, and add a clip to a second pack. Reorder and remove a clip, then relaunch Soundly to check persistence.
2. Trim a saved Reel to a short segment. Test both Save as new audio and Replace existing audio. Preview the result and restore the original.
3. Open Settings, enable the floating panel, grant display-over-other-apps access, and enable the panel after returning. Move the bubble to each edge and rotate the phone.
4. Open the panel over another app, search for a clip, preview from each filter, and open Share to WhatsApp with a real audio file. Make sure the panel collapses and WhatsApp handles recipient selection.
5. Drag the panel down to collapse it. Release a short drag to verify that it returns to the open position. Disable the panel from its notification. Revoke overlay permission during use and verify the bubble disappears. Force-stop and reopen Soundly to check saved position and pack persistence.
6. Add the Soundly Soundboard Quick Settings tile. Enable quick access for a pack and pin its shortcut on a supported launcher.

### Share from the floating panel

Tap a clip once to preview it. Double-tap the clip to open WhatsApp and choose a recipient. For screen readers, each clip has a **Share with WhatsApp** accessibility action.
