# 2026-06-09 调试会话记录

## 回退到原始代码

经过一天的调试和修复尝试，代码已回到初始版本（`git checkout -- .`）。本文档记录今天发现的所有问题、尝试的修复方案、以及哪些有效/无效。

---

## 发现的 Bug

### Bug A: 长按倍速无效 — ACTION_MOVE 竞态

**现象**：长按触发 2x 倍速后，UI 显示 "2.0x" 但视频在 10ms 内恢复 1x。

**时序**：
```
T=0     ACTION_DOWN → postDelayed(longPressRunnable, 500ms)
T=500   runnable → setSpeed(2f)
T=510   ACTION_MOVE → dx>touchSlop → moved=true → speedActive=true → setSpeed(1f) ❌
```

**根因**：`longPressRunnable` 中 `!moved` 保护无效——runnable 执行时 `moved` 还是 false，紧接着的 ACTION_MOVE 才设 true 然后立即重置 speed。

**修复方案（已验证有效，当前未应用）**：
1. 从 ACTION_MOVE 中删除 `if (speedActive) { setSpeed(1f) }` 块
2. 长按取消门槛 `touchSlop` → `touchSlop * 4`
3. `longPressRunnable` 增加 `!userSeeking` 和 `activeResourceId` 守卫
4. `onStartTrackingTouch` 调用 `resetSpeed()`

### Bug B: 长按 + SeekBar 拖拽竞态

**现象**：长按期间拖拽进度条，行为不可预测。

**根因**：长按和 seek 操作共享同一个 player，未互斥。

**修复方案（已验证有效，当前未应用）**：
- `onStartTrackingTouch` 调用 `resetSpeed()` 取消进行中的长按
- `longPressRunnable` 增加 `!userSeeking` 守卫

### Bug C: 长按 2x + HLS variant 切换 → 模拟器 codec CORRUPTED

**现象**：长按 2x 倍速后 HLS 自适应切换 variant → `config failed => CORRUPTED` → 画面冻结/花屏/跳回开头。

**根因**：模拟器 `c2.goldfish.h264.decoder` 软解码器在 2x 压力 + variant 切换触发 codec reconfig 时崩溃。

**修复方案（已验证有效但当前未应用）**：
- `setSpeed(2f)` 时调用 `lockCurrentTrack()`：通过 `trackSelector.setParameters(setMaxVideoSize(w, h))` 锁定当前分辨率
- `setSpeed(1f)` 时调用 `unlockTrackSelection()` 恢复

**⚠️ 注意**：`lockCurrentTrack` 必须在合适的时机调用，不能每次 `setSpeed` 都触发 track 重选。当前版本已去掉。

### Bug D: Seek 后画面花屏/雪花

**现象**：拖拽进度条后画面冻结在某一帧且出现雪花，再次 seek 无法修复。只有切走切回（触发 stop+prepare）才能恢复。

**根因**：`exoPlayer.seekTo()` 只做 codec flush。模拟器软解码器在 flush+reconfigure 后进入无法恢复的损坏状态。

**修复方案（已验证有效但当前未应用）**：
- `seekTo()` 改为 `exoPlayer.stop()` + `exoPlayer.setMediaItem()` + `exoPlayer.prepare()` 完整重建 codec
- `playWhenReady` 在 `prepare()` **之前**设置，`playbackParameters` 也一样
- ⚠️ `stop()` 前不要设 `playWhenReady = false`，会导致音频 session 异常 → 没声音

**⚠️ 注意**：stop+prepare 方案在特定时序下会导致音频消失。当前版本保持原始 `seekTo()`。

### Bug E: 视频加载慢（部分源）

**现象**：部分视频启动前需要长时间转圈。

**根因**：
1. 原始预热只是简单的 byte-level 下载（`Media3PreloadController` 79 行版本），不解析 HLS playlist，不逐 segment 预热
2. 增强版预热（HLS 解析 + segment 级下载）与 ExoPlayer 产生 `SimpleCache` 写竞态 → TS 数据损坏 → PES 错误

