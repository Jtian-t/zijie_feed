# A11 后台释放恢复 — 设计与实现

## 概述

onPause 释放 Codec 等资源，onResume 快速恢复到正确位置和状态。

## 快照结构

```kotlin
data class PlaybackSnapshot(
    val index: Int,           // 当前 page 在 RecyclerView 中的位置
    val resourceId: String,   // 当前播放的资源 ID
    val positionMs: Long,     // 播放位置 (ms)
    val playWhenReady: Boolean, // 是否正在播放
    val speed: Float          // 播放速度 (1f 或 2f)
)
```

## 生命周期流程

```
onPause:
  → PlayerSlotCoordinator.onBackgrounded()
      → player.snapshot(activeIndex)     // 保存快照
          → 记录: index, resourceId, positionMs, playWhenReady, speed
      → player.release()                 // 释放资源
          → progressJob.cancel()         // 停止进度更新
          → tailCacheJob.cancel()        // 停止 MOOV 预缓存
          → playerView.player = null     // 解绑 Surface
          → player.release()             // 释放 ExoPlayer (codec, audio, decoder)
          → player = null
      → preloader.cancel()               // 取消预加载

onResume:
  → PlayerSlotCoordinator.onForegrounded()
      → snapshot?.let { restore ->
          → selectPage(restore.index, "foreground-restore")
              → 重建 ExoPlayer
              → setMediaItem(restore.resource)
              → seekTo(restore.positionMs)
              → playWhenReady = restore.playWhenReady
              → speed = restore.speed
        }
```

## 关键设计

### 完全释放, 完全重建

不是"暂停 Codec", 而是"release 整个 ExoPlayer, 恢复时重建"。理由:
- 释放最彻底, 后台不持有任何硬件资源
- 某些设备上"暂停 Codec"可能不完全释放, 导致其他 app 无法使用硬件解码器
- 重建的延迟可接受 (利用缓存加速)

### 恢复加速

恢复时利用已有缓存:
- MP4: `CacheDataSource` 命中 → 零网络延迟
- HLS: 已缓存的 segment → 跳过下载
- MOOV: 已预缓存 → 无需远程拉取

### 边界保护

```kotlin
// 快照过期检测
val restore = snapshot?.takeIf {
    it.index == index && it.resourceId == item.resource.id
}
```

只有当前页面和当前资源与快照匹配时才恢复。如果用户在后台期间数据变化(如资源列表刷新), 快照自动失效。

## 实现文件

- [PlayerSlotCoordinator.kt](../app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt) (onBackgrounded/onForegrounded)
- [Media3MiniPlayer.kt](../app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt) (snapshot/release/prepare)
- [PlaybackModels.kt](../app/src/main/java/com/example/minifeed/playback/PlaybackModels.kt) (PlaybackSnapshot)
