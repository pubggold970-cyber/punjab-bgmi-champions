# Punjab BGMI Champions — Android AI Scanner

This is the native Android starter project for the one-phone screen-capture path.

## Current milestone
- Requests Android's official MediaProjection permission.
- Starts a foreground media-projection service after the user approves.
- Creates a virtual display and keeps capture active until the user stops it.

## Not implemented yet
- OCR / kill-feed parsing.
- Team/player roster matching.
- Live leaderboard sync or YouTube overlay integration.

The app does not bypass Android permission prompts. The user must approve screen sharing each time Android requires it.

## Build
The GitHub Actions workflow in `.github/workflows/android-scanner.yml` builds a debug APK.
