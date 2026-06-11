# Nova MiniFeed 自研短视频 Feed

Nova MiniFeed 是一个 Android 短视频信息流项目，目标是实现类似抖音的上下滑全屏视频 Feed：播放、暂停、进度拖动、长按倍速、点赞、评论、本地状态、视频列表、预加载、缓存、弱网降级、后台释放与恢复，并提供可复查的性能证据。

> 重要说明：原题要求“禁用 ExoPlayer 等成熟播放器，直接基于 Android 媒体底层 API 自研解码、渲染、预加载与调度”。当前提交采用 AndroidX Media3 / ExoPlayer 作为成熟播放核心，保留 Feed 调度、资源发现、缓存策略、预加载策略、指标采集和验收报告体系。也就是说：产品可用性和稳定性优先，但不满足原题 A3 的“自研播放内核”硬约束。

## 架构图

![Nova MiniFeed 架构图](assets/architecture.png)

## 项目结构

| 路径 | 说明 |
|---|---|
| `android-app/` | Android 工程源码，可直接用 Android Studio 打开 |
| `android-app/app/src/main/java/com/example/minifeed/` | Kotlin 业务源码 |
| `android-app/app/src/main/assets/catalog/bootstrap_catalog.json` | 内置视频资源目录 |
| `android-app/app/src/test/` | 单元测试 |
| `doc/` | 分模块设计、实现、调试与项目文档 |
| `perf-evidence/` | Perfetto、gfxinfo、meminfo、logcat、截图等性能证据 |
| `README.md` | 项目总览、运行指南、架构图、功能勾选表 |
| `AI_USAGE.md` | AI 辅助开发采纳/未采纳案例 |
| `DECISIONS.md` | 关键架构决策记录 |
| `BUGFIX.md` | 真实踩坑、排查过程和根因 |
| `PERFORMANCE_REPORT.md` | 性能证据汇总 |
| `MISSING_MATERIALS.md` | 仍缺失或无法补齐的材料说明 |

## 运行方式

环境要求：

- Android Studio 或 Gradle
- JDK 17
- Android SDK，compileSdk 36
- 一台真机或模拟器

命令行构建：

```powershell
cd android-app
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

安装调试包：

```powershell
cd android-app
.\gradlew.bat :app:installDebug
```

也可以直接在 Android Studio 中打开 `android-app/`，选择 `app` 配置运行。

## 核心功能

| 编号 | 功能 | 当前状态 | 说明 |
|---|---|---|---|
| A1 | 上下滑无限视频流 | 已实现代码路径，有性能证据 | `RecyclerView + PagerSnapHelper`，生成 1 万条 Feed 身份 |
| A2 | 播放/暂停/进度条/倍速 | 已实现 | 点击暂停/播放，SeekBar 拖动，长按 2 倍速 |
| A3 | 视频解码与渲染 | 采用 Media3 路线 | 使用 Media3/ExoPlayer + PlayerView，不满足原题自研 MediaCodec 内核约束 |
| A4 | 点赞/评论 UI | 已实现 | 本地状态保存，无需后端 |
| A5 | 视频列表数据 | 部分满足 | 有 mock catalog、资源探测与 1 万条 Feed 生成；可播放 URL 数量仍需继续扩充 |
| A6 | 智能预加载 | 已实现策略 | 支持 next item、active ahead、HLS segment warming，证据见性能目录 |
| A7 | 三级缓存 | 已实现策略 | 运行时 buffer + `SimpleCache` 磁盘 LRU + OkHttp/Media3 网络层 |
| A8 | 边下边播 | 采用 Media3 路线 | MP4/HLS 通过 Media3 `CacheDataSource` 播放，不使用自研本地代理主链路 |
| A9 | 1 万条流畅滑动 | 有 Perfetto/gfxinfo 证据 | 200 次自动滑动，`gfxinfo` 95th=7ms，Janky frames 1 |
| A10 | 弱网降级 | 已实现策略，证据不足 | 带宽估计与 `WeakNetworkPolicy` 已有，仍需限速网络下的视频档位证据 |
| A11 | 后台释放与恢复 | 已实现策略，有日志证据 | 保存 item/position/play intent，后台释放，前台恢复 |

## 技术选型

- 语言：Kotlin
- UI：传统 View，`RecyclerView + PagerSnapHelper`
- 播放：AndroidX Media3 / ExoPlayer
- 异步：Coroutines
- 网络：OkHttp，项目自实现 `RetryInterceptor`
- 缓存：Media3 `SimpleCache + CacheDataSource`
- 性能工具：Perfetto、gfxinfo、meminfo、logcat、Android Studio Profiler
- 数据：内置 mock JSON catalog，支持 HTTPS remote catalog

## 关键模块

| 模块 | 职责 |
|---|---|
| `MainActivity` | 启动 Feed、绑定生命周期、展示主页面 |
| `VideoFeedAdapter` | 全屏视频 item、点赞评论 UI、触摸交互 |
| `PlayerSlotCoordinator` | 保证同一时间只有当前可见 item 持有 active player |
| `Media3MiniPlayer` | 封装 ExoPlayer 的 prepare/play/pause/seek/speed/release |
| `Media3SourceFactory` | 按 MP4/HLS 创建 Media3 source |
| `Media3CacheManager` | 初始化 `SimpleCache`、LRU、cache data source |
| `Media3PreloadController` | 预加载策略、active ahead、HLS warming |
| `WeakNetworkPolicy` | 弱网判断与播放降级策略 |
| `CatalogRepository` | 加载本地/远端视频 catalog |
| `ResourceDiscoveryService` | URL 探测、去重、私网地址拒绝 |
| `Metrics` | JSONL 指标和 logcat 事件输出 |

## 性能证据摘要

最新完整 200 次滑动证据位于：

`perf-evidence/20260610-005709/`

关键结果：

- Perfetto trace：`minifeed_200_swipes_full.perfetto-trace`
- trace 文件大小：615,253,191 bytes
- 有效 ftrace 时间跨度：79.927614761s
- 200 次滑动耗时：65,578ms
- `gfxinfo` 95th percentile：7ms
- Janky frames：1，比例 0.01%

详细说明见 `PERFORMANCE_REPORT.md`。

## 必交材料状态

| 材料 | 状态 |
|---|---|
| 源代码 | 已整理在 `android-app/` |
| Git 仓库 ≥ 30 个有意义 commit | 当前历史只有 4 个 commit，无法凭空补足历史 |
| `README.md` | 已补齐中文总览、架构图、运行指南、功能勾选表 |
| `AI_USAGE.md` | 已补齐 6 个 AI 方案案例与采纳理由 |
| `DECISIONS.md` | 已补齐 ADR 架构决策记录 |
| `BUGFIX.md` | 已补齐真实踩坑、排查过程、根因 |
| 性能报告 | 已补齐 `PERFORMANCE_REPORT.md`，证据在 `perf-evidence/` |
| Demo 视频 | 当前仓库未发现 5-10 分钟 Demo 视频，见 `MISSING_MATERIALS.md` |

## 项目结论

当前项目更像一个“成熟播放器路线的短视频 Feed 工程化实现”：Feed UI、调度、缓存、预加载、弱网策略、生命周期、日志和性能证据已经具备；但如果评分严格要求自研 `MediaCodec + SurfaceView/TextureView + AudioTrack` 播放内核，则需要回到自研播放管线重做 A3/A8 的核心实现。
