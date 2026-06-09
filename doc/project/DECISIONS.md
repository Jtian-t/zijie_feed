# Architecture Decisions

## ADR-001: Media3 as the Playback Core

Status: Accepted

The new implementation uses AndroidX Media3 / ExoPlayer for playback, HLS, audio, seek, ABR, buffering and decoder lifecycle. This changes the original self-built-player constraint, but matches the current goal: a usable, reliable short-video app.

详见 [SELF_BUILT_TO_MEDIA3_MIGRATION.md](SELF_BUILT_TO_MEDIA3_MIGRATION.md) — 自研版经验传承与迁移分析。

## ADR-002: Single Active Player

Status: Accepted

Only the visible feed item owns a real `ExoPlayer`. Adjacent pages are preloaded through cache warming, not through additional active audio/video renderers. This reduces double-audio risk, codec pressure and lifecycle complexity.

## ADR-003: Trusted Catalog Discovery Instead of Web Crawling

Status: Accepted

Automatic resource discovery means trusted JSON catalogs plus URL probes. The app rejects local/private-network URLs and does not scrape YouTube, TikTok, social feeds, IPTV lists or arbitrary HTML pages.

## ADR-004: URL-Based Cache Identity

Status: Accepted

Cache and preload keys use normalized URL identity, not feed item id. Feed ids can repeat the same resource across 10,000 identities without wasting disk cache or causing duplicate network work.

## ADR-005: Dynamic Buffer Strategy by Video Duration

Status: Accepted

Buffer parameters are selected dynamically based on video duration. Short videos (<5min) use aggressive parameters (8s min / 90s max / 5s rebuffer recovery). Long videos (≥5min) use conservative parameters (12s min / 300s max / 10s rebuffer recovery). This prevents mid-playback buffer exhaustion on 10+ minute videos while keeping short-video memory usage reasonable. The ExoPlayer is recreated when the duration category changes between videos.

## ADR-006: Track Selection Lock During Speed Playback

Status: Accepted

When playback speed > 1x (long-press 2x), the `DefaultTrackSelector` is locked to the current video resolution via `setMaxVideoSize(currentWidth, currentHeight)`. This prevents HLS adaptive bitrate variant switches, which trigger codec reconfiguration that the emulator's `c2.goldfish.h264.decoder` cannot handle (reports `config failed => CORRUPTED`). Track selection is restored to `setMaxVideoSizeSd()` when speed returns to 1x.

## ADR-007: Current Video Tail Warming Beyond ExoPlayer Buffer Window

Status: Accepted

`warmCurrentVideo()` preheats segments of the currently-playing long video (≥5min) that lie beyond ExoPlayer's buffer window (300s). It skips the first 300s of segments to avoid concurrent cache writes with ExoPlayer's own downloads, which would cause TS byte-stream corruption (`PesReader: Unexpected start code prefix`). Uses an independent coroutine Job so feed preloading cancellation does not affect current-video warming.
