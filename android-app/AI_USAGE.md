# AI Usage Notes

本文档记录了 Nova MiniFeed 项目中使用 AI 辅助开发的 ≥5 个案例，包括 AI 给出的方案、我是否采纳、以及理由。

---

## 案例 1：是否从自研播放器迁移到 Media3/ExoPlayer

**背景**：原始项目要求"禁用 ExoPlayer 等高层封装"自研播放内核，但自研 `MediaExtractor + MediaCodec + AudioTrack + HLS segment reader + local proxy` 在 HLS 首帧、seek、音频倍速、缓存和生命周期恢复上维护成本极高。

**AI 给出的方案**：AI 建议保留 Feed UI、预加载策略、Metrics 等有价值的自研部分，但将播放内核替换为 AndroidX Media3/ExoPlayer。AI 提供了详细的 `mature-player-reimplementation-guide.md` 文档，包含架构设计、模块拆分（`Media3MiniPlayer`、`Media3SourceFactory`、`Media3CacheManager` 等）和分阶段实施计划。

**我是否采纳**：✅ **采纳**。

**理由**：
- 自研路线在 HLS、音频倍速、seek 等场景确实存在稳定性问题（详见 `BUGFIX.md` Bug #5）。
- Media3 的 `SimpleCache`、`HlsMediaSource`、`PlaybackParameters` 等 API 能直接覆盖 A7/A8/A10 等进阶需求。
- 保留了 Feed 调度、预加载策略、资源发现等自定义逻辑，项目仍有工程价值。
- 虽然不满足原题"禁用成熟播放器"约束，但项目目标已经调整为"做出可用的短视频 App"。

**关键决策记录**：`DECISIONS.md` ADR-001。


## 案例 2：单 Active Player vs 多 Player 池

**背景**：短视频 Feed 需要上下滑动切换视频。AI 在 `mature-player-reimplementation-guide.md` 中建议只保留 1 个 active `ExoPlayer`，next/previous 只做 cache warming 预加载，不持有完整播放中的 player。

**AI 给出的方案**：AI 提供了 A/B 两种方案：
- A：1 个 active player（稳定性优先）
- B：1 个 active + 1 个 warm player（高端设备可选）

并详细说明了方案 B 的风险：双音频、codec 争抢、中端设备内存/解码压力。

**我是否采纳**：✅ **采纳方案 A**（单 active player）。

**理由**：
- Feed 稳定性是第一优先级。
- 中端设备（骁龙 778G 级别）同时运行两个 ExoPlayer 可能导致硬件解码器不够用。
- `PlayerSlotCoordinator` 的 `attachPage`/`selectPage` 机制配合 `Media3PreloadController` 的 cache warming 已经能在滑动时提供不错的体验。

**关键决策记录**：`DECISIONS.md` ADR-002。


## 案例 3：资源发现策略——信任目录 vs 全网爬取

**背景**：原题要求"mock JSON"提供视频列表，但项目需要自动发现可用资源。AI 建议了一个两层发现策略。

**AI 给出的方案**：
1. 内置 bootstrap catalog（可信种子资源）
2. 支持可配置的 HTTPS remote catalog URL
3. 对每个资源做 lightweight probe（HLS playlist marker 检测、MP4 Range header 探测）
4. 拒绝私有/本地网络 URL（防 SSRF）
5. 不做自动网页爬取——不解析 YouTube/TikTok/抖音/快手/IPTV 等页面

**我是否采纳**：✅ **采纳**。

**理由**：
- 自动爬取全网视频存在版权、稳定性、安全三重风险。
- Lightweight probe（仅下载前 64KB 或检查 playlist marker）兼顾了验证准确性和资源消耗。
- 私有网络拒绝逻辑（`InetAddress` 检查）是安全底线。
- Remote catalog 机制保留了扩展性。

**未采纳的部分**：AI 还建议做"资源健康度评分"和"基于历史播放成功率的优先级"，考虑到复杂度暂时跳过。

**关键决策记录**：`DECISIONS.md` ADR-003。


## 案例 4：缓存键策略——URL 规范化 vs Feed ID

**背景**：Feed 中有 10,000 条 identity（feedId），但只有少数几个真实资源 URL 循环复用。AI 在 guide 中强调"不要把 item id 当 cache key"。

**AI 给出的方案**：
- 缓存和预加载的 key 必须基于 normalized URL，而不是 feed item id。
- 相同 URL 只缓存一份，不同 feedId 共享。
- Normalization 要剥离 token、signature、expires 等易变查询参数。
- 相邻两个 item 不应是同一 content family。

