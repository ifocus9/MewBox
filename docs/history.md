# MewBox 个人观影/阅读档案与 WebDAV 云同步实施计划

> **版本**：2.2（定稿）
> **核心目标**：建立独立于播放历史与本地书架的个人永久观影/阅读档案系统，优先适配坚果云 WebDAV，同步观影记录、阅读记录与进度，并同步备份播放历史（断点续播与轨偏好）。
> **架构基线**：严格遵循 `AGENTS.md`（Kotlin + Jetpack Compose Material 3 + Room + DataStore + OkHttp + Kotlinx Serialization + Hilt），**零新增第三方依赖**。

---

## 一、明确范围边界（克制落地）

### 1.1 本期实现范围
1. **双层独立持久化**：
   - **运行态（现有结构保持稳定）**：`history`（断点续播）、`track_preference`（音视频/字幕轨偏好）、`book`（本地 TXT/EPUB 文件与章节索引缓存）。
   - **永久档案态（本次新增）**：`watch_record`（永久观影记录）与 `reading_record`（永久阅读记录），彻底剥离 `configId`、`siteKey`、`vodId` 与本机绝对路径等临时绑定。
   - **两张表严格分离**：清空 `history`、切换或删除订阅源、删除本地电子书文件时，均**不影响**永久档案。
2. **全自动记录采集**：
   - 播放器内基于单调时钟精确累计真实观看时长（拖动进度条、暂停、缓冲不计时），满足阈值自动记录与自动流转「已看」状态。
   - 阅读与听书时自动镜像进度至 `reading_record`（以源文件 SHA-256 为主键），重装后重新导入同一本文件自动精准恢复章节、字符偏移与听书句号。
3. **WebDAV 同步与备份（优先适配坚果云）**：
   - 同步永久档案（`watch_record` + `reading_record` + 档案墓碑）；
   - 同步备份播放历史与轨偏好（`history` + `track_preference` + 历史墓碑）。
4. **设置页集中查看与管理**：
   - 将「观影与阅读记录」统一放入设置页二级页（影音设置与阅读设置均提供入口），页面内通过两段 Tab（`观影记录 | 阅读记录`）切换查看与管理，不改动现有追剧页与书架主界面结构；
   - WebDAV 云同步设置页同样在影音设置与阅读设置均提供入口。

### 1.2 本期明确不做（严控复杂度）
1. **不同步订阅源（`config`）**：订阅源链接不上传、不从 WebDAV 同步（重装后由用户按需自行添加或导入订阅）。
2. **不做本地 JSON / ZIP 文件的手动导出与导入**（全部数据流转通过 WebDAV 完成）。
3. **暂不做 App 内手动标记影片状态与手动补录外部观影/阅读记录**（首期专注全自动采集与同步恢复）。
4. **不上传电子书原文件（TXT/EPUB）、本地封面图片或 SQLite 原库文件**（纯轻量 JSON 同步）。

---

## 二、总体架构与分层边界

```text
ui (Compose Screens / ViewModels)
  ├── WebDavSettingsScreen       # 影音 / 阅读双入口云同步设置页
  └── MediaArchiveScreen         # 影音 / 阅读双入口统一档案二级页（观影记录 | 阅读记录 Tab）
          │
          ▼
domain (协程编排，严禁引用 Compose/View)
  ├── archive/ArchiveRepository  # 自动入库、TMDB主键升级、SHA-256进度恢复
  ├── sync/SyncCoordinator       # Mutex串行锁、ETag条件拉取、防抖/后台补推、429退避
  ├── sync/SyncMerger            # 纯函数双向合并 (LWW + 墓碑 + 按configUrl绑本地订阅)
  ├── SiteRepository             # 播放历史删除墓碑、新增订阅时自动回绑未关联历史、推送触发
  └── book/BookRepository        # 导入SHA-256计算、云端进度自动续接、删书留记录
          │
          ▼
api + db + bean
  ├── api/sync/RemoteSyncStorage # 统一云端存储抽象契约 (首期实现 WebDAV)
  ├── api/sync/WebDavSyncStorage # 坚果云优先适配 (@Named("webdav") OkHttpClient)
  ├── api/sync/WebDavConfigRepository # DataStore + AndroidKeyStore 密码加密 + ETag/Dirty/Backoff
  ├── db/AppDatabase (v9 -> v10) # WatchRecordDao / ReadingRecordDao / SyncTombstoneDao
  └── bean/ArchiveEntities.kt & bean/SyncModels.kt
```

