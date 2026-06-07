# Nova MiniFeed

Nova MiniFeed is a fresh Android short-video feed implementation built around AndroidX Media3 / ExoPlayer.

It intentionally does not reuse the old self-built `MediaCodec + AudioTrack + HLS reader + local proxy` playback path. The app keeps the valuable product requirements instead: full-screen vertical feed, local social state, Media3 playback for MP4/HLS, cache-backed edge playback, active-only player ownership, preloading, lifecycle restore, and evidence-oriented logging.

## Run

```powershell
gradle :app:assembleDebug
```

Open `android-app` in Android Studio, or install the generated debug APK on a device/emulator.

## Current Capabilities

- Full-screen vertical video feed with 10,000 generated feed identities.
- MP4 progressive and HLS playback via Media3.
- Single active `ExoPlayer`; non-active pages are lightweight UI.
- Tap to play/pause, seek bar, long press for 2x speed.
- Local like/comment state.
- `SimpleCache + CacheDataSource` disk cache with LRU eviction.
- Neighbor resource preloading through Media3 `DataSource`.
- Runtime resource discovery from trusted catalogs and lightweight URL probing.
- Background release and foreground restore snapshot.

## Resource Discovery

The app does not crawl arbitrary websites. It reads a trusted bootstrap catalog, optional HTTPS remote catalogs, probes each URL, rejects unsafe/private-network targets, and deduplicates resources by normalized URL/content family.

Production usage should point `REMOTE_CATALOG_URLS` at your own HTTPS JSON catalog or CDN-hosted assets with clear license/provenance.

## Evidence Status

The code paths for A6-A8/A10/A11 are implemented, but device acceptance is still required:

- A9 needs Perfetto/Systrace evidence.
- A10 needs weak-network simulation evidence.
- A11 needs real background/foreground resource release logs.
- A7 cache hit rate needs repeated-view measurements.
