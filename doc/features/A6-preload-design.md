# A6 智能预加载设计

## 目标

预加载分为两类，并且两类任务互相独立、可取消、可统计：

1. **后续视频预热**：当前视频被选中后，预热 `activeIndex + 1..3` 的视频，降低滑到下一条后的首帧等待。
2. **当前视频后段预热**：播放当前视频时，根据当前播放位置和真实 buffer 位置，主动预热更靠后的区间，降低长视频中后段 seek 或继续播放时的等待。

本轮只完成代码路径和静态校验，未做真机弱网/播放验收。

## 调度模型

`Media3PreloadController` 使用两条任务队列：

| 队列 | 类型 | 触发 | 取消 |
|---|---|---|---|
| `nextItemsJob` | `PreloadKind.NEXT_ITEM` | `PlayerSlotCoordinator.selectPage()` 调用 `onActiveItemChanged()` | 切换页面、后台、release |
| `activeAheadJob` | `PreloadKind.ACTIVE_AHEAD` | 播放进度更新后调用 `onActivePlaybackProgress()` | 新的 active-ahead 计划、后台、release |

后续视频预热参数：

| 位置 | 预算 |
|---|---:|
| `activeIndex + 1` | 3 MB |
| `activeIndex + 2` | 1 MB |
| `activeIndex + 3` | 1 MB |

当前视频后段预热参数：

| 参数 | 值 |
|---|---:|
| 触发间隔 | 目标位置比当前 buffer 至少领先 12s |
| 目标位置 | 当前播放位置 + 45s |
| MP4 单次预算 | 4 MB |
| HLS 策略 | 当前视频 active-ahead 暂停；后续视频仍可预热 playlist/key/init/明确 byte-range |
| 冷却 | 8s |
| 去重 | 同一资源目标位置至少前进 15s 才允许下一次 active-ahead |
| 播放保护 | 播放器 preparing/buffering 时取消预热；切页后延迟 1.5s 再启动后续视频预热 |

## HLS 安全策略

HLS 不再做任意长度的半截 TS 片段缓存，因为之前出现过 `PesReader Unexpected start code prefix`、音频噪声、画面异常等风险。当前策略是：

- master playlist、media playlist、key、init segment 可进入预热；
- 有明确 `EXT-X-BYTERANGE` 且能完整落入预算的段可缓存；
- 没有明确 byte-range 的普通媒体段默认跳过；
- `ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = false`，后续真机验证稳定后才能打开。
- `ENABLE_HLS_ACTIVE_AHEAD_PRELOAD = false`，因为当前视频 HLS active-ahead 如果只能反复预热 playlist，会和播放读取抢 IO，导致 rebuffer 增多。
- 后续视频 HLS 预热只在当前播放稳定后启动，避免和首帧加载、rebuffer 抢同一个缓存/网络通道。

## UI 显示

`FeedPlaybackState` 新增：

- `bufferedPositionMs`
- `fastSeekableStartMs`
- `fastSeekableEndMs`
- `activeAheadPreloadEndMs`

进度条 secondary progress 使用 `max(fastSeekableEndMs, activeAheadPreloadEndMs)`。其中：

- `fastSeekableEndMs` 来自 ExoPlayer 真实 buffer 位置，表示当前可快速 seek 的安全窗口；
- `activeAheadPreloadEndMs` 来自业务预热任务完成后的目标区间，表示后段已有缓存准备。

## 代码位置

- `android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PreloadModels.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt`
- `android-app/app/src/main/java/com/example/minifeed/feed/VideoFeedAdapter.kt`