### 网络与安全隔离约束
- 在 `di/Modules.kt` 的 `NetworkModule` 中新增 `@Named("webdav") OkHttpClient`：
  - 使用**系统标准 TLS**（严禁复用源站 `@Named("api")` 的 `SSLCompat`）；
  - 超时配置：`connectTimeout(15s)`、`readTimeout(30s)`、`writeTimeout(30s)`、`followRedirects(true)`。
- WebDAV 密码经 Android 原生 `AndroidKeyStore`（`AES/GCM/NoPadding`）加密后再存入独立 Preferences DataStore（`webdav_sync`）；`Timber` 日志严禁打印密码、明文凭证或 `Authorization` 请求头。

---

## 三、坚果云（Nutstore）WebDAV 优先适配规范

针对坚果云免费版/标准版 WebDAV 的协议特性与限流策略，制定以下协议与存储规范：

### 3.1 默认预设与目录约定
- **默认服务器地址**：`https://dav.jianguoyun.com/dav/`
- **默认远端目录**：`/MewBox`
- **认证方式**：UTF-8 `Authorization: Basic ...`（界面明确提示坚果云需使用「应用专用密码」而非登录密码）。
- **禁止对 `/dav/` 根目录发 `MKCOL`**：坚果云不允许对 `/dav/` 根路径创建目录（会返回 403/405）。建目录逻辑 `ensureDirectory()` 仅针对应用子目录（如 `MewBox`、`MewBox/backups`）逐级发 `MKCOL`，并将 `201` / `405` / `301` / `302` 均视为目录就绪。

### 3.2 远端文件组织（双聚合文件 + 月度只读快照）
坚决**不采用**“一条观影记录一个 JSON 文件 + 按年月设备建目录”的碎片方案（该方案在重装恢复时需递归 `PROPFIND` 并并发拉取数百个小文件，极易触发坚果云 HTTP 429 限流）。

远端目录统一采用极简的 **2 个主同步文件 + 只读月度快照**：

```text
/MewBox/
├── archive.json              # schemaVersion=1：watchRecords + readingRecords + archiveTombstones
├── playback_backup.json      # schemaVersion=1：histories + trackPreferences + historyTombstones
└── backups/                  # 云端防误改只读兜底快照（每月最多写 1 次）
    ├── 2026-11.json
    └── 2026-12.json
```

- **请求数极简**：单次完整双向同步仅需 **2~4 次 HTTP 请求**（无变更时仅 2 次条件 `GET` 返回 `304`），重装全量恢复 1 秒完成。
- **独立域隔离**：`archive.json`（永久档案）与 `playback_backup.json`（播放历史备份，受「同时同步播放历史」开关控制）各自独立拉取、合并与上传，互不拖累。
- **云端月度快照**：仅在每月首次成功同步且 `archive.json` 存在数据时，写入 `/MewBox/backups/YYYY-MM.json`（保留最近 12 份，绝不覆盖历史月份），不增加日常同步负担。

### 3.3 连接测试读写探针
点击设置页「测试连接」时按序执行以下探测，精准定位问题（绝不只提示模糊的“连接失败”）：
1. 对目标子目录发 `PROPFIND (Depth: 0)`，若 `404` 则通过 `MKCOL` 自动初始化目录；
2. 向目标子目录写入极小探针文件 `.mewbox_probe`（`PUT`）并立即删除（`DELETE`），验证真实读写权限，拦截只读账号静默失败；
3. 明确区分错误提示：`401/403`（账号或应用专用密码错误）、`404`（WebDAV 路径无效）、`429`（请求受限）、只读权限不足、TLS/网络不可达。

---

## 四、WebDAV 同步机制与触发时机

### 4.1 同步核心模型与单次同步状态机

采用 **Local-First（本地优先）+ 独立域脏标记 + `ETag` 条件拉取 + `Pull → Merge → Push`** 同步模型：
- **本地优先**：所有观影、阅读与历史变更首先写入本地 Room，**完全不依赖网络**；本地写入同时在 DataStore 置位对应域的持久化脏标记（`archiveDirty` / `backupDirty`）。
- **独立 `ETag` 与按需推送**：DataStore 分别为 `archive.json` 和 `playback_backup.json` 缓存上次同步的 `ETag`（`archiveEtag` / `backupEtag`）；无变更时只做轻量条件查询，绝不空写远端文件。

