# Architecture Decisions

## ADR-001: Media3 as the Playback Core

Status: Accepted

The new implementation uses AndroidX Media3 / ExoPlayer for playback, HLS, audio, seek, ABR, buffering and decoder lifecycle. This changes the original self-built-player constraint, but matches the current goal: a usable, reliable short-video app.

## ADR-002: Single Active Player

Status: Accepted

Only the visible feed item owns a real `ExoPlayer`. Adjacent pages are preloaded through cache warming, not through additional active audio/video renderers. This reduces double-audio risk, codec pressure and lifecycle complexity.

## ADR-003: Trusted Catalog Discovery Instead of Web Crawling

Status: Accepted

Automatic resource discovery means trusted JSON catalogs plus URL probes. The app rejects local/private-network URLs and does not scrape YouTube, TikTok, social feeds, IPTV lists or arbitrary HTML pages.

## ADR-004: URL-Based Cache Identity

Status: Accepted

Cache and preload keys use normalized URL identity, not feed item id. Feed ids can repeat the same resource across 10,000 identities without wasting disk cache or causing duplicate network work.
