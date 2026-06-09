# Architecture Decisions

## ADR-001: Media3 as the Playback Core

Status: Accepted

The current implementation uses AndroidX Media3 / ExoPlayer for playback, HLS, audio, seek, ABR, buffering and decoder lifecycle. This intentionally changes the original self-built-player constraint, but matches the current goal: a usable and reliable short-video app.

Impact: original assignment checks that require a self-built `MediaCodec + SurfaceView/TextureView + AudioTrack` playback core are not satisfied by this route.

## ADR-002: Single Active Player

Status: Accepted

Only the visible feed item owns a real `ExoPlayer`. Adjacent pages are preloaded through cache warming, not through additional active audio/video renderers. This reduces double-audio risk, codec pressure and lifecycle complexity.

## ADR-003: Trusted Catalog Discovery Instead of Web Crawling

Status: Accepted

Automatic resource discovery means trusted JSON catalogs plus URL probes. The app rejects local/private-network URLs and does not scrape YouTube, TikTok, social feeds, IPTV lists or arbitrary HTML pages.

## ADR-004: URL-Based Cache Identity

Status: Accepted

Cache and preload keys use normalized URL identity, not feed item id. Feed ids can repeat the same resource across 10,000 identities without wasting disk cache or causing duplicate network work.

## ADR-005: Fixed Conservative Buffer Profile

Status: Accepted

The current source uses one conservative Media3 `DefaultLoadControl` profile:

- `MIN_BUFFER_MS = 15_000`
- `MAX_BUFFER_MS = 90_000`
- `BUFFER_FOR_PLAYBACK_MS = 3_000`
- `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 8_000`

Earlier experiments explored duration-based dynamic buffers and a 300s long-video window. Those experiments are documented in `doc/project/DEBUG_SESSION_2026-06-09.md`, but they are not the current source state.

## ADR-006: HLS Segment Warming Is Enabled but Requires Evidence

Status: Accepted with validation required

The current preloader parses HLS playlists and can warm keys, init segments and media segments:

- `ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = true`
- `ENABLE_HLS_ACTIVE_AHEAD_PRELOAD = true`

Real-device smoke on 2026-06-09 did not reproduce the emulator snow/visual-loss issue, but weak-network and cache-contention evidence is still required before calling this fully accepted for performance validation.

## ADR-007: Emulator Decoder Issues Are Not Treated as Real-Device Failures

Status: Accepted

The second-video snow/visual-loss symptom was observed in emulator-oriented logs and is consistent with `media.swcodec` / `c2.goldfish` soft-decoder behavior. User real-device smoke on 2026-06-09 did not reproduce it. Reports should track it as an emulator risk unless real-device evidence appears.
