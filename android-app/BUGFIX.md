# BUGFIX.md — Nova MiniFeed 踩坑记录

更新时间：2026-06-09

## 当前状态说明

本文件记录当前 Media3 路线仍然成立的踩坑结论。历史上尝试过的动态 buffer、`lockCurrentTrack()`、全量 seek 重建、回退增强预热等实验，详见 `doc/project/DEBUG_SESSION_2026-06-09.md`；它们不是当前源码的完整现状。

2026-06-09 真机 smoke 结论：模拟器上出现过的第二个视频雪花/画面丢失但声音继续问题，在真机上未复现。当前按模拟器软解码器风险记录。

## Bug #1: 切换视频时音频滋滋声/爆音

**现象**：上下滑切换视频时，偶尔听到短暂滋滋声或爆音。

**根因**：切换 media item 时旧 audio session 和新 session 存在竞态；倍速参数若不指定 pitch，也会增加音频重采样压力。

**当前修复**：

```kotlin
exoPlayer.stop()
exoPlayer.setMediaItem(mediaItem, startPositionMs)
exoPlayer.playWhenReady = playWhenReady
exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
exoPlayer.prepare()
```

**状态**：当前源码已按上述顺序执行。

## Bug #2: 2x 倍速变声

**现象**：长按 2x 后声音变尖。

**根因**：`PlaybackParameters(speed)` 默认 pitch 跟随 speed。

**当前修复**：统一使用 `PlaybackParameters(speed, 1f)` 保持音高。

## Bug #3: Buffer 太激进导致频繁 rebuffer

**现象**：早期参数过小，播放器很快进入 READY，但播放中容易频繁 rebuffer。

**当前修复**：使用固定保守 buffer profile：

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

**说明**：历史调试中尝试过按长短视频动态 buffer 和 300s 长视频窗口，但当前源码未启用。

## Bug #4: 评论输入框和 Feed 手势冲突

**现象**：评论面板打开后，输入框焦点、软键盘和 RecyclerView 触摸拦截可能互相影响。

**当前处理**：

- 评论面板可见时优先让评论面板处理触摸；
- 输入框 touch 时调用 `requestDisallowInterceptTouchEvent(true)`；
- `showComments()` 中延迟请求焦点并显示软键盘。

**待观察**：不同输入法兼容性仍需要真机覆盖。

## Bug #5: 自研 HLS 首帧慢

**现象**：自研 `MediaExtractor + MediaCodec + HLS segment reader` 路线中，HLS 首帧慢且兼容性问题多。

**根因**：自研 HLS 需要处理 playlist、variant、audio rendition、TS/fMP4、timestamp、seek、buffer starvation 等复杂细节。

**当前修复**：迁移到 Media3 HLS 播放核心。该路线不满足原题自研播放内核硬约束，但更适合当前产品稳定性目标。

## Bug #6: 模拟器画面雪花/画面丢失但声音继续

**现象**：模拟器上第二个视频或 seek/variant 切换后，可能出现视频雪花/冻结/画面丢失，但音频继续。

**判断**：结合日志和历史调试，原因更接近 `media.swcodec` / `c2.goldfish` 软解码器在 HLS、variant 切换、seek/flush 或 I/O 竞争下的视频 renderer 异常。

**当前状态**：2026-06-09 用户确认真机未复现。当前按模拟器风险记录，不作为真机主路径失败。

**当前保护**：

- `onVideoCodecError` / 大量 dropped frames / 多次 rebuffer 会触发 `video_self_heal`；
- self-heal 会 `stop()`、重新 `setMediaItem()`、`prepare()`，并限制到 SD 级别；
- fatal decoder error 会触发 skip next。

## Bug #7: HLS 预加载与 active playback 资源竞争

**现象**：HLS segment 级预热可能在弱网或模拟器上和 active playback 抢网络、磁盘 I/O 或 `SimpleCache`。

**当前状态**：当前源码开启 HLS full segment warming 和 HLS active-ahead preload。真机 smoke 正常，但需要 metrics 证明预加载收益没有换来更多 rebuffer。

**验收建议**：

- 对比开启预加载前后的 `first_ready`；
- 统计 `rebuffer_start` / `rebuffer_end`；
- 统计 repeated-view cache hit/miss；
- 在弱网限速下验证是否需要降低预热预算。

## 总结

| 问题 | 当前状态 |
|---|---|
| 音频滋滋声/爆音 | 已通过 stop + prepare 顺序和 pitch=1f 缓解 |
| 2x 变声 | 已修复 |
| 频繁 rebuffer | 已改为固定保守 buffer profile，仍需设备数据 |
| 评论输入 | 已做触摸和焦点处理，仍需多输入法验证 |
| 自研 HLS 慢 | 当前改为 Media3 路线 |
| 模拟器雪花 | 真机未复现，按模拟器风险处理 |
| HLS 预加载竞争 | 当前开启，待 metrics 量化 |
