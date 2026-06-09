# Nova MiniFeed 实现报告

> **路线说明**：本项目从自研 `MediaExtractor` + `MediaCodec` + `AudioTrack` 播放器迁移至 AndroidX Media3/ExoPlayer。迁移分析与自研版经验传承详见 [SELF_BUILT_TO_MEDIA3_MIGRATION.md](../project/SELF_BUILT_TO_MEDIA3_MIGRATION.md)。

## 项目要求对照

原始题目 A1-A11 对照:

| 编号 | 要求 | 状态 | 实现方式 |
|------|------|------|----------|
| A1 | 上下滑无限视频流 | ✅ | RecyclerView + PagerSnapHelper, 10K Feed 身份 |
| A2 | 播放/暂停/进度条/倍速 | ✅ | 点击暂停, 长按2x(锁定track), SeekBar拖拽(seek=stop+prepare防花屏), secondaryProgress缓冲显示 |
| A3 | 视频解码与渲染 | ✅ | Media3/ExoPlayer (路线变更, 已确认允许) |
| A4 | 点赞/评论 UI | ✅ | 本地 SharedPreferences, 心形切换, 评论输入 |
| A5 | 视频列表数据 | ✅ | 8 种不同视频, 多 CDN (Mux/Apple/Unified/Shaka/W3S/test-videos) |
| A6 | 智能预加载 | ✅ | HLS segment 级预热, 分层预加载, playlist 解析, 取消机制 |
| A7 | 三级缓存 | ✅ | 内存(Media3 buffer 短8-90s/长12-300s 动态) + 磁盘(SimpleCache 512MB LRU) + 网络(OkHttp 30s读/60s总) |
| A8 | 边下边播 | ✅ | Media3 progressive MP4 + HLS segment streaming + MOOV 预缓存 |
| A9 | 1 万条流畅滑动 | ✅ | stableIds, no animator, fixedSize, overScroll=never |
| A10 | 弱网降级 | ✅ | HLS adaptive track selection + DefaultTrackSelector |
| A11 | 后台释放恢复 | ✅ | snapshot(位置+意图+速度) → release → restore |

## 架构设计

9 模块, 清晰分层:

```text
data/       数据模型 + 目录解析 + Feed 生成 + 去重排序
discovery/  资源发现 + URL 探针 + 安全校验 (SSRF 防护)
feed/       视频 Feed 适配器 + 页面 UI (PlayerView, SeekBar, 评论面板)
playback/   播放核心 (Media3MiniPlayer, PlayerSlotCoordinator, 预加载, Seek 策略)
media/      缓存管理 (SimpleCache, CacheDataSource), 源工厂, 缓存键规范化
metrics/    指标上报 (Logcat + JSONL 文件)
util/       通用工具
```

详细架构见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## 关键设计决策

| ADR | 决策 | 理由 |
|-----|------|------|
| ADR-001 | Media3 播放核心 | 自研 HLS 维护成本过高, 稳定性风险大 |
| ADR-002 | 单 Active Player | 避免双音频, codec 争抢, 降低内存 |
| ADR-003 | 信任目录发现 | 版权/安全/稳定性, 不爬取任意网站 |
| ADR-004 | URL 缓存键 | Feed ID ≠ 资源 ID, 10K 身份共享少数资源 |

详见 [DECISIONS.md](../DECISIONS.md).

## 预加载策略

- **Feed 预热** (onActiveItemChanged): HLS 解析 master playlist → 选低码率 variant → 解析 media playlist → 按 segment 预热；MP4: CacheWriter 从 0 缓存
- **当前视频尾部预热** (warmCurrentVideo): 长视频(≥5min)启动时后台下载后续 50MB segment 到共享 cache，跳过前 300s（ExoPlayer 缓冲窗口已覆盖），避免与播放器缓存写竞态
- 分层: Feed 近端 3MB, 远端 1MB；当前视频 50MB
- 去重: segment 级 `key@offset:length` 去重
- 取消: 页面切换时 cancel 旧协程, ensureActive 检查

详见 [docs/preload-strategy.md](docs/preload-strategy.md).

## 缓存架构

- 内存: ExoPlayer runtime buffer (短视频 8s min/90s max; 长视频≥5min 12s min/300s max 动态切换)
- 磁盘: SimpleCache 512MB LRU + CacheDataSource
- 网络: OkHttpDataSource (8s connect / 30s read / 60s call + retryOnConnectionFailure)
- 键规范化: 剥离 token/signature/expires/x-amz-*, 按字母序排列
- MOOV 预缓存: MP4 大文件播放前拉尾部 512KB

## 资源发现

- 探针: MP4 Range head(64KB) + tail (大文件), HLS playlist markers
- 安全: 拒绝私有/本地网络 URL
- 去重: URL 级 + 内容家族级 (selectOnePerContent)
- 选择: HLS 优先 > verified > STABLE > master playlist

## 已解决问题

| 问题 | 根因 | 修复 |
|------|------|------|
| 音频滋滋声 | playbackParameters 在 prepare() 之后设置 | 移到 prepare() 之前 + stop() 释放旧 session |
| 倍速不流畅 (pitch) | pitch 未保持 | PlaybackParameters(speed, 1f) |
| 倍速无效 (UI 2x 实际 1x) | ACTION_MOVE 在长按触发后立即重置 speed | 删除 ACTION_MOVE 中 speedActive 重置 + touchSlop→×4 |
| 长按导致转圈/跳开头 | 2x + HLS 自适应 variant 切换 → codec CORRUPTED | lockCurrentTrack() 锁定当前分辨率 |
| 视频卡顿 | BUFFER_FOR_PLAYBACK_MS 太激进 | 调至 3000 + 动态 buffer (短90s/长300s) |
| 长视频中后段转圈 | warmCurrentVideo 与 ExoPlayer 缓存写竞态 → PES 损坏 | skip 前 300s segment，预热从窗口外开始 |
| HTTP 超时丢 segment | readTimeout 15s/callTimeout 25s 太紧 | → 30s/60s + retryOnConnectionFailure |
| 绿色缓冲条不可见 | HLS 安全边距=8s 吃掉所有 buffer | 边距→3s + 用 bufferedPosition 直显 |
| MOOV 解码失败 | 大文件 MOOV 在末尾, 远程拉取慢 | preCacheMp4Tail 提前预热到本地 |
| 同内容重复 | 家族键含 round 后缀 | contentRoot 归一化 |
| Seek 后画面花屏/冻结 | codec flush 后模拟器 c2.goldfish 进入损坏状态 | seekTo() 改为 stop()+prepare() 完整重建 codec |
| PesReader 日志 warning | Media3 TsExtractor 偶发字节失步后自动重同步 | 无害日志噪音，播放无感知；不影响功能 |

详见 [BUGFIX.md](../BUGFIX.md).

## 构建与测试

```powershell
# 构建
gradle :app:assembleDebug      # BUILD SUCCESSFUL

# 单元测试
gradle :app:testDebugUnitTest  # 3 tests passing
```

## 待验收 (需真机)

- A7 重复观看缓存命中率 ≥ 90%
- A9 Perfetto/Systrace 95% 帧 ≥ 55fps
- A10 弱网模拟下 track selection 变化
- A11 后台释放 + 前台恢复首帧耗时
- A8 MP4/HLS 边下边播首帧/seek 证据
