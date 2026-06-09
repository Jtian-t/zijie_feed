# A6 智能预加载策略文档

## 概述

Nova MiniFeed 的预加载策略基于 `Media3PreloadController`，利用 Media3 的 `CacheDataSource` 对即将观看的视频资源进行 cache warming。策略的设计目标是：在不显著增加网络带宽和磁盘 I/O 的前提下，减少用户滑动到下一个视频时的首帧等待时间。

## 策略模型

### 角色优先级（从高到低）

| 优先级 | 角色 | 说明 | 预加载量 |
|--------|------|------|----------|
| P0 | ACTIVE_STARTUP | 当前正在播放的视频，由 `ExoPlayer` 自行管理 buffer | 播放器自动 |
| P1 | NEXT_NEAR | 紧邻的下一个视频（activeIndex + 1） | 3 MB |
| P2 | NEXT_FAR | 下下个视频（activeIndex + 2, +3） | 1 MB |
| P3 | CURRENT_TAIL | 当前播放的长视频(≥5min)尾部 segment 预热 | 50 MB, 跳过前 300s |
| P4 | REPEATED_VIEW | 同一资源家族的重复观看（缓存命中验证用） | 不额外预加载 |

### 预加载触发时机

```
用户滑动 → selectPage(targetIndex)
  → player.prepare(currentResource)    // P0: 立即播放
  → preloader.onActiveItemChanged(targetIndex, feedItems)
      → cancel 之前未完成的 feed 预热任务
      → 对 targetIndex+1 做 3MB warm  (P1)
      → 对 targetIndex+2 做 1MB warm  (P2)
      → 对 targetIndex+3 做 1MB warm  (P2)
  → preloader.warmCurrentVideo(currentResource)  // P3: 当前长视频尾部预热
      → 独立 currentVideoJob, 与 feed 预热不互相取消
      → 跳过前 300s segment (ExoPlayer 缓冲窗口已覆盖)
      → 从窗口外开始预热 50MB → 避免缓存写竞态
```

### 预加载取消条件

- 用户滑动到新页面 → 旧预加载任务被 cancel。
- 用户滑动方向变化 → 不再在窗口内的预加载任务被 cancel。
- App 进入后台 → 所有预加载任务被 cancel（`onBackgrounded()`）。

## 关键技术细节

### 1. URL 级去重

预加载 key 使用 `CacheKeyNormalizer.normalize(url)`，不是 `feedItem.feedId`。同一个 URL 在同一个 generation 中只预加载一次，通过 `distinctBy { CacheKeyNormalizer.normalize(it.resource.url) }` 保证。

```
feedItems (10,000 identities)
  → 去重后只有少数唯一的 resource URL
  → 每个唯一 URL 的缓存数据被所有引用该 URL 的 feedItem 共享
```

### 2. CacheDataSource 管线

```
Media3PreloadController
  → CacheDataSource (read)
      → 命中缓存 → 直接返回（无需网络请求）
      → 未命中 → Upstream DataSource (OkHttp) 拉取 → 写入 SimpleCache
```

预加载的数据通过 `DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION` 允许缓存分段，避免因 3MB 连续范围太大而失败。

### 3. 分层预加载量

| 距离 | 预加载量 | 覆盖时长（1Mbps 码率） | 理由 |
|------|----------|------------------------|------|
| +1 (近端) | 3 MB | ~24 秒 | 用户最可能滑到的下一个视频，需要覆盖足够的播放时长 |
| +2, +3 (远端) | 1 MB | ~8 秒 | 用户快速滑动时可能到达，提供首帧和初始 buffer |

### 4. 资源家族分散

`FeedResourceSelector.ordered()` 确保相邻 feedItem 不来自同一 `contentFamilyKey`，避免预加载时对同一 CDN origin 发起过多并发请求。

## 策略限制与未来改进

| 当前限制 | 未来改进方向 |
|----------|--------------|
| 只看 forward（+1/+2/+3），不回看 | 保留 previous item 的缓存热度，支持方向变化 |
| 预加载量与码率无关 | 根据资源 `bitrateKbps` 动态调整预加载字节数 |
| 不考虑当前网络状况 | 集成 `BandwidthEstimator`，弱网时降低预加载量 |
| 固定预加载 3 个 | 根据滑动速度动态调整预加载窗口大小 |
| 不预加载当前位置的前一个 | 考虑用户向上滑的场景 |

## 验收标准

- 滑动到下一个视频的首帧时间 < 缓存命中场景下的本地读取延迟（通常 < 200ms）。
- 预加载不引起当前视频播放的卡顿（网络带宽充足时）。
- 弱网下预加载自动降级（P1 降为 1MB，P2 跳过）。
- 相同 URL 不重复预加载。
