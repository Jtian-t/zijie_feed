# Nova MiniFeed 进阶功能实现报告

## 本轮范围

本轮按 A6-A11 进阶要求补齐代码路径和方案文档：

- A6 双预热：后续视频预热 + 当前视频后段预热；
- A7 三级缓存：内存 LRU + Media3 磁盘 LRU + OkHttp 网络层，并加入 200 MB 内存预算采样；
- A8 边下边播：继续使用 Media3 `CacheDataSource`，MP4/HLS 走成熟播放器路径；
- A9 列表流畅滑动：保留单 active player，RecyclerView 固定缓存窗口；
- A10 弱网降级：基于带宽估计和 rebuffer 次数动态限制清晰度/最低码率；
- A11 后台释放恢复：后台 snapshot + release，前台 restore，并增加日志。

按用户要求，本轮**不做真实播放、弱网、Perfetto 或真机内存测试**，只做语法和静态构建校验。

## 实现状态

| 项 | 状态 | 说明 |
|---|---|---|
| A6 智能预加载 | 已实现代码路径，待真实验收 | `NEXT_ITEM` 和 `ACTIVE_AHEAD` 两条预热队列。HLS 普通媒体段默认不半截缓存，避免 TS/PES 风险。 |
| A7 三级缓存 | 已实现代码路径，待真实验收 | L1 `MemoryTierCache`，L2 `SimpleCache`，L3 OkHttp。加入 200 MB heap 预算采样和 L1 写入前预算判断。 |
| A8 边下边播 | 已实现基础路径，待真实验收 | Media3 progressive/HLS + `CacheDataSource`。未实现自建本地代理。 |
| A9 1 万条流畅滑动 | 已实现基础优化，待 Perfetto | Stable id、单 active player、无 item animator、固定 item view cache。未跑 10K/Perfetto。 |
| A10 弱网降级 | 已实现策略路径，待弱网模拟 | `WeakNetworkPolicy` 根据带宽和 rebuffer 决策 360p/720p/放开限制。 |
| A11 后台释放恢复 | 已实现代码路径，待设备验证 | snapshot 保存位置、播放意图、速度；后台 release；前台恢复并记录日志。 |

## 关键代码

- `android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PreloadModels.kt`
- `android-app/app/src/main/java/com/example/minifeed/media/AdvancedCachePolicy.kt`
- `android-app/app/src/main/java/com/example/minifeed/media/Media3CacheManager.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/WeakNetworkPolicy.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt`

## 静态校验

已运行：

```powershell
.\gradlew.bat testDebugUnitTest
```

结果：`BUILD SUCCESSFUL`。

当前只代表 Kotlin/Java 编译和单元测试通过，不代表真实播放验收完成。

## 待真实验收

- A6：验证后续视频首帧耗时、active-ahead 命中率、seek 到后段是否减少等待；
- A7：用 Android Studio Profiler 或 dumpsys 验证 heap 峰值低于 200 MB；
- A8：验证 MP4/HLS 边播边缓存、断网续播、Range/CacheSpan 行为；
- A9：使用 10K feed 和 Perfetto/Systrace 验证帧率；
- A10：弱网模拟下验证清晰度切换和 rebuffer 改善；当前策略为低码率起播、差网/反复 rebuffer 降到 360p、好网最高 720p，避免模拟器或低端设备被 1080p 解码压垮；
- 视频画面异常保护：缓存目录升级到 v3，绕开旧脏缓存；短时间多次 rebuffer、严重掉帧或 codec error 会触发 `video_self_heal`，释放并重建当前播放项，同时锁到 360p 低码率。
- A11：后台长停留、前台恢复、进程重建后的恢复行为。
