# Nova MiniFeed 进阶功能完成度审查报告

更新时间：2026-06-09

## 审查结论

当前项目已经完成 Media3 成熟播放器路线下的短视频 Feed 主功能和 A6-A11 进阶功能代码路径。真机播放 smoke 已确认：先前在模拟器上观察到的第二个视频画面雪花/画面丢失但声音继续的问题，在真机上未复现。因此该问题应记录为模拟器软解码器风险，而不是当前真机主路径失败。

需要强调：这是一条产品化 Media3/ExoPlayer 路线，不是原始题面要求的自研 `MediaCodec + SurfaceView/TextureView + AudioTrack + 本地代理` 路线。若按原题严格验收，A3 与 A8 的硬性技术约束不满足；若按“稳定可用的短视频 Feed”目标验收，当前代码已经覆盖主要功能，但还缺 Perfetto、弱网、缓存命中率、内存峰值等设备量化证据。

## A6-A11 状态

| 项 | 当前实现 | 证据状态 | 待补 |
|---|---|---|---|
| A6 智能预加载 | `Media3PreloadController` 支持 `NEXT_ITEM` 与 `ACTIVE_AHEAD`；切页后延迟启动后续 3 个资源预热；按 normalized URL 去重；播放 busy 时取消预热 | 代码路径已实现，策略文档已更新 | 统计预加载命中、首帧改善和是否引入 rebuffer |
| A7 三级缓存 | L1 `MemoryTierCache`，L2 Media3 `SimpleCache` + LRU，L3 OkHttp/Media3 upstream；内存预算采样 | 代码路径和单元测试已实现 | 重复观看 cache hit rate、heap 峰值 < 200MB、磁盘 LRU 行为 |
| A8 边下边播 | MP4 progressive/HLS 由 Media3 边下边播；`CacheDataSource` 边读边写；MP4 预读尾部 512KB moov 区域 | 产品路线已实现 | 原题要求的自建本地代理未实现；需边播边缓存日志 |
| A9 1 万条流畅滑动 | 10,000 Feed identity、single active player、stable id、禁用 item animator、固定 view cache | 代码优化已实现 | Perfetto/Systrace、95% 帧 >= 55fps、200 次滑动 0 crash |
| A10 弱网降级 | `AnalyticsListener.onBandwidthEstimate` + `WeakNetworkPolicy`；按 poor/moderate/good 限制最低码率和最大高度；记录 `network_quality` | 策略路径已实现 | 弱网模拟下的 selected track/height/bitrate 证据 |
| A11 后台释放恢复 | `onPause` 保存 snapshot 并 `release` player、取消 preload；`onResume` 通过 snapshot 恢复 item/position/play intent/speed | 代码路径已实现 | 后台长停留、恢复首帧耗时、资源释放日志 |

## 基础功能状态

| 项 | 当前实现 | 审查结论 |
|---|---|---|
| A1 上下滑 Feed | RecyclerView + PagerSnapHelper；10,000 条 identity | 功能已实现，首帧指标待统计 |
| A2 播放控制 | 点击暂停/播放、SeekBar、长按 2x | 已实现 |
| A3 解码渲染 | Media3/ExoPlayer + PlayerView | 产品路线已实现；原题自研硬约束不满足 |
| A4 点赞评论 | 本地 `LocalSocialStore` | 已实现 |
| A5 列表数据 | trusted bootstrap catalog + remote catalog + probe + 去重 | 机制已实现；内置资源数量未达到 100+ URL |

## 真机与模拟器差异

已知现象：模拟器上第二个视频可能出现加载慢、画面雪花或视频画面丢失但声音继续。结合日志和历史调试记录，原因更可能是模拟器 `media.swcodec` / `c2.goldfish` 软解码器在 HLS、variant 切换、seek/flush 或缓存 I/O 竞争下进入异常状态。真机 smoke 未复现，说明这不是当前产品主路径阻断问题。

后续仍建议保留以下日志过滤规则：

- 重点看：`MiniFeedPlayback`、`MiniFeedPreload`、`Media3`、`ExoPlayer`、`MediaCodec`、`media.swcodec`、`AndroidRuntime`
- 多数可忽略：`AGTM parsing failed`、`SatelliteController`、GMS Binder、蓝牙 MediaControl 噪声

## 关键风险与建议

- 若目标是原题高分验收，需要重新实现或保留一条自研 `MediaCodec` 播放路径，否则 A3/A8 会被扣为不满足硬约束。
- 若目标是产品稳定性，保持 Media3 路线更合理，后续优先补设备证据而不是回到自研 HLS/AudioTrack 管线。
- 当前 HLS full segment 预热开启，真机 smoke 正常，但弱网/模拟器上可能放大缓存和网络竞争；建议后续用 metrics 证明预热收益，再决定是否降低 HLS 预热 aggressiveness。
- MP4 `preCacheMp4Tail()` 当前在 `prepare()` 中同步执行，某些大 MP4 或慢 CDN 会推迟真正的 `setMediaItem/prepare`，后续可考虑改为异步或仅在预加载阶段执行。

## 已有静态验证

项目已有单元测试覆盖：

- catalog 解析与 Feed 排序；
- cache key normalization；
- 内存 LRU；
- fast seekable window；
- seek/speed/weak network 策略。

现有测试能证明策略函数和基础数据逻辑可用，但不能替代真机播放、性能、弱网和缓存命中率验收。
