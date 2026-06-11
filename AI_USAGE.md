# AI_USAGE.md - AI 辅助开发记录

本文记录 Nova MiniFeed 开发中使用 AI 辅助分析、方案设计和排障的案例。每个案例都包含 AI 给出的方案、是否采纳以及理由。

## 案例 1：是否从自研播放管线迁移到 Media3/ExoPlayer

背景：原题要求禁用 ExoPlayer/IjkPlayer 等成熟播放器，直接基于 `MediaExtractor + MediaCodec + AudioTrack + HLS segment reader + local proxy` 自研播放内核。但项目在 HLS 首帧、seek、音频倍速、缓存一致性、后台恢复和弱网处理上维护成本很高。

AI 方案：保留 Feed UI、预加载策略、资源发现、缓存调度和 metrics，将播放内核迁移到 AndroidX Media3 / ExoPlayer，并拆分为 `Media3MiniPlayer`、`Media3SourceFactory`、`Media3CacheManager`、`Media3PreloadController` 等模块。

是否采纳：采纳。

理由：

- 自研 HLS 与音频链路在短时间内稳定性风险过高。
- Media3 的 `HlsMediaSource`、`SimpleCache`、`CacheDataSource`、`PlaybackParameters` 能直接覆盖 HLS、缓存、边下边播和倍速。
- 项目仍保留 Feed 调度、资源筛选、缓存 key、预加载优先级、弱网策略和指标采集等自定义工程价值。
- 代价是明确不满足原题“禁用成熟播放器”的硬约束。

对应决策：`DECISIONS.md` ADR-001。

## 案例 2：单 active player 还是多 player 池

背景：短视频 Feed 上下滑时，最直观的做法是为当前页和下一页都准备播放器。但多播放器会带来双音频、codec 竞争、surface 生命周期和内存峰值问题。

AI 方案：

- 方案 A：只保留 1 个 active player，下一页只做 cache warming。
- 方案 B：1 个 active player + 1 个 warm player，高端设备可选。

是否采纳：采纳方案 A。

理由：

- 中端设备上多个 ExoPlayer 同时持有 codec/surface/audio 的风险更高。
- 当前 `PlayerSlotCoordinator` 能保证只有可见 item 绑定 active player。
- `Media3PreloadController` 对下一条做缓存预热，能在不持有第二个播放器的情况下改善首帧体验。

对应决策：`DECISIONS.md` ADR-002。

## 案例 3：视频资源发现使用可信目录而不是全网爬取

背景：项目需要 mock JSON 提供视频列表，也希望自动发现可用视频 URL。全网爬取容易引入版权、稳定性和安全风险。

AI 方案：

1. 使用内置 bootstrap catalog 作为可信种子资源。
2. 支持可配置的 HTTPS remote catalog。
3. 对 URL 做轻量探测：HLS 检查 playlist marker，MP4 检查 Range/响应头。
4. 拒绝私网、本机和不可信地址，避免 SSRF。
5. 不解析 YouTube、TikTok、抖音、快手、IPTV 页面或任意 HTML。

是否采纳：采纳。

理由：

- 可信目录可控、可复现，更适合课程验收。
- 轻量探测能在较低网络成本下提高资源可用性。
- 私网拒绝是必要安全底线。
- 全网爬取不稳定且可能触碰版权问题。

对应决策：`DECISIONS.md` ADR-003。

## 案例 4：缓存 key 使用 URL 规范化而不是 feedId

背景：Feed 生成 1 万条身份，但真实视频资源数量远少于 1 万。若用 feedId 作为缓存 key，会为同一 URL 生成大量重复缓存。

AI 方案：

- 预加载和缓存 key 基于 normalized URL / playlist identity。
- 剥离 `token`、`signature`、`expires`、`x-amz-*` 等易变查询参数。
- 相同 URL 在同一 generation 只预热一次。
- Feed 排序尽量避免相邻 item 使用同一 content family。

是否采纳：采纳。

理由：

- 避免 1 万条 Feed 身份导致磁盘缓存爆炸。
- 提高重复观看命中率。
- 减少重复下载和预加载任务竞争。

对应决策：`DECISIONS.md` ADR-004。

## 案例 5：UI 使用传统 View 而不是 Jetpack Compose

背景：原题允许 Jetpack Compose 或传统 View。项目核心页面是高频滑动的视频 Feed，并需要直接嵌入 `PlayerView`。

AI 方案：优先使用传统 View：`RecyclerView + PagerSnapHelper + PlayerView`。Compose 可作为备选，但 `AndroidView(PlayerView)` 在回收、重建、触摸冲突和播放器生命周期上会增加复杂度。

是否采纳：采纳传统 View。

理由：

- `PlayerView` 与 RecyclerView item 生命周期配合更直接。
- 点击暂停、长按倍速、SeekBar 拖动、评论面板触摸拦截都更容易精细控制。
- 当前项目只有一个复杂主页面，Compose 的声明式收益不如生命周期确定性重要。

对应决策：`DECISIONS.md` ADR-008。

## 案例 6：短视频 buffer 参数从激进首帧改为保守播放

背景：早期 buffer 设置偏小，首帧可以更快进入 READY，但播放中容易反复 rebuffer，尤其 HLS 和弱网场景明显。

AI 方案：将长视频常用的“尽快起播”思路调整为短视频 Feed 的“稍等一下但稳定播放”策略，增加最小 buffer、最大 buffer 和 rebuffer 后恢复门槛。

是否采纳：部分采纳并实测调参。

当前固定配置：

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

理由：

- 短视频用户停留时间短，播放中卡顿比首帧多等几百毫秒更伤体验。
- HLS 和弱网场景需要更保守的缓冲窗口。
- 固定配置比复杂动态配置更容易验收和排障。

对应决策：`DECISIONS.md` ADR-005。

## 总结

| # | AI 方案 | 采纳情况 | 关键理由 |
|---|---|---|---|
| 1 | 自研播放内核迁移到 Media3 | 采纳 | 稳定性和工程可用性优先 |
| 2 | 单 active player | 采纳 | 降低 codec、音频、内存竞争 |
| 3 | 可信 catalog + URL probe | 采纳 | 可控、安全、可复现 |
| 4 | URL 规范化作为 cache key | 采纳 | 避免 1 万条身份重复缓存 |
| 5 | 传统 View UI | 采纳 | PlayerView 生命周期更直接 |
| 6 | 保守 buffer profile | 部分采纳并调参 | 降低 HLS/弱网 rebuffer |
