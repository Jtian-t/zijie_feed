# 成熟播放器重构交接文档

> 目标：把当前自研短视频 Feed 项目的需求、成熟设计方案、已遇到的困难和解决思路沉淀下来。后续如果允许使用成熟播放器，可基于这份文档用 AndroidX Media3/ExoPlayer 重新实现项目，而不是继续维护自研 `MediaExtractor + MediaCodec + AudioTrack` 播放管线。

## 使用方式

后续新线程或新实现可以直接引用本文件：

```text
请阅读 docs/mature-player-reimplementation-guide.md，
按其中的 Media3 成熟播放器方案重新实现 MiniFeed 项目，
保留 Feed UI、预加载、缓存、弱网降级、生命周期恢复和验收证据要求。
```

如果要做成 Codex skill，可以把本文件拆为：

- `SKILL.md`：保留“目标、推荐架构、实施流程、验收标准”。
- `references/current-project-lessons.md`：保留当前项目踩坑和排查经验。
- `references/media3-implementation-plan.md`：保留 Media3 实现细节。

## 前提说明

当前项目原题要求是“禁用 ExoPlayer/IjkPlayer/AndroidVideoCache 等成熟播放器，必须自研播放内核”。因此当前代码大量使用：

- `MediaExtractor`
- `MediaCodec`
- `TextureView` / `Surface`
- `AudioTrack`
- OkHttp Range
- 自研 HLS playlist/segment 管线
- 自研本地代理和缓存

如果后续改用成熟播放器，这会变成一个新的实现路线：**不再满足原题“禁用成熟播放器”的约束，但更适合产品化稳定播放、HLS 兼容性和性能验收。**

推荐成熟播放器方案：

- 首选：AndroidX Media3 ExoPlayer。
- 不建议继续使用旧 ExoPlayer2 包名。
- 不建议优先使用 IjkPlayer，除非目标是特殊直播/软解场景。
- 不建议把 Android `MediaPlayer` 当主方案，它的可控性、HLS/缓存/ABR/调试能力不如 Media3。

官方参考资料：

- Media3 ExoPlayer 总览：https://developer.android.com/media/media3/exoplayer
- Media3 HLS 指南：https://developer.android.com/media/media3/exoplayer/hls
- Media3 Network stacks：https://developer.android.com/media/media3/exoplayer/network-stacks
- Media3 downloading / caching：https://developer.android.com/media/media3/exoplayer/downloading-media
- `LoadControl` API：https://developer.android.com/reference/androidx/media3/exoplayer/LoadControl

资料校验日期：2026-06-07。实际落地前应检查最新 Media3 稳定版本。

## 项目目标复述

实现一个类似抖音的上下滑短视频 Feed：

- 单页全屏视频。
- 支持 MP4 和 HLS。
- 支持播放、暂停、进度条拖拽、长按 2 倍速。
- 支持点赞、评论等本地 UI 状态。
- 支持 100+ 视频资源，生成 1 万条 Feed 身份。
- 支持当前视频播放和上下滑切换。
- 支持缓存、预加载、弱网降级、生命周期释放恢复。
- 提供可验证的性能和稳定性报告。

## 原项目验收要求

### 基础功能

| 编号 | 要求 | 说明 |
|---|---|---|
| A1 | 上下滑无限视频流 | 单页全屏，滑动顺滑，首帧目标 `< 800ms` |
| A2 | 播放/暂停/进度条/倍速 | 点击暂停，长按 2 倍速，拖拽 seek |
| A3 | 视频解码和渲染 | 原题要求自研 `MediaCodec + SurfaceView/TextureView`；新路线改为 Media3 |
| A4 | 点赞/评论 UI | 本地状态即可 |
| A5 | 视频列表数据 | mock JSON，包含大量 MP4/HLS URL |

### 进阶功能

