# A6 智能预加载 — 设计与实现

## 概述

实现自定义 N=3 个视频的预加载策略。在用户观看当前视频时，后台对后续视频进行缓存预热，减少滑动切换后的首帧等待时间。

## 策略模型

### 角色优先级

| 优先级 | 角色 | 预加载量 | 触发条件 |
|--------|------|----------|----------|
| P0 | ACTIVE_STARTUP | 由 ExoPlayer 自行管理 | 当前页选中 |
| P1 | NEXT_NEAR | 3 MB | activeIndex + 1 |
| P2 | NEXT_FAR | 1 MB × 2 | activeIndex + 2, +3 |

### 触发与取消

```
用户滑动 → selectPage(targetIndex)
  → player.prepare(currentResource)         // P0: 立即播放
  → preloader.onActiveItemChanged(targetIndex)
      → activeJob?.cancel()                 // 取消上一页的预加载任务
      → warm(item[targetIndex+1], 3MB)      // P1
      → warm(item[targetIndex+2], 1MB)      // P2
      → warm(item[targetIndex+3], 1MB)      // P2

取消条件:
  - 用户滑动到新页面 → cancel 旧协程
  - App 进入后台 → cancel 全部
  - ensureActive() 检查协程是否被取消
```

## HLS 预热流程

这是最复杂的部分。HLS 预热不是简单的"下载 N 字节"，而是需要解析 playlist 结构，按 segment 序列有针对性地预热。

```
warmHls(resource)
  │
  ├── 1. 下载 master playlist (256KB)
  │      → HlsPlaylistParser.parse()
  │
  ├── 2. 识别 playlist 类型
  │      ├── HlsMediaPlaylist (单层) → 直接用
  │      └── HlsMultivariantPlaylist (多层)
  │           ├── selectVariant() → 选最低码率 variant
  │           └── selectAudioRendition() → 独立音频轨
  │
  ├── 3. 下载 media playlist(s) (256KB each)
  │      → video playlist + audio playlist (如有)
  │
  ├── 4. 按 segment 顺序预热 (CacheWriter)
  │      for each segment:
  │        ├── 检查 EXT-X-KEY (加密) → 预热密钥 (16KB)
  │        ├── 计算 byteRange (offset + length)
  │        ├── seen set 去重 (key@offset:length)
  │        └── CacheWriter.cache() → 写入 SimpleCache
  │
  └── 5. 达到 maxBytes 或 segment 耗尽 → 结束
```

## MP4 预热

```
warmMp4(resource)
  → CacheWriter 从 position=0 开始缓存
  → 缓存 maxBytes 字节到 SimpleCache
  → 后续播放时 CacheDataSource 命中 → 零网络延迟
```

## Segment 级去重

```kotlin
val identity = "$cacheKey@$byteOffset:$byteLength"
if (!seen.add(identity)) return  // 已预热, 跳过
```

同一 URL 的同一 byteRange 只预热一次。这对 HLS 尤其重要——video 和 audio playlist 可能引用相同的基础 URL，去重避免重复下载。

## 分层预加载量设计

| 距离 | 量 | 覆盖时长 (1Mbps) | 理由 |
|------|-----|-------------------|------|
| +1 (近端) | 3 MB | ~24 秒 | 用户最可能滑到, 需覆盖足够播放时长 |
| +2/+3 (远端) | 1 MB | ~8 秒 | 覆盖首帧 + 初始 buffer, 用户快速滑动时有效 |

## 当前视频尾部预热

除 Feed 后续视频预热外，`warmCurrentVideo()` 在长视频(≥5min)选中时触发，下载当前视频后续 segment 到共享 `SimpleCache`。

```
selectPage(index)
  → player.prepare(currentResource)
  → preloader.onActiveItemChanged(index)   // Feed 预热 (独立 activeJob)
  → preloader.warmCurrentVideo(resource)   // 当前视频预热 (独立 currentVideoJob)
```

### 避免缓存写竞态

`warmCurrentVideo` 和 ExoPlayer 共享 `SimpleCache`。两者同时下载相同 segment 会导致 cache entry 写入竞态 → TS 字节流损坏 → `PesReader: Unexpected start code prefix`。

修复：跳过前 `CURRENT_VIDEO_SKIP_DURATION_MS`(300s) 的 segment——这些由 ExoPlayer 的缓冲窗口覆盖，预热从窗口之外开始。

```
ExoPlayer 负责:  [segment 0 ──── segment ~150]  ← 300s buffer 窗口
warmCurrentVideo:              [segment 151 ──── 末尾]  ← 50 MiB
```

### 参数

| 参数 | 值 | 说明 |
|------|-----|------|
| CURRENT_VIDEO_MIN_DURATION_MS | 300,000 (5min) | 只对长视频触发 |
| CURRENT_VIDEO_MAX_BYTES | 50 MiB | 单次预热上限 |
| CURRENT_VIDEO_SKIP_DURATION_MS | 300,000 (5min) | 跳过 ExoPlayer 缓冲窗口 |

## 实现文件

- [Media3PreloadController.kt](../app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt)
