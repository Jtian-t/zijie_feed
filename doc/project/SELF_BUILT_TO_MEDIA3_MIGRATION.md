# 从自研播放器到 Media3：迁移分析与经验传承

## 概述

Nova MiniFeed 经历了两个版本：

- **v1（自研）**：`D:\claude_program\Feed_vedio_codex` — 基于 `MediaExtractor` + `MediaCodec` + `AudioTrack` + `TextureView` 从零构建
- **v2（当前）**：基于 AndroidX Media3 / ExoPlayer

本文档解释：为什么从自研路线转向成熟解码器、自研阶段学到什么、以及这些经验在 Media3 方案中如何运用。

---

## 一、自研项目的工程量

### 1.1 自研播放核心 — `MediaCodecMiniPlayer.kt`（1401 行）

自研播放器直接操作 Android 底层媒体 API：

```
MediaExtractor（解封装 TS/MP4）
  → MediaCodec（H.264/AAC 解码）
    → Surface / TextureView（视频渲染）
    → AudioTrack（音频输出，PCM 重采样实现倍速）
```

需要手动管理的复杂问题：

| 问题域 | 自研实现 | 代码量 |
|---|---|---|
| 音视频同步 | `MediaClock` 以 AudioTrack 为主时钟，手动调度视频帧 | ~300 行 |
| Seek 门控 | `SeekGatePolicy` — seek 后先渲染目标帧再恢复音频 | ~200 行 |
| Codec 生命周期 | 手动管理 `MediaCodec` 的 configure/start/flush/release | ~400 行 |
| 倍速播放 | PCM 音频重采样 + 高速丢帧策略 | ~250 行 |
| 错误恢复 | `AudioSinkStateMachine`（10 个状态）+ codec 超时恢复 | ~350 行 |
| 首帧超时 | `HLS_PREPARE_FIRST_FRAME_TIMEOUT_MS = 20s` | ~100 行 |

### 1.2 自研 HLS 栈（11 个文件）

| 文件 | 职责 | 行数 |
|---|---|---|
| `HlsPlaylist.kt` | Master/Media playlist 数据结构 + 解析 | 304 |
| `HlsPresentation.kt` | Variant 选择 + segment 时间线组装 | 156 |
| `HlsSegmentBufferManager.kt` | Segment 下载调度 + 水位线管理 | 496 |
| `HlsSegmentReader.kt` | 逐 segment 读取供 MediaExtractor 消费 | — |
| `HlsFetcher.kt` | HTTP segment 下载 + 重试 | 104 |
| `HlsTimestampNormalizer.kt` | TS/FMP4 时间戳归一化 | — |
| `HlsVariantSelector.kt` | 带宽自适应 variant 选择 | — |
| `HlsSegmentCache.kt` | Segment 级磁盘缓存 | — |
| `HlsSegmentPreloadWorker.kt` | 后台预加载调度 | — |
| `HlsCapabilityGate.kt` | 加密/直播/event 分类过滤 | — |

总计约 **2000+ 行** 自研 HLS 代码，仅覆盖 VOD（点播）场景，不支持直播、DRM、fMP4、字幕。

### 1.3 自研网络与缓存基础设施

| 文件 | 职责 |
|---|---|
| `LocalProxyServer.kt` | 本地 HTTP 代理（类似 AndroidVideoCache） |
| `RangeFetcher.kt` | HTTP Range 请求 + 断点续传 |
| `BandwidthEstimator.kt` | 滑动窗口带宽采样 |
| `AdaptiveSelection.kt` | 弱网降级策略 |
| `MemoryDiskCacheStore.kt` | 内存 + 磁盘 LRU 缓存 |
| `PreloadScheduler.kt` | 预加载角色优先级调度 |

### 1.4 已知遗留问题（自研版 README 原文）

> - Audio output can still produce electric noise on some starts, seeks, or source formats
> - Seek stability is not yet production-grade, especially after repeated long-distance drags
> - Some HLS streams still load slowly
> - Emulator codec and Surface lifecycle logs are noisy

---

## 二、为什么"退而求其次"使用成熟解码器

### 2.1 自研路线不可逾越的鸿沟

| 问题 | 自研状态 | Media3 状态 |
|---|---|---|
| HLS playlist 解析 | VOD only，304 行手写解析器 | 完整的 VOD/Live/Event/DVR + fMP4/TS |
| HLS variant 自适应 | 保守降级，非无缝切换 | 原生 ABR，segment 边界无缝切换 |
| Codec 生命周期 | 手动管理，模拟器上频繁 CORRUPTED | 成熟的状态机 + SW fallback |
| 音视频同步 | AudioTrack 时钟 + 手动帧调度 | 内置 MediaClock，经过数年验证 |
| Seek 稳定性 | "not yet production-grade" | 久经考验 |
| DRM/加密 | 完全不支持 | Widevine 集成 |
| 字幕 | 不支持 | 内置支持 WebVTT/TTML |
| 缓存 | 自研 SimpleLocalProxyServer | SimpleCache + CacheDataSource |
| 社区维护 | 1 人 | Google + 开源社区 |

