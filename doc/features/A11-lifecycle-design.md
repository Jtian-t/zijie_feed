# A11 后台释放恢复设计与当前状态

更新时间：2026-06-09

## 目标

App 进入后台时释放播放器、解码器、音频和 Surface 绑定资源；回到前台时恢复到正确的视频、位置、播放意图和速度。

当前实现基于 Media3/ExoPlayer 的 `release()` / 重建流程，不是自研 `MediaCodec` 直接释放流程。

## 快照结构

```kotlin
data class PlaybackSnapshot(
    val index: Int,
    val resourceId: String,
    val positionMs: Long,
    val playWhenReady: Boolean,
    val speed: Float
)
```

## 当前生命周期流程

```text
MainActivity.onPause()
  -> PlayerSlotCoordinator.onBackgrounded()
      -> player.snapshot(activeIndex)
      -> log background_release
      -> player.release()
          -> progressJob.cancel()
          -> active PlayerView.player = null
          -> ExoPlayer.release()
          -> activeResource = null
      -> preloader.cancel()

MainActivity.onResume()
  -> PlayerSlotCoordinator.onForegrounded()
      -> 如果 snapshot 对应页面仍 attached
      -> log foreground_restore
      -> selectPage(snapshot.index, "foreground-restore")
      -> Media3MiniPlayer.prepare(..., snapshot.positionMs, snapshot.playWhenReady, snapshot.speed)
```

## 边界保护

`selectPage()` 只在快照 index 和 resource id 均匹配当前 item 时恢复旧位置：

```kotlin
val restore = snapshot?.takeIf {
    it.index == index && it.resourceId == item.resource.id
}
```

如果资源列表变化、页面未 attached 或 index 不匹配，则不会强行恢复旧状态。

## 已实现日志

- `background_release`
- `foreground_restore`
- `release`
- `prepare`
- `first_ready`

这些日志可以用于 A11 验收，但当前仍缺正式设备报告。

## 待验收

- 后台进入后确认不再持有 active `ExoPlayer`。
- 前台恢复后确认 item、position、playWhenReady、speed 正确。
- 记录前台恢复到 `first_ready` 的耗时。
- 长时间后台、锁屏、切到其他 app 后恢复。

## 实现文件

- `android-app/app/src/main/java/com/example/minifeed/MainActivity.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PlayerSlotCoordinator.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/PlaybackModels.kt`
