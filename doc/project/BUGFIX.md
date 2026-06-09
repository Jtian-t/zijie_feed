# BUGFIX.md — Nova MiniFeed 踩坑记录

## Bug #1: 切换视频时出现音频滋滋声/爆音

**现象**：上下滑动切换视频时，偶尔听到短暂的滋滋声或爆音。

**根因**：`playbackParameters` 在 `prepare()` 之后设置，旧音频 session 与新 session 切换存在竞态窗口。

**修复**：`playbackParameters` 在 `prepare()` **之前**设置，`pitch=1f` 保持原音高。

---

## Bug #2: 长按 2x 倍速播放效果不流畅

**现象**：长按触发 2x 倍速后，声音变尖细刺耳。

**根因**：`PlaybackParameters(speed)` 默认 `pitch = speed`。

**修复**：`PlaybackParameters(speed, 1f)`。

---

## Bug #3: 视频播放频繁卡顿和 rebuffer

**现象**：播放-卡顿-播放-卡顿的恶性循环。

**根因**：`BUFFER_FOR_PLAYBACK_MS` 太小（原为 500ms），buffer 参数过于激进。

**修复**：MIN_BUFFER→8000, MAX_BUFFER→30000, PLAYBACK→3000, REBUFFER→5000。

**后续改进**：动态 buffer 策略——长视频(≥5min)使用 300s 前瞻窗口。代码已实现但当前回退（见 `DEBUG_SESSION_2026-06-09.md`）。

---

## Bug #4: 评论输入框键盘无法正常弹出

**根因**：`IME_FLAG_NO_EXTRACT_UI` 与部分输入法不兼容 + RecyclerView 触摸拦截竞态。

**修复**：`SHOW_IMPLICIT` + 150ms 延迟。

---

## Bug #5: HLS 视频首帧加载缓慢（自研路线历史）

已迁移到 Media3。

---

## Bug #6: 长视频中后段多次转圈（PES start code 损坏）

**现象**：12 分钟 HLS 长视频中后段频繁 buffering，日志大量 `PesReader: Unexpected start code prefix`。

**根因**：`warmCurrentVideo` 与 ExoPlayer 并发写同一 cache entry → SimpleCache 竞态 → TS 字节流损坏。

**修复**：`warmCurrentVideo` 跳过前 300s segment。增强预热代码已实现但当前回退（模拟器上缓存竞态无法完全消除）。

---

## Bug #7: 长按倍速播放无效——UI 显示 2x 但实际 1x

**现象**：长按触发 2x 后，UI 显示 "2.0x"，但视频立即恢复 1x。

**根因**：`ACTION_MOVE` 中 `if (speedActive) { setSpeed(1f) }` 在倍速触发后 10ms 内取消。长按触发门槛 `touchSlop`(~8dp) 在模拟器上过于苛刻。`longPressRunnable` 可能跨页面污染 speed。

**修复方案（已验证有效，当前未应用）**：
1. 删除 ACTION_MOVE 中 `speedActive` 重置
2. 长按取消门槛 `touchSlop` → `touchSlop * 4`
3. `longPressRunnable` 增加 `!userSeeking` + `activeResourceId` 守卫
4. `onStartTrackingTouch` 调用 `resetSpeed()`

---

## Bug #8: 长按倍速导致解码器崩溃后画面冻结、声音正常

**现象**：2x 倍速 + HLS variant 切换 → codec CORRUPTED → 视频 decoder 崩溃但音频独立运行。

**根因**：模拟器 `c2.goldfish.h264.decoder` 在 2x + variant 切换触发 codec reconfig 时崩溃。

**修复方案（已验证有效，当前未应用）**：`setSpeed(2f)` 时 `lockCurrentTrack()` 锁定当前分辨率。⚠️ 必须在合适时机调用，不能每次 `setSpeed` 都触发 track 重选（会导致音频消失）。

---

## Bug #9: Seek 后画面雪花/冻结，再次 seek 无法恢复

**现象**：拖动进度条后画面卡在雪花帧，再次 seek 无法修复。只有切走切回能恢复。

**根因**：`exoPlayer.seekTo()` 只做 codec flush。模拟器软解码器在 flush 后进入损坏状态。

**修复方案（部分有效，当前未应用）**：`seekTo()` → `stop()` + `setMediaItem()` + `prepare()` 完整重建。⚠️ `playWhenReady` 必须在 `prepare()` 之前设置；`stop()` 前不要设 `playWhenReady = false`（否则音频消失）。

---

## Bug #10: 增强预热导致音频消失和闪帧

**现象**：启用 HLS 解析 + segment 级预热后，视频闪帧、音频消失、app 崩溃（channel unrecoverably broken）。

**根因**：增强预热（HLS playlist 解析 + CacheWriter 写 segment）与 ExoPlayer 的 CacheDataSource 产生 I/O 竞争 → TS 数据损坏。

**修复**：回退到原始简单预热（byte-level，不解析 HLS）。增强预热代码保留在 git 历史中。

---

## Bug #11: 部分视频加载缓慢

**现象**：部分 HLS 源启动前需要长时间转圈等待。

**根因**：原始预热只做简单的 byte 级下载，不解析 HLS playlist 结构。增强预热能加速但引入缓存竞态。

**当前状态**：预热保持原始版本。HTTP 超时已放宽（30s/60s + retry）以减少 CDN 抖动影响。

---

## 总结

| Bug # | 状态 |
|--------|------|
| 1-5 | ✅ 已修复 |
| 6 | ⚠️ 修复方案已验证，当前未应用（模拟器缓存竞态） |
| 7 | ⚠️ 修复方案已验证，当前未应用（代码已回退） |
| 8 | ⚠️ 修复方案已验证，当前未应用（需解决 track 重选副作用） |
| 9 | ⚠️ 修复方案已验证，当前未应用（需解决音频消失副作用） |
| 10 | ✅ 通过回退增强预热修复 |
| 11 | ⚠️ 部分缓解（HTTP 超时放宽），根因需真机验证 |

详见 [DEBUG_SESSION_2026-06-09.md](DEBUG_SESSION_2026-06-09.md) 完整调试记录。