#### 单次同步执行流程（两个文件各自独立走完 6 步）

```text
[1. 前置校验]
  ├─ 检查启用开关与服务器配置是否完整；
  ├─ 非手动触发时检查 429 退避窗 (now < backoffUntil 则跳过)；
  └─ 获取 Mutex 串行锁（同步中收到新请求仅置 pendingResync = true，不并发）
       │
       ▼
[2. 条件拉取 (Conditional GET)]
  ├─ 携带 If-None-Match: <cachedEtag> 请求远端文件；
  ├─ HTTP 304 Not Modified  -> 标记 remoteChanged = false，跳过下载与解析；
  ├─ HTTP 404 Not Found     -> 标记 remoteMissing = true（首次建库）；
  └─ HTTP 200 OK            -> 读取新 ETag，校验 JSON 结构与 schemaVersion
       │
       ▼
[3. 无变短路]
  └─ 若 remoteChanged == false && !remoteMissing && !localDirty -> 直接结束（零落库、零 PUT）
       │
       ▼
[4. 本地事务合并 (SyncMerger)]
  ├─ 按自然主键执行 LWW + 墓碑双向合并（详情见 6.4 节）；
  ├─ 若存在云端新记录或本机状态更新，在 Room 事务内原子落库并清理 90 天过期墓碑；
  └─ 判断合并结果相对远端快照是否有实质新增/变更（needUpload）
       │
       ▼
[5. 按需上传 (Conditional PUT)]
  ├─ 当 localDirty || needUpload || remoteMissing 为 true 时执行 PUT；
  ├─ 若有旧 ETag 可携带 If-Match 防止极小概率双端并发写覆盖；
  │    ├─ 遇 412 Precondition Failed -> 自动重新拉取远端合并并重试 PUT 1 次；
  │    └─ 遇 409 Conflict            -> 自动 ensureDirectory() 后重试 PUT 1 次；
  └─ 仅在 PUT 返回 2xx 成功时，更新缓存 ETag、清零对应 dirty 标记并更新 lastSyncAt
       │
       ▼
[6. 月度只读快照]
  └─ 仅当 archive.json 本次成功同步且当月 YYYY-MM 尚未快照时，补写 backups/YYYY-MM.json
```

#### 同步状态机（暴露给 UI 的 `StateFlow<SyncState>`）
```text
Idle ─▶ Checking ─▶ Merging ─▶ Uploading ─▶ Success
  ▲                                            │
  └────────── RateLimited / Error ◀────────────┘
```

### 4.2 完整同步触发时机矩阵

| 触发场景 | 是否同步 | 同步方式与范围 | 冷却 / 退避限制 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| **播放中 / 阅读翻页 / 听书朗读中** | **否** | — | — | **严禁发起网络请求**，只更新本地检查点，避免影响播放流畅度与触发限流 |
| **打开「观影与阅读记录」档案页** | **否** | — | — | 直接查询本地 Room，零等待即时渲染 |
| **播放会话结束**（退出播放器 / 退出全屏 / 切集 / 播完） | **是** | 写本地并置脏 → **15 秒防抖**推送（`archive` + 若开启则含 `backup`） | 受 429 退避限制 | 连续切集自动合并为 1 次同步；先 `Pull-Merge-Push` |
| **退出阅读器 / 停止听书** | **是** | 写本地并置 `archiveDirty` → **15 秒防抖**推送（仅 `archive.json`） | 受 429 退避限制 | 不触发 `playback_backup.json` |
| **删除单条观影/阅读记录或删除/清空播放历史** | **是** | 写墓碑并置对应脏标记 → **15 秒防抖**推送 | 受 429 退避限制 | 保证删除操作同步到云端不复活 |
| **App 退入后台（`MainActivity.onStop`）** | **条件触发** | 仅当 `archiveDirty || backupDirty` 时**立即**取消防抖并补推一次 | 受 429 退避限制 | 防止用户退出播放器后直接滑掉进程导致防抖任务未执行 |
| **App 冷启动 / 切回前台（`MainActivity.onStart`）** | **是** | 1. 若存在遗留脏标记（如断网/强杀残留）：跳过 10m 冷却立即补推合并<br>2. 否则执行 `syncIfStale()` 拉取合并 | 受 **10 分钟冷却** 与 429 退避限制 | 无论启动时处于影音模式还是阅读模式均生效 |
| **网络由断开恢复可用** | **条件触发** | 仅当存在遗留脏标记时自动补推一次 | 受 429 退避限制 | 监听系统网络可用回调，不无故空拉取 |
| **设置页点击「立即同步」** | **是** | 立即执行完整双文件双向同步 | **忽略** 10m 冷却与退避窗 | 用户显式触发，立刻给出成功/失败反馈 |
| **设置页「强制上传 / 强制恢复」** | **是** | 二次确认后跳过合并，直接单向覆盖远端或本地 | 忽略冷却与退避 | 仅作为冲突/异常兜底手段，折叠存放于设置页底部 |

