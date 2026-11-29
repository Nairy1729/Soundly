# CMF Phone 2 Pro Reel import checks

1. Install the APK as an update. Check that clips saved by the previous build still play.
2. Start the fixture server, create the ADB reverse tunnel described in the backend README and save the import settings. Allow notifications when prompted.
3. Send the synthetic fixture URL through Android ACTION_SEND. Verify the acknowledgement and return to the previous screen while processing continues. Check the completion notification, saved name, duration, waveform, and audio playback.
4. Share the same URL again. Check that the library retains a single clip.
5. Disconnect the server. Verify a retry or useful failure notification and confirm there is no successful library entry.
6. Try the completion actions for Play, Open library and Share to WhatsApp. Confirm WhatsApp opens with the audio attachment and waits for user input.
7. Configure the authorized Cobalt instance and use an approved public Reel. Share it from Instagram. Verify the actual share payload, original Reel audio and useful name. Check that restricted media fails without a saved clip.

