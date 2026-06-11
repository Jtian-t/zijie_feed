# MiniFeed Perfetto 重录性能报告

测试时间：2026-06-10 00:58-01:00  
测试设备：23116PN5BC / Android 16 / 1080x2400 @ 420dpi  
测试包名：`com.example.minifeed`  
ADB serial：`d88b364a`

## 结论

旧目录 `../20260610-002914/minifeed_200_swipes.perfetto-trace` 在 Perfetto UI 中只显示 `7.213947809s`，不是 UI 操作问题，而是采集期间事件量过大、环形缓冲覆盖了前面的数据。因此旧 trace 不能作为 200 次滑动全过程的 Perfetto 证据。

本次已重录全程 Perfetto：

- `minifeed_200_swipes_full.perfetto-trace`: `615,253,191` bytes
- 有效 ftrace 时间跨度：`79.927614761s`
- 200 次自动滑动耗时：`65,578ms`
- `gfxinfo` 95th percentile：`7ms`
- Janky frames：`1 (0.01%)`

判定：本次 Perfetto 覆盖 200 次滑动全过程；`gfxinfo` 帧耗时也支持 95% 帧满足 60fps 预算。

## 采集方式

采集命令见 `perfetto-command.txt`：

```text
perfetto --background-wait -o /data/misc/perfetto-traces/minifeed_200_swipes_full.perfetto-trace -t 80s -b 512mb -s 1024mb --app com.example.minifeed gfx view input wm am sched freq idle
```

关键调整：

- 将 Perfetto buffer 从默认级别提升到 `512mb`。
- 采集时长设置为 `80s`，覆盖 200 次滑动前后余量。
- 保留渲染、输入、调度相关数据源，避免无关高频事件挤占缓冲。

## 关键证据

### Perfetto 有效时长

`trace-duration-validation.txt`：

```text
bytes=615253191
ftrace_events_with_ts=12339661
ftrace_duration_s=79.927614761
```

说明：这次不是只看 trace 文件包级 timestamp，而是解析 ftrace event timestamp 的首尾范围；该范围与 Perfetto UI 可视时间轴更一致。

### 200 次滑动

`swipe-loop.txt`：

```text
total_swipes=200 elapsed_ms=65578
```

### 帧率

`after-swipes-gfxinfo.txt`：

```text
Total frames rendered: 15094
Janky frames: 1 (0.01%)
50th percentile: 5ms
90th percentile: 5ms
95th percentile: 7ms
99th percentile: 13ms
Number Missed Vsync: 0
Number Frame deadline missed: 1
```

说明：60fps 单帧预算约为 `16.67ms`。本次 `95th=7ms`，`99th=13ms`，均低于 `16.67ms`。

## 文件清单

- `minifeed_200_swipes_full.perfetto-trace`
- `trace-duration-validation.txt`
- `perfetto-command.txt`
- `swipe-loop.txt`
- `after-swipes-gfxinfo.txt`
- `after-swipes-meminfo.txt`
- `after-swipes-screen.png`

## 截图建议

提交时优先截图：

- Perfetto UI 顶部时间轴，确认总范围约 `00:01:20`。
- `after-swipes-gfxinfo.txt` 中 `Janky frames: 1 (0.01%)`、`95th percentile: 7ms`、`99th percentile: 13ms`。
