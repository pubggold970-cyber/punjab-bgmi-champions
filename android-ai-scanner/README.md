# Punjab BGMI Champions — PBO Live Studio Android

Native Android app for one-phone BGMI screen capture, OCR-assisted scoring, tournament management, overlay and direct RTMP streaming.

## Present in the source
- Android MediaProjection screen-sharing permission and foreground capture service.
- On-device ML Kit text recognition from sampled screen frames.
- Team and player roster management (up to 16 teams / 4 players per team), saved locally.
- Conservative kill-feed candidate matching against registered player names; requires repeated OCR sightings before awarding a point.
- Local team/player kill totals, undo, match history, automatic result/lobby signals and tournament result sharing.
- Floating leaderboard overlay with player stats and a Final-4 layout.
- Optional Supabase live snapshot / elimination sync using the organizer-provided private key.
- Direct RTMP streaming service for screen and microphone.
- JSON backup and restore for local tournament data.

## Ranking rule
Teams are ranked by total points, then by kill count as the tie-breaker, then by their original team order. Current-match cloud placement uses current-match points and current-match kills.

## Important limitations — do not treat OCR as ground truth
- Kill-feed parsing is heuristic: it currently assumes exactly two registered player names on one OCR line and assumes the first name is the killer. BGMI UI layouts, OCR mistakes, name overlap, symbols, and feed wording can cause missed or incorrect events.
- Player life status is updated conservatively only when OCR reads a registered player's name together with an explicit status word on the same feed line. A two-name knock/elimination row is attributed to the second (victim) name; a revive/recall row must identify exactly one player. BGMI recall notifications that do not include the player's name cannot safely identify who returned, so that case remains unconfirmed and must be validated with real match screenshots. Icon-only states are not inferred.
- Automatic match-end/lobby detection is text-signal based and must be tested against real BGMI screens.
- Direct RTMP streaming, overlay rendering, cloud sync, and APK installation/update flows need device-level validation on the target phone and network.
- The repository source/version metadata alone does not prove that it is byte-for-byte the source used to build an already-installed APK.
- A successful clean build and full on-device tournament test are not claimed by this README.

## Android permissions
Android's screen-sharing prompt must be approved whenever the OS requires it. Overlay, camera, microphone, and notification permissions are separately controlled by Android.

## Build
The GitHub Actions workflow at `.github/workflows/android-scanner.yml` builds a release APK. Install/update compatibility depends on keeping the same application ID and signing key.
