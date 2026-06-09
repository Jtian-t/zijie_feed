# A7 三级缓存设计

## 目标

实现内存、磁盘、网络三级缓存，并把运行时内存峰值控制在 200 MB 预算内。当前版本完成代码路径和静态校验，真实内存峰值还需要真机或 profiler 验证。

## 三级缓存

| 层级 | 实现 | 用途 | 预算 |
|---|---|---|---:|
| L1 内存 | `MemoryTierCache` | playlist、key、init、小资源 | 24 MB |
| L2 磁盘 | Media3 `SimpleCache` + `LeastRecentlyUsedCacheEvictor` | MP4/HLS 播放缓存、预热数据 | 512 MB |
| L3 网络 | OkHttp + Media3 `CacheDataSource` upstream | 缓存未命中时请求源站 | 15s connect / 30s read / 60s call |

## 200 MB 内存预算

`AdvancedCachePolicy` 定义：

- `MEMORY_PEAK_BUDGET_BYTES = 200 MB`
- `MEMORY_TIER_BYTES = 24 MB`
- `SMALL_RESOURCE_MEMORY_LIMIT_BYTES = 512 KB`

`Media3CacheManager.cacheBudgetSnapshot()` 采样：

- 当前 heap 使用量；
- 历史峰值；
- L1 内存缓存占用；
- L1/L2/总体内存预算。

`memoryPut()` 会在写入前判断 projected heap 是否仍低于 200 MB；超出则拒绝进入 L1，资源仍可进入 L2 磁盘缓存。

## LRU 策略

`MemoryTierCache` 使用 access-order `LinkedHashMap`，超过预算时淘汰最久未访问项。磁盘层使用 Media3 LRU evictor。

## 断点续传

磁盘层依赖 Media3 `SimpleCache` 和 `CacheDataSource`：

- 已缓存 span 可直接复用；
- 未缓存区间继续走 upstream；
- `FLAG_IGNORE_CACHE_ON_ERROR` 保证缓存读异常时回退网络。

## 代码位置

- `android-app/app/src/main/java/com/example/minifeed/media/AdvancedCachePolicy.kt`
- `android-app/app/src/main/java/com/example/minifeed/media/Media3CacheManager.kt`
- `android-app/app/src/test/java/com/example/minifeed/media/MemoryTierCacheTest.kt`
