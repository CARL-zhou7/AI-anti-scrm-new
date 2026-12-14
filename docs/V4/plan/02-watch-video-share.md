# V4 模块 02：演绎视频保存与分享（WATCH 走通，REVERSE 预留接入点）

## 1. 开发基线和范围

- 代码：本地 `feature/watch-video-share`，基于 `develop/v1.4` 的 `9b0bc2c`（V4 志愿者投稿已合入）。只交付 Spring Boot 后端与 Vue 网页用户端，并顺带覆盖现有后台演示页复用到的同一套报告页；小程序不动。社区评议工作只在本地 stash（`stash@{0}`），本轮不恢复、不修改、不验收。
- 技术以 `docs/V4` 四份正式文档为准：Java 21、Spring Boot 3.5.16、Spring MVC/Security/Data JPA、MySQL 8.0.45、Flyway、Vue 3。保持模块化单体，复用现有 `ApiResponse` 封套、请求号、CSRF、登录会话、`domain_job` 租约任务、`command_receipt` 幂等、私有存储（头像/语音）与 FFmpeg 后台任务思路；不引入 Redis、MQ 或图编排。
- 本轮只做 WATCH 的「生成—保存—播放/下载—分享检查—匿名链接—撤回」链路，并把共用「定稿快照」契约做成 WATCH 适配器实现；REVERSE 引擎、页面、按钮不在本轮，不写对外空接口，不把「预留」说成「已接通」。
- 不切分支、不建 Worktree、不提交、不推送、不合并、不提 PR、不另起并行任务；只用 Flyway 前向迁移；不连接真实库、不使用真实内容、不安装系统工具。

## 2. 复用内容（先盘点再动）

| 复用 | 位置 | 用法 |
|---|---|---|
| 统一响应/异常/请求号 | `common/api/ApiResponse`、`common/error/ApiException`、`GlobalExceptionHandler` | 视频接口沿用 `{code,message,data,requestId}` 与错误码；404/409/416 语义沿用现有习惯 |
| 登录与权限 | `SecurityConfig`、`auth.web.dto.Account` | 本人接口只认登录用户；匿名分享路径单独 `permitAll`，令牌校验在服务层 |
| 会话/轮次/台词/快照 | `SimulationSessionRepository`、`SimulationRoundRepository`、`SimulationMessageRepository`、`ConfigurationSnapshots`、`ReportEligibility` | WATCH 适配器只读这些定稿数据；`internalNoteForAgents()` 永不进入视频 |
| 音色与 TTS | `SimulationProperties.getTts()`、`TtsClient`、`SentenceSegmenter`、`Mp3Frames` | 从 `runtime_snapshot.media_config` 取双方音色，逐句重新合成定稿语音；用 MP3 帧计算真实时长 |
| 私有存储模式 | `AvatarStore`、`VoiceAudioStore` | 新增 `VideoObjectStore`：内容相对路径、原子写、realpath 越界防护、Range 读取 |
| 后台任务/租约/幂等 | `DomainJobRepository`、`CaseCheckWorker`、`command_receipt` | 新增 `VIDEO_RENDER`、`VIDEO_SHARE_CHECK` 两种 job；领取/重试/代次围栏复用 |
| 报告页 | `SimulationViews.ReportView`、`SimulationStateAssembler.reportView`、`ReportView.vue` | 报告载荷增加可选 `video` 投影（状态查询入口），页面在总结页按需生成 |
| 私有媒体入口写法 | `SimulationService.audio`、`TempAudioStore` | 本人媒体下载/播放沿用「先校验归属再取字节」，匿名媒体单独校验分享有效性 |

明确不复用、也不改动：现有 TTS 临时语音释放逻辑、报告生成、社区评议、收藏/回收站/视频编辑、模型配置。

## 3. 实施顺序

