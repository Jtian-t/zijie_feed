# Nova MiniFeed 架构文档

## 1. 整体分层

```text
┌──────────────────────────────────────────┐
│  UI Layer (feed/)                         │
│  VideoFeedAdapter, VideoPageView          │
├──────────────────────────────────────────┤
│  Coordination (playback/)                  │
│  PlayerSlotCoordinator                     │
├──────────────────┬───────────────────────┤
│  Playback        │  Preload              │
│  Media3MiniPlayer│  Media3PreloadCtrl    │
├──────────────────┴───────────────────────┤
│  Media Layer (media/)                     │
│  Media3CacheManager, Media3SourceFactory  │
│  CacheKeyNormalizer                       │
├──────────────────────────────────────────┤
│  Data Layer (data/ + discovery/)          │
│  CatalogRepository, ResourceDiscovery    │
│  FeedResourceSelector, LocalSocialStore   │
├──────────────────────────────────────────┤
│  Infrastructure (metrics/, util/)         │
│  MetricsReporter, ViewExtensions          │
└──────────────────────────────────────────┘
```

## 2. 启动流程

```
MainActivity.onCreate()
  → CatalogRepository.loadBootstrap()
  → ResourceDiscoveryService.discover()
      ├── dedupeByPlayableIdentity()   // URL 去重
      ├── selectOnePerContent()        // 按内容家族选代表 (HLS 优先)
      └── probe() × N                  // 并发探针验证
  → CatalogRepository.buildFeed(resources, 10_000)
      └── generateRounds()             // 第1轮顺序, 后续轮随机打乱
  → PlayerSlotCoordinator(feedItems)
  → VideoFeedAdapter + RecyclerView
```

## 3. 播放核心

### 3.1 Media3MiniPlayer

单例 ExoPlayer, 页面切换时复用。

```
prepare(resource, playerView, startPos, playWhenReady, speed)
  → ensurePlayer()                    // 懒创建 ExoPlayer
  → exoPlayer.stop()                  // 停止旧 item, 释放 audio session
  → preCacheMp4Tail() [MP4 only]     // 异步预热 MOOV atom 到 SimpleCache
  → setMediaItem() + set speed       // 先设 speed, 再 prepare (避免重配)
  → exoPlayer.prepare()
  → startProgressTicker()            // 250ms 定时更新 position/buffer
```

关键设计决策:
- `playbackParameters` 在 `prepare()` **之前**设置, 避免音频解码器重配产生滋滋声
- `stop()` 确保旧 audio session 完全释放, 防止跨视频音频污染
- MP4 大文件(>5MB)播放前通过 `CacheDataSource` 拉尾部 512KB 到本地缓存

### 3.2 Buffer 配置

动态策略——按视频时长选择参数：

| 参数 | 短视频 (<5min) | 长视频 (≥5min) | 说明 |
|------|---------------|----------------|------|
| MIN_BUFFER_MS | 8,000 | 12,000 | rebuffer 后最低保留量 |
| MAX_BUFFER_MS | 90,000 | **300,000** | 最大前瞻缓冲 |
| BUFFER_FOR_PLAYBACK_MS | 3,000 | 3,000 | 首帧前需要攒的量 |
| BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS | 5,000 | **10,000** | rebuffer 后恢复播放需要的量 |

长视频使用更大的前瞻窗口（300s），避免播放到中后段时 buffer 耗尽。切换视频时如果时长类别变化，重建 ExoPlayer 以应用新的 LoadControl。

### 3.3 PlayerSlotCoordinator

管理 active player 与 RecyclerView 页面的绑定。

```
selectPage(index, reason)
  → attachedPages[index]?.playerView
  → player.prepare(resource, playerView, ...)
  → preloader.onActiveItemChanged(index)

attachPage(handle)    // RecyclerView onViewAttachedToWindow
detachPage(index)     // RecyclerView onViewDetachedFromWindow

onBackgrounded()      // snapshot + release player
onForegrounded()      // restore from snapshot
```

### 3.4 Seek 策略 (SeekStrategy)

```
用户拖拽 SeekBar → seekTo(targetMs)
  → SeekStrategy.decide(targetMs, durationMs, fastSeekableStartMs, fastSeekableEndMs)
      ├── 在 fastSeekable 窗口内 → PRELOADED_SYNC
      └── 在 fastSeekable 窗口外 → NETWORK_JUMP
  → exoPlayer.stop()              // 完全释放 codec (不是 flush)
  → exoPlayer.setMediaItem(item, targetMs)
  → exoPlayer.prepare()           // 重建 codec 实例
  → exoPlayer.playWhenReady = wasPlaying
```

**为什么不用 `seekTo()`?** 模拟器 `c2.goldfish.h264.decoder` 在 codec flush 后进入损坏状态，输出雪花/冻结帧。`seekTo()` 只做 flush；`stop()`+`prepare()` 彻底销毁并重建 codec 实例，确保干净的解码状态。

FastSeekable 窗口计算 (FastSeekableWindowStrategy):
```
visibleEnd = min(bufferedPosition - safetyMargin, duration)
safetyMargin: HLS=3s, MP4=1.5s
```

## 4. 预加载系统

### 4.1 Media3PreloadController

页面切换时对后续视频 + 当前长视频进行缓存预热。