### 4.3 并发控制、限流退避与容错规则
1. **串行互斥与排队合并**：`SyncCoordinator` 使用单 `Mutex` 串行执行同步任务；同步进行中若收到新触发，仅置 `pendingResync = true` 并在当前任务完成后最多补跑 1 次，绝不并发竞争或队列堆积。
2. **429 / 503 限流退避**：识别坚果云 `HTTP 429` / `503` 及 `Retry-After` 响应头；未提供 `Retry-After` 时按 **5 分钟 → 15 分钟 → 30 分钟 → 60 分钟** 指数退避并持久化 `backoffUntil` 与连续失败次数（任意一次成功即归零）。退避窗口期内跳过自动同步，并在设置页状态卡明确提示恢复时间（如“坚果云请求频繁，将在 XX:XX 后自动恢复”）。
3. **断网与强杀不丢数据**：只要 `PUT` 未明确成功，绝不清零 `archiveDirty` / `backupDirty`，下次启动或网络恢复时自动重试。
4. **远端 JSON 损坏保护**：反序列化或 `schemaVersion` 校验失败时，立即中止合并并向上报错提示，**严禁删除或覆盖任何本地已有数据**。

---

## 五、数据层设计（Room v9 → v10）

> `app/compose_compiler_config.conf` 已包含 `com.mewbox.tv.bean.*`，新增不可变实体与状态类自动满足 Compose 稳定性要求。

### 5.1 观影记录实体：`watch_record`（新建 `bean/ArchiveEntities.kt`）

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | `String` (PK) | 跨设备自然主键：优先 `tmdb:<movie\|tv>:<tmdbId>`；无 TMDB 匹配时退化为 `title:<normalizedTitle>` |
| `title` | `String` | 规范片名（优先 TMDB 中文名，其次原始片名） |
| `year` | `String` | 年份（如 `"2024"`，可为空） |
| `mediaType` | `String` | `"movie"` / `"tv"` / `"unknown"` |
| `posterUrl` | `String` | 海报地址（优先 TMDB 永久图床，其次原站海报） |
| `tmdbId` | `Int?` | 关联 TMDB ID（可选） |
| `status` | `String` | `"watching"`（在看）/ `"watched"`（已看） |
| `lastEpisodeName` | `String` | 最近看到集名（如 `"第12集"`） |
| `lastEpisodeIndex` | `Int` | 最近看到集序（0-based） |
| `totalEpisodes` | `Int` | 已知总集数（0 表示未知，电影固定为 1） |
| `progress` | `Float` | 当前集或电影观看进度 `0f..1f` |
| `watchCount` | `Int` | 累计有效观影次数（支持二刷/重看统计） |
| `totalWatchedSeconds` | `Long` | 真实累计观看秒数（单调时钟统计，拖动不计） |
| `timezoneId` | `String` | 首次/最近记录时区 ID（用于年度归属口径一致） |
| `firstWatchedAt` | `Long` | 首次有效观看时间戳 |
| `lastWatchedAt` | `Long` | 最近有效观看时间戳 |
| `finishedAt` | `Long` | 达到已看标准时间戳（未看完为 0） |
| `updatedAt` | `Long` | LWW 同步合并时间戳 |