| 编号 | 要求 | 原项目描述 | 成熟播放器路线解释 |
|---|---|---|---|
| A6 | 智能预加载 | 自定义 N 个视频预加载策略 | 保留自定义策略，但底层交给 Media3 preload/cache |
| A7 | 三级缓存 | 内存 + 磁盘 + 网络，LRU，断点续传 | 使用 Media3 `SimpleCache`/`CacheDataSource` + 播放器内存 buffer + 网络 DataSource |
| A8 | 边下边播 | HTTP Range + 本地代理 | Media3 对 MP4/HLS 天然边下边播；如严格要求代理，可保留薄代理做兼容/诊断 |
| A9 | 1 万条流畅滚动 | Perfetto/Systrace 证明 95% 帧 >= 55fps | 使用单 active player + 轻量 holder 绑定，提交 Perfetto 报告 |
| A10 | 弱网降级 | 检测带宽自动切换清晰度 | 使用 Media3 自适应 track selection 和带宽估计 |
| A11 | 后台释放恢复 | `onPause` 释放 Codec，`onResume` 快速恢复 | 使用 player release/restore，保存 item、position、play intent |

## 当前项目已实现和可复用部分

建议保留：

- `CatalogRepository`、`VideoItem`、mock catalog 结构。
- 生成 1 万条 Feed 的逻辑。
- Feed UI 的基本布局、点赞/评论本地状态。
- `PlayerSlotCoordinator` 的“只让 active item 真正播放”的思想。
- `PreloadScheduler` 的角色模型：`ACTIVE_STARTUP`、`ACTIVE_AHEAD`、`SEEK_TARGET`、`NEXT_PRELOAD`。
- `BandwidthEstimator` 的采样和弱网决策思想。
- `Metrics` 事件体系和报告目录。
- `docs/` 中已有的 A6/A7/A8/A9/A10/A11 验收文档和报告模板。
- 对重复 URL 的资源级去重策略：所有资源先按 URL/playlist 去重，未用完不同资源前不要重复同一资源。

建议替换或删除：

- `MediaCodecMiniPlayer`
- `AudioSink`
- `Pcm16AudioProcessor`
- `ExtractorFileSampleSource`
- `HlsPlaylistSampleSource`
- 自研 `HlsSegmentReader` / `HlsSegmentBufferManager` / `HlsPresentationResolver` 的播放职责
- `SimpleLocalProxyServer` 作为主播放路径

这些组件可以保留为“自研路线历史参考”，但不应继续作为成熟播放器路线的核心。

## 当前遇到的主要困难

### 1. HLS 首轮播放慢

自研管线需要解析 playlist、选择 variant、下载 segment、打开 extractor、配置 codec。公共 HLS 资源还存在 TS/fMP4、音视频分离、时间戳、不稳定 CDN 等差异。

表现：

- HLS 加载停在 `Loading 0:00 / 0:30`。
- 每段 `MediaExtractor` 打开慢。
- 首帧不稳定，常超过 800ms。
- seek 后黑屏或只有进度变化。

成熟播放器解决思路：

- 直接使用 `HlsMediaSource`。
- 让 Media3 处理 playlist、segment、timestamp、buffer、extractor、ABR。
- 自定义层只负责 Feed 策略、资源选择、UI 状态和指标。

### 2. 音频滋滋声/电音

自研 `AudioTrack` 输出需要自己处理：

- PCM 格式转换。
- speed resample。
- `AudioTrack.write` 阻塞。
- seek 后音频 clock re-anchor。
- release/flush 与新 session 交错。
- 旧 session buffer 污染新 session。
- 时间戳跳变。

这类问题很容易表现为“滋滋声”“电流声”“爆音”“声音缺失”。

成熟播放器解决思路：

- 使用 Media3 默认 audio renderer。
- 倍速用 `PlaybackParameters`，不要自写 PCM 重采样。
- seek、flush、renderer lifecycle 交给 Media3。
- 只监听错误和音频 session 事件，做 UI 和日志诊断。

### 3. seek 状态复杂

自研 seek 需要确保：

1. 旧 generation 丢弃。
2. video decoder 先出目标帧。
3. audio clock 之后恢复。
4. UI 区分 seeking、buffering、playing。

否则会出现：

- 拖拽后画面卡在旧帧。
- 音频从新位置播放但视频不动。
- Play UI 闪烁。
- 进度条和真实播放不同步。

成熟播放器解决思路：

- 使用 `player.seekTo(positionMs)`。
- 监听 `Player.Listener` 中的 `onPlaybackStateChanged`、`onIsPlayingChanged`、`onPositionDiscontinuity`。
- UI 不直接猜测 decoder 状态，而是基于 player state 和自定义 seek intent。

### 4. 本地代理和 Range 播放不稳定

自研代理容易踩到：

- Range header 不完整。
- content length / content range 错误。
- cache partial entry 不健康。
- blocking watermark 策略导致首帧等待过长。
- `MediaExtractor` 读取正在追加的文件可能提前 EOF。

