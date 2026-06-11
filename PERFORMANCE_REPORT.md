# PERFORMANCE_REPORT.md - 性能报告

本文汇总 Nova MiniFeed 当前可提交的性能证据。原始证据文件保留在 `perf-evidence/` 目录中。

## 测试环境

| 项目 | 信息 |
|---|---|
| 测试时间 | 2026-06-10 00:58-01:00 |
| 测试设备 | 23116PN5BC |
| Android 版本 | Android 16 |
| 分辨率 | 1080x2400 @ 420dpi |
| 包名 | `com.example.minifeed` |
| ADB serial | `d88b364a` |
| 证据目录 | `perf-evidence/20260610-005709/` |

## 结论

本次重录 Perfetto 覆盖了 200 次自动滑动全过程，`gfxinfo` 也支持 95% 帧满足 60fps 预算。

关键结果：

| 指标 | 结果 |
|---|---:|
| Perfetto trace 文件大小 | 615,253,191 bytes |
| 有效 ftrace 时间跨度 | 79.927614761s |
| 自动滑动次数 | 200 |
| 200 次滑动耗时 | 65,578ms |
| Total frames rendered | 15,094 |
| Janky frames | 1，0.01% |
| 50th percentile | 5ms |
| 90th percentile | 5ms |
| 95th percentile | 7ms |
| 99th percentile | 13ms |
| Missed Vsync | 0 |
| Frame deadline missed | 1 |

60fps 单帧预算约为 16.67ms。本次 `95th=7ms`、`99th=13ms`，均低于 16.67ms。

## 采集命令

原始命令见：

`perf-evidence/20260610-005709/perfetto-command.txt`

核心命令：

```text
perfetto --background-wait -o /data/misc/perfetto-traces/minifeed_200_swipes_full.perfetto-trace -t 80s -b 512mb -s 1024mb --app com.example.minifeed gfx view input wm am sched freq idle
```

关键调整：

- 采集时长设置为 80s，覆盖 200 次滑动前后余量。
- Perfetto buffer 提升到 512mb。
- shared buffer 设置为 1024mb。
- 保留渲染、输入、调度、频率、窗口和 Activity 相关数据源。

## 旧 trace 问题与修复

旧目录：

`perf-evidence/20260610-002914/minifeed_200_swipes.perfetto-trace`

问题：在 Perfetto UI 中只显示约 7.21s，不能作为 200 次滑动全过程证据。

判断：采集期间事件量过大，环形缓冲覆盖了前段数据。

修复：使用更大的 buffer 和 80s 时长重新采集，生成新 trace：

`perf-evidence/20260610-005709/minifeed_200_swipes_full.perfetto-trace`

## 证据文件清单

| 文件 | 说明 |
|---|---|
| `minifeed_200_swipes_full.perfetto-trace` | 完整 Perfetto trace |
| `trace-duration-validation.txt` | ftrace 时间跨度校验 |
| `perfetto-command.txt` | Perfetto 采集命令 |
| `swipe-loop.txt` | 200 次自动滑动耗时 |
| `after-swipes-gfxinfo.txt` | 帧率与 jank 统计 |
| `after-swipes-meminfo.txt` | 滑动后内存信息 |
| `after-swipes-screen.png` | 滑动后截图 |

## 验收项映射

| 验收项 | 当前证据 |
|---|---|
| A9 1 万条流畅滑动 | 200 次自动滑动、Perfetto trace、gfxinfo |
| 滑动帧率 | `95th=7ms`，`Janky frames=1 (0.01%)` |
| 崩溃率 | 本轮自动滑动未记录崩溃 |
| 内存观察 | 有 `after-swipes-meminfo.txt`，仍建议补 Android Studio Profiler 截图 |
| 后台恢复 | `perf-evidence/20260610-002914/` 中有 lifecycle logcat 与前后台截图 |

## 仍需补充的性能证据

- A1 首帧 `< 800ms` 的批量统计。
- A7 重复观看场景 cache hit rate 与内存峰值 `< 200MB` 的稳定证据。
- A8 MP4/HLS 边下边播的 cache span、seek 和 Range/segment 日志。
- A10 弱网限速下清晰度/码率切换证据。
- Android Studio Profiler 截图或内存曲线截图。