### 5.2 阅读记录实体：`reading_record`（新建 `bean/ArchiveEntities.kt`）

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | `String` (PK) | 本地书籍源文件 **SHA-256（`contentHash`）** |
| `title` | `String` | 书名 |
| `author` | `String` | 作者 |
| `format` | `String` | `"txt"` / `"epub"` |
| `status` | `String` | `"reading"`（在读）/ `"finished"`（已读） |
| `chapterCount` | `Int` | 总章数 |
| `lastChapterIndex` | `Int` | 当前章节索引（重装导入同文件精准恢复） |
| `lastChapterTitle` | `String` | 当前章节标题（无本地文件时用于列表展示） |
| `lastCharOffset` | `Int` | 章内字符偏移（重装精准续读） |
| `lastTtsSentenceIndex` | `Int` | 听书句号偏移（重装精准续听） |
| `progress` | `Float` | 全书阅读进度 `0f..1f` |
| `totalReadSeconds` | `Long` | 累计有效阅读/听书秒数 |
| `timezoneId` | `String` | 时区 ID |
| `firstReadAt` | `Long` | 首次阅读时间戳 |
| `lastReadAt` | `Long` | 最近阅读时间戳 |
| `finishedAt` | `Long` | 读完时间戳（未读完为 0） |
| `updatedAt` | `Long` | LWW 同步合并时间戳 |

### 5.3 软删除墓碑实体：`sync_tombstone`（新建 `bean/ArchiveEntities.kt`）

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `entityType` | `String` (复合 PK) | `"watch"` / `"reading"` / `"history"` |
| `syncKey` | `String` (复合 PK) | 对应实体的跨设备自然主键 |
| `deletedAt` | `Long` | 删除时间戳（多端 LWW 比较防“已删复活”，超过 90 天自动清理） |

### 5.4 现有模型与数据库迁移
- **`bean/BookModels.kt`**：`BookEntity` 新增 `val contentHash: String = ""`。
- **`bean/SyncModels.kt`**：填充 `WebDavConfig`、`SyncState`、`SyncStatus`、`SyncSummary`、以及 `ArchiveSnapshot` / `PlaybackBackupSnapshot`（均含 `schemaVersion = 1` 与 `exportedAt`；`PlaybackBackupSnapshot` 仅含 `histories`、`trackPreferences`、`historyTombstones`，不包含 `configs`）。
- **`db/AppDatabase.kt` & `di/Modules.kt`**：
  - 数据库版本从 `9` 升级至 `10`，编写 `MIGRATION_9_10`（新建三张表并建立必要索引：`idx_watch_last_at`、`idx_watch_status`、`idx_reading_last_at`、`idx_reading_status`；`ALTER TABLE book ADD COLUMN contentHash TEXT NOT NULL DEFAULT ''`）；
  - 新增 `WatchRecordDao`、`ReadingRecordDao`、`SyncTombstoneDao`，并在 `DatabaseModule` 注册迁移与三个 DAO。

---

## 六、全自动采集与双向合并设计

### 6.1 观影记录全自动采集（`domain/archive/ArchiveRepository.kt` + `DetailPlaybackTracker.kt`）
1. **单调时钟真实观看计时**：
   - 在 `DetailPlaybackTracker` 中通过 `SystemClock.elapsedRealtime()` 维护当前会话真实播放时长 `accumulatedWatchMs`；
   - 仅当处于 `PlaybackState.READY && isPlaying` 时累加增量，暂停、缓冲、拖动进度条、加载错误均不计入真实时长。
2. **防脏数据入库门槛**：
   - 单次会话满足以下任一条件即触发入库/更新 `watch_record`：
     - 真实累计观看时长 **≥ 120 秒（2 分钟）**，或
     - 当前集/影片播放进度 **≥ 15%**，或
     - 触发片尾跳过 / `PlaybackState.ENDED`。
   - 避免“点开看 10 秒卡顿退出”污染个人永久观影档案。
3. **主键升级与跨源去重**：
   - 若详情页 `DetailTmdbCoordinator` 已解析出 `tmdbId`，主键固定为 `tmdb:<mediaType>:<tmdbId>`；
   - 若此前无 TMDB 结果时已落库过 `title:<normalizedTitle>` 记录，本次带入 `tmdbId` 时自动合并迁移至 `tmdb:...` 主键，继承原有 `firstWatchedAt`、`watchCount` 与 `totalWatchedSeconds`，并对旧 `title:` 键写入墓碑。