成熟播放器解决思路：

- MP4 progressive 直接用 Media3 ProgressiveMediaSource。
- HLS 直接用 HlsMediaSource。
- 磁盘缓存使用 `SimpleCache` + `CacheDataSource.Factory`。
- 不再让 extractor 读取正在追加的普通文件。

### 5. 资源重复导致切换竞态

当前 catalog 中存在多个 item 指向相同或相似 URL。用户感受到“前后滑动像同一个视频”，并怀疑预加载相同资源导致音频错位。

判断：

- 重复预加载同 URL 不会直接把音频混在一起。
- 但它会抢网络、抢 cache、制造并发任务，放大切换竞态。
- 自研音频输出如果没有 session 隔离，就可能表现为滋滋声。

成熟播放器解决思路：

- Feed 生成时保证不同资源未用完前不重复。
- 预加载和缓存 key 必须基于 normalized URL / playlist identity，而不是 item id。
- active player 切换时直接 detach/release 或 stop old player，避免旧输出继续写。

### 6. 系统日志噪声干扰判断

用户多次看到：

- GMS Binder 错误。
- SatelliteController 日志。
- Wi-Fi / NetworkStack 日志。
- `AGTM parsing failed`。
- `BestClock No network time available`。

这些大多不是 app 播放器 bug。真正需要关注的是 app 包名下的：

- `MiniFeedPlayback`
- `MiniFeedBuffering`
- `NuCachedSource2`
- `MediaCodec`
- `AudioTrack`
- `PlayerSlotCoordinator`
- `ExoPlayer` / `Media3` 相关日志
- `AndroidRuntime` / `FATAL EXCEPTION`

后续成熟播放器路线也必须保留日志过滤规则，避免被系统噪声带偏。

## 成熟播放器推荐架构

```text
Feed UI
  -> RecyclerView / ViewPager2 / PagerSnapHelper
  -> VideoFeedAdapter
  -> PlayerSlotCoordinator
      -> Media3PlayerSession(active only)
      -> PreloadPolicyController
      -> LifecyclePlaybackController
      -> MetricsReporter

Playback
  -> AndroidX Media3 ExoPlayer
      -> ProgressiveMediaSource for MP4
      -> HlsMediaSource for HLS
      -> PlayerView / TextureView / SurfaceView
      -> PlaybackParameters for speed
      -> TrackSelectionParameters for quality
      -> AnalyticsListener for metrics

Cache / Network
  -> CacheDataSource.Factory
  -> SimpleCache + LRU evictor
  -> OkHttpDataSource or Cronet/HttpEngine DataSource
  -> BandwidthMeter
  -> Cache metrics wrapper

Evidence
  -> JSONL metrics
  -> Perfetto / Systrace
  -> Android Studio Profiler
  -> smoke reports
```

### Player 数量策略

推荐默认策略：

- 只保留 1 个 active `ExoPlayer` 真正播放。
- next/previous 不持有完整播放中的 player。
- next item 只做 cache/preload 或轻量 prepare，视设备性能再决定是否启用第二个 warm player。

理由：

- Feed 稳定性优先。
- 避免多个 player 同时占用 codec/surface/audio。
- 降低中端设备内存和硬件解码压力。

可选增强：

- 高端设备或验证通过后，可以启用 1 个 next warm player。
- warm player 必须静音、暂停、不绑定可见 audio output。
- 滑走时必须明确 stop/release，避免双音频。

## 模块设计

### 1. `Media3MiniPlayer`

替代当前 `MediaCodecMiniPlayer`。

职责：

- 封装 ExoPlayer。
- 接收 `PlaybackSource` 或 `VideoItem`。
- 支持 `prepare/play/pause/seek/release/setSpeed`。
- 把 Media3 state 转换成项目统一 `PlayerState`。
- 把首帧、buffering、error、position、duration 输出为项目 metrics。

核心事件：

- `Player.STATE_IDLE`
- `Player.STATE_BUFFERING`
- `Player.STATE_READY`
- `Player.STATE_ENDED`
- `onIsPlayingChanged`
- `onPlayerError`
- `onPositionDiscontinuity`
- `AnalyticsListener.onRenderedFirstFrame`
- `AnalyticsListener.onAudioUnderrun`

注意：