1. **计划与只读核对**（本文件）：核对分支/状态、四份文档、现有总结页/终态/TTS/任务代码，记录复用边界与风险。
2. **数据层**：新增 Flyway 前向迁移 `V69__watch_video_share.sql`（当前分支最高 V64；社区迁移 V65–V68 只在 stash，不导入，合并后顺延为 V69，写前复查编号）。`teaching_video` 与 `video_share` 两表，只落列不做回收站/收藏。
3. **共用定稿快照契约**（REVERSE 预留点）：`video.snapshot.FinalCutSnapshot`（模式、会话、终态、人物、台词、音色/素材指纹、字幕时间轴、成片标签）+ `FinalCutSnapshotProvider` + `FinalCutDraft`（快照 + 本行音频字节）。WATCH 适配器 `WatchFinalCutSnapshotProvider` 从定稿会话重建。渲染器/存储/权限/分享只依赖快照与 `VideoObjectStore`，不依赖 WATCH 实体结构。
4. **渲染**：`VideoRenderer` 用 Java Graphics2D 逐行生成 1280×720 画面幻灯片（本机可用的 FFmpeg 无 PNG 解码器，故幻灯片用 JPEG；封面仍为 PNG），FFmpeg 拼接画面、行级拼接音频并编码 H.264/AAC MP4；同时产出 SRT 时间轴与封面。FFmpeg 路径可配（`VIDEO_FFMPEG`），缺失时任务失败为 `FFMPEG_UNAVAILABLE` 并可重试，不安装系统工具、不用测试桩冒充成片。
5. **后台任务**：`VIDEO_RENDER`（快照重建→渲染→原子入库→登记分享检查）、`VIDEO_SHARE_CHECK`（脱敏/合规检查→PASSED/REJECTED；只改变可分享性，不主动签发链接）。复用 `domain_job`：每次领取在数据库原子递增代次、心跳只续租不换代次、用数据库时间判定租约；编码前/编码中/写结果前三道校验（`VideoJobFence` 在事务内条件校验当前代次+租约+状态后才登记成片与任务状态），失效的任务停止编码并只清理自己的代次目录。
6. **接口**：视频生成（仅 FINISHED 可生成、幂等、同版本不重复生成、失败可重试）、本人查看/播放/下载/删除、**本人主动**创建分享（检查中 202）、撤回分享、匿名公开播放（含 Range）、报告页视频投影。错误码按 04 契约：`STATE_CONFLICT`、`VIDEO_NOT_READY`、`SHARE_NOT_ALLOWED`、`IDEMPOTENCY_CONFLICT`、`RANGE_NOT_SATISFIABLE` 等。
7. **Web**：总结页视频卡片（仅 FINISHED 显示生成入口；生成中/失败重试/播放下载/主动分享/本地分享状态），完成后「视频制作好了」弹窗（AI 模拟、持链接可见提示、审核中→链接+复制反馈+撤回），新增匿名分享播放页；浏览器按登录账号隔离视频状态，旧账号迟到响应不得污染当前账号界面。
8. **测试与验收**：单元/集成测试 + 隔离 MySQL 冒烟脚本 + 真实 FFmpeg 成片验证 + 前端 Vitest/构建；最后按验收清单逐项记录实测结果。

## 4. 接口与数据改动

### 4.1 新增表（Flyway V69，前向）

`teaching_video`：`id`、`session_id`（唯一，一个会话一条正式视频）、`owner_id`、`kind`(FULL/PARTIAL；本轮只生成 FULL，PARTIAL 仅为历史数据兼容/未来保留)、`rendered_revision`、`render_status`(QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED)、`snapshot_ref`、`snapshot_hash`、`object_ref`、`subtitle_ref`、`cover_ref`、`share_check`(PENDING/PASSED/REJECTED)、`share_checked_revision`、`label`、`failure_reason`、回收站预留列（`deleted_at`/`purge_at`/`deletion_batch`/`delete_origin`）、`row_version`、时间戳；索引 `(owner_id, deleted_at, purge_at)`。

`video_share`：`id`、`video_id`、`token_hash`（唯一）、`video_revision`、`status`(PENDING/ACTIVE/REVOKED/REJECTED)、`share_check`、`created_at`/`activated_at`/`revoked_at`；索引 `(video_id, status)`。数据库只存令牌 SHA-256，原令牌只在创建响应中出现；撤回后保持失效，重新分享必须换新凭据。

