# DECISIONS.md - 架构决策记录

本文使用 ADR 风格记录 Nova MiniFeed 的关键架构决策。

## ADR-001：使用 Media3/ExoPlayer 作为播放核心

状态：已采纳。

决策：当前实现使用 AndroidX Media3 / ExoPlayer 负责 MP4/HLS 播放、解码、渲染、seek、倍速、缓存接入、ABR 和播放器生命周期。

背景：自研 `MediaExtractor + MediaCodec + AudioTrack + HLS segment reader` 路线在 HLS 首帧、音频倍速、seek、弱网、后台恢复和缓存一致性上维护成本过高。

影响：

- 提升播放稳定性和工程可维护性。
- 不满足原题 A3 “必须自研 MediaCodec 播放内核，禁用 ExoPlayer”的约束。
- Feed UI、预加载、缓存策略、资源探测和 metrics 仍由项目自研。

## ADR-002：同一时间只保留一个 active player

状态：已采纳。

决策：只有当前可见视频 item 持有真正的 `ExoPlayer`；前后相邻 item 不持有完整播放实例，只做缓存预热。

理由：

- 避免双音频。
- 降低 codec、surface、audio session 和内存压力。
- 保持生命周期清晰，减少滑动切换竞态。

影响：首帧体验依赖 `Media3PreloadController` 的预热效果，而不是第二个 warm player。

## ADR-003：资源发现使用可信 catalog 和轻量 probe

状态：已采纳。

决策：视频资源来自内置 bootstrap catalog 和可配置 HTTPS remote catalog；资源可用性通过轻量 probe 判断。项目不做任意网页爬取，不解析短视频平台页面，不访问私网/本机地址。

理由：

- 课程验收需要可复现资源。
- 全网爬取存在版权、稳定性和安全风险。
- 私网拒绝可降低 SSRF 风险。

影响：A5 的“100+ URL”需要继续扩充可信 catalog，而不是通过爬虫临时拼凑。

## ADR-004：缓存身份使用 normalized URL

状态：已采纳。

决策：缓存和预加载 key 基于 normalized URL / playlist identity，而不是 feed item id。

理由：

- 1 万条 feedId 可能复用同一批真实资源。
- 使用 feedId 会造成重复缓存和重复下载。
- URL 规范化后更容易统计 cache hit/miss。

影响：`CacheKeyNormalizer` 会剥离易变查询参数，并保证同一资源共享磁盘缓存。

## ADR-005：使用固定保守 buffer profile

状态：已采纳。

决策：播放器使用固定的保守 Media3 `DefaultLoadControl` 配置：

| 参数 | 当前值 |
|---|---:|
| `MIN_BUFFER_MS` | 15,000 |
| `MAX_BUFFER_MS` | 90,000 |
| `BUFFER_FOR_PLAYBACK_MS` | 3,000 |
| `BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` | 8,000 |

理由：

- 短视频 Feed 更怕播放中反复卡顿。
- HLS 和弱网场景下需要更稳的缓冲窗口。
- 固定策略便于复现、排障和验收。

## ADR-006：HLS segment warming 默认启用，但验收必须看证据

状态：已采纳，仍需持续验证。

决策：预加载器可以解析 HLS playlist，并预热 key、init segment 和 media segment。

理由：

- HLS 首帧和滑动切换常受 playlist/segment 拉取影响。
- 提前预热能改善下一条起播。

风险：

- 弱网或低端设备上，预热可能与 active playback 争抢网络和磁盘 I/O。
- 必须结合 `first_ready`、`rebuffer_start/end`、cache hit/miss 和 Perfetto 证据判断收益。

## ADR-007：模拟器解码花屏不作为真机主路径失败

状态：已采纳。

决策：模拟器上观察到的第二个视频雪花、画面丢失但音频继续问题，暂按 `media.swcodec` / `c2.goldfish` 软解码器风险记录；真机未复现时不作为产品主路径失败。

理由：

- 2026-06-09 真机 smoke 未复现该问题。
- 模拟器软解码器与真机硬件解码路径差异明显。

影响：仍保留 self-heal、错误日志和 fatal decoder error 保护。

## ADR-008：UI 采用传统 View

状态：已采纳。

决策：主 Feed 使用 `RecyclerView + PagerSnapHelper + PlayerView`，暂不采用 Jetpack Compose。

理由：

- `PlayerView` 与传统 View 生命周期天然匹配。
- 高频滑动、触摸拦截、评论面板、SeekBar 和长按倍速更容易控制。
- 降低 `AndroidView` 嵌入播放器造成的重组和回收复杂度。

## ADR-009：OkHttp 重试使用自研 Interceptor

状态：已采纳。

决策：网络层保留自研 `RetryInterceptor`，对可重试错误做有限次数、带退避的重试。

理由：

- 原题要求 OkHttp 裸用并自己写 Interceptor，禁用 Retrofit 高级封装。
- 重试逻辑属于项目可控的网络韧性能力。

影响：重试必须保持有限次数，避免弱网下放大请求风暴。
