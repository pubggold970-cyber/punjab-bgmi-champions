# Punjab BGMI Champions — Android AI Scanner

Native Android starter for the one-phone screen-capture path.

## Implemented
- Requests Android's official MediaProjection permission.
- Starts a foreground media-projection service after the user approves.
- Creates a virtual display and receives screen frames through ImageReader.
- Runs on-device ML Kit text recognition on a throttled sample of captured frames.
- Writes changed recognized screen text to Android Logcat under `PunjabBGMI-OCR`.
- Shows a basic OCR activity status in the persistent notification.
- Releases the frame, bitmap, recognizer, and projection resources when finished.

## Not implemented / not yet validated
- BGMI-specific kill-feed parsing and reliable kill-event detection.
- Player-name recognition and 16-team roster matching.
- Confirmed kill-event extraction and leaderboard updates.
- Live leaderboard sync or YouTube overlay integration.
- A successful APK build and on-device OCR test for this revision.

OCR reads visible text only. It does not yet infer kills from BGMI icons or weapon symbols, and recognized text must not be treated as a confirmed kill.

The app does not bypass Android permission prompts. The user must approve screen sharing whenever Android requires it.

## Build
The GitHub Actions workflow in `.github/workflows/android-scanner.yml` builds a debug APK on pushes affecting this folder.
