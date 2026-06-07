# BUGFIX.md — Nova MiniFeed 踩坑记录

## Bug #1: 切换视频时出现音频滋滋声/爆音

**现象**：上下滑动切换视频时，偶尔听到短暂的滋滋声或爆音，尤其在快速连续滑动时更明显。

**排查过程**：
1. 首先怀疑是 Media3/ExoPlayer 本身的音频渲染问题，添加 `AnalyticsListener` 监听 `onAudioUnderrun` 事件，未发现 underrun。
2. 检查 logcat，发现切换时旧的 `AudioTrack` session 尚未完全释放，新 session 就开始写入数据。
3. 定位到 `Media3MiniPlayer.prepare()` 中切换视频的逻辑：直接调用 `setMediaItem()` + `prepare()`，没有先 `stop()`。
4. 查看 Media3 源码确认：`ExoPlayer.stop()` 会 reset internal playlists、释放 codec 和 AudioTrack 资源；不调用 `stop()` 直接 `setMediaItem()` 时，内部虽然会做清理，但存在竞态窗口。
5. 进一步发现 `PlaybackParameters` 设置在 `prepare()` 之后但没有指定 `pitch` 参数，2x 倍速时默认 pitch=speed，导致音频采样率翻倍，更容易触发 AudioTrack buffer 溢出。

**根因**：
- `ensurePlayer()` 返回已存在的 player 后，没有先 `stop()` 就直接 `setMediaItem()`，旧音频 session buffer 可能污染新 session。
- `PlaybackParameters(speed)` 不保持音高（pitch），导致倍速时采样率变化，增加 AudioTrack 压力。

**修复**（commit: 见 git log）：
```kotlin
// prepare() 中：
exoPlayer.stop()                    // ← 新增：先完全停止旧 session
exoPlayer.clearMediaItems()         // ← 新增：清空旧 playlist
exoPlayer.setMediaItem(mediaItem, startPositionMs)
// ...
exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)  // ← pitch=1f 保持原音高
```

**教训**：切换 MediaItem 时必须先 `stop()`，不能依赖 Media3 的内部清理。倍速播放始终指定 `pitch=1f`。


## Bug #2: 长按 2x 倍速播放效果不流畅

**现象**：长按触发 2x 倍速后，声音变尖细刺耳（类似快进磁带），视频画面也有轻微跳跃感，整体体验不流畅。

**排查过程**：
1. 检查 `Media3MiniPlayer.setSpeed()` 实现：`player?.playbackParameters = PlaybackParameters(speed)`，只传了 speed 没传 pitch。
2. Media3 的 `PlaybackParameters(speed)` 默认 `pitch = speed`，2x 时 pitch 也是 2.0，导致音频频率翻倍，声音变尖细。
3. 确认不是性能问题——在 Profiler 中 2x 倍速播放时 CPU/GPU 使用正常，是音频处理方式的问题。
4. 检查长按检测逻辑：`ViewConfiguration.getLongPressTimeout()` 默认 500ms，且 `moved` 标志在超过 `touchSlop`（约 8dp）后才设为 true，存在滑动时误触发的可能。

**根因**：
- `PlaybackParameters(speed)` 未保持音高，2x 时 pitch=2.0 导致音频失真。
- 长按检测与滑动检测的阈值边界不够清晰。

**修复**：
```kotlin
// setSpeed() 改为：
player?.playbackParameters = PlaybackParameters(speed, 1f)  // pitch=1f 保持原音高
```

**教训**：Media3 的 `PlaybackParameters` 默认行为是 pitch 跟随 speed——这对短视频场景不合适。短视频的 2x 倍速应该是"快放但不变声"，始终传 `pitch=1f`。


## Bug #3: 视频播放频繁卡顿和 rebuffer

**现象**：视频开始播放后，经常播放 1-2 秒就卡住进入 buffering，然后播放几秒又卡住，形成"播放-卡顿-播放-卡顿"的恶性循环。

**排查过程**：
1. 首先怀疑网络问题，用 Charles Proxy 抓包发现下载速度在 2-5 Mbps，对于 720p 视频绰绰有余。
2. 检查 `DefaultLoadControl` 的 buffer 配置，发现 `BUFFER_FOR_PLAYBACK_MS = 500`（只缓冲 500ms 就开始播放）。
3. 理解 Media3 的 buffer 机制：播放器攒够 `BUFFER_FOR_PLAYBACK_MS` 的数据后从 `STATE_BUFFERING` 转到 `STATE_READY` 开始播放。500ms 意味着任何微小的网络抖动（延迟增加 100-200ms）都会导致 buffer 耗尽，触发 rebuffer。
4. 进入 rebuffer 后，`BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1000` 只需要再攒 1 秒数据就恢复，这很容易再次耗尽 → 恶性循环。
5. `MIN_BUFFER_MS = 1500` 也太小，rebuffer 后只保留 1.5 秒 buffer 就开始播放，不足以吸收网络波动。
6. 预加载只有 256KB ~ 2 秒视频数据，而且不进播放器 buffer 管线，对减少卡顿帮助甚微。