不改 `simulation_session` 表：WATCH 适配器返回模式常量；REVERSE 落地时再加 `mode` 列并新增自己的适配器（见 §7）。

### 4.2 接口（前缀 `/anti.scam/v1`）

- `POST /simulations/{id}/videos`（本人，KeyIn{requestKey}）：仅 `FINISHED`（FULL）会话可生成；未结束/中途退出/中断/零完整轮一律 409 `STATE_CONFLICT`，不创建行、不入队。重复点击/同键同参返回同一视频：已有 SUCCEEDED 返回 200，处理中 202，FAILED 重试入队 202；同键不同参 409 `IDEMPOTENCY_CONFLICT`；非本人 404。
- `GET /videos/{id}`（本人）→ Video 投影（不含内部引用）。
- `GET /videos/{id}/media`（本人，支持 Range）→ 脱敏成片；未成功 409 `VIDEO_NOT_READY`；非本人 404；非法 Range 416。
- `DELETE /videos/{id}`（本人）→ 软删并撤回全部有效分享。
- `POST /videos/{id}/shares`（本人，KeyIn，**必须本人主动调用**；保存/渲染完成/打开总结页都不会自动签发）：历史 PARTIAL 或检查不通过 409 `SHARE_NOT_ALLOWED`；未成功 409 `VIDEO_NOT_READY`；检查中 202 Pending{shareCheck:"PENDING"}；通过后 200/201 Share{shareId,url}；同请求键重放返回同一分享。
- `DELETE /videos/{id}/shares/{shareId}`（本人）→ 撤回；此后旧链接、媒体、任何 Range 请求均 404。
- `GET /shared-videos/{token}`、`GET /shared-videos/{token}/media`（匿名）：只返回该版本脱敏成片与 `AI 模拟` 标识，不返回会话、原文检索、私有素材、个人信息或内部数值。
- `GET /simulations/{id}/report` 的报告载荷新增可选 `video` 字段，供总结页发现与轮询；根 `openapi.yaml` 按 04 文档第 7 行的「根契约合并时校正」约定，本轮不在此分支改根契约。

### 4.3 权限与可见性

本人接口：登录 + 归属校验（非本人一律 404，不泄露存在性）；写操作仍走 CSRF。匿名分享：仅当分享为 ACTIVE、视频未删除、`share.video_revision == video.rendered_revision`、成片对象存在时返回字节；每次读取（含 Range）都重新校验。分享检查通过只代表该版本通过，任何重做/素材修订都必须重新审核。

## 5. 关键实现决定

1. **按需生成**：只有 `POST /videos` 创建任务；打开总结页不创建任务。同会话唯一视频行保证重复点击不产生第二份；生成中/失败/重试都在报告载荷的 `video` 中可见。
2. **定稿快照**：WATCH 适配器只读 `SimulationRound.phase == COMPLETE` 的轮次与其中 `SCAMMER/VICTIM` 台词，人物名/头像来自会话冻结快照，音色来自 `runtime_snapshot.media_config`；临时语音已被释放，因此按定稿台词重新合成，不读取私有临时文件。
3. **渲染**：Java 生成 1280×720 深色画面（AI 模拟角标、说话人、头像、换行字幕），每行时长取该行 MP3 帧解析出的真实时长（`Mp3Frames`），字幕时间轴按行累计；FFmpeg concat 画面 + AAC 音频输出 MP4（`libo264rt`/`yuv420p`/faststart）。成片、SRT、封面、快照 JSON 存私有目录，数据库只存相对引用与哈希。
4. **分享检查与默认私有**：渲染成功后自动登记检查任务；检查快照哈希与成片修订一致、为 FULL、会话正常完成、台词/字幕无内部备注或禁止内部数值、标签为 AI 模拟。通过只代表该版本可被显式分享，保存本身不产生任何链接；本人主动调用分享接口才创建待定/有效分享，拒绝则不能分享。检查是确定性脱敏/一致性校验，不是人工复核。
5. **前端状态**：页面轮询报告载荷；本地 `localStorage` 只保存 `videoId/shareId/token` 以支持刷新后复制/撤回，不保存任何私有内容；匿名页不读取登录态数据。

