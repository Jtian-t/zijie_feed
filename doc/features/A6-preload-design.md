# A6 智能预加载设计与当前状态

更新时间：2026-06-09

## 目标

预加载用于减少滑到下一条视频后的等待，并为当前播放项提供更靠后的缓存窗口。当前实现基于 Media3 `CacheDataSource` / `CacheWriter`，不是自研 extractor 或本地代理。

## 当前调度模型

`Media3PreloadController` 有两类任务：

| 队列 | 类型 | 触发 | 取消/保护 |
|---|---|---|---|
| `nextItemsJob` | `PreloadKind.NEXT_ITEM` | `PlayerSlotCoordinator.selectPage()` 后立即调用 `onActiveItemChanged()`（与播放并行） | 新页面选择、后台、release；播放器 preparing/buffering 时取消 |
| `activeAheadJob` | `PreloadKind.ACTIVE_AHEAD` | 播放进度更新后调用 `onActivePlaybackProgress()` | 新 active-ahead 计划、后台、release；播放 busy 时取消 |

后续视频预热参数：

| 位置 | 当前预算 |
|---|---:|
| `activeIndex + 1` | 8 MB |
| `activeIndex + 2` | 3 MB |
| `activeIndex + 3` | 3 MB |

当前视频 active-ahead 参数：

| 参数 | 当前值 |
|---|---:|
| 触发条件 | 目标位置比当前真实 buffer 至少领先 12s |
| 目标位置 | 当前播放位置 + 45s |
| 单次预算 | 4 MB |
| 冷却 | 8s |
| 去重 | 同一资源目标位置至少前进 15s 才允许下一次 |

## HLS 预热状态

当前源码状态：

- `ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = true`
- `ENABLE_HLS_ACTIVE_AHEAD_PRELOAD = true`
- 解析 master/media playlist；
- 选择与当前播放高度接近的 variant，缺省时选择低码率 variant；
- 可预热 media playlist、audio rendition、key、init segment 和普通媒体 segment；
- segment 级去重使用 `key@offset:length`。

风险：HLS segment 预热可能在弱网或模拟器上与 active playback 争抢网络、磁盘 I/O 或 `SimpleCache` 写入。2026-06-09 真机 smoke 未复现第二个视频雪花/画面丢失问题，但仍需用 metrics 证明预加载收益大于 I/O 竞争成本。

## UI 显示

`FeedPlaybackState` 包含：

- `bufferedPositionMs`
- `fastSeekableStartMs`
- `fastSeekableEndMs`
- `activeAheadPreloadEndMs`
- `cacheBudgetSummary`

进度条 secondary progress 使用 `max(fastSeekableEndMs, activeAheadPreloadEndMs)`。

## 验收证据待补

- 预加载命中后下一条首帧耗时；
- 预加载期间 active playback 的 rebuffer 数量；
- HLS segment 预热的 cache hit/miss；
- 弱网下是否需要降低预热窗口或关闭 HLS full segment 预热。

## 代码位置

- `android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PreloadModels.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt`
- `android-app/app/src/main/java/com/example/minifeed/feed/VideoFeedAdapter.kt`