4. **自动判定「已看」与二刷计数**：
   - **电影**（`mediaType == "movie"` 或总集数 `<= 1`）：进度 **≥ 85%**、或触发片尾跳过、或 `PlaybackState.ENDED` → 自动标记为 `watched` 并写入 `finishedAt`；
   - **剧集**（`mediaType == "tv"` 或总集数 `> 1`）：持续更新最新集名、集序、总集数与进度；当播放到最后一集且进度 **≥ 85%** / 片尾跳过 / `ENDED` → 自动标为 `watched`；
   - **重看/二刷**：距离上次记录间隔超过一定周期（如 24 小时）或已完成影片再次达到有效门槛重新观看，累加 `watchCount` 与 `totalWatchedSeconds`，保留最早 `firstWatchedAt`。

### 6.2 阅读记录全自动采集与重装精准续读（`domain/book/BookRepository.kt`）
1. **导入即计算 SHA-256 + 云端进度自动恢复**：
   - `importFromUri()` 拷贝本地书籍流时同步套用 `DigestInputStream(SHA-256)` 算出 `contentHash`，零额外磁盘 IO；
   - 随即查询 `reading_record`，若命中重装后从 WebDAV 同步回来的同哈希记录，自动将 `lastChapterIndex`、`lastCharOffset`、`lastTtsSentenceIndex`、`progress` 回填到新导入的 `BookEntity`，并在界面提示“已恢复云端阅读进度”。
2. **进度镜像与自动标「已读」**：
   - `updateProgress()` 同步更新 `reading_record`（记录当前章节标题与阅读位置）；
   - 当处于最后一章且 `progress >= 0.98f` 时自动标为 `finished`（已读）并记录 `finishedAt`。
3. **删本地书不删记录**：
   - 书架 `deleteBook()` 仅删本地 `book` 行与私有目录文件，**永久保留 `reading_record`**；
   - 仅在档案页主动删除阅读记录时，才从 `reading_record` 移除并写入 `reading` 墓碑。

### 6.3 存量数据一次性平滑回填
- 升级至 v10 后首次进入业务时，在后台执行一次幂等初始化（DataStore 记录已完成标志 `legacyBackfilled = true`，仅执行一次）：
  - 将存量 `book` 补齐 `contentHash` 并回填至 `reading_record`；
  - 将存量 `history` 按规范片名去重回填至 `watch_record`（作为历史初始档案）。

### 6.4 双向合并引擎（`domain/sync/SyncMerger.kt`）与不同步订阅时的历史恢复策略
采用纯函数设计，方便完整单元测试覆盖：
1. **永久档案合并（`watch_record` & `reading_record`）**：
   - 按自然主键 `id` 汇总本地与远端；
   - 对比 `max(local.updatedAt, remote.updatedAt)` 与 `max(localTombstone.deletedAt, remoteTombstone.deletedAt)`：墓碑较新则保持删除并保留较新墓碑；否则保留 `updatedAt` 较新的一侧，并合并保留最早的非零 `firstWatchedAt`/`firstReadAt` 与更大的 `watchCount`/`totalWatchedSeconds`/`totalReadSeconds`。
2. **播放历史（`history`）与轨偏好（`track_preference`）合并（不同步 `config`）**：
   - 跨设备自然主键统一为 `"${normalizedConfigUrl}|${siteKey}|${vodId}"`（每条记录自身携带 `configUrl`），彻底消除各设备随机 `configId` 不同导致的冲突与重复；
   - 按自然主键执行 LWW + 墓碑合并；
   - **重装按 `configUrl` 绑定本地订阅（两种操作顺序均兼容）**：
     - **情况 A（先添订阅后同步）**：同步落库时查本地 `config` 表，按 `normalizedConfigUrl` 匹配当前设备对应的 `Config.id`，将拉回的 `history.configId`、`history.key` 与关联 `track_preference.key` 重映射到本机合法 `configId`；若本机暂未添加该 `configUrl` 的订阅，保留原 `configId` 先存入库（完整留存不丢数据）；
     - **情况 B（先同步后添订阅）**：在 `SiteRepository` / `SubscriptionCoordinator` 保存/导入订阅时，自动扫描本地 `history` 中 `configUrl` 匹配当前订阅但 `configId` 尚未对齐的记录，将其 `configId`、`key` 与关联 `track_preference.key` 事务重映射到当前订阅的 `Config.id`——确保无论重装后先同步还是先填订阅，「追剧 → 播放记录」都能立即展示并精准断点续播。
