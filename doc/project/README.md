# Nova MiniFeed

抖音风格上下滑短视频 Feed 应用，基于 AndroidX Media3 / ExoPlayer。

## 架构

```
┌─────────────────────────────────────────────────────┐
│                    MainActivity                      │
│  ┌───────────────────────────────────────────────┐  │
│  │          RecyclerView (Vertical Snap)          │  │
│  │  ┌─────────────────────────────────────────┐  │  │
│  │  │         VideoFeedAdapter                 │  │  │
│  │  │  ┌──────────┐ ┌──────────┐ ┌──────────┐ │  │  │
│  │  │  │ Page 0   │ │ Page 1   │ │ Page 2   │ │  │  │
│  │  │  │ PlayerView│ │ (静态UI) │ │ (静态UI) │ │  │  │
│  │  │  │ ← active │ │          │ │          │ │  │  │
│  │  │  └──────────┘ └──────────┘ └──────────┘ │  │  │
│  │  └─────────────────────────────────────────┘  │  │
│  └───────────────────────────────────────────────┘  │
│                         │                           │
│  ┌───────────────────────────────────────────────┐  │
│  │           PlayerSlotCoordinator                │  │
│  │  ┌──────────────────┐ ┌────────────────────┐  │  │
│  │  │ Media3MiniPlayer  │ │Media3PreloadCtrl   │  │  │
│  │  │ (单 ExoPlayer)    │ │ (后N个视频预热)     │  │  │
│  │  └──────────────────┘ └────────────────────┘  │  │
│  └───────────────────────────────────────────────┘  │
│                         │                           │
│  ┌───────────────────────────────────────────────┐  │
│  │               Media3 / ExoPlayer               │  │
│  │  ┌──────────┐ ┌──────────┐ ┌──────────────┐  │  │
│  │  │HLS Source│ │MP4 Source│ │CacheDataSource│  │  │
│  │  └──────────┘ └──────────┘ └──────────────┘  │  │
│  │                      │                        │  │
│  │  ┌──────────────────────────────────────┐    │  │
│  │  │     SimpleCache (512MB LRU 磁盘)      │    │  │
│  │  └──────────────────────────────────────┘    │  │
│  └───────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────┘

启动流程:
  CatalogRepository → ResourceDiscoveryService (探针验证)
    → selectOnePerContent (按内容去重)
    → CatalogRepository.buildFeed (10K 条, 轮次随机)
    → VideoFeedAdapter + PlayerSlotCoordinator
```

## 运行

```powershell
# 构建
gradle :app:assembleDebug

# 测试
gradle :app:testDebugUnitTest
```

## 功能勾选表

| 编号 | 功能 | 状态 | 说明 |
|------|------|------|------|
| A1 | 上下滑无限视频流 | ✅ | RecyclerView + PagerSnapHelper, 10K 条 Feed |
| A2 | 播放/暂停/进度条/倍速 | ✅ | 点击暂停, 长按2x, SeekBar 拖拽 |
| A3 | 视频解码与渲染 | ✅ | Media3/ExoPlayer (路线变更, 已确认) |
| A4 | 点赞/评论 UI | ✅ | 本地 SharedPreferences 持久化 |
| A5 | 视频列表数据 | ✅ | 8 种不同视频, 多 CDN 源 |
| A6 | 智能预加载 | ✅ | HLS segment 级预热, 分层预加载量, see docs/preload-strategy.md |
| A7 | 三级缓存 | ✅ | 内存(Media3 buffer) + 磁盘(SimpleCache 512MB LRU) + 网络(OkHttp) |
| A8 | 边下边播 | ✅ | Media3 progressive MP4 + HLS segment streaming + MOOV 预缓存 |
| A9 | 1 万条流畅滑动 | ✅ | RecyclerView 优化 (stableIds, no animator, fixed size) |
| A10 | 弱网降级 | ✅ | HLS adaptive track selection + DefaultTrackSelector |
| A11 | 后台释放恢复 | ✅ | onPause snapshot + release, onResume restore |

## 资源列表

| # | 内容 | 类型 | 来源 |
|---|------|------|------|
| 1 | Big Buck Bunny | HLS | Mux CDN |
| 2 | Tears of Steel | HLS | Unified Streaming |
| 3 | Angel One | HLS | Google Shaka |
| 4 | BipBop | HLS | Apple CDN |
| 5 | 测试图案 001 | HLS | Mux CDN |
| 6 | DK 转盘 | HLS | Mux CDN |
| 7 | Jellyfish 水母 | MP4 | test-videos.co.uk |
| 8 | W3Schools 测试视频 | MP4 | w3schools.com |

6/8 支持 HLS 多码率自适应 (A10).

## 模块结构

```
com.example.minifeed/
├── data/          数据模型 + 目录解析 + Feed 生成 + 去重排序
├── discovery/     资源发现 + URL 探针 + 安全校验
├── feed/          视频 Feed 适配器 + 页面 UI (PlayerView, SeekBar, 评论)
├── playback/      播放核心 (Media3MiniPlayer, PlayerSlotCoordinator, 预加载)
├── media/         缓存管理 (SimpleCache), 源工厂, 缓存键规范化
├── metrics/       指标上报 (Logcat + JSONL 文件)
└── util/          通用工具 (dp, 时长格式化, 命中检测)
```

## 文档索引

| 文档 | 说明 |
|------|------|
| [README.md](README.md) | 项目概述 |
| [AI_USAGE.md](AI_USAGE.md) | AI 使用记录 (6 案例) |
| [DECISIONS.md](DECISIONS.md) | 架构决策记录 (4 ADR) |
| [BUGFIX.md](BUGFIX.md) | 踩坑记录 (5 问题) |
| [docs/preload-strategy.md](docs/preload-strategy.md) | A6 预加载策略 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 详细架构设计 |
| [docs/IMPLEMENTATION_REPORT.md](docs/IMPLEMENTATION_REPORT.md) | 实现报告 |
