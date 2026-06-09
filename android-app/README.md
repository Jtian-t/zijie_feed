# Nova MiniFeed

Nova MiniFeed is an Android short-video feed built around AndroidX Media3 / ExoPlayer. It keeps the product-facing MiniFeed requirements: full-screen vertical feed, MP4/HLS playback, local social state, cache-backed playback, preloading, lifecycle restore, weak-network policy, and evidence-oriented logging.

Important scope note: the original assignment required a self-built `MediaCodec + SurfaceView/TextureView + AudioTrack + local proxy` playback core and banned ExoPlayer/IjkPlayer. This repository has intentionally moved to a Media3 product route. That improves playback stability, but it does not satisfy the original self-built playback-core constraint.

## Run

```powershell
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
```

Open `android-app` in Android Studio, or install the generated debug APK on a device.

## Current Capabilities

- Full-screen vertical video feed with 10,000 generated feed identities.
- MP4 progressive and HLS playback through Media3.
- One active `ExoPlayer`; non-active pages remain lightweight UI.
- Tap to play/pause, seek bar, and long press for 2x speed.
- Local like/comment state.
- Trusted bootstrap catalog, optional HTTPS remote catalogs, URL probing, private-network URL rejection, normalized URL dedupe.
- `SimpleCache + CacheDataSource` disk cache with LRU eviction.
- L1 memory cache for small resources plus OkHttp/Media3 network upstream.
- Next-item and active-ahead preload paths through Media3 `DataSource`.
- Background snapshot + player release, foreground restore.
- Logcat and JSONL metrics for playback, preload, and discovery.

## Requirement Review

| Item | Status | Notes |
|---|---|---|
| A1 vertical infinite feed | Implemented, needs metric evidence | RecyclerView + PagerSnapHelper + 10,000 identities; first-frame < 800ms still needs device statistics. |
| A2 play/pause/progress/speed | Implemented | Tap toggle, SeekBar, long-press 2x. |
| A3 decode/render | Product route implemented, original constraint not met | Uses Media3/ExoPlayer + PlayerView, not a self-built MediaCodec core. |
| A4 like/comment UI | Implemented | Local state only. |
| A5 mock video data | Partially met | Trusted catalog/probe pipeline exists, but built-in catalog does not contain 100+ playable URLs after dedupe. |
| A6 intelligent preload | Implemented, needs device evidence | Next 3 resources and active-ahead cache warming. |
| A7 three-tier cache | Implemented, needs measurements | Memory tier + SimpleCache LRU + network upstream; hit rate and heap peak still need reports. |
| A8 edge playback | Product route implemented, original proxy constraint not met | Media3 progressive/HLS + CacheDataSource; no self-built local proxy. |
| A9 10K smooth scroll | Code path implemented, evidence missing | Needs Perfetto/Systrace and 200-swipe stability evidence. |
| A10 weak-network downgrade | Strategy implemented, evidence missing | Bandwidth estimate + WeakNetworkPolicy; needs throttled-network proof. |
| A11 background release/restore | Implemented, needs device logs | Snapshot/release/restore code path exists; restore latency evidence still needed. |

## Device Status

On 2026-06-09, real-device smoke playback did not reproduce the emulator-only issue where the second video showed snow/visual loss while audio continued. The emulator symptom is tracked as a `media.swcodec` / `c2.goldfish` soft-decoder risk, not as a confirmed real-device product blocker.

## Evidence Still Needed

- A1 first-frame statistics from `first_ready` metrics.
- A7 repeated-view cache hit rate, disk cache behavior, and heap peak under 200 MB.
- A8 MP4/HLS edge-playback logs for cache span and seek behavior.
- A9 Perfetto/Systrace or equivalent frame evidence: 95% frames >= 55fps, 200 swipes with 0 crash.
- A10 weak-network selected-track/height/bitrate evidence.
- A11 background/foreground resource-release and restore-latency logs.

See `docs/IMPLEMENTATION_REPORT.md` and `doc/implementation/IMPLEMENTATION_REPORT.md` for the current review report.