- 不要在 UI 层直接读取一堆 ExoPlayer 状态自行拼状态。
- 统一由 `Media3MiniPlayer` 输出项目内状态。

### 2. `Media3SourceFactory`

职责：

- 根据 URL/mime/sourceType 创建 `MediaItem`。
- MP4 使用 progressive。
- HLS 使用 HLS module。
- 统一设置 media id、tag、headers、cache key。

规则：

- `mediaId` 使用稳定业务 id。
- `customCacheKey` 或等价机制使用 normalized URL/playlist key。
- HLS 资源必须保留 playlist URL。
- 不再把 HLS segment 手工拼成 MP4。

### 3. `Media3CacheManager`

职责：

- 初始化 `SimpleCache`。
- 配置 LRU 磁盘缓存大小。
- 提供 `CacheDataSource.Factory`。
- 导出 cache hit/miss/network bytes 指标。
- 支持清理和 repeated-view 验收。

A7 映射：

- 内存：ExoPlayer runtime buffer + item metadata/resource map。
- 磁盘：`SimpleCache`。
- 网络：DataSource。
- LRU：cache evictor。
- 断点续传：由 cache span 和 DataSource 继续请求支持。

### 4. `Media3PreloadController`

保留当前 A6 策略思想，但底层不再自己开 extractor。

输入：

- active index。
- feed direction。
- swipe velocity。
- playback progress。
- source type。
- bandwidth estimate。
- cache health。
- seek target。

输出：

- active startup priority。
- active ahead。
- next 1-2 item cache warm。
- seek target priority。
- low priority repeated-view warm。

建议策略：

- 当前 item：最高优先级。
- 用户 seek：高于 next preload。
- 正常滑动：预加载下一个。
- 快速向下滑：预加载下两个。
- 方向变化：取消不在窗口内任务。
- 同 URL 去重：同一 normalized URL 在同一 generation 只预加载一次。
- 所有 HLS/MP4 不同资源未用完前不要重复。

### 5. `Media3QualityController`

职责：

- 配置默认清晰度策略。
- 使用带宽估计和 track selection 做弱网降级。
- 记录降级原因、当前 bitrate、候选 bitrate。

A10 验收重点：

- 不只写“有 BandwidthEstimator”。
- 必须在弱网模拟中证明 selected track 变化或至少选择了低 bitrate variant。
- 输出 `BandwidthDecision` 事件。

### 6. `LifecyclePlaybackController`

职责：

- `onPause` 保存播放快照。
- release 或 stop active player。
- 释放 surface/audio/codec。
- `onResume` 根据快照恢复 item、position、play intent。

快照字段：

- active item id。
- adapter index。
- URL / source type。
- positionMs。
- durationMs。
- wasPlaying。
- selected quality / degraded state。
- last error。

A11 验收重点：

- 证明进入后台后释放资源。
- 证明恢复后能回到正确 item 和 position。
- 证明恢复首帧耗时。

## Feed 和资源策略

### 资源排序

目标：

- 所有不同资源使用完之前，不重复使用同一 URL。
- 更困难、更完整、更丰富的 HLS 放前面。
- preference/reference/smoke 短资源放后面。
- MP4 和 HLS 交替出现，避免一段连续 HLS 全部失败导致用户误判 app 坏了。

建议：

```text
第 1 轮：
  rich HLS 1
  MP4 1
  rich HLS 2
  MP4 2
  rich HLS 3
  MP4 3
  ...

第 2 轮：
  stable short HLS
  MP4 fallback
  reference HLS
  MP4 fallback

第 3 轮之后：
  允许重复，但按 resource key 循环
```

### catalog 要求

每个资源建议包含：

- id。
- title。
- sourceType：MP4/HLS。
- URL。
- mimeType。
- width/height。
- durationMs。
- bitrateKbps。
- tags。
- stability：stable/experimental。
- contentFamilyKey。
- license/provenance。

### 重复 URL 规则

- Feed 展示 id 可以不同。
- 缓存/preload key 必须相同。
- 指标里同时记录 item id 和 resource key。
- 相邻两个 item 不应是同一 content family，除非正在做重复观看缓存验收。

## A6-A11 成熟播放器实现方案

### A6 智能预加载

实现：

- 保留 `PreloadScheduler`。
- 输出策略角色，不直接操作 `MediaExtractor`。
- 对 MP4/HLS 统一做资源级预热。
- 使用 Media3 cache/preload 能力或 CacheDataSource 触发预读。

