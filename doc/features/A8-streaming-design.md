# A8 边下边播 — 设计与实现

## 概述

实现 HTTP Range 请求 + 边下边播, 类似 AndroidVideoCache 思路但基于 Media3 自实现。

## MP4 边下边播

```
Media3 ProgressiveMediaSource
  → 1. Range 请求文件头 → 解析 ftyp/moov atom
  → 2. 如果 moov 在文件末尾 → Range 请求文件尾 → 获取 moov
  → 3. 解析 moov → 得到 codec 配置、帧索引
  → 4. 按播放位置 Range 请求 mdat 数据
  → 5. CacheDataSource 缓存所有请求过的 Range
```

### MOOV 预缓存优化

大 MP4 文件 (>5MB) 的 moov atom 通常在文件末尾。如果不预缓存，Media3 需要先远程拉取尾部才能开始解码 → 首帧慢。

我们的优化: `preCacheMp4Tail()` — 在 `prepare()` 之前通过 CacheDataSource 拉取尾部 512KB 到本地缓存。

```
prepare() 流程:
  → stop old player
  → if MP4 && fileSize > 5MB:
      → HEAD 请求获取 Content-Length
      → CacheDataSource 请求 bytes=[last512KB-]
      → 写入 SimpleCache (异步, 不阻塞 prepare)
  → setMediaItem()
  → prepare() — Media3 需要 moov → 从本地缓存毫秒级读取
```

## HLS 边下边播

HLS 天然支持边下边播——每个 segment 是独立的 .ts/.m4s 文件，播放器按需下载。

```
Media3 HlsMediaSource
  → 1. 下载 master playlist
  → 2. 根据带宽选 variant
  → 3. 下载 media playlist
  → 4. 按顺序下载 .ts/.m4s segment
  → 5. 当前 segment 播完 → 下载下一个
  → 6. CacheDataSource 缓存所有 segment
```

HLS 的 segment 下载天然就是"Range 请求"（每个 segment 是独立的 HTTP 请求），且支持自适应码率（A10）。

## 缓存与边下边播的协同

```
第 1 次播放:
  Segment 1 [网络下载 → 解码 → SimpleCache 缓存]
  Segment 2 [网络下载 → 解码 → SimpleCache 缓存]
  ...

第 2 次播放 (同一视频):
  Segment 1 [SimpleCache 命中 → 零网络 → 解码]
  Segment 2 [SimpleCache 命中 → 零网络 → 解码]
  ...
```

## Buffer 策略

动态按视频时长选择：

| 参数 | 短视频 (<5min) | 长视频 (≥5min) |
|------|---------------|----------------|
| 最小缓冲 | 8s | 12s |
| 最大前瞻缓冲 | 90s | 300s |
| 首帧阈值 | 3s | 3s |
| 卡顿恢复阈值 | 5s | 10s |

长视频 300s 前瞻窗口覆盖播放点前方 5 分钟内容，避免中后段 buffer 耗尽。HTTP 超时：30s read / 60s call + retryOnConnectionFailure，减少 CDN 抖动导致的 segment 超时。

## Seek 策略

Seek 使用 `stop()` + `prepare()` 完整重建 codec，而非 `seekTo()` 的轻量 flush。模拟器 `c2.goldfish.h264.decoder` 在 flush 后进入损坏状态（画面花屏/冻结），只有彻底销毁重建 codec 实例才能恢复。代价是 seek 延迟增加 ~300-500ms。

## 实现文件

- [Media3MiniPlayer.kt](../app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt) (preCacheMp4Tail, prepare 流程, 动态 buffer)
- [Media3CacheManager.kt](../app/src/main/java/com/example/minifeed/media/Media3CacheManager.kt) (CacheDataSource, HTTP 超时)
- [Media3SourceFactory.kt](../app/src/main/java/com/example/minifeed/media/Media3SourceFactory.kt) (HLS/MP4 source 创建)
