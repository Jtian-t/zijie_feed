# Media3 MiniFeed 实施手册

本文是 `media3-minifeed-reimplementation` skill 的实施参考。用于把当前 MiniFeed 项目迁移到 AndroidX Media3/ExoPlayer 成熟播放器路线。

## 推荐模块

```text
android-app/app/src/main/java/com/example/minifeed/
  player/
    PlayerContracts.kt
    Media3MiniPlayer.kt
    Media3PlayerFactory.kt
  media3/
    Media3SourceFactory.kt
    Media3CacheManager.kt
    Media3AnalyticsMapper.kt
    Media3QualityController.kt
  scheduler/
    PlayerSlotCoordinator.kt
    Media3PreloadController.kt
    LifecyclePlaybackController.kt
  perf/
    Metrics.kt
```

## 播放器职责

`Media3MiniPlayer` 应提供项目需要的最小稳定接口：

- `prepare(item, startPositionMs, playWhenReady)`
- `attachSurface` 或绑定 `PlayerView`
- `play()`
- `pause()`
- `seekTo(positionMs)`
- `setSpeed(speed)`
- `release()`
- `snapshotState()`
- player state listener
- player error listener

不要在主路径里继续暴露自研 decoder、extractor、audio sink 细节。

## SourceFactory

按资源类型创建 MediaSource：

- MP4/progressive：`ProgressiveMediaSource`
- HLS：`HlsMediaSource`
- 未知类型：先按 URL 后缀和 MIME hint 判断，再兜底 progressive

需要保留 normalized cache key：

- 去掉无意义 query 参数时要谨慎。
- 同一 URL 在不同 item 中复用同一 cache key。
- item id 只用于 UI 状态，不用于缓存身份。

## A6 智能预加载

保留现有预加载策略思想：

- active item 最高优先级。
- seek target 高优先级。
- next 1-3 个 item 中优先预取 HLS playlist 和 MP4 头部。
- previous 只做低优先级或不预取。
- 滑动方向改变时取消旧方向预取。
- 不同资源未用完前不要重复预加载同一个 URL。

成熟播放器路线可选实现：

- 使用 Media3 cache 写入任务预取数据。
- 使用 `PreloadManager` 或自定义 cache warming controller，取决于项目 Media3 版本。
- HLS 先预取 playlist 和前几个 segment。
- MP4 预取开头 range 和 moov 所需数据。

验收必须有：

- 策略文档。
- 调度日志。
- cache hit/miss。
- 首帧或 rebuffer 改善数据。

## A7 三级缓存

成熟播放器路线的三级缓存可以解释为：

- 播放器内存 buffer：Media3 `LoadControl` 管理。
- 磁盘缓存：`SimpleCache` + LRU evictor。
- 网络层：DataSource/OkHttp/默认 HTTP stack。

建议实现：

- 单例 `SimpleCache`。
- 明确最大磁盘缓存大小。
- 使用 `CacheDataSource.Factory` 包装 upstream。
- 统计 cache hit/miss、bytes from cache、bytes from network。
- 对异常 partial cache 提供清理策略。

验收必须有：

- cache 目录和大小策略。
- LRU 淘汰说明。
- 重复观看命中率报告。
- 弱网或断网下缓存命中样例。

## A8 边下边播

Media3 对 progressive MP4 和 HLS 都是边拉边播，不需要自研代理才能工作。

如果文档必须体现 HTTP Range 和本地代理：

- MP4 可以用 DataSource Range 请求作为主要边播证据。
- 自研本地代理可以降级为可选诊断路径，不建议主路径依赖。
- HLS 更稳定的边播方式是 playlist + segment cache，不建议把 HLS 强行套进 MP4 本地代理模型。

验收报告要分别写：

- MP4：是否发起 range / progressive read，首帧和缓存命中情况。
- HLS：playlist、segment 预取、segment cache 命中、seek 目标 segment 加载。

## A9 流畅滚动

实现要点：

- active item 持有播放器。
- 其他 holder 不创建重型 decoder。
- 滑动时及时 detach/release 旧 surface。
- adapter 绑定只做轻量 UI 工作。
- 图片/封面/metadata 不阻塞主线程。

验收必须有设备证据：

- Perfetto 或 Systrace trace。
- 95% 帧率或 frame time 报告。
- 1 万条列表滑动场景。
- 记录设备、系统版本、构建版本、测试视频类型。

没有 Perfetto 报告时，只能说“代码路径已实现，A9 待设备验收”。

## A10 弱网降级

Media3 路线使用 adaptive track selection：

- 配置 HLS master playlist 多码率资源。
- 使用默认 bandwidth meter 或自定义带宽采样上报。
- 根据弱网切换到低码率 variant。
- 网络恢复后允许升档。

测试要包含：

- 正常网络。
- 限速网络。
- 高延迟/丢包。
- 切换前后的 selected track/bitrate 日志。
- rebuffer 次数。

没有真实多码率 HLS 时，可以模拟多码率 catalog，但文档必须标注“模拟多码率”。

## A11 后台释放恢复

建议行为：

- `onPause` 保存当前 item id、URL、position、speed、playWhenReady。
- `onPause` stop/release player，释放 decoder、surface、audio。
- `onResume` 重建 player。
- `onResume` 重新 prepare 同一 media item。
- seek 到保存位置。
- 根据 play intent 决定是否自动播放。

验收必须有：

- release 日志。
- resume 恢复位置日志。
- 恢复耗时。
- 后台前后音频没有残留输出。

## 最小测试清单

单元测试：

- catalog 不重复策略。
- preload priority 排序和取消。
- cache key normalization。
- lifecycle snapshot/restore。
- weak-network quality decision。

设备 smoke：

- MP4 首帧。
- HLS 首帧。
- 上下滑 50 次。
- seek 10 次。
- 长按 2 倍速。
- 后台恢复 10 次。
- 弱网 HLS 切换。
- 重复播放 cache hit。

报告：

- A6 preload report。
- A7 cache report。
- A8 edge-download report。
- A9 Perfetto frame report。
- A10 weak-network report。
- A11 lifecycle report。

## 实施时的禁止事项

- 不要声称设备验收通过，除非实际跑过设备并有报告。
- 不要把系统日志噪声当作 app bug 修。
- 不要继续扩大自研 `AudioTrack` 主路径。
- 不要让多个 feed item 同时持有重型 player。
- 不要把 item id 当 cache key。
- 不要把 HLS 强行按 MP4 Range 代理模型处理。