验收材料：

- `docs/preload-strategy.md`。
- scheduler 单元测试。
- 重复 URL 去重测试。
- 预加载 metrics。

### A7 三级缓存

实现：

- 磁盘：`SimpleCache`。
- 网络：DataSource。
- 内存：ExoPlayer buffer + app metadata cache。
- LRU：磁盘 evictor。
- hit/miss：监听 cache span 或包装 DataSource 统计。

验收材料：

- repeated-view cache report。
- hit rate >= 90%。
- 缓存目录大小和 eviction 记录。

### A8 边下边播

实现：

- MP4：Progressive playback + HTTP range + cache。
- HLS：HlsMediaSource segment streaming。
- 不再手写 HLS segment reader。
- 不再让 `MediaExtractor` 读追加文件。

验收材料：

- MP4 首帧、seek、重复观看缓存报告。
- HLS 首帧、跨 segment 播放、seek、弱网 buffering 报告。

### A9 1 万条流畅滚动

实现：

- 1 万条只是 identity，不是 1 万个 player。
- RecyclerView stable ids。
- 当前页绑定 PlayerView。
- 非当前页只展示封面/静态 UI。
- 滑动时 active player rebind。

验收材料：

- Perfetto/Systrace。
- 95% 帧 >= 55fps。
- 200 次滑动 0 crash。
- `gfxinfo` 只能做辅助，不能替代 Perfetto。

### A10 弱网降级

实现：

- HLS 多码率使用 Media3 track selection。
- MP4 多 variant 选择低 bitrate URL。
- 网络差时优先降低 next prepare/preload。
- active item 是否允许中途降级由体验决定，建议先允许 HLS 自适应，MP4 active 不强行切。

验收材料：

- 弱网模拟配置。
- bandwidth samples。
- selected bitrate 变化。
- buffering/recovery 事件。

### A11 后台释放恢复

实现：

- `onPause` 保存 snapshot。
- release player 或 stop + clear surface。
- `onResume` 重新构建 player，恢复 media item 和 position。
- wasPlaying 为 true 才自动播放。

验收材料：

- release latency。
- restore first-frame time。
- 恢复 item id/position/play intent。
- 后台期间无 codec 持有证据。

## 成熟播放器实现阶段计划

### Phase 0：创建新分支和隔离路线

建议新分支：

```text
codex/media3-reimplementation
```

原则：

- 不在当前自研播放器主线上大改。
- 新增 `media3` 包或 `player/media3` 包。
- 原自研播放器保留到新路线稳定。

### Phase 1：接入 Media3 基础播放

任务：

- 添加 Media3 依赖。
- 创建 `Media3MiniPlayer`。
- 支持 MP4 播放、暂停、seek、倍速。
- 用 PlayerView 或自定义 Surface 接入 Feed。
- 替换 active item 播放路径。

验收：

- 3 个 MP4 连续滑动可播放。
- 没有黑屏。
- 没有双音频。

### Phase 2：HLS 接入

任务：

- 添加 HLS module。
- HLS item 使用 playlist URL 创建 media item。
- 支持 HLS VOD 播放、seek、duration。
- 对 experimental/live/event 做明确状态。

验收：

- 至少 5 个 stable HLS VOD 可首帧、播放、seek。
- 不再手工打开每段 extractor。

### Phase 3：缓存和预加载

任务：

- 接入 `SimpleCache`。
- 接入 `CacheDataSource.Factory`。
- 让 `PreloadScheduler` 输出缓存预热任务。
- 实现 normalized URL 级去重。

验收：

- 重复观看 hit rate >= 90%。
- 相同 URL 不重复拉取。

### Phase 4：弱网和清晰度

任务：

- HLS 使用 adaptive track selection。
- MP4 多 variant 使用带宽策略选 URL。
- 输出 BandwidthDecision。
- 加弱网模拟报告。

验收：

- 网络降速后 selected bitrate 降低。
- 恢复网络后策略稳定，不频繁抖动。

### Phase 5：生命周期和性能证据

任务：

- 后台 release/restore。
- 200 swipe smoke。
- Perfetto。
- Android Studio Profiler。
- 首帧统计。

验收：

- A9/A11 报告完整。
- 没有 `FATAL EXCEPTION`。
- 没有明显音频滋滋声。