**我是否采纳**：✅ **采纳**。

**理由**：
- 如果按 feedId 缓存，10,000 条 Feed 会尝试缓存 10,000 份副本，磁盘立即爆满。
- `CacheKeyNormalizer` 剥离了 `token`、`signature`、`expires`、`x-amz-*` 等易变参数，确保相同资源的缓存命中。
- `FeedResourceSelector.ordered()` 的 adjacent family 避免逻辑防止用户感知到"重复视频"。

**关键决策记录**：`DECISIONS.md` ADR-004。


## 案例 5：视频页面 UI 架构——传统 View vs Jetpack Compose

**背景**：原题要求"Jetpack Compose **或** 传统 View（任选，需说明理由）"。

**AI 给出的方案**：AI 提供了对比分析：
- Compose 方案：声明式 UI、更少样板代码、与 Coroutines/Flow 天然集成。但 `PlayerView`（AndroidView）在 Compose 中的嵌入存在生命周期问题和额外的 recomposition 开销。
- 传统 View 方案：`PlayerView` 直接作为 `RecyclerView` item，生命周期由 View 系统管理，触摸事件处理更直观。

**我是否采纳**：✅ **采纳传统 View 方案**。

**理由**：
- `PlayerView` 和 `RecyclerView` 的触摸事件协调（点击暂停、长按倍速、滑动翻页、seek bar 拖拽）在传统 View 体系中更直接可控。
- Compose 的 `AndroidView` 包装在频繁的 RecyclerView 回收/重建场景中可能引入性能问题。
- 项目只涉及一个复杂页面（Feed），Compose 的声明式优势不明显。

**未采纳的部分**：AI 还建议用 `ViewPager2` 替代 `RecyclerView + PagerSnapHelper`。我保留了 RecyclerView 方案，因为 `PagerSnapHelper` 更灵活地控制 snap 行为和滑动检测。


## 案例 6：Buffer 参数配置——AI 的初始建议 vs 实际调优

**背景**：视频播放频繁卡顿（BUGFIX.md Bug #3）。

**AI 初始化时给出的 buffer 配置**：`MIN_BUFFER_MS=1500, BUFFER_FOR_PLAYBACK_MS=500`。这是 Media3 官方文档示例的默认值，适用于长视频播放器（YouTube 风格），但对短视频 Feed 过于激进。

**我是否采纳**：❌ **初始采纳了，但后来发现不适合短视频场景，已修正**。

**修正过程**：
- 在真机上观察到频繁 rebuffer 后，AI 帮助分析了 Media3 的 buffer 状态机。
- AI 指出短视频场景（用户停留 5-30 秒）与长视频场景（用户停留数分钟）的 buffer 策略应不同：
  - 短视频：首帧前多攒一些（3 秒），减少播放中的 rebuffer 概率。
  - 长视频：首帧越快越好（500ms），边放边攒。
- 后续又针对 HLS、弱网和频繁切换场景提高了缓冲上限，当前源码固定配置为：
  `MIN_BUFFER_MS=15000, MAX_BUFFER_MS=90000, BUFFER_FOR_PLAYBACK_MS=3000, BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS=8000`。

历史上的 `8000/30000/3000` 是中间调参结果，不再代表当前实现。

**教训**：框架默认参数是为通用场景设计的，不能盲目套用。特别是短视频 Feed 场景——用户随时可能滑走，与其"尽快开始然后卡顿"，不如"稍等一下但流畅播放"。


## 总结

| # | 案例 | AI 方案 | 采纳? | 关键理由 |
|---|------|---------|-------|----------|
| 1 | 迁移到 Media3 | 保留 Feed 层，替换播放内核 | ✅ | 自研 HLS/音频维护成本过高 |
| 2 | 单 Active Player | A: 1 个 / B: 1+1 warm | ✅ (A) | 稳定性优先，中端设备友好 |
| 3 | 资源发现策略 | 信任目录+probe，不爬取 | ✅ | 版权/安全/稳定性 |
| 4 | 缓存键策略 | URL 规范化，非 feedId | ✅ | 10K items 共享少数字资源 |
| 5 | UI 架构选型 | 传统 View vs Compose | ✅ (View) | PlayerView 生命周期更可控 |
| 6 | Buffer 参数 | 初始500ms → 当前15s/90s/3s/8s | ❌→✅ | 短视频场景与弱网/HLS buffer 策略不同 |
