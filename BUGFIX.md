# BUGFIX.md - 真实踩坑与排查记录

本文记录 Nova MiniFeed 开发中遇到的真实问题、排查过程、根因判断和当前修复状态。

## Bug #1：切换视频时偶发滋滋声/爆音

现象：上下滑切换视频时，偶尔听到短暂滋滋声或爆音。

排查过程：

1. 先排查系统日志，过滤掉 GMS Binder、Wi-Fi、SatelliteController 等系统噪声。
2. 重点观察 `MiniFeedPlayback`、`ExoPlayer`、`AudioTrack`、`PlayerSlotCoordinator` 日志。
3. 发现问题常出现在切换 media item、旧 session 刚停止、新 session 准备开始的窗口期。

根因：旧 audio session 与新 session 存在短暂竞态；倍速参数如果未固定 pitch，也会增加音频重采样压力。

修复：

```kotlin
exoPlayer.stop()
exoPlayer.setMediaItem(mediaItem, startPositionMs)
exoPlayer.playWhenReady = playWhenReady
exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
exoPlayer.prepare()
```

状态：已缓解，仍需多机型长时间验证。

## Bug #2：长按 2 倍速后声音变尖

现象：长按进入 2x 播放后，声音音调变尖。

排查过程：

1. 检查倍速入口，确认 UI 状态正确。
2. 查看 Media3 `PlaybackParameters` 使用方式。
3. 发现只设置 speed 时，pitch 可能跟随 speed。

根因：未显式固定 pitch。

修复：统一使用：

```kotlin
PlaybackParameters(speed, 1f)
```

状态：已修复。

## Bug #3：buffer 太激进导致播放中频繁 rebuffer

现象：早期参数下首帧较快，但 HLS 或弱网播放中容易反复进入 buffering。

排查过程：

1. 观察 `STATE_READY`、`STATE_BUFFERING` 和 `rebuffer_start/end` 日志。
2. 对比 MP4 与 HLS，HLS 更容易受 segment 拉取影响。
3. 分析短视频场景：用户停留时间短，播放中卡顿比首帧多等几百毫秒更严重。

根因：buffer profile 偏向“尽快起播”，不适合短视频 Feed 的 HLS/弱网场景。

修复：改为固定保守配置。

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

状态：已调整，仍需更多弱网证据。

## Bug #4：评论输入框与 Feed 手势冲突

现象：评论面板打开后，输入框焦点、软键盘和 RecyclerView 触摸拦截互相影响，可能导致输入框无法稳定聚焦或 Feed 被误滑动。

排查过程：

1. 复现评论面板打开、点击输入框、拖动评论区域、返回 Feed 的流程。
2. 检查 View 层级触摸分发。
3. 发现 RecyclerView 仍可能拦截部分输入区域触摸。

根因：评论面板可见时，Feed 主列表和评论输入区域的触摸优先级没有明确隔离。

修复：

- 评论面板可见时优先让评论面板处理触摸。
- 输入框 touch 时调用 `requestDisallowInterceptTouchEvent(true)`。
- 展示评论时延迟请求焦点并显示软键盘。

状态：已修复主要路径，不同输入法兼容性仍需真机覆盖。

## Bug #5：自研 HLS 首帧慢且兼容性差

现象：自研 `MediaExtractor + MediaCodec + HLS segment reader` 路线中，HLS 首帧慢，seek 后容易黑屏或进度变化但画面不动。

排查过程：

1. 检查 playlist 解析、variant 选择、segment 下载、extractor 打开和 codec 配置耗时。
2. 对比 MP4 progressive 与 HLS，HLS 问题更集中。
3. 梳理 HLS 复杂度：TS/fMP4、音视频分离、时间戳、seek、buffer starvation、CDN 响应差异。

根因：短时间内自研完整 HLS 播放链路成本过高，且容易在边界格式上失稳。

修复：迁移到 Media3 HLS 播放核心，项目层只保留 Feed 策略、缓存、资源选择和指标。

状态：产品路线已修复；但该修复不满足原题“禁用成熟播放器”的约束。

## Bug #6：模拟器第二个视频花屏/画面丢失但音频继续

现象：模拟器上第二个视频或 seek/variant 切换后，可能出现画面雪花、冻结、丢失，但音频继续。

排查过程：

1. 查看 `media.swcodec`、`c2.goldfish`、MediaCodec 和 ExoPlayer 日志。
2. 在真机 smoke 中复测。
3. 用户于 2026-06-09 确认真机未复现。

根因判断：更接近模拟器软解码器在 HLS、variant 切换、seek/flush 或 I/O 竞争下的 renderer 异常。

保护措施：

- 监听 `onVideoCodecError`。
- 大量 dropped frames 或多次 rebuffer 时触发 `video_self_heal`。
- self-heal 执行 `stop()`、重新 `setMediaItem()`、`prepare()`。
- fatal decoder error 时跳过当前资源。

状态：按模拟器风险记录，不作为真机主路径失败。

## Bug #7：HLS 预加载与当前播放争抢资源

现象：HLS segment warming 开启后，在弱网或模拟器上可能与 active playback 争抢网络、磁盘 I/O 或 `SimpleCache`。

排查过程：

1. 对比开启预热前后的首帧、rebuffer 和 cache 行为。
2. 查看 `Media3PreloadController` 的任务调度和取消时机。
3. 分析 active item、next item、seek target 的优先级。

根因：预加载收益依赖网络和设备条件；如果不限制优先级，预热可能反过来伤害当前播放。

当前处理：

- active startup 优先级最高。
- seek target 高于 next preload。
- 同一 normalized URL 在同一 generation 只预热一次。
- HLS active-ahead 和 full segment warming 保留，但需要通过 metrics 判断收益。

状态：已做策略保护，仍需弱网 A/B 证据。

## Bug #8：Perfetto trace 只显示 7 秒，不能覆盖 200 次滑动

现象：旧目录 `perf-evidence/20260610-002914/minifeed_200_swipes.perfetto-trace` 在 Perfetto UI 中只显示约 7.21 秒，无法证明 200 次滑动完整过程。

排查过程：

1. 检查 Perfetto UI 时间轴。
2. 判断不是 UI 操作问题，而是采集期间事件量过大，环形缓冲覆盖了前面的数据。
3. 增大 trace buffer 并重新采集。

根因：Perfetto buffer 太小，长时间滑动下 ftrace 事件覆盖。

修复：使用 80s 采集、512mb buffer、1024mb shared buffer 重录。

结果：

- 新 trace：`perf-evidence/20260610-005709/minifeed_200_swipes_full.perfetto-trace`
- 有效 ftrace 时间跨度：79.927614761s
- 200 次滑动耗时：65,578ms
- `gfxinfo` 95th=7ms，Janky frames 1

状态：已修复性能证据采集问题。

## 总结

| 问题 | 当前状态 |
|---|---|
| 切换视频滋滋声/爆音 | 已缓解，需多机型验证 |
| 2x 变声 | 已修复 |
| 频繁 rebuffer | 已改为保守 buffer profile |
| 评论输入冲突 | 已修复主要路径 |
| 自研 HLS 首帧慢 | 产品路线迁移到 Media3 |
| 模拟器花屏 | 真机未复现，按模拟器风险处理 |
| HLS 预加载竞争 | 已做优先级保护，需弱网证据 |
| Perfetto trace 被覆盖 | 已重录完整 trace |