3. **墓碑生命周期**：在 `SiteRepository` 删除/清空播放历史时写入对应 `history` 墓碑；每次合并自动清理 `deletedAt` 超过 90 天的过期墓碑。

---

## 七、UI 界面规划（全部收拢至设置页，克制融入现有体系）

严格沿用 `MewBoxTheme`、`SettingCard`、`MewSheetShell`、`glassTopBarSurface`、`Icons.Rounded.*`；**不修改 `HistoryScreen`（保留现有 `播放记录 | 豆瓣想看`）和 `BookshelfScreen` 顶栏结构**。

### 7.1 设置页双入口挂载
- **影音模式 `SettingsScreen`**：在「数据服务」卡片中新增两项：
  - 「观影与阅读记录」→ 跳转 `media_archive?tab=watch`（默认定位「观影记录」Tab）；
  - 「WebDAV 云同步」→ 跳转 `webdav_settings`。
- **阅读模式 `ReaderSettingsScreen`**：在设置列表中新增同一组入口：
  - 「观影与阅读记录」→ 跳转 `media_archive?tab=reading`（默认定位「阅读记录」Tab）；
  - 「WebDAV 云同步」→ 跳转 `webdav_settings`。

### 7.2 统一档案二级页：`MediaArchiveScreen`（新建 `ui/archive/MediaArchiveScreen.kt` + `MediaArchiveViewModel.kt`）
- 路由：`media_archive?tab={tab}`（`tab` 默认 `watch`，支持 `watch` / `reading`）。
- 顶部返回栏 + 两段文字/分段 Tab（`观影记录 | 阅读记录`），配合 `HorizontalPager(pageCount = { 2 })` 左右切换：
  1. **「观影记录」Tab**：
     - 顶部精简统计卡：累计已看、今年已看、在看数量；
     - 状态筛选胶囊：`全部` / `已看` / `在看`；
     - 列表展示：海报、片名、年份/类型、状态标签、集数/进度与最近观看时间；
     - 交互：点击跳转聚合搜索（`search?keyword=...`）快速找源续看；长按或点击右上角管理按钮支持删除（写入 `watch` 墓碑并触发防抖同步）。
  2. **「阅读记录」Tab**：
     - 顶部精简统计卡：累计已读、今年已读、在读数量；
     - 状态筛选胶囊：`全部` / `已读` / `在读`；
     - 列表展示：书名、作者、进度条、最后章节标题，以及轻量关联状态（「本地已关联」/「仅云端记录」）；
     - 交互：本地书存在时点击直接打开阅读器（`reader/{bookId}`）；仅云端记录点击提示“重新导入同文件即可自动续读”；支持删除（写入 `reading` 墓碑并触发防抖同步）。

### 7.3 WebDAV 云同步设置页：`WebDavSettingsScreen`（新建 `ui/setting/WebDavSettingsScreen.kt` + `WebDavSettingsViewModel.kt`）
- 路由：`webdav_settings`，沿用 `TmdbSettingsScreen` 视觉风格。
- **页面区块**：
  - 同步状态摘要卡：上次同步时间、状态提示（含 429 退避剩余提示）、本地数据概览（`观影 X · 阅读 Y · 播放历史 Z`）；
  - 服务配置卡：启用开关、服务器地址（默认 `https://dav.jianguoyun.com/dav/`）、用户名、应用专用密码（支持显隐切换）、远端目录（默认 `/MewBox`）；
  - 同步选项：自动同步开关、同时同步播放历史（断点续播）开关；
  - 操作按钮：「测试连接」「立即同步」；底部折叠区提供「强制上传覆盖远端」「强制从远端恢复」（均带二次确认弹窗）。

---

## 八、分阶段实施路线与验证清单

