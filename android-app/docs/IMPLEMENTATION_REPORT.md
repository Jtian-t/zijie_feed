# Nova MiniFeed 当前完成度审查报告

更新时间：2026-06-09

## 结论摘要

当前代码已经完成一条可运行的 AndroidX Media3 / ExoPlayer 短视频 Feed 产品路线：支持 MP4/HLS 播放、上下翻页、单 active player、播放控制、本地点赞评论、10,000 条 Feed 身份、预加载、三级缓存、弱网降级策略、后台释放恢复和 metrics 日志。

但它不满足原始题面的硬性限制：原题要求禁用 ExoPlayer/IjkPlayer，并必须使用 `MediaCodec + SurfaceView/TextureView` 自研播放内核；当前实现明确采用 Media3/ExoPlayer 作为播放核心。因此如果按原题严格评分，A3 和 A8 的“自研内核/自建代理”约束不通过；如果按当前产品化目标评分，播放稳定性和可维护性优先，真机 smoke 结果已确认第二个视频的模拟器雪花问题在真机上未复现。

## 审查依据

- 原始需求：`项目要求.md`
- 当前源码：`android-app/app/src/main/java/com/example/minifeed/**`
- 设计与报告：`doc/features/**`、`doc/implementation/**`
- 用户提供设备结论：2026-06-09 真机播放未复现第二个视频雪花/画面丢失问题
- 静态证据：已有 `testDebugUnitTest` 测试结果文件和单元测试覆盖

## A1-A11 完成度

| 项 | 原始要求 | 当前状态 | 审查结论 |
|---|---|---|---|
| A1 | 上下滑无限视频流，首帧 < 800ms | RecyclerView + PagerSnapHelper；生成 10,000 条 Feed identity；单页 Feed 可上下翻页 | 功能已实现；首帧 < 800ms 仍需设备日志量化 |
| A2 | 播放/暂停/进度条/长按倍速 | 点击切换播放状态、SeekBar、长按 2x；倍速使用 Media3 `PlaybackParameters` | 已实现 |
| A3 | 必须自研 `MediaCodec + SurfaceView/TextureView`，禁用 ExoPlayer | 当前使用 Media3/ExoPlayer + `PlayerView` | 产品路线已实现；原题硬约束不满足 |
| A4 | 本地点赞/评论 UI | `LocalSocialStore` + Feed item UI 本地保存点赞和评论 | 已实现 |
| A5 | mock JSON，100+ HLS/MP4 URL | 内置 trusted bootstrap catalog + remote catalog 扩展；运行时会 dedupe/按内容家族选代表，实际进入 Feed 的唯一资源少于 100 | catalog 机制已实现；“100+ URL”数量要求未满足 |
| A6 | 智能预加载，提交策略文档 | `Media3PreloadController` 支持 next item 与 active-ahead；按 URL 去重、可取消、写 metrics | 代码路径和文档已实现；预加载收益待真机量化 |
| A7 | 内存 + 磁盘 + 网络三级缓存，LRU，断点续传 | L1 `MemoryTierCache`、L2 `SimpleCache` LRU、L3 OkHttp/Media3 DataSource；cache span 支持续读 | 代码路径已实现；命中率和内存峰值待设备报告 |
| A8 | HTTP Range + 自建本地代理，边下边播 | Media3 Progressive/HLS + `CacheDataSource` 边播边缓存；MP4 有尾部 moov 预缓存 | 产品路线已实现；原题“自建本地代理”不满足 |
| A9 | 1 万条流畅滑动，Perfetto/Systrace 证明 | 10,000 identity、stable id、禁用 item animator、单 player | 优化路径已实现；缺 Perfetto/Systrace 和 200 次自动滑动数据 |
| A10 | 弱网降级，带宽检测自动切清晰度 | Analytics 带宽估计 + `WeakNetworkPolicy` 动态限制最低码率/最大高度 | 策略已实现；弱网模拟证据待补 |
| A11 | 后台释放资源，前台快速恢复 | `onPause` snapshot + `release` + cancel preload；`onResume` restore | 代码路径已实现；恢复耗时和资源释放日志待补 |

## 关键实现证据

- Feed/UI：`MainActivity.kt`、`VideoFeedAdapter.kt`
- 播放核心：`Media3MiniPlayer.kt`
- active player 管理：`PlayerSlotCoordinator.kt`
- 预加载：`Media3PreloadController.kt`
- 缓存：`Media3CacheManager.kt`、`AdvancedCachePolicy.kt`
- 弱网策略：`WeakNetworkPolicy.kt`
- 资源发现：`ResourceDiscoveryService.kt`、`ResourceProbe.kt`
- 指标：`Metrics.kt`
- 单元测试：catalog 解析、资源排序、cache key、内存 LRU、seek、speed、弱网策略

## 真机与模拟器结论

2026-06-09 用户确认：第二个视频在真机上没有加载慢后雪花/画面丢失、声音继续的问题。结合日志和历史调试记录，模拟器上的雪花更符合 `c2.goldfish`/`media.swcodec` 软解码器在 HLS、variant 切换或 seek/flush 场景下的视频渲染异常。该问题不应作为真机主路径失败处理，但仍应在报告中标为模拟器风险。

## 仍需补齐的验收证据

- A1：记录 `first_ready` elapsed，统计真机首帧 < 800ms 达成率。
- A7：重复观看场景统计 cache hit/miss、缓存命中率 >= 90%、heap 峰值 < 200MB。
- A8：MP4/HLS 边下边播、断网/续播、seek 行为日志。
- A9：Perfetto/Systrace 或 `gfxinfo`，证明 95% 帧 >= 55fps；200 次自动滑动 0 崩溃。
- A10：弱网限速下 selected track/bitrate/height 变化和 rebuffer 改善数据。
- A11：后台释放、前台恢复位置/速度/播放意图和恢复首帧耗时日志。

## 当前风险

- 原题评分风险：Media3 路线不满足 A3 的自研播放内核限制，也不满足 A8 的自建本地代理限制。
- 资源数量风险：内置 catalog 不是 100+ 个可播放 URL；资源发现会按内容家族去重，Feed 10,000 条主要复用少量稳定资源。
- 预加载风险：当前 HLS segment 预热开启，可能在弱网或模拟器上和 active playback 争抢网络/缓存 I/O；真机 smoke 未复现雪花，但仍建议后续通过 metrics 量化。
- 证据风险：代码路径完成不等于验收完成，Perfetto、弱网、缓存命中率、内存峰值仍需真实设备数据。
