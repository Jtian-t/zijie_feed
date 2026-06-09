# Nova MiniFeed 当前架构文档

更新时间：2026-06-09

## 1. 范围说明

当前项目采用 AndroidX Media3 / ExoPlayer 作为播放核心。它是一条产品化成熟播放器路线，不是原始题面要求的自研 `MediaCodec + SurfaceView/TextureView + AudioTrack + 本地代理` 路线。

真机 smoke 已确认：模拟器上曾出现的第二个视频雪花/画面丢失但声音继续问题，在真机上未复现。该问题保留为模拟器软解码器风险。

## 2. 整体分层

```text
UI Layer
  MainActivity
  VideoFeedAdapter / VideoPageView
    -> PlayerView, controls, like/comment UI

Coordination Layer
  PlayerSlotCoordinator
    -> one active Media3MiniPlayer
    -> Media3PreloadController
    -> lifecycle snapshot/restore

Playback Layer
  Media3MiniPlayer
    -> ExoPlayer
    -> Player.Listener + AnalyticsListener
    -> seek/speed/buffer/state mapping

Media Layer
  Media3SourceFactory
  Media3CacheManager
  CacheKeyNormalizer
  AdvancedCachePolicy / MemoryTierCache

Data and Discovery
  CatalogRepository
  ResourceDiscoveryService
  ResourceProbe
  FeedResourceSelector
  LocalSocialStore

Metrics
  MetricsReporter
    -> Logcat tags
    -> filesDir/metrics/session-*.jsonl
```

## 3. 启动流程

```text
MainActivity.onCreate()
  -> MetricsReporter.init()
  -> Media3CacheManager()
  -> CatalogRepository.loadBootstrap()
  -> ResourceDiscoveryService.discover()
      -> trusted bootstrap + optional remote HTTPS catalogs
      -> URL/content-family dedupe
      -> HLS/MP4 probe
      -> private/local network URL rejection
  -> CatalogRepository.buildFeed(resources, 10_000)
  -> PlayerSlotCoordinator(...)
  -> VideoFeedAdapter + RecyclerView
  -> selectPage(0, "initial")
```

## 4. Feed 与 active player

RecyclerView 配置：

- `LinearLayoutManager` vertical
- `PagerSnapHelper`
- `itemAnimator = null`
- `setHasFixedSize(true)`
- `setItemViewCacheSize(5)`
- stable IDs in `VideoFeedAdapter`

播放器策略：

- 全局只有一个 active `ExoPlayer`。
- 相邻页面只持有 UI，不创建 warm player。
- 页面切换时，`PlayerSlotCoordinator.selectPage()` 调用 `Media3MiniPlayer.prepare()`，把同一个 player 绑定到新的 `PlayerView`。

## 5. 播放流程

当前 `Media3MiniPlayer.prepare()` 顺序：

```text
ensurePlayer()
reset playback state
detach old PlayerView
bind new PlayerView
exoPlayer.stop()
if MP4: preCacheMp4Tail(resource)
setMediaItem(mediaItem, startPositionMs)
set playWhenReady
set PlaybackParameters(speed, pitch = 1f)
prepare()
start progress ticker
log prepare
```

注意：`preCacheMp4Tail()` 当前在 `prepare()` 中同步执行。它能改善大 MP4 moov 在尾部时的启动稳定性，但在慢 CDN 上可能推迟真正的 `setMediaItem/prepare`，后续可考虑前移到预加载阶段或改为异步。

## 6. Buffer 参数

当前代码使用固定 LoadControl 参数：

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

这不是动态长短视频 buffer 策略。历史调试中曾尝试更激进的长视频 300s 前瞻窗口，但当前源码未启用。

## 7. Seek 策略

Seek 分两类：

- 如果目标在 fast-seekable window 内，直接使用 `exoPlayer.seekTo()`。
- 如果是 HLS 且目标不在预加载窗口内，执行 `rebuildForSeek()`：`stop()`、`setMediaItem(..., position)`、恢复 `playWhenReady`/speed、`prepare()`。

这比“所有 seek 都 stop+prepare”更保守。模拟器上 `c2.goldfish` 软解码器可能在 flush 或 reconfigure 后出现雪花；真机 smoke 未复现该问题。