## 关键测试清单

### 单元测试

- catalog 去重排序。
- content family 分散。
- preload role priority。
- seek target priority 高于 next preload。
- cache key 使用 URL 而不是 item id。
- weak-network selection。
- lifecycle snapshot restore policy。

### 集成/设备测试

- MP4 首帧。
- HLS 首帧。
- HLS 跨 segment 播放 60 秒。
- HLS seek 到 10s/30s/60s。
- MP4 seek。
- 长按 2 倍速。
- 前后滑动同一资源 family。
- 快速滑动 200 次。
- 后台 10 秒后恢复。
- 弱网降级。
- 重复观看缓存。

### 日志扫描

关注：

- `AndroidRuntime`
- `FATAL EXCEPTION`
- `ExoPlaybackException` / `PlaybackException`
- `AudioTrack`
- `DecoderInitializationException`
- Media3 `AnalyticsListener` errors。

忽略或降权：

- GMS Binder。
- SatelliteController。
- Wi-Fi scan noise。
- SurfaceFlinger unrelated warning。

## 重要经验和不要再踩的坑

### 不要继续自研 HLS 播放核心

HLS 的困难不只是“下载 m3u8 和 ts 文件”。真正麻烦的是：

- playlist 更新。
- variant/rendition。
- fMP4/TS。
- init segment。
- discontinuity。
- timestamp normalization。
- seek 到 segment。
- audio/video demux。
- buffer starvation。
- extractor EOF 语义。

这些正是 Media3 已经成熟处理的部分。

### 不要自写 AudioTrack 倍速作为主路径

自研 PCM resample 会引入：

- pitch 改变。
- 写入阻塞。
- scratch buffer 复用。
- session 污染。
- seek 后 clock 错位。

成熟路线直接用 player playback speed。

### 不要把 item id 当 cache key

Feed 里同一资源会重复出现。cache/preload key 必须基于：

- normalized URL。
- playlist identity。
- selected variant。
- headers/cache key。

item id 只用于 UI 和 social state。

### 不要用系统噪声日志判断播放失败

必须用 app tag、Media3 listener、player error、metrics 判断。

### 不要用“构建通过”冒充验收通过

A9/A10/A11 必须有设备证据：

- Perfetto。
- Profiler。
- weak-network report。
- 200-swipe report。
- cache hit report。

## 建议文件结构

```text
android-app/app/src/main/java/com/example/minifeed/
  player/
    Media3MiniPlayer.kt
    Media3PlayerFactory.kt
    PlayerContracts.kt
  media3/
    Media3SourceFactory.kt
    Media3CacheManager.kt
    Media3AnalyticsMapper.kt
    Media3QualityController.kt
  scheduler/
    PlayerSlotCoordinator.kt
    Media3PreloadController.kt
    LifecyclePlaybackController.kt
  data/
    CatalogRepository.kt
    Models.kt
  perf/
    Metrics.kt
```

## 后续实现提示词模板

```text
你现在要基于 docs/mature-player-reimplementation-guide.md，
把当前 MiniFeed 项目从自研 MediaCodec 播放管线迁移到 AndroidX Media3/ExoPlayer。

要求：
1. 保留 Feed UI、catalog、点赞评论本地状态、metrics 思路。
2. 新增 Media3MiniPlayer，不要继续扩展 MediaCodecMiniPlayer。
3. MP4 使用 progressive Media3 播放。
4. HLS 使用 Media3 HLS module。
5. 保留 A6 PreloadScheduler 策略，但底层改成 Media3 cache/preload。
6. 使用 SimpleCache/CacheDataSource 实现 A7/A8。
7. 使用 Media3 自适应能力实现 A10。
8. 实现 onPause release/onResume restore。
9. 写单元测试和 smoke 验收报告。
10. 不要声称 A9/A10/A11 完成，除非有设备证据。
```

## 最终判断

当前自研路线已经证明：基础功能可以做出来，但 HLS、音频、seek、缓存、性能证据要做到稳定非常难，且维护成本高。后续如果目标是“稳定完成项目并满足进阶验收”，更成熟的路线是：

```text
Feed/调度/缓存策略/验收证据自定义
播放内核/HLS/音频/ABR/decoder lifecycle 交给 Media3
```

这样既保留项目的工程价值，也能避免继续把大量时间消耗在成熟播放器已经解决过的底层播放问题上。