**根因**：
- Buffer 参数过于激进：`BUFFER_FOR_PLAYBACK_MS=500` 导致播放器过早开始播放。
- 预加载策略不完善：量太少（256KB），不进播放器管线。

**修复**：
```kotlin
// Buffer 参数调优：
const val MIN_BUFFER_MS = 8_000           // 5000 → 8000：rebuffer 后保留更多数据
const val MAX_BUFFER_MS = 30_000          // 15000 → 30000：允许更大的前瞻缓冲
const val BUFFER_FOR_PLAYBACK_MS = 3_000  // 500 → 3000：首帧前攒够 3 秒
const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000  // 1000 → 5000

// 预加载增强：
const val PRELOAD_ITEM_COUNT = 3          // 2 → 3
const val PRELOAD_BYTES_NEAR = 3MB        // 256KB → 3MB（最近的下一个，约 24 秒）
const val PRELOAD_BYTES_FAR = 1MB         // 新增（更远的，约 8 秒）
```

**教训**：短视频 Feed 场景的 buffer 策略不同于长视频播放器。短视频用户滑动频繁、停留时间短，需要更保守的 buffer（攒更多再开始放），而不是激进地"尽快开始播放"。


## Bug #4: 评论输入框键盘无法正常弹出

**现象**：点击评论按钮后，评论区面板弹出，但输入框不自动获取焦点，键盘不弹出。手动点击输入框有时键盘弹出又立即收起。

**排查过程**：
1. 检查 `showComments()` 方法，使用了 `SHOW_IMPLICIT` + 120ms 延迟后 `SHOW_FORCED` 的双重策略。
2. `windowSoftInputMode` 设置为 `adjustResize|stateHidden`，`stateHidden` 会在 Activity 启动时隐藏键盘，但不影响运行时。
3. 根因定位：评论区 `LinearLayout` 设置了 `requestDisallowInterceptTouchEvent(true)`，这阻止了父 `RecyclerView` 拦截触摸事件。但问题在于输入框的 `onTouchEvent` 触发了 `requestDisallowInterceptTouchEvent`，而此时焦点尚未完全转移到输入框。
4. 进一步发现 `CommentEditText.onCreateInputConnection()` 中修改了 `EditorInfo`，但 `IME_FLAG_NO_EXTRACT_UI` + `IME_ACTION_NONE` 组合在某些输入法（如百度输入法、Gboard 旧版本）上会导致键盘不弹出。
5. 最终确认是输入法兼容性问题 + RecyclerView 的触摸事件拦截竞争。

**根因**：
- `IME_FLAG_NO_EXTRACT_UI` 与部分输入法不兼容。
- `RecyclerView` 的触摸拦截与评论区输入框的焦点请求存在竞态。
- `stateHidden` 不影响运行时键盘，但双重 `showSoftInput` 策略本身是 workaround 而非 root fix。

**修复**：
```kotlin
// showComments() 中的键盘弹出改为：
commentInput.post {
    commentInput.requestFocus()
    commentInput.isFocusableInTouchMode = true
}
commentInput.postDelayed({
    val imm = context.getSystemService<InputMethodManager>()
    imm?.showSoftInput(commentInput, InputMethodManager.SHOW_IMPLICIT)
}, 150L)
```

**教训**：Android 输入法兼容性是老问题。`SHOW_FORCED` 过于激进，`SHOW_IMPLICIT` + 延迟 150ms 是更稳妥的策略。另外应避免在 `onCreateInputConnection` 中过度修改 `EditorInfo`。


## Bug #5: HLS 视频首帧加载缓慢（自研路线历史）

**现象**（自研播放器路线，现已迁移到 Media3）：使用自研 `MediaExtractor + MediaCodec` 播放 HLS 时，`Loading 0:00 / 0:30` 长时间不变化，首帧经常超过 5 秒。

**排查过程**：
1. 自研管线流程：解析 m3u8 playlist → 选择 variant → HTTP 下载 TS segment → MediaExtractor 解析 TS → MediaCodec 解码 → Surface 渲染。
2. 每个环节都有延迟：m3u8 解析需 200-500ms，TS 下载 800-2000ms，extractor 打开 300-600ms，codec 配置 200-400ms。
3. 公共 HLS 资源中 TS/fMP4 混合、音视频分离、DTS/PTS 时间戳不一致等问题进一步拖慢。
4. 最终决定迁移到 Media3（见 `DECISIONS.md` ADR-001），因为自研 HLS 播放管线维护成本远高于产品价值。

**根因**：自研 HLS 播放需要处理 playlist 解析、variant 选择、segment 下载、TS demux、codec 配置等一系列 Media3 已内置的能力。每步的手动实现都引入了不必要的延迟。

**修复**：采用 AndroidX Media3/ExoPlayer 替代自研播放管线（当前路线）。

**教训**：HLS 的复杂性远超"下载 m3u8 和 TS 文件"。playlist 更新、variant/rendition、fMP4/TS、init segment、discontinuity、timestamp normalization、seek 到 segment、audio/video demux、buffer starvation、extractor EOF 语义——这些都是 Media3 已成熟处理的领域。
