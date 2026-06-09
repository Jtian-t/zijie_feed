# A8 边下边播设计与当前状态

更新时间：2026-06-09

## 范围说明

当前实现使用 Media3 progressive MP4 / HLS 与 `CacheDataSource` 完成边下边播和边播边缓存。这是一条产品化 Media3 路线，不是原题要求的自建本地 HTTP 代理路线。

因此：

- 产品能力：MP4/HLS 可以按需拉取、播放并写入 `SimpleCache`。
- 原题硬约束：未实现类似 AndroidVideoCache 的自建本地代理，严格按原题验收时 A8 技术约束不通过。

## MP4 边下边播

```text
Media3 ProgressiveMediaSource
  -> 通过 upstream DataSource 按需请求 MP4 数据
  -> CacheDataSource 优先读取 SimpleCache
  -> cache miss 时走 OkHttp upstream
  -> 网络数据边返回给播放器，边写入 SimpleCache
```

### MP4 尾部 moov 预缓存

`Media3MiniPlayer.prepare()` 中对 MP4 执行 `preCacheMp4Tail()`：

```text
if MP4:
  HEAD 获取 Content-Length
  如果文件大于 5MB:
    读取尾部 512KB
    写入 SimpleCache
```

这个优化用于处理 moov atom 位于文件尾部的大 MP4，减少播放器准备阶段再次远程拉取尾部元数据的概率。

当前注意点：`preCacheMp4Tail()` 是同步调用，发生在 `setMediaItem()` 和 `prepare()` 之前。慢 CDN 或 HEAD/Range 变慢时，它可能推迟真正的播放准备。后续可把该逻辑前移到预加载阶段，或改成异步且不阻塞 active item prepare。

## HLS 边下边播

HLS 本身以 playlist + segment 为单位拉流：

```text
HlsMediaSource
  -> 下载 master/media playlist
  -> 选择 variant / audio rendition
  -> 按播放进度请求 segment
  -> CacheDataSource 命中则读缓存
  -> miss 则走网络并写入 SimpleCache
```

项目额外提供 HLS 预热逻辑：解析 playlist，并在预算内缓存 key、init segment 和媒体 segment。该逻辑能提升后续播放命中率，但也可能在弱网或模拟器上和 active playback 争抢 I/O，需要用 metrics 验证收益。

## Buffer 策略

当前代码使用固定 buffer 参数：

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

历史调试中曾尝试按长短视频动态切换 buffer，但当前源码未启用动态 buffer。

## Seek 策略

当前 seek 分两种：

- 在 fast-seekable window 内：使用 `exoPlayer.seekTo()`。
- HLS 且目标不在预加载窗口内：执行 `stop()` + `setMediaItem(resource, position)` + `prepare()` 重建播放项。

模拟器上 `c2.goldfish` 软解码器可能在 seek/flush/reconfigure 后出现雪花或冻结；2026-06-09 真机 smoke 未复现该问题。

## 验收证据待补

- MP4/HLS 播放过程中的 cache hit/miss 或 cache span 证据。
- 首播与重复播放的网络字节对比。
- seek 到已缓存区间和未缓存区间的耗时对比。
- 断网/弱网下边播边缓存行为。

## 实现文件

- `android-app/app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt`
- `android-app/app/src/main/java/com/example/minifeed/media/Media3CacheManager.kt`
- `android-app/app/src/main/java/com/example/minifeed/media/Media3SourceFactory.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt`
