# Nova MiniFeed 实现报告

## 项目要求理解

原始题目要求 A1-A11：上下滑无限短视频流、播放暂停/seek/倍速、解码渲染、点赞评论、本地 mock catalog、智能预加载、三级缓存、边下边播、1 万条流畅滚动、弱网降级、后台释放恢复。

原始题面禁止 ExoPlayer/IjkPlayer 等成熟播放器，但当前目标已经调整为“让 app 更完善、可用、顺利播放短视频”。因此本实现采用 AndroidX Media3 / ExoPlayer 作为播放核心，并明确这是一条产品化成熟播放器路线，不再满足原题的“自研播放内核”限制。

## 现有自研方案可行性判断

旧方案有可保留的思想：Feed UI、active-only player、catalog 去重、预加载优先级、弱网采样、metrics 和验收报告意识。

旧方案不适合继续作为主播放路径：自研 `MediaExtractor + MediaCodec + AudioTrack + HLS segment reader + local proxy` 在 HLS 首帧、seek、音频倍速、Range/partial cache、生命周期释放恢复上维护成本高，且更难稳定达到 A6-A11 的设备验收。

## 新实现架构

```text
ResourceDiscoveryService
  -> trusted bootstrap / remote JSON catalog
  -> ResourceProbe HEAD/Range/m3u8 lightweight validation
  -> FeedResourceSelector dedupe / source mix / family spread

RecyclerView vertical feed
  -> VideoFeedAdapter
  -> PlayerSlotCoordinator
      -> one active Media3MiniPlayer
      -> Media3PreloadController
      -> lifecycle snapshot release/restore

Media3
  -> ExoPlayer
  -> HLS / progressive MP4
  -> SimpleCache + CacheDataSource + LRU
```

## 已实现能力

- 从零创建 `android-app` Android 工程。
- Media3/ExoPlayer 播放 MP4 与 HLS。
- 单 active player，翻页时 rebind 到当前 `PlayerView`。
- 点击播放/暂停、seek bar、长按 2x speed。
- 本地点赞和评论状态。
- 1 万条 Feed identity 生成。
- `SimpleCache + CacheDataSource` 磁盘缓存，LRU 上限 512MB。
- 后续 2 个资源的 cache warming 预加载。
- 后台 snapshot + release，前台 restore。
- 内置可信 seed catalog，并支持可配置 HTTPS remote catalog。
- 运行时探测资源：HLS playlist marker、MP4 Range header、私网/localhost URL 拒绝、URL 去重。
- 策略单元测试：catalog 解析、cache key normalization、资源去重排序。

## 自动寻找资源的边界

本实现不会自动爬取全网视频，也不会解析 YouTube/TikTok/抖音/快手等平台页面或随机 IPTV 列表。自动寻找资源定义为：从可信 bootstrap catalog、用户/自有 remote JSON catalog 中发现候选资源，经过探测、去重和安全过滤后进入 Feed。

这是为了保证版权、稳定性、安全性和可维护性。

## 验证结果

已通过：

```powershell
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
```

仍需真机/模拟器验收：

- A7 重复观看 cache hit rate >= 90%。
- A8 MP4/HLS 边下边播首帧、seek、跨 segment 证据。
- A9 Perfetto/Systrace，95% 帧 >= 55fps，200 次滑动 0 crash。
- A10 弱网限速下 HLS selected track/bitrate 变化。
- A11 后台 release 与前台恢复首帧耗时日志。
