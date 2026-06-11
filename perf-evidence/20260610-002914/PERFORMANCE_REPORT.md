# MiniFeed 真机性能验收报告

测试时间：2026-06-10 00:29-00:35  
测试设备：23116PN5BC / Android 16 / qcom / 1080x2400 @ 420dpi  
测试包名：`com.example.minifeed`  
测试构建：`installDebug` 后直接在真机运行  
ADB serial：`d88b364a`

## 结论

| 项目 | 标准 | 结果 | 判定 |
|---|---:|---:|---|
| 首帧时间 | < 800ms | 冷启动 `first_ready=439ms` | 通过 |
| 滑动帧率 | 95% 帧 >= 55fps，提交 Perfetto | `gfxinfo` 95th=7ms，约等价 95% 帧 >= 60fps；本目录旧 Perfetto 有效 ftrace 仅 7.21s，已在 `../20260610-005709` 重录全程 trace | gfxinfo 通过，旧 Perfetto 不作为全程证据 |
| 内存峰值 | 单视频播放期间 < 200MB | 200 次滑动后 `TOTAL PSS=196,597KB`，约 192.0MB | 通过但接近阈值 |
| 崩溃率 | 200 次自动滑动 0 崩溃 | 200 次滑动完成，pid 前后均为 14442，未发现 AndroidRuntime/fatal 日志 | 通过 |
| 缓存命中率 | 重复观看 >= 90% | 复播首帧 1534ms -> 385ms，预热 `warmed 0B`，cache 目录稳定 3.1MB | 有缓存旁证，缺直接 hit/miss 埋点 |
| A11 后台恢复 | onPause 释放 Codec，onResume 快速恢复 | `background_release` + `release` + `foreground_restore` 日志齐全，HOT restore WaitTime=64ms | 通过 |

## 关键证据

### 首帧

- `am-start.txt`: cold launch `TotalTime=336ms`, `WaitTime=341ms`
- `startup-logcat.txt`: `first_ready elapsed=439ms`
- `app-metrics-session-20260610-002935.jsonl`: `first_ready elapsed_ms=439`

### 200 次滑动与帧率

- `swipe-loop.txt`: `total_swipes=200 elapsed_ms=60477`
- `pid-before-swipes.txt`: `14442`
- `pid-after-swipes.txt`: `14442`
- `after-swipes-gfxinfo.txt`:
  - Total frames rendered: 13316
  - Janky frames: 1 (0.01%)
  - 50th percentile: 5ms
  - 90th percentile: 5ms
  - 95th percentile: 7ms
  - 99th percentile: 13ms
  - Number Missed Vsync: 0
  - Number Frame deadline missed: 1
- `minifeed_200_swipes.perfetto-trace`: 该旧 trace 文件有效 ftrace 时间跨度仅 `7.213947809s`，原因是默认/较小环形缓冲在 200 次滑动期间被高频事件覆盖，只保留了末尾几秒。它不能作为“覆盖 200 次滑动全过程”的 Perfetto 证据。
- `../20260610-005709/minifeed_200_swipes_full.perfetto-trace`: 已重录，使用 512MB buffer，有效 ftrace 时间跨度 `79.927614761s`，覆盖 200 次滑动全过程。

说明：60fps 的单帧预算约为 16.67ms。本次 `gfxinfo` 95th=7ms，99th=13ms，均低于 16.67ms，因此可作为 95% 帧达到 60fps 的截图证据。

### 内存

- `before-swipes-meminfo.txt`: `TOTAL PSS=144,231KB`
- `after-swipes-meminfo.txt`: `TOTAL PSS=196,597KB`
- `background-meminfo.txt`: `TOTAL PSS=111,520KB`
- `foreground-restore-meminfo.txt`: `TOTAL PSS=143,341KB`

说明：200 次滑动后的单点 PSS 约 192.0MB，低于 200MB 但非常接近阈值。建议报告中写“本次通过，仍需持续观察峰值”。

### 重复观看缓存旁证

冷 cache 复播实验：

- `repeat-cold-logcat.txt`: `first_ready elapsed=1534ms`
- `repeat-cold-cache-du.txt`: cache 增长到 `3.1M`
- `repeat-cold-logcat.txt`: `ACTIVE_AHEAD hls warmed 1413948B`

warm cache 复播实验：

- `repeat-warm-logcat.txt`: `first_ready elapsed=385ms`
- `repeat-warm-cache-du.txt`: cache 仍为 `3.1M`
- `repeat-warm-logcat.txt`: `ACTIVE_AHEAD hls warmed 0B`

说明：这些结果证明重复观看明显受益于缓存，但当前代码没有输出 Media3 cache hit/miss 计数，不能严格计算“缓存命中率 >= 90%”。如需硬性证明，需要补充 CacheDataSource hit/miss 埋点。

### 生命周期恢复

- `lifecycle-logcat.txt`:
  - `background_release item=bbb-mux-hls pos=77071 playWhenReady=true`
  - `release item=bbb-mux-hls`
  - `foreground_restore item=bbb-mux-hls pos=77071 playWhenReady=true`
  - `prepare item=bbb-mux-hls pos=77071`
  - `first_ready elapsed=1925ms`
- `foreground-restore-am-start.txt`: HOT restore `TotalTime=60ms`, `WaitTime=64ms`

说明：后台释放与前台恢复路径有效；但本次前台恢复后首帧为 1925ms，高于首帧标准 800ms。A11 可判定恢复链路通过，若要求“恢复后首帧 < 800ms”，该项需要继续优化。

## 附件清单

- `startup-screen.png`
- `after-swipes-screen.png`
- `foreground-restore-screen.png`
- `after-swipes-gfxinfo.txt`
- `after-swipes-framestats.txt`
- `minifeed_200_swipes.perfetto-trace`，注意：该旧 Perfetto 仅保留末尾约 7.21s，提交截图请改用 `../20260610-005709/minifeed_200_swipes_full.perfetto-trace`
- `after-swipes-meminfo.txt`
- `app-metrics-session-20260610-002935.jsonl`
- `repeat-cold-logcat.txt`
- `repeat-warm-logcat.txt`
- `lifecycle-logcat.txt`

## 未完全覆盖项

- A10 弱网降级：本次没有执行网络限速/丢包实验，只从普通网络下观察到 `network_quality` 和 `variant_switch` 日志。
- 缓存命中率：有复播速度和 `warmed 0B` 旁证，但没有严格 hit/miss 分母，不能给出 90% 命中率数字。
- 原理答辩：这是人工答辩项，本次性能自动化不覆盖。
