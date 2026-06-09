# A10 弱网降级设计与当前状态

更新时间：2026-06-09

## 目标

在弱网或反复 rebuffer 时降低视频清晰度和码率压力，减少卡顿。当前实现基于 Media3 HLS adaptive track selection，并叠加项目自定义 `WeakNetworkPolicy`。

## 当前实现

### Media3 自适应播放

HLS master playlist 由 Media3 解析，Media3 会根据带宽和缓冲状态在 segment 边界选择合适 variant。项目在 `DefaultTrackSelector` 初始化时禁用字幕轨，并默认限制到 SD 级别，降低模拟器和中低端设备的解码压力。

### 项目自定义弱网策略

`Media3MiniPlayer` 通过 `AnalyticsListener.onBandwidthEstimate()` 接收带宽估计，并结合 rebuffer 次数和 decoding stall 调用 `WeakNetworkPolicy.update()`。

当前决策：

| 网络质量 | 条件来源 | 决策 |
|---|---|---|
| `UNKNOWN` | 等待带宽估计 | force lowest bitrate, max height 360p |
| `POOR` | 带宽 < 600Kbps 或反复网络 rebuffer | force lowest bitrate, max height 360p |
| `MODERATE` | 600Kbps 到 3Mbps | max height 480p |
| `GOOD` | >= 3Mbps | max height 720p |

策略带有 hysteresis：

- 升级需要 3 个连续样本；
- 降级需要 2 个连续样本；
- variant switch 后进入冷却，避免频繁来回切。

## 日志与证据

当前会记录：

- `bandwidth_estimate`
- `network_quality`
- `network_quality_cooldown`
- `variant_switch`
- `rebuffer_start`
- `decoding_stall`

这些日志可用于弱网验收，但还没有形成 Charles/Network Link Conditioner 或 Android Studio 网络限速下的正式报告。

## 长按倍速与模拟器风险

历史调试中曾尝试 `lockCurrentTrack()`：长按 2x 时锁定当前分辨率，避免 HLS variant 切换触发模拟器 `c2.goldfish` codec reconfiguration 失败。该方案在模拟器上对花屏有帮助，但也可能引入 track 重选副作用，因此当前源码未启用。

2026-06-09 真机 smoke 未复现第二个视频雪花/画面丢失问题，因此当前报告将该现象记录为模拟器软解码器风险，而不是 A10 主路径失败。

## 验收证据待补

- 限速 500Kbps / 1Mbps / 恢复网络的 selected track 或视频高度变化；
- rebuffer 次数与降级前后对比；
- `network_quality` 日志与真实网络条件的对应关系；
- 弱网下预加载是否需要降级或关闭 HLS full segment warming。

## 实现文件

- `android-app/app/src/main/java/com/example/minifeed/playback/WeakNetworkPolicy.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/Media3MiniPlayer.kt`
- `android-app/app/src/main/java/com/example/minifeed/playback/Media3PreloadController.kt`