```
selectPage(index)
  → player.prepare(currentResource)
  → preloader.onActiveItemChanged(index, feedItems)   // Feed 后续视频预热
      → cancel 旧 feed 预热任务
      → for i in 1..3:
          ├── near (i=0): 3MB 预热
          └── far  (i>0): 1MB 预热
  → preloader.warmCurrentVideo(currentResource)        // 当前长视频尾部预热
      → cancel 旧 currentVideoJob (独立 Job, 与 feed 预热不互相取消)
      → if duration ≥ 5min:
          ├── HLS → warmHls(resource, 50MB, skipInitialDurationMs=300s)
          │       跳过前 300s segment (ExoPlayer 缓冲窗口已覆盖)
          │       从窗口外开始预热 → 避免缓存写竞态
          └── MP4 → warmSingleResource(resource, 0, 50MB)
```

### 4.2 HLS 预热细节

- 解析 `HlsMultivariantPlaylist` → 选最低码率 variant
- 检测独立 audio rendition → 额外预热音频 segment
- 加密流: 预热 `EXT-X-KEY` URI
- 去重: `seen` set 用 `key@offset:length` 做 segment 级去重
- 取消: `ensureActive()` 检查协程状态

## 5. 缓存架构

### 5.1 三级缓存

| 层 | 实现 | 淘汰策略 |
|------|------|----------|
| 内存 | ExoPlayer runtime buffer (短视频 8s/90s, 长视频 12s/300s) | 滑动窗口 |
| 磁盘 | SimpleCache + CacheDataSource | LRU, 512MB 上限 |
| 网络 | OkHttpDataSource (8s connect / 30s read / 60s call + retry) | N/A |

### 5.2 缓存键规范化 (CacheKeyNormalizer)

```
https://example.com/video.mp4?token=abc&quality=720p&expires=123
→ https://example.com/video.mp4?quality=720p
```

剥离 `token`, `signature`, `expires`, `x-amz-*` 等易变参数, 按字母序排列剩余参数。

### 5.3 CacheDataSource 管线

```
Media3 请求 → CacheDataSource
  ├── 命中 → 返回缓存数据
  └── 未命中 → Upstream DataSource (OkHttp) → 写入 SimpleCache → 返回
```

## 6. 资源发现

### 6.1 ResourceDiscoveryService

```
discover()
  → bootstrap + remote catalogs
  → dedupeByPlayableIdentity()   // URL 级去重
  → selectOnePerContent()        // 内容家族级去重
  → probe() × N                  // 并发验证
  → 排序: verified 优先, STABLE 优先
```

### 6.2 selectOnePerContent 选择策略

每组同内容家族中选一个代表:

| 优先级 | 规则 |
|--------|------|
| 1 | HLS > MP4 (自适应) |
| 2 | verified > unverified |
| 3 | STABLE > EXPERIMENTAL |
| 4 | 路径深度浅 (master playlist) |
| 5 | URL 含 master/stream/variant (master 标记) |
| 6 | URL 短 (同深度时) |

### 6.3 ResourceProbe

- MP4: Range `bytes=0-65535` + 检查 `ftyp` atom → 大文件额外验证 tail Range
- HLS: GET playlist + 检查 `#EXTM3U` + `#EXT-X-STREAM-INF|#EXTINF`
- 安全: 拒绝私有/本地网络 URL (防 SSRF)

## 7. Feed 生成

### 7.1 FeedResourceSelector

按家族轮询排列, 确保同家族视频最大间隔:

```text
Input:  A1 A2 A3 B1 B2 C1
Output: A1 B1 C1 A2 B2 A3
        间隔≥2     间隔≥2
```

### 7.2 buildFeed 轮次随机

```
第 1 轮 (0-6):   FeedResourceSelector.ordered() — 精心排列
第 2 轮 (7-13):  shuffle(Random(1)) — 随机, 修复相邻同家族
第 3 轮 (14-20): shuffle(Random(2)) — 再次随机
...
第 N 轮:         不同排列, 10,000 条无限滚动
```

## 8. 生命周期

```
onPause → PlayerSlotCoordinator.onBackgrounded()
  → player.snapshot()   // 保存 index, position, playWhenReady, speed
  → player.release()    // 释放 ExoPlayer, codec, audio
  → preloader.cancel()

onResume → PlayerSlotCoordinator.onForegrounded()
  → snapshot → selectPage(index, "foreground-restore")
  → 恢复 position + play intent
```

## 9. 错误恢复

- **Fatal decoder 错误**: `onFatalPlaybackError` → `skipToNext()` 自动跳转
- **Codec 错误**: `AnalyticsListener.onVideoCodecError` 记录 + `DefaultRenderersFactory` SW fallback
- **Codec reconfig 防护** (长按倍速): `lockCurrentTrack()` 锁定当前分辨率, 防止 HLS variant 切换触发 codec reconfiguration 崩溃
- **网络错误**: `CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR` + 自动重试
- **缓存写竞态防护**: `warmCurrentVideo` 跳过 ExoPlayer 缓冲窗口内的 segment, 避免与播放器并发写同一 cache entry
- **Seek codec 重建**: `seekTo()` 用 `stop()+prepare()` 代替 `seekTo()` (flush), 彻底销毁重建 codec 实例, 避免模拟器 flush 后花屏冻结
- **PesReader warning**: Media3 TsExtractor 偶发字节失步后自动重同步, 无害日志噪音, 不影响播放

## 10. 指标

MetricsReporter 双写:
- **Logcat**: tag `MiniFeedPlayback` / `MiniFeedPreload` / `MiniFeedDiscovery`
- **JSONL 文件**: `filesDir/metrics/session-*.jsonl`

关键事件: `prepare`, `first_ready`, `buffering_end`, `error`, `codec_error`, `audio_underrun`, `dropped_frames`, `moov_cached`, `page_selected`, `seek`, `seek_reset`
