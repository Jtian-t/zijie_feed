# MISSING_MATERIALS.md - 缺失材料说明

本文列出当前仓库中仍未完全满足交付清单的材料，避免把“代码路径存在”误写成“验收证据已经完整”。

## 1. Git commit 数量不足

交付清单要求：Git 仓库 ≥ 30 个有意义 commit。

当前仓库实际历史：

```text
0216617 feat: self-implemented OkHttp RetryInterceptor
dc3feb5 feat: adaptive bandwidth + preload enhancement — two-round repair
cf66df3 Save Media3 preload buffering improvements
e8071d7 Initial version
```

当前只有 4 个 commit。历史 commit 不能凭空补造为真实开发过程，因此该项无法通过文档补齐。后续如继续开发，应按功能拆分提交，例如：

- feed UI
- 播放控制
- catalog
- 资源探测
- 缓存 key
- 预加载
- 弱网策略
- 生命周期恢复
- metrics
- 性能证据
- 文档整理

## 2. Demo 视频缺失

交付清单要求：5-10 分钟功能演示视频。

当前仓库中未发现可提交的 Demo 视频文件。已有可用于制作 Demo 的材料包括：

- `android-app/minifeed-main-final.png`
- `android-app/minifeed-comment-final.png`
- `android-app/minifeed-comment-keyboard-final.png`
- `perf-evidence/20260610-005709/after-swipes-screen.png`
- `outputs/019eb1ac-e602-7391-a342-c8e8f415dee7/presentations/minifeed-defense/output/MiniFeed项目答辩-自研到Media3.pptx`
- `outputs/manual-20260611-minifeed-architecture-ai/presentations/minifeed-architecture-ai/output/MiniFeed架构设计与AI协作答辩.pptx`

建议 Demo 视频结构：

| 时间 | 内容 |
|---|---|
| 0:00-0:40 | 项目介绍与原题约束说明 |
| 0:40-2:00 | 上下滑 Feed、播放/暂停、进度条、倍速 |
| 2:00-3:00 | 点赞、评论、本地状态 |
| 3:00-4:00 | 资源 catalog、1 万条 Feed、URL 探测 |
| 4:00-5:30 | 缓存、预加载、后台恢复 |
| 5:30-7:00 | Perfetto/gfxinfo 性能证据 |
| 7:00-8:00 | Media3 路线与自研播放内核约束差异 |

## 3. A5 资源数量仍需扩充

交付清单要求：mock JSON 包含 100+ HLS/MP4 URL。

当前项目有 catalog、URL probe 和 1 万条 Feed 身份生成逻辑，但可信可播放 URL 数量仍需继续扩充。建议只添加版权和稳定性明确的公开测试资源，避免爬取短视频平台或未经授权的媒体地址。

## 4. A10 弱网降级证据不足

当前已有 `WeakNetworkPolicy` 和带宽估计策略，但缺少限速环境下的清晰度/码率切换截图或日志。

建议补充：

- 使用 Android Studio Network Profiler、路由器限速或系统网络限速工具。
- 记录 selected track、height、bitrate、bandwidth estimate。
- 提交弱网前后日志和截图。

## 5. A1/A7/A8/A11 仍可加强

| 项目 | 当前情况 | 建议补充 |
|---|---|---|
| A1 首帧 | 有播放路径，缺批量首帧统计 | 汇总 `first_ready` metrics |
| A7 缓存 | 有 `SimpleCache` 与 LRU，缺重复观看命中率 | 提交 cache hit/miss 报告 |
| A8 边下边播 | Media3 支持，缺专项日志 | 提交 MP4/HLS cache span、seek 日志 |
| A11 后台恢复 | 有代码和部分日志 | 提交恢复耗时、恢复位置、资源释放日志 |

## 结论

当前仓库已经补齐主要 Markdown 交付材料、性能报告和架构图入口；真正无法由整理工作补齐的是历史 commit 数量和 Demo 视频。其余性能证据可以通过继续真机采集逐步补强。
