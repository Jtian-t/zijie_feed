# MiniFeed 项目要求与踩坑复盘

本文是 `media3-minifeed-reimplementation` skill 的项目背景参考。用于后续用成熟播放器重新实现 MiniFeed 时，快速理解原项目目标、进阶要求、当前自研路线的问题和判断边界。

## 一句话目标

实现一个类似抖音的 Android 短视频 Feed：上下滑全屏播放 MP4/HLS，支持基础交互，并具备预加载、三级缓存、边下边播、弱网降级、后台恢复和可提交的性能验收证据。

## 原始约束

原题要求禁用成熟播放器：

- 禁用 ExoPlayer。
- 禁用 IjkPlayer。
- 禁用 AndroidVideoCache。
- 要求自研 `MediaCodec + SurfaceView/TextureView` 播放核心。

本 skill 面向的是新的成熟播放器路线：如果项目目标从“证明能自研播放器”转为“稳定完成产品级播放体验和进阶验收”，则推荐使用 AndroidX Media3/ExoPlayer 重新实现播放核心。

因此要在文档和验收里讲清楚：成熟播放器路线不再满足原题“禁用成熟播放器”的约束，但更适合稳定播放、HLS 兼容性、音频输出和弱网自适应。

## A1-A11 要求

| 编号 | 要求 | 核心验收 |
|---|---|---|
| A1 | 上下滑无限视频流 | 单页全屏，首帧目标小于 800ms，滑动状态稳定 |
| A2 | 播放/暂停/进度条/倍速 | 点击暂停，拖拽 seek，长按 2 倍速 |
| A3 | 视频解码和渲染 | 原路线自研 MediaCodec；新路线使用 Media3 |
| A4 | 点赞/评论 UI | 本地状态可保持，不要求真实后端 |
| A5 | 视频列表数据 | mock JSON，100+ 资源，生成 1 万条 Feed 身份 |
| A6 | 智能预加载 | 自定义 N 个视频预加载策略，有策略文档和日志 |
| A7 | 三级缓存 | 内存 + 磁盘 + 网络，LRU 淘汰，断点续传或等价恢复能力 |
| A8 | 边下边播 | MP4 Range / HLS segment 边播，有验证报告 |
| A9 | 1 万条流畅滚动 | Perfetto/Systrace 证明 95% 帧达到目标 |
| A10 | 弱网降级 | 检测带宽并自动切换清晰度或码率 |
| A11 | 后台释放恢复 | onPause 释放播放器资源，onResume 快速恢复位置和播放意图 |

## 当前自研路线可保留的东西

建议保留：

- Feed UI 基本形态。
- `CatalogRepository`、`VideoItem` 和 mock catalog。
- 1 万条 Feed 身份生成思路。
- 点赞、评论等本地 UI 状态。
- `PlayerSlotCoordinator` 中“只让 active item 真正播放”的思想。
- `PreloadScheduler` 的角色模型：`ACTIVE_STARTUP`、`ACTIVE_AHEAD`、`SEEK_TARGET`、`NEXT_PRELOAD`。
- `BandwidthEstimator` 的采样和弱网判断思想。
- metrics、report、docs 目录下的验收报告框架。
- 资源去重策略：不同 URL/playlist 未用完前不要重复使用同一资源。

建议迁移或替换：

- `MediaCodecMiniPlayer` 只作为历史对照，不作为成熟路线主入口。
- `AudioSink` 不再承担主路径音频输出。
- 自研 `Pcm16AudioProcessor` 不再承担主路径倍速。
- 自研 HLS playlist/segment/extractor 管线不再承担主路径播放。
- 自研本地代理不再作为主播放入口；如保留，只用于诊断或严格 A8 兼容。

## 主要困难和原因

### HLS 首轮慢和黑屏

HLS 不只是下载 `.m3u8` 和 `.ts`。稳定实现需要处理：

- master/media playlist。
- variant 和 rendition。
- TS/fMP4/init segment。
- discontinuity。
- timestamp normalization。
- seek 到 segment。
- segment 预取和取消。
- extractor EOF 语义。
- 音视频 track 对齐。

自研路线中，播放线程经常临时打开 `MediaExtractor`，公共 HLS segment 每段探测和打开开销高，容易出现首轮慢、seek 后黑屏、只有进度条在走。

成熟路线建议：HLS 使用 Media3 `HlsMediaSource`，playlist、segment、timestamp、extractor 和 ABR 交给 Media3。

### 音频滋滋声、电音、爆音

自研 `AudioTrack` 输出容易在这些地方出问题：

- PCM 采样位深和通道数转换。
- 倍速重采样。
- `AudioTrack.write` 阻塞或短写。
- seek 后 audio clock 没有重新 anchor。
- 旧 generation 的 buffer 没丢干净。
- release/flush 与新 session 交错。
- 生产者和消费者速度不匹配导致 underrun。
- 网络卡顿导致 sample 时间戳断裂。

用户看到“两个视频滑动过程中有滋滋声，前后像同一个视频”时，重复资源通常不是直接原因，但重复预加载会抢网络和 cache，放大切换竞态。如果旧 `AudioTrack` session 没隔离，就可能表现成错位或爆音。

成熟路线建议：音频输出交给 Media3 默认 audio renderer；倍速用 `PlaybackParameters`；切换 item 时 stop/release old player 或严格 detach old surface/audio session。

### Seek 状态不稳定

自研 seek 必须保证：

- 旧 generation 丢弃。
- video decoder 先产出目标帧。
- audio clock 再恢复。
- UI 分清 seeking、buffering、playing。

否则会出现：

- 拖拽后旧帧不动。
- 只有音频或只有进度条。
- Play UI 闪烁。
- 音画不同步。

成熟路线建议：使用 `player.seekTo(positionMs)`，UI 只监听 player state 和 seek intent，不直接猜 decoder 内部状态。

### 本地代理和 Range 不稳

自研 MP4 代理常见风险：

- Range header 处理不完整。
- `Content-Length`/`Content-Range` 不一致。
- 缓存 partial entry 被误认为可播放完整文件。
- 首帧 high watermark 阻塞过久。
- extractor 读取正在追加的文件，提前遇到 EOF。

成熟路线建议：MP4 用 Media3 progressive source；缓存用 `SimpleCache + CacheDataSource`；不让 extractor 直接读取正在追加的普通文件。

### 系统日志噪声

以下日志通常不是 MiniFeed 播放 bug：

- GMS Binder / GmsClient / Chimera。
- SatelliteController。
- Wi-Fi scan / NetworkStack / HalDevMgr。
- SurfaceFlinger `AGTM parsing failed`。
- `BestClock No network time available`。

真正应优先看：

- app 包名 `com.example.minifeed` 下的日志。
- `MiniFeedPlayback`、`MiniFeedBuffering`、`PlayerSlotCoordinator`。
- `Media3` / `ExoPlayer` / `AudioTrack` / `MediaCodec`。
- `AndroidRuntime` / `FATAL EXCEPTION`。

## 成熟路线总体判断

自研路线适合证明底层能力，但不适合继续堆复杂度解决 HLS、音频、seek、缓存和 ABR。成熟路线应该保留项目的业务和调度价值，把成熟播放器已经解决的底层播放问题交给 Media3：

```text
Feed / 调度 / 缓存策略 / 验收证据：项目自定义
播放内核 / HLS / 音频 / ABR / decoder lifecycle：Media3
```

