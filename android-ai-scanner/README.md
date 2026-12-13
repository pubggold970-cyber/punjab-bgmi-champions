# Punjab BGMI Champions — Android AI Scanner

Native Android starter for the one-phone screen-capture path.

## Implemented
- Requests Android's official MediaProjection permission.
- Starts a foreground media-projection service after the user approves.
- Creates a virtual display and receives screen frames through ImageReader.
- Acquires and closes the latest frame to keep the capture queue flowing.
- Updates the persistent notification when frames arrive and periodically reports the frame count.
- Stops capture when the user stops the service or Android revokes the projection.

## Not implemented yet
- On-device OCR / kill-feed parsing.
- Player-name recognition and 16-team roster matching.
- Confirmed kill-event extraction.
- Live leaderboard sync or YouTube overlay integration.

The app does not bypass Android permission prompts. The user must approve screen sharing whenever Android requires it. Receiving frames is not the same as recognizing kills; OCR and human confirmation still need to be added and tested.

## Build
The GitHub Actions workflow in `.github/workflows/android-scanner.yml` builds a debug APK.
