# A9 1 万条流畅滑动 — 设计与实现

## 概述

提供 1 万条 Feed 身份, 滑动帧率 ≥ 55fps (95% 帧), 200 次滑动 0 崩溃。

## RecyclerView 优化

```kotlin
// MainActivity.kt
recyclerView.apply {
    layoutManager = LinearLayoutManager(ctx, VERTICAL, false)
    itemAnimator = null              // 禁用动画 — 减少重组
    setHasFixedSize(true)            // 固定尺寸 — 跳过 measure 计算
    overScrollMode = OVER_SCROLL_NEVER // 禁用过度滚动效果
}
```

| 优化项 | 效果 |
|--------|------|
| `itemAnimator = null` | 滑动时不播放 add/remove 动画, 减少主线程负担 |
| `setHasFixedSize(true)` | RecyclerView 尺寸不变 → 跳过 `requestLayout` |
| `overScrollMode = NEVER` | 禁用橡皮筋效果, 减少 overdraw |
| `setHasStableIds(true)` + `getItemId` | RecyclerView 可精确跟踪 item 身份, 避免不必要的 rebind |

## 1 万条 Feed 生成

10,000 条是 **身份** (identity), 不是 10,000 个 Player。

```kotlin
buildFeed(resources, 10_000) {
    // 106 个资源去重后剩 7-8 个唯一视频
    // 第 1 轮: 顺序播放所有唯一视频 (HLS/MP4 交替, 同家族分离)
    // 第 2+ 轮: 每轮随机打乱顺序, 修复相邻同家族
    // → 10,000 条 Feed 身份, 每个对应一个 VideoResource
}
```

## 单 Active Player 策略

关键设计: **只有一个 ExoPlayer**。非当前页只是轻量 UI (封面/静态状态), 不持有播放器。

```
Page N-2: 静态 UI (封面文字)
Page N-1: 静态 UI (释放了 playerView)
Page N:   ExoPlayer + PlayerView ← 唯一 active player
Page N+1: 静态 UI (预加载暖缓存, 但不创建 player)
Page N+2: 静态 UI
```

滑动时:
- 旧 page 的 `PlayerView.player = null` (解除绑定)
- 新 page 的 `PlayerView.player = exoPlayer` (重新绑定)
- ExoPlayer 复用, 只切换 MediaItem

## 性能保障

- **主线程**: 只有 UI 布局和触摸事件, 播放/解码在 Media3 内部线程
- **GC**: 单 player 复用, 不频繁创建/销毁, 减少 GC 压力
- **内存**: 单 player 复用降低 codec/buffer 抖动；具体 heap、codec 和 buffer 峰值仍需用 profiler 或 `gfxinfo` 设备数据补证，不能仅凭代码宣称 `≤50MB`
- **预加载**: 后台 IO 协程, 不阻塞主线程

## 验收标准

- Perfetto/Systrace: 95% 帧 ≥ 55fps
- 200 次滑动 0 crash
- `gfxinfo` 可作为辅助指标

## 实现文件

- [MainActivity.kt](../app/src/main/java/com/example/minifeed/MainActivity.kt) (RecyclerView 配置)
- [CatalogRepository.kt](../app/src/main/java/com/example/minifeed/data/CatalogRepository.kt) (Feed 生成)
- [PlayerSlotCoordinator.kt](../app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt) (单 player 管理)