| 阶段 | 交付内容 | 主要涉及文件 |
| :--- | :--- | :--- |
| **Phase 1：数据层与迁移** | 定义 `WatchRecordEntity`、`ReadingRecordEntity`、`SyncTombstoneEntity`、`SyncModels`；`BookEntity` 增 `contentHash`；完成 Room `MIGRATION_9_10` 与三个 DAO 注册 | `bean/ArchiveEntities.kt`、`bean/SyncModels.kt`、`bean/BookModels.kt`、`db/AppDatabase.kt`、`di/Modules.kt` |
| **Phase 2：WebDAV 存储与合并算法** | `@Named("webdav")` client、`AndroidKeyStore` 加密存储、`WebDavConfigRepository`、`RemoteSyncStorage`、`WebDavSyncStorage`（坚果云适配）、`SyncMerger` | `api/sync/*`、`domain/sync/SyncMerger.kt`、`di/Modules.kt` |
| **Phase 3：自动采集与同步调度** | `ArchiveRepository`、`SyncCoordinator`；接入 `DetailPlaybackTracker`（单调时钟真实时长 + 自动标已看 + 退出防抖同步）、`BookRepository`（SHA-256 + 云端进度续接）、`SiteRepository`（墓碑 + 新增订阅回绑历史 + 防抖推送）、`MainActivity`（`onStart` 冷却拉取/`onStop` 脏标记补推/网络恢复监听） | `domain/archive/ArchiveRepository.kt`、`domain/sync/SyncCoordinator.kt`、`ui/detail/DetailPlaybackTracker.kt`、`domain/book/BookRepository.kt`、`domain/SiteRepository.kt`、`MainActivity.kt` |
| **Phase 4：UI 界面闭环** | `WebDavSettingsScreen` 与 `MediaArchiveScreen`（统一 `观影记录 \| 阅读记录` Tab），挂入 `SettingsScreen` 与 `ReaderSettingsScreen` 并注册导航路由 | `ui/setting/WebDavSettingsScreen.kt`、`ui/setting/SettingsScreen.kt`、`ui/reader/setting/ReaderSettingsScreen.kt`、`ui/archive/MediaArchiveScreen.kt`、`ui/archive/MediaArchiveViewModel.kt`、`MainActivity.kt` |
| **Phase 5：测试与验收** | 编写单元测试并完成编译与端到端闭环验证 | `app/src/test/...` |

### 测试与验收标准
1. **单元测试（`./gradlew :app:testDebugUnitTest`）**：
   - `SyncMergerTest`：覆盖永久档案 LWW 合并、墓碑防复活、`title:` → `tmdb:` 主键升级合并、累计时长与重看次数合并、90 天墓碑清理；以及不同步 `config` 时播放历史按 `configUrl` 绑定本地订阅、`TrackPreference` 联动重映射、和“先同步后添订阅”自动回绑场景。
   - `WebDavSyncStorageTest`（基于已引入的 `okhttp-mockwebserver`）：覆盖坚果云 `/dav/` 根路径跳过 `MKCOL`、`PROPFIND 404` 自动建子目录、`405` 视为已存在、`If-None-Match` 返回 `304` 跳过下载、`PUT 409` 自动补建目录 retry、`412` 并发冲突拉取合并重试、读写探针、`401/403/429`（含 `Retry-After`）错误处理。
   - `ArchiveAutoStatusTest`：覆盖单调时钟真实时长过滤（拖动不计数）、2 分钟入库门槛、电影 ≥ 85% / 剧集末集播完自动标已看、阅读 ≥ 98% 自动标已读、重装导入同 `contentHash` 电子书自动续接进度。
2. **构建验证（`./gradlew :app:assembleDebug`）**：
   - Room 顺利导出 v10 schema，无循环依赖与编译错误。
3. **实机闭环验收**：
   - 配置坚果云 WebDAV → 探针测试连接通过 → 观影/阅读自动生成记录并在退出播放器/阅读器后自动同步上传 → 在设置页「观影与阅读记录」统一切换 Tab 查看统计与列表 → 卸载或清除 App 数据模拟重装 → 重配坚果云同步拉取并重填订阅 → 播放历史、观影记录、阅读记录完整恢复，重新导入同本 TXT/EPUB 自动接续上次阅读与听书进度。

---

## 九、后续演进（不做在本期）
- App 内手动标记影片状态（在看/已看/弃剧）与手动补录外部观影/阅读记录；
- 年度观影/阅读报告与多维统计视图；
- `RemoteSyncStorage` 扩展支持 GitHub 私有仓库 / Cloudflare D1 后端。
