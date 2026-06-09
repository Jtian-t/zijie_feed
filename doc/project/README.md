# Nova MiniFeed

更新时间：2026-06-09

Nova MiniFeed 是一个基于 AndroidX Media3 / ExoPlayer 的上下滑短视频 Feed。它保留了短视频产品侧能力：全屏 Feed、MP4/HLS 播放、本地点赞评论、单 active player、预加载、三级缓存、弱网策略、后台释放恢复和 metrics 日志。

## 重要范围说明

原始题目要求禁用 ExoPlayer/IjkPlayer，并必须自研 `MediaCodec + SurfaceView/TextureView + AudioTrack + 本地代理` 播放内核。当前代码已经转向 Media3 产品化路线，因此：

- 从可用性和稳定性角度：当前主功能和多数进阶功能代码路径已完成；
- 从原题硬约束角度：A3 自研播放内核、A8 自建本地代理不满足。

2026-06-09 真机 smoke 结论：模拟器上出现过的第二个视频雪花/画面丢失但声音继续问题，在真机上未复现。该问题记录为模拟器软解码器风险。

## 运行

```powershell
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
```

## 功能完成度

| 项 | 当前状态 | 说明 |
|---|---|---|
| A1 上下滑无限视频流 | 已实现，待量化 | RecyclerView + PagerSnapHelper，10,000 条 Feed identity；首帧 < 800ms 需设备统计 |
| A2 播放/暂停/进度条/倍速 | 已实现 | 点击暂停/播放、SeekBar、长按 2x |
| A3 视频解码与渲染 | 产品路线已实现，原题硬约束不满足 | Media3/ExoPlayer + PlayerView，不是自研 MediaCodec |
| A4 点赞/评论 UI | 已实现 | 本地状态 |
| A5 视频列表数据 | 部分满足 | trusted bootstrap/remote catalog/probe 机制已实现；内置 catalog 未达到 100+ 可播放 URL |
| A6 智能预加载 | 已实现，待量化 | next item + active-ahead cache warming |
| A7 三级缓存 | 已实现，待量化 | MemoryTierCache + SimpleCache LRU + OkHttp/Media3 upstream |
| A8 边下边播 | 产品路线已实现，原题代理约束不满足 | Media3 progressive/HLS + CacheDataSource；未自建本地代理 |
| A9 1 万条流畅滑动 | 代码路径已实现，证据缺失 | 需 Perfetto/Systrace 和 200 次滑动 0 crash |
| A10 弱网降级 | 策略已实现，证据缺失 | `WeakNetworkPolicy` + Media3 adaptive track selection |
| A11 后台释放恢复 | 已实现，待设备日志 | snapshot + release + restore |

## 资源与发现

资源发现不会爬取任意网页。当前策略是：

- 内置 trusted bootstrap catalog；
- 可选 HTTPS remote catalog；
- HLS/MP4 轻量探针；
- 拒绝私有/本地网络 URL；
- normalized URL 和 content family 去重。

## 文档索引

| 文档 | 说明 |
|---|---|
| `android-app/README.md` | 当前工程 README |
| `android-app/docs/IMPLEMENTATION_REPORT.md` | A1-A11 当前完成度审查 |
| `doc/implementation/IMPLEMENTATION_REPORT.md` | 进阶功能审查报告 |
| `doc/architecture/ARCHITECTURE.md` | 当前源码架构说明 |
| `doc/features/A6-preload-design.md` | 当前预加载设计 |
| `doc/features/A7-cache-design.md` | 三级缓存设计 |
| `doc/features/A8-streaming-design.md` | 当前边下边播设计 |
| `doc/features/A9-smooth-scroll-design.md` | 10K Feed 滑动设计 |
| `doc/features/A10-weak-network-design.md` | 当前弱网降级设计 |
| `doc/features/A11-lifecycle-design.md` | 当前生命周期释放恢复设计 |
| `doc/project/DEBUG_SESSION_2026-06-09.md` | 历史调试记录，不代表当前源码全部状态 |