## 8. 预加载

`Media3PreloadController` 有两类任务，均在**当前视频播放期间**并行执行：

| 任务 | 触发时机 | 预热对象 | 预算 |
|---|---|---|---:|
| `NEXT_ITEM` | 选中页面后立即启动（与 `player.prepare()` 并行，不等待首帧） | 后续 3 个视频的 HLS segment / MP4 头部 | +1: 8MB, +2/+3: 3MB |
| `ACTIVE_AHEAD` | 播放进度每 250ms 更新一次 | **当前视频**播放点前方 45s 的 segment | 4MB |

即：看视频 N 时，已经在下载视频 N+1/N+2/N+3 的数据到 `SimpleCache`；同时也在预热视频 N 自己前方未播放到的 segment。用户滑动到 N+1 时，数据已在本地磁盘缓存中。

**竞态保护：**
- `segmentOverlapsActiveBuffer()`：预热器每 250ms 获取播放器当前缓冲窗口 `[positionMs, bufferedPositionMs]`，跳过落入该窗口的 segment——播放器自己正在下载的 segment，预热器不碰
- NEXT_ITEM 预热的是**不同视频 URL**，与当前视频的 segment 文件不重叠，不会触发 `SimpleCache` 内部锁竞争
- 预热 `DataSpec` 携带 `FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED`，TCP 拥塞控制自然偏向实时消费的播放器

**已知局限：**
- 弱网（<600Kbps）下预热和播放共享带宽，可能拖慢当前视频首帧。后续可在 `WeakNetworkPolicy` 判为 POOR 时暂停 `NEXT_ITEM` 预热，仅保留 `ACTIVE_AHEAD`

## 9. 缓存架构

| 层级 | 实现 | 说明 |
|---|---|---|
| L1 内存 | `MemoryTierCache` | 小资源缓存，24MB 上限，access-order LRU |
| L2 磁盘 | Media3 `SimpleCache` | 512MB LRU |
| L3 网络 | OkHttp + Media3 `DefaultDataSource` | 15s connect / 30s read / 60s call + retry |

缓存 key 使用 `CacheKeyNormalizer.normalize()`，基于 URL 身份而不是 feed item id。这样 10,000 条 Feed identity 可共享同一真实资源缓存。

## 10. 弱网策略

弱网降级由两部分组成：

- Media3 自带 HLS adaptive track selection。
- 项目自定义 `WeakNetworkPolicy` 根据 `onBandwidthEstimate`、rebuffer 次数和 decoding stall 判定 quality，并设置：
  - poor: force lowest bitrate, max height 360p
  - moderate: max height 480p
  - good: max height 720p

当前代码没有启用历史尝试过的 `lockCurrentTrack()` 长按倍速锁分辨率方案。

## 11. 生命周期

```text
onPause
  -> PlayerSlotCoordinator.onBackgrounded()
      -> player.snapshot(activeIndex)
      -> player.release()
      -> preloader.cancel()

onResume
  -> PlayerSlotCoordinator.onForegrounded()
      -> selectPage(snapshot.index, "foreground-restore")
```

快照包含：

- active index
- resource id
- positionMs
- playWhenReady
- speed

## 12. Metrics

Logcat tag：

- `MiniFeedPlayback`
- `MiniFeedPreload`
- `MiniFeedDiscovery`

JSONL 输出：

- `filesDir/metrics/session-*.jsonl`

关键事件包括：

- `prepare`
- `first_ready`
- `rebuffer_start`
- `rebuffer_end`
- `decoding_stall`
- `dropped_frames`
- `codec_error`
- `load_error`
- `video_self_heal`
- `network_quality`
- `page_selected`
- `background_release`
- `foreground_restore`

## 13. 验收状态

代码路径不等于验收完成。当前仍需补：

- A1 首帧 < 800ms 的真机统计；
- A7 cache hit rate、heap 峰值和磁盘 LRU 数据；
- A8 边下边播和 seek 的 cache span 日志；
- A9 Perfetto/Systrace 与 200 次滑动 0 crash；
- A10 弱网 selected track/bitrate/height 证据；
- A11 后台释放与前台恢复耗时日志。
