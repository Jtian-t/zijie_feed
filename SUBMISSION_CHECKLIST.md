# SUBMISSION_CHECKLIST.md - 交付清单

| 材料 | 要求 | 当前状态 | 路径 |
|---|---|---|---|
| 源代码 | Git 仓库，≥ 30 个有意义 commit | 源码已整理；commit 当前只有 4 个 | `android-app/` |
| README.md | 架构图、运行指南、功能勾选表 | 已补齐 | `README.md` |
| AI_USAGE.md | ≥ 5 个 AI 方案案例 + 理由 | 已补齐 6 个案例 | `AI_USAGE.md` |
| DECISIONS.md | ADR 格式关键架构决策 | 已补齐 9 个 ADR | `DECISIONS.md` |
| BUGFIX.md | ≥ 3 个真实踩坑 + 排查过程 + 根因 | 已补齐 8 个问题 | `BUGFIX.md` |
| 性能报告 | Profiler / Perfetto / 内存截图 | 已有 Perfetto、gfxinfo、meminfo、截图；Profiler 截图仍建议补充 | `PERFORMANCE_REPORT.md`、`perf-evidence/` |
| Demo 视频 | 5-10 分钟功能演示 | 当前缺失 | `MISSING_MATERIALS.md` |

## Git 历史状态

当前 commit 数量不足 30 个，该项无法通过一次整理真实补齐。建议后续继续开发时按独立功能点拆分提交，保持每个 commit 可读、可回滚、可解释。

## 推荐提交入口

评审优先阅读顺序：

1. `README.md`
2. `SUBMISSION_CHECKLIST.md`
3. `AI_USAGE.md`
4. `DECISIONS.md`
5. `BUGFIX.md`
6. `PERFORMANCE_REPORT.md`
7. `MISSING_MATERIALS.md`
8. `android-app/`
