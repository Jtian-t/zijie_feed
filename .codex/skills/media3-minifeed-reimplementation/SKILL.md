---
name: media3-minifeed-reimplementation
description: Use this project-specific Chinese workflow when reimplementing or planning the MiniFeed short-video app with a mature Android player such as AndroidX Media3/ExoPlayer. Applies to tasks about replacing the self-built MediaExtractor/MediaCodec/AudioTrack/HLS pipeline, preserving Feed UI, preload/cache/weak-network/lifecycle requirements, writing acceptance evidence, or explaining current project requirements, difficulties, and Media3 migration strategy.
---

# Media3 MiniFeed Reimplementation

本 skill 用于把当前 MiniFeed 项目从自研播放管线迁移到成熟播放器路线。默认使用 AndroidX Media3/ExoPlayer；除非用户明确要求，不再继续扩展 `MediaExtractor + MediaCodec + AudioTrack + 自研 HLS segment reader` 作为主播放核心。

## 首先读取

先读取项目文档：

- `docs/mature-player-reimplementation-guide.md`

这份中文文档是主交接材料，包含：

- 项目 A1-A11 要求。
- 当前自研方案中可保留和应替换的模块。
- HLS 慢、黑屏、seek 波动、音频滋滋声、电音、本地代理/Range 不稳等问题的原因。
- 使用 Media3/ExoPlayer 重新实现的推荐架构。
- A6-A11 的成熟播放器实现路线和验收证据要求。

必要时再读取：

- `docs/architecture.md`
- `docs/preload-strategy.md`
- `docs/final-advanced-acceptance-report.md`
- `docs/a8-edge-download-validation-report.md`
- `docs/performance-report.md`
- `DECISIONS.md`

## 工作原则

- 保留 Feed UI、catalog、点赞评论本地状态、1 万条 Feed 身份、metrics 和验收报告体系。
- 新增成熟播放器实现时，优先创建 `Media3MiniPlayer` / `Media3PlayerFactory` / `Media3SourceFactory` / `Media3CacheManager` 等新模块。
- 不要继续把复杂度堆进 `MediaCodecMiniPlayer`、`AudioSink`、自研 HLS reader 或自研本地代理主路径。
- MP4 用 Media3 progressive source。
- HLS 用 Media3 HLS module。
- 倍速用 Media3 `PlaybackParameters`，不要自写 PCM 重采样作为主路径。
- 缓存 key 使用 normalized URL / playlist identity，不要用 feed item id。
- 旧自研代码可以暂留用于对比，但成熟播放器路线应有清晰入口和可切换开关。

## 推荐实施顺序

1. 梳理当前入口：找到 Feed active item 如何绑定 player、如何切换上下滑、如何处理 pause/resume。
2. 引入 Media3 依赖：包含 ExoPlayer、HLS、UI、DataSource/OkHttp 或默认网络栈。
3. 实现 `Media3MiniPlayer`：覆盖 prepare、play、pause、seek、speed、release、state listener、error listener。
4. 接入 Feed active slot：保证同一时间只有 active item 持有真正播放器资源。
5. 实现 source factory：按 URL/content type 选择 MP4 progressive 或 HLS source。
6. 实现 A6 预加载：保留现有 N 个视频策略，底层改为 Media3 cache/preload 或缓存写入。
7. 实现 A7/A8：使用 `SimpleCache`、LRU evictor、`CacheDataSource.Factory`，让播放天然边下边播；如保留本地代理，只作为兼容和诊断路径。
8. 实现 A10：接入带宽估计和 adaptive track selection，提供弱网模拟报告。
9. 实现 A11：onPause 保存 item/position/play intent 并 release，onResume 快速重建并 seek 恢复。
10. 写单元测试、smoke 测试和验收报告。

## 验收诚实规则

不要把“代码存在”或“构建通过”说成进阶验收完成。必须按证据判断：

- A6：需要预加载策略文档、调度日志、命中率或首帧改善数据。
- A7：需要内存/磁盘/网络层说明、LRU 策略、cache hit/miss 统计。
- A8：需要 MP4/HLS 边下边播验证，说明是否使用 Range、Media3 cache 或代理路径。
- A9：需要 Perfetto/Systrace 或帧率报告，证明 95% 帧达到目标。
- A10：需要弱网模拟和码率/清晰度切换证据。
- A11：需要后台释放、恢复位置、恢复速度和资源释放日志。

如果没有设备证据，要明确写成“实现了代码路径/待设备验证”，不要写成“已通过验收”。

## 日志判断

播放问题优先看 app 包名和播放器相关日志：

- `MiniFeedPlayback`
- `MiniFeedBuffering`
- `Media3`
- `ExoPlayer`
- `AudioTrack`
- `MediaCodec`
- `PlayerSlotCoordinator`
- `AndroidRuntime`

以下通常是系统噪声，除非同时伴随 app 崩溃或播放器错误：

- GMS Binder
- SatelliteController
- Wi-Fi scan / NetworkStack
- SurfaceFlinger `AGTM parsing failed`
- `BestClock No network time available`

## 后续提示词模板

```text
请使用 media3-minifeed-reimplementation skill，
先阅读 docs/mature-player-reimplementation-guide.md，
然后把当前 MiniFeed 项目从自研 MediaCodec 播放管线迁移到 AndroidX Media3/ExoPlayer。

要求保留 Feed UI、catalog、预加载策略、缓存证据、弱网降级、生命周期恢复和 A6-A11 验收报告；
不要继续扩展自研 AudioTrack/HLS reader 作为主路径；
没有设备证据的验收项必须标注为待验证。
```
