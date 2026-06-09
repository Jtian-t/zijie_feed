# A6 智能预加载策略

更新时间：2026-06-09

## 范围

当前预加载基于 Media3 `CacheDataSource` / `CacheWriter` 做 cache warming。它服务于当前 Media3 产品路线，不是原题自研 `MediaExtractor` / 本地代理路线。

## 优先级模型

| 优先级 | 角色 | 说明 | 当前预算 |
|---|---|---|---:|
| P0 | ACTIVE_STARTUP | 当前正在播放的视频，由 ExoPlayer 自行拉流和缓冲 | 播放器自动 |
| P1 | NEXT_NEAR | 紧邻的下一个视频，`activeIndex + 1` | 8 MB |
| P2 | NEXT_FAR | 下下个视频，`activeIndex + 2/+3` | 3 MB |
| P3 | ACTIVE_AHEAD | 当前视频播放点前方更远区间 | 4 MB |

## 触发流程

```text
用户滑动 -> selectPage(targetIndex)
  -> player.prepare(currentResource)
  -> 立即触发，如果 activeIndex 未变化:
       preloader.onActiveItemChanged(targetIndex, feedItems)
         -> cancel 旧 nextItemsJob
         -> 对 targetIndex+1 做 8MB warm
         -> 对 targetIndex+2/+3 做 3MB warm

播放进度更新 -> onActivePlaybackProgress(resource, position, buffered)
  -> 如果播放器不在 preparing/buffering
  -> 如果 target(position + 45s) 至少领先真实 buffer 12s
  -> 启动 ACTIVE_AHEAD 4MB warm
```

## 去重与取消

- 预加载 key 使用 `CacheKeyNormalizer.normalize(url)`，不是 `feedId`。
- 后续视频窗口用 normalized URL 去重，同一个真实资源不重复预热。
- App 进入后台时取消所有预加载任务。
- 播放器 preparing/buffering 时取消预加载，避免抢首帧或 rebuffer 资源。

## HLS 策略

当前源码开启 HLS playlist/segment 级预热：

- `ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = true`
- `ENABLE_HLS_ACTIVE_AHEAD_PRELOAD = true`
- 解析 master/media playlist；
- 选择接近当前播放高度的 variant，缺省时选低码率 variant；
- 支持 key、init segment、audio rendition 和 media segment 预热；
- segment 身份使用 `key@offset:length` 去重。

已知风险：在模拟器或弱网下，HLS segment 预热可能和 active playback 争抢网络、磁盘 I/O 或 `SimpleCache` 写入。2026-06-09 真机 smoke 未复现第二个视频雪花/画面丢失问题；后续仍需用 metrics 证明预加载没有引入 rebuffer。

## 验收指标

- 滑到下一条后的 `first_ready` elapsed 相比无预加载更低。
- 预加载期间 active item 的 `rebuffer_start` 不增加。
- 重复观看场景出现 cache hit，网络字节下降。
- 弱网下能根据证据决定是否降低预热预算或关闭 HLS full segment warming。
