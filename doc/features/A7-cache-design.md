# A7 三级缓存 — 设计与实现

## 概述

实现内存 + 磁盘 + 网络三级缓存，LRU 淘汰策略，支持断点续传。

## 架构

```
┌─────────────────────────────────────┐
│ 第 1 级: 内存                        │
│ ExoPlayer Runtime Buffer            │
│ 短8-90s / 长12-300s (DefaultLoadControl) │
│ 滑动窗口, 自动淘汰                    │
├─────────────────────────────────────┤
│ 第 2 级: 磁盘                        │
│ SimpleCache + LRU Evictor           │
│ 512MB 上限, 自动淘汰最久未用          │
│ 支持断点续传 (CacheSpan)             │
├─────────────────────────────────────┤
│ 第 3 级: 网络                        │
│ OkHttpDataSource                    │
│ 8s connect / 30s read / 60s call    │
│ 支持 Range 请求, 重定向               │
└─────────────────────────────────────┘
```

## 缓存管线

```
Media3 数据请求
  → CacheDataSource.read()
      ├── 缓存命中 → 直接返回磁盘数据
      └── 缓存未命中 → UpstreamDataSource (OkHttp)
           → 下载 → 写入 SimpleCache → 返回
               └── 下一次相同请求 → 命中
```

## 实现细节

### 磁盘缓存 (SimpleCache)

```kotlin
// Media3CacheManager.kt
val simpleCache = SimpleCache(
    cacheDir = File(cacheDir, "media3-playback-cache"),
    evictor = LeastRecentlyUsedCacheEvictor(512 * 1024 * 1024), // 512MB
    databaseProvider = StandaloneDatabaseProvider(context)
)
```

- **LRU 淘汰**: 超过 512MB 时自动淘汰最久未访问的缓存项
- **断点续传**: `CacheSpan` 记录已缓存的范围, 网络中断后可从断点继续
- **容错**: `FLAG_IGNORE_CACHE_ON_ERROR` — 缓存读取失败时 fallback 到网络

### 缓存键规范化 (CacheKeyNormalizer)

```
原始 URL:
https://cdn.example.com/video.mp4?token=abc123&quality=720p&expires=1700000000

规范化后:
https://cdn.example.com/video.mp4?quality=720p
```

剥离 `token`, `signature`, `expires`, `x-amz-*` 等易变参数，按字母序排列剩余参数。确保同一资源的多次请求命中同一缓存。

### 网络层 (OkHttp)

```kotlin
OkHttpClient.Builder()
    .connectTimeout(8, SECONDS)   // 建立连接
    .readTimeout(30, SECONDS)     // 读取数据 (HLS segment 下载宽容度)
    .callTimeout(60, SECONDS)     // 整体超时
    .retryOnConnectionFailure(true)
```

### 内存层 (ExoPlayer Buffer) — 动态策略

```kotlin
// 短视频 (<5min):
DefaultLoadControl.Builder()
    .setBufferDurationsMs(8_000, 90_000, 3_000, 5_000)

// 长视频 (≥5min):
DefaultLoadControl.Builder()
    .setBufferDurationsMs(12_000, 300_000, 3_000, 10_000)
```

按 `resource.durationMs` 在 `prepare()` 时动态选择。切换时长类别时重建 ExoPlayer 以应用新 LoadControl。长视频 300s 前瞻窗口避免中后段 buffer 耗尽。

## 验收标准

- 重复观看场景缓存命中率 ≥ 90%
- 缓存目录大小 ≤ 512MB
- 断点续传: 网络中断后恢复下载不从头开始

## 实现文件

- [Media3CacheManager.kt](../app/src/main/java/com/example/minifeed/media/Media3CacheManager.kt)
- [CacheKeyNormalizer.kt](../app/src/main/java/com/example/minifeed/media/CacheKeyNormalizer.kt)
- [Media3MiniPlayer.kt](../app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt) (buffer 配置)