**核心矛盾**：项目要求"用底层 API 展示对原理的理解"，但 HLS 的工程复杂度远超教学范畴。自研版的 2000+ 行 HLS 代码只覆盖了 VOD 的冰山一角，且遗留大量稳定性问题。继续投入自研路线意味着把时间花在修复 Media3 早已解决的问题上，而非实现 Feed 场景的核心价值。

### 2.2 "退而求其次"的本质是务实

"退而求其次"不是退步，而是**将有限的工程资源从"重新发明轮子"转移到"Feed 场景差异化"**。Media3 接管了解码、HLS、音视频同步、ABR 等基础设施，团队可以聚焦于：

- Feed 级预加载策略（next items 预热、active-ahead 预热、MP4 moov/tail 辅助缓存）
- 固定短视频 buffer 策略（当前为 15s/90s/3s/8s）和弱网降级
- 模拟器兼容性修复（seek 网络跳转重建、自愈降级；真机 smoke 未复现第二个视频花屏/画面丢失）
- 长按倍速交互优化
- 缓存键规范化和去重

---

## 三、自研阶段学到的经验 → Media3 方案中的运用

### 经验 1：预加载需要角色优先级和生成隔离

**自研版**（`PreloadScheduler.kt` + ADR-010）：

```
角色: ACTIVE_STARTUP, ACTIVE_AHEAD, SEEK_TARGET, NEXT_PRELOAD, LOW_PRIORITY_CACHE_WARM
机制: generation token + 优先级 + 取消 + 有界并发
```

**Media3 版**的运用 → [`Media3PreloadController.kt`](../../android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt)：

```
分层预加载: P0(ACTIVE_STARTUP), P1(NEXT_NEAR=8MB), P2(NEXT_FAR=3MB), P3(ACTIVE_AHEAD=4MB/约2个HLS segments)
MP4 prepare 前同步预读尾部 512KB，主要用于 moov/tail 辅助缓存；不是 50MB 独立当前视频预热 Job
取消: 页面切换 cancel 旧 next-items 协程；active-ahead 使用独立 Job 和 cooldown/step 限流
```

### 经验 2：缓存键应该基于 URL 身份而非 Feed 身份

**自研版**（ADR-004 + ADR-011）：

> Cache identity is representation-based rather than feed-item-based. MP4 range cache identity includes normalized URL/variant/range metadata; HLS cache identity includes selected playlist, variant/rendition, segment URI, byte range, and playlist fingerprint.

**Media3 版**的运用 → [`CacheKeyNormalizer.kt`](../../android-app/app/src/main/java/com/example/minifeed/media/CacheKeyNormalizer.kt)：

```kotlin
// 剥离 token/signature/expires/x-amz-* 等易变参数
// 按字母序排列剩余参数
// 同一资源的不同 Feed ID 共享同一缓存
```

### 经验 3：单 Active Player + 数据预加载

**自研版**（ADR-002 + ADR-012）：

> Only the active player owns codecs; nearby items preload data and metadata. This keeps hardware codec pressure and memory risk lower.

**Media3 版**的运用 → [`PlayerSlotCoordinator.kt`](../../android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt)：

```
单 ExoPlayer 实例，页面切换时复用（stop → setMediaItem → prepare）
预加载仅做 cache warming，不创建额外 player 实例
```

### 经验 4：Seek 后需要视频帧先渲染，再恢复音频时钟

**自研版**（ADR-015 — SeekGate Ordering）：

> Seek operations capture user playback intent, flush stale decoder output, render the target-position video frame first, then restore audio clock ownership.

**Media3 版**的运用 → seek 按预加载窗口分流：

自研版发现模拟器 `c2.goldfish.h264.decoder` 在 flush 后可能进入损坏状态（花屏/冻结），只有彻底销毁重建 codec 才能恢复。当前 Media3 版没有对所有 seek 都重建：落在 fast/preloaded window 内时仍使用轻量 `seekTo()`；HLS 网络跳转或超出预加载窗口时使用 `stop()+setMediaItem()+prepare()` 重建，并记录 `seek_rebuild` 指标。2026-06-09 真机 smoke 未复现第二个视频花屏/画面丢失，当前把该问题视为模拟器软解码/Surface 风险。

### 经验 5：后台释放 + 前台恢复的 Snapshot 模式

**自研版**（ADR-016）：

> Background entry captures active item id/index, selected variant, visible position, duration, user intent, degraded-quality state, cache key, and diagnostics, then releases codec/extractor/audio/surface-bound resources.

**Media3 版**的运用 → [`PlayerSlotCoordinator.kt`](../../android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt)：

```kotlin
onBackgrounded() → player.snapshot() → player.release() → preloader.cancel()
onForegrounded() → selectPage(snapshot.index, "foreground-restore")
```

Snapshot 保存 `index`, `resourceId`, `positionMs`, `playWhenReady`, `speed`。

### 经验 6：HLS Segment 级预热与去重

**自研版**（`HlsSegmentBufferManager.kt`）：

```
Segment 级水位线管理 (lowWatermarkUs / highWatermarkUs)
按 segment 顺序预热
byteRange 级别去重
```

