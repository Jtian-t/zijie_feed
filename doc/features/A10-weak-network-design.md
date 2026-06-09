# A10 弱网降级 — 设计与实现

## 概述

检测带宽自动切换清晰度，模拟多码率场景。

## 实现策略

### HLS Adaptive Track Selection (主要)

6/8 资源是 HLS master playlist, 每个包含多码率 variant:

| 流 | Variants | 码率范围 |
|-----|----------|----------|
| Big Buck Bunny (Mux) | 5 | 246Kbps ~ 6.2Mbps |
| BipBop (Apple) | 5 | 265Kbps ~ 2Mbps |
| Test 001 (Mux) | 6 | 110Kbps ~ 1Mbps |
| DK Turntable (Mux) | 8 | 198Kbps ~ 2.3Mbps |
| Tears of Steel (Unified) | 5 | 493Kbps ~ 2.5Mbps |
| Angel One (Shaka) | 5 | 100Kbps ~ 1.4Mbps |

Media3 的 `DefaultTrackSelector` 自动根据带宽选择合适的 variant:

```
网络好 → 选高码率 variant (1080p, 6Mbps)
网络差 → 选低码率 variant (240p, 200Kbps)
网络恢复 → 自动升回高码率
```

### 配置

```kotlin
DefaultTrackSelector(appContext).apply {
    setParameters(
        buildUponParameters()
            .setMaxVideoSizeSd()           // 限制最大分辨率 (SD)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)  // 禁用字幕轨
    )
}
```

### 弱网下的预加载策略

```kotlin
// 预加载选最低码率 variant
selectVariant(playlist) {
    // 选 bitrate 最低的 variant
    // 弱网下减少预加载带宽占用
    variants.minBy { it.format.bitrate }
}
```

## 切换流程

```
1. Media3 BandwidthMeter 持续采样下载速度
2. 检测到带宽下降
   → DefaultTrackSelector 切换到低码率 variant
   → HLS 无缝切换 (segment 边界切换, 不中断播放)
3. 检测到带宽恢复
   → DefaultTrackSelector 切换回高码率 variant
```

## 验收

- 弱网模拟 (Charles Proxy / Network Link Conditioner) 限速至 500Kbps
- 验证 selected track bitrate 降低
- 验证恢复带宽后 selected track bitrate 回升
- 切换过程不中断播放 (HLS 天然支持)

## 长按倍速时的 Track 锁定

模拟器 `c2.goldfish.h264.decoder` 软解码器在 2x 倍速 + HLS variant 切换时无法处理 codec reconfiguration，报 `config failed => CORRUPTED` 导致解码管线崩溃。

修复：`setSpeed(speed > 1f)` 时调用 `lockCurrentTrack()`——读取当前视频分辨率，通过 `trackSelector.setParameters(setMaxVideoSize(w, h))` 锁定当前 variant，禁止自适应切换。`setSpeed(1f)` 时调用 `unlockTrackSelection()` 恢复 `setMaxVideoSizeSd()`。

```kotlin
// lockCurrentTrack(): 锁定当前分辨率
trackSelector.setParameters(
    trackSelector.parameters.buildUpon()
        .setMaxVideoSize(currentWidth, currentHeight)
        .build()
)

// unlockTrackSelection(): 恢复自适应
trackSelector.setParameters(
    trackSelector.parameters.buildUpon()
        .setMaxVideoSizeSd()
        .build()
)
```

## 实现文件

- [Media3MiniPlayer.kt](../app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt) (TrackSelector 配置 + lockCurrentTrack)
- [Media3PreloadController.kt](../app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt) (低码率 variant 选择)