## 6. 验收与测试

- 后端：Maven 单元 + 隔离 MySQL 集成（迁移、幂等、权限、显式分享状态机、Range、撤回后 404、仅 FINISHED 可生成、快照适配器内部备注不出现）。
- 慢任务租约：MySQL 集成测试验证正常续租不被抢、并发扫描仅一个有效领取、超时后新代次接手而旧代次的晚报成功/失败/心跳均无效、取消任务不能被迟到心跳复活。
- Web：Vitest、TypeScript、构建；总结页入口条件、弹窗复制、匿名页、撤回后失效、切账号清空视频状态且旧请求迟到不污染界面、API 错误展示。
- 隔离环境手工验收：没点不生成；点击后成片可播/可下载；刷新仍可播；保存后无链接、手动分享/复制成功；无痕窗口可播；撤回后旧链接和媒体（含 Range）失效；其他账号 404；同一浏览器 A→B→A 切换后 B 看不到 A 的视频、切回 A 恢复；重复点击不出两份；中断/退出/未结束无生成入口且后端拒绝。
- 任一必测项失败/未执行：留在 feature，不提交、不合并，报告阻塞原因。

## 7. REVERSE 预留契约（本轮只到「接入点」）

未来 REVERSE 引擎完成后，**只需要**提供同一份 `FinalCutSnapshot` 并注册一个 `FinalCutSnapshotProvider` 实现（模式 `REVERSE`），即可复用本模块全部生成、存储、状态查询、分享与匿名播放能力；总结页只需把入口接到同样的 `POST /simulations/{id}/videos` 与 `video` 投影。

需要提供的字段（`FinalCutSnapshot`）：
- `mode`（WATCH/REVERSE）、`sessionId`（REVERSE 侧外部会话标识，仅内部使用；对外仍用本模块视频 ID）、`kind`(FULL/PARTIAL)、`endingReason`（终态摘要，仅内部/字幕外展示）、`label`（对外固定「AI 模拟」）。
- `scammer`/`victim`：显示名、头像公开键、音色 ID、语速；REVERSE 可提供已录制的行级音频引用（`FinalCutDraft.audio` 以行 ID 映射字节），或提供台词由本模块重新合成（需提供音色）。
- `lines`：按时间顺序的 `messageId/roundNo/speaker/content/audioKey`；不得包含 `internal_note`、内部评分、提示词或私有素材引用。
- 字幕时间轴：WATCH 由行级音频实时计算；REVERSE 若已有精确时间轴，可在快照中提供行级/句级起止毫秒，渲染器优先使用并校验与音频时长一致。

接入位置：`video.snapshot.FinalCutSnapshotProvider`（按模式选择实现）；`VideoTaskExecutor` 不感知具体模式；报告页 `video` 投影与弹窗完全复用。未实现前不出对外空接口，不注册 REVERSE 适配器，不写「已接通」。

## 8. 风险与说明

- 根 `openapi.yaml` 的 `ReportView`/V4 视频路径按 04 文档约定在根契约合并时统一校正，本轮新增字段为可选、向后兼容；若监督者要求在本分支同步根契约，再按合并流程处理。
- 分享创建接口的 202→200 语义依赖后台检查；页面需轮询。撤回后「重新分享」必须新键新令牌，旧 key 重放返回冲突。
- 真实 Qwen TTS/网络不可用时，隔离验收使用现有 silent TTS 并如实标注「音频为静音测试轨」，不冒充真实音色；成片仍为真实 MP4。
- FFmpeg 未在系统 PATH 时需通过 `VIDEO_FFMPEG` 指向可用可执行文件（本机验证使用 WeGame 自带 ffmpeg，不安装系统工具）；渲染分辨率/编码参数集中在配置里，便于后续调整。
