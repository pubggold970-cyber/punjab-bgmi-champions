# PBO AI Director — implementation plan

## Goal
Add an AI-assisted live director to the existing PBO Live Studio app. Keep the current Stable application ID, signing configuration, update path, OCR/scoreboard, guest commentary, and RTMP pipeline intact. This is not a separate app.

## Desired broadcast behavior
1. Monitor every configured video feed that is actually available to the host.
2. Detect fight activity from time-aligned signals (OCR kill-feed changes, knock/elimination/revive text, player/observer camera activity, and optional on-device visual motion analysis).
3. Rank active fights and switch the program output to the highest-confidence feed.
4. Preserve a rolling pre-event buffer so a confirmed kill/knock can be replayed, then return automatically to the current live program.
5. Keep manual director override and a safe fallback to the host's original BGMI screen capture.

## Verified current architecture (feature/guest-commentary-audio-video)
- `YouTubeLiveService` creates a RootEncoder `GenericStream` with `ScreenSource(applicationContext, projection)` as its video source.
- `PboGuestVideoEncoderLayer` inserts a LiveKit guest renderer as a `ViewFilterRender` overlay in the outgoing GL pipeline. It is a guest picture-in-picture layer, not a selector for independent BGMI spectator feeds.
- `MainActivity` already parses OCR text and kill-feed events for tournament scoring.
- Current source does not expose a registry of multiple independent spectator/gameplay feeds, a frame-analysis interface for all feeds, or a rolling replay buffer/clip playback source.

## Required architecture
### A. Feed registry
Introduce a `DirectorFeed` abstraction with stable feed ID, label, source type, availability, timestamp, and lifecycle. Initial adapters:
- `HOST_SPECTATOR`: current MediaProjection / BGMI spectator screen.
- `GUEST_CAMERA`: existing LiveKit guest video track (optional picture-in-picture or full-screen source).
- `REMOTE_SPECTATOR`: explicitly connected second observer device/browser feed. Do not imply this exists until a real ingest path is implemented.

A feed is selectable only while connected and receiving fresh frames. No feed may be fabricated from OCR metadata.

### B. Fight activity scoring
Create a deterministic, testable activity scorer first; AI/ML is an optional later provider. Inputs include timestamped OCR kill-feed events, knock/elimination/revive signals, and frame motion/audio activity where permission and performance allow. Apply event de-duplication, confidence thresholds, cooldowns, and hysteresis to prevent rapid switching. Unknown/ambiguous OCR must not award kills or trigger a confident replay.

### C. Program switching
Add a director controller with AUTO / MANUAL modes, minimum shot duration, switch cooldown, and fallback to HOST_SPECTATOR. The output must be switched in the encoder's video composition pipeline; changing only a floating overlay is not sufficient.

### D. Instant replay
Capture a bounded rolling buffer per feed (initial target 8–12 seconds before an event plus 3–5 seconds after). On a confirmed event, freeze a replay clip, label it with the player/team and event, play it as a temporary program source, then return to the latest live feed. If a source cannot provide decodable frames or the buffer is unavailable, skip replay and stay live. Do not claim replay works from a screenshot or OCR text alone.

### E. UI
Add an AI DIRECTOR panel to the existing PBO app:
- AUTO DIRECTOR toggle
- current program feed and detected fight/team
- feed availability indicators
- replay status / last replay
- MANUAL TAKE and RETURN TO LIVE controls
The existing leaderboard, kill totals, guest controls, and YouTube stream controls remain unchanged.

## Delivery phases
1. Feed registry + activity event model + deterministic tests.
2. Encoder-side source switching with one real source; preserve guest overlay and screen fallback.
3. Multi-feed ingest adapter and device/network lifecycle handling.
4. Rolling replay buffer and replay-to-live transitions.
5. Optional on-device ML fight detector and performance tuning.

## Acceptance tests
- One-feed mode never claims to show another fight; AUTO mode stays on host spectator feed.
- Two or more real feeds: selecting an active fight changes the actual YouTube program video, not just an app preview.
- Kill/knock events are de-duplicated and do not alter existing score logic.
- Replay includes pre-event context, plays once, and returns to live without interrupting audio, OCR, leaderboard, or RTMP.
- Feed disconnect, stale frames, low bandwidth, app backgrounding, and encoder errors safely fall back to a live available feed.
- Manual override always takes priority.
- Existing Stable application ID/signing/update path is unchanged.

## Validation boundary
A source-code change or successful Android build does not prove correct YouTube output. Validate on the target phone with a private/unlisted test stream and at least two actual video feeds before enabling AUTO by default.


## Phase 1 implementation note (feed registry groundwork)
- Added `PboDirectorFeedRegistry`: a source is not selectable merely because it was registered; an adapter must report a decoded frame, and the frame timestamp must remain fresh.
- Added unit coverage for no-frame sources, stale/future frames, disconnect/reconnect, out-of-order timestamps, and removal.
- This is a contract/test layer only. It is not yet wired to MediaProjection frame callbacks, a remote observer ingest, or RootEncoder source switching. Until those adapters exist, the director must not advertise a second live gameplay feed.


## Phase 1 bridge implementation note
- Added `PboDirectorFeedBridge` to connect future decoded-frame callbacks to the registry and director lifecycle.
- Added unit tests for registration-without-frames, decoded-frame eligibility, disconnect, and removal.
- This bridge is intentionally adapter-neutral. It does not synthesize frame heartbeats and is not yet connected to `ScreenSource` or a remote observer decoder. The current RTMP service still has one MediaProjection screen source; there is no actual second spectator feed or encoder-side program switch yet.

## Single-phone replay planning groundwork
- Added `PboReplayWindowPlanner` for confirmed, recent, high-confidence OCR fight events from the existing host screen.
- It plans a bounded pre-event/post-event highlight window, merges nearby fight events, de-duplicates event IDs, rejects stale/low-confidence/future events, and bounds pending work.
- Added unit tests for window timing, event merging, duplicate/invalid events, one-time readiness, and queue bounds.
- Important limitation: this is timeline planning only. It does not capture encoded frames, create a video clip, or play a replay. The current `ScreenSource` path has not yet been connected to a rolling frame buffer or replay playback source. Until that encoder/frame-buffer work and on-device validation are complete, PBO must remain live and must not claim a replay was shown.
- In the no-second-phone configuration, AI Director can analyze only the current captured BGMI screen. It cannot switch to another team's independent perspective.