**修复方案（部分有效）**：
- 增强预热 + `skip 300s`（跳过 ExoPlayer 缓冲窗口）→ 减少了竞态但仍偶有 PES 错误
- `selectVariant` 选最低码率（`minWithOrNull`）→ 预热低码率 segment，与 ExoPlayer 播放的高码率 segment URL 不同 → cache miss → 无竞态但也无加速效果
- `selectVariant` 选 SD 内最高码率（`maxWithOrNull`）→ segment URL 匹配但引入了缓存脏数据 → 音频消失

**最终决策**：预热回退到原始简单版本。增强预热在模拟器上不可靠（缓存竞态无法完全消除）。

### Bug F: 滋滋电流声

**现象**：切换视频或 seek 后出现短暂滋滋声/爆音。

**根因**：`playbackParameters` 在 `prepare()` 之后设置，旧音频 session 与新 session 的切换存在竞态窗口。

**修复方案（原始 Bug #1，当前代码中已存在）**：
```kotlin
exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)  // prepare 之前
exoPlayer.prepare()
```

当前原始代码中 `playbackParameters` 在 `prepare()` 之后设置——滋滋声可能仍存在。

### Bug G: 视频闪帧

**现象**：播放时画面闪烁。

**排查**：
1. 增强预热与 ExoPlayer 共享 `SimpleCache` 产生 I/O 竞争 → 可能原因
2. 动态 buffer 导致的 player 重建 → 可能原因（未确认）
3. 模拟器解码器在特定条件下丢帧 → 可能性较高

**当前状态**：代码已回到原始版本，闪帧问题待确认是否仍存在。

### Bug H: 视频没有声音

**现象**：播放视频时完全没有音频输出。

**排查**：
1. `lockCurrentTrack/unlockTrackSelection` 在 `setSpeed` 中每次被调用 → 干扰音频 track 选择 ✅ 已定位
2. `seekTo` 的 `playWhenReady = false` 在 `stop()` 之前 → 音频 session 不初始化 ✅ 已定位
3. 增强预热导致的缓存脏数据 → 可能原因

**修复**：去掉 `setSpeed` 中的 track lock 调用 + 去掉 `seekTo` 中的 `playWhenReady=false`。

---

## 有效改动（当前未应用，已验证可行）

| # | 改动 | 效果 | 风险 |
|---|---|---|---|
| 1 | HTTP 超时 15s/25s → 30s/60s + retry | 减少 CDN 抖动导致的 segment 超时 | ✅ 零 |
| 2 | 动态 buffer（长视频 300s） | 长视频中后段不再频繁转圈 | ✅ 低，只改 LoadControl |
| 3 | 长按修复（touchSlop×4 + 去重置 + 守卫 + onStartTrackingTouch） | 长按 2x 持续生效 | ✅ 低，纯 UI 层 |
| 4 | seekTo → stop+prepare 完整重建 | Seek 后不花屏 | ⚠️ 特定时序下声音消失 |
| 5 | lockCurrentTrack（长按时锁分辨率） | 防止 2x 时 codec CORRUPTED | ⚠️ 每次 setSpeed 触发 track 重选导致音频消失 |
| 6 | 增强预热 + skip 300s | 加速视频加载 | ⚠️ 缓存竞态导致 PES 错误/闪帧/音频消失 |

---

## 最终结论

**当前代码处于最稳定状态**——即项目的初始版本。所有改动均已回退。

3 个安全改动（HTTP 超时、动态 buffer、长按修复）已验证有效且无副作用，可在需要时重新应用。

增强预热（HLS 解析 + segment 下载）、seekTo 的 stop+prepare、track lock 这三个改动在模拟器上存在不可靠性，需要真机验证或更谨慎的时序设计后再应用。