**Media3 版**的运用 → [`Media3PreloadController.warmHlsSegments()`](../../android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt)：

```
seen set 用 "key@offset:length" 做 segment 级去重
round-robin 遍历 video + audio playlist 的 segment
CacheWriter 写入共享 SimpleCache
ACTIVE_AHEAD 只预热与目标时间窗相交的 segment，并跳过当前 active buffer 已覆盖的 segment，避免与 ExoPlayer 写入 SimpleCache 争抢；不再使用固定“跳过前 300s”的规则
```

### 经验 7：弱网降级策略

**自研版**（ADR-013）：

> Bandwidth estimates and buffer health influence future prepare/preload variant choices. Seamless mid-play ABR is deferred.

**Media3 版**的运用：

```
DefaultTrackSelector 的内置 ABR 接管了运行时自适应（自研版做不到的无缝切换）
自研版的保守降级思路保留在：
  - 播放数据源 HTTP 超时放宽（15s connect / 30s read / 60s call）
  - 预加载尽量选择较低码率或接近当前高度的 variant（降低带宽压力）
  - `WeakNetworkPolicy` 按带宽、rebuffer 和 decoding-stall 调整 `forceLowestBitrate` / `maxVideoHeight`
  - 长按倍速通过 `SpeedPolicy` 和 rebuffer 时降速控制风险；当前源码没有 `lockCurrentTrack()`
```

### 经验 8：错误恢复与诊断

**自研版**（ADR-014 + `AudioSinkStateMachine`）：

```
AudioSink 状态机: idle → configuring → warmup → started → writing →
  underrun → recovering → recreate required → disabled → failed
Generation 检查丢弃过期 decoder 输出
```

**Media3 版**的运用：

```
AnalyticsListener 监听 codec_error / audio_codec_error / dropped_frames / load_error
onFatalPlaybackError → skipToNext() 自动跳转
rebuffer_start / rebuffer_end 指标量化每次卡顿耗时
seek_rebuild 指标监控 HLS 网络跳转触发的 codec 重建
```

---

## 四、对比总结

| 维度 | 自研版 (v1) | Media3 版 (v2) |
|---|---|---|
| 播放核心 | 1401 行 `MediaCodecMiniPlayer` | ~600 行 `Media3MiniPlayer` |
| HLS 栈 | 11 文件，~2000 行，VOD only | 0 行（Media3 内置） |
| 音视频同步 | 手动 MediaClock + AudioTrack | Media3 内置 |
| 倍速播放 | PCM 重采样 + 帧丢弃策略 | `PlaybackParameters(speed, 1f)` |
| 自适应码率 | 保守降级，非无缝 | 原生 ABR，无缝切换 |
| 缓存 | 自研 LocalProxyServer | SimpleCache + CacheDataSource |
| Seek 恢复 | SeekGate 门控 | 模拟器上用 stop+prepare 重建 |
| 稳定性 | "not production-grade" | Media3 验证过的状态机 |
| 已修复 bug | 自研版遗留大量问题 | 10 个已修复 bug 完整记录 |

### 自研版的价值

自研版不是浪费——它提供了无法从文档中获得的第一手经验：

1. **理解 HLS 的真实复杂度**：解析 playlist、segment 调度、timestamp 归一化、variant 选择——每一层都有坑
2. **理解模拟器 codec 的局限性**：`c2.goldfish.h264.decoder` 的 flush/reconfigure 失败模式 → 驱动了 Media3 版的 HLS 网络跳转重建和自愈降级方案；真机 smoke 未复现第二个视频花屏/画面丢失
3. **建立正确的架构直觉**：预加载角色优先级、缓存键设计、单 player 模式、snapshot/restore 生命周期——这些决策在 Media3 版中全部保留
4. **知道什么时候不该重复造轮子**：2000 行 HLS 代码只覆盖 VOD → 深刻理解 Media3 的价值

---

## 五、经验传承关系图

```
自研版经验                          Media3 版运用
─────────────────────────────────────────────────────────
PreloadScheduler 角色优先级    →   Media3PreloadController 分层预热
ADR-004/011 URL 缓存身份       →   CacheKeyNormalizer
ADR-002 单 Active Player      →   PlayerSlotCoordinator
ADR-015 SeekGate 门控          →   fast window 内轻量 seek，HLS 网络跳转用 stop()+prepare()
ADR-016 Snapshot/Restore       →   onBackgrounded/onForegrounded
HlsSegmentBufferManager 去重   →   warmHlsSegments seen set
ADR-013 弱网保守降级           →   HTTP 超时 + WeakNetworkPolicy + SpeedPolicy
AudioSinkStateMachine 恢复     →   AnalyticsListener + rebuffer_start/rebuffer_end
Generation 检查丢弃过期输出     →   next-items Job 取消 + active-ahead Job 限流
```

详见 [BUGFIX.md](../BUGFIX.md)（10 个 bug 的排查与修复），[DECISIONS.md](../DECISIONS.md)（ADR-001 迁移决策 + ADR-005/006/007 新增决策）。
