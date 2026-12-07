# 第四阶段（AI情景演绎模块）开发计划

> **面向 AI 执行者：** 本计划的每一步均使用复选框（`- [ ]`）语法，请按顺序逐任务（Task）执行。每个 Task 结束都必须通过其验证步骤，并完成一次 git 提交后再进入下一个 Task。本计划建立在已完成的「登录注册模块 + 首页模块 + 场景画像配置模块 + 管理后台模块」代码之上，请在现有文件与现有约定上增量开发，不要重写既有模块，不要改变既有对外契约（Task 1、Task 2 中明确列出的 V1.1 基线对齐改动除外）。
>
> **开工前必须先完成「Task 0：开工检查」。第七章决策 D-1～D-4 已于 2026-10-18 由需求方确认（见 7.1），Task 0 中将其写入 README。** 任何与本计划冲突的需求文档条文，以四份 V1.1/V3.2 文档为准，并回报差异，不得自行补定业务规则。

**目标（Goal）：** 交付可运行的「AI情景演绎模块」垂直切片——普通用户在配置页点击「进入演绎」后进入演绎页；资源加载完成后点击「开始演绎」开始计时；依次观看场景介绍动画（≤15秒）与双方人物卡（合计≤8秒）；随后左右舞台逐轮演出：骗子发言→受害者回应→底部解说与五档风险节点条→5秒阅读停留→下一轮；最少5轮、最多20轮、有效时长600秒；可打开设置暂停（停表，单场累计计入≤300秒）、切换声音、继续或退出；正式结束时同事务写入唯一结局与 PENDING 报告记录并进入复盘入口；退出、刷新、生成/语音/媒体/保存故障与半轮超时按中断收敛。对应《接口文档 V1.1》API-14～API-21、API-42～API-44 共 11 个接口、11 类 SSE 事件，以及 API-13 的快照头像授权扩展。

**架构（Architecture）：** 延续 Spring Boot 模块化单体，新增与 `content`、`admin` 并列的五个包：`simulation`（会话、轮次、消息、报告记录的领域与短事务，开始/状态/回执/暂停/退出服务，编排引擎、预备区、计时与收敛）、`agent`（三角色上下文装配、Prompt 渲染、模型调用、输出解析与业务校验）、`media`（音色映射、分句、CosyVoice 网关客户端、临时音频）、`timing`（点击计时采样与校准）、`sse`（事件中心）。编排原则为**落库与发布严格顺序、计算允许流水线提前**：候选内容只在服务端内存预备区中提前生成，轮到其阶段才以短事务保存，提交后才经 SSE 发布；前端以单一「演出控制器」驱动开场、立绘两帧嘴部开合、气泡、分句逐字、动作说明、解说与风险、阅读停留和暂停，三类呈现回执是唯一能推进演绎的写操作。

**技术栈（Tech Stack）：** 沿用既有锁定版本：Java 21（Corretto 21.0.8）+ Spring Boot 3.5.16（web / data-jpa / security / validation / flyway-mysql）+ MySQL 8.0.45 + Flyway；前端 Vue 3.5.44 + Vue Router 4.5.1 + Pinia 3.0.3 + Vite 6.4.4 + TypeScript 5.9.3 + Vitest 5.0.5 + Vue Test Utils 2.4.6 + jsdom 26.1.0；契约校验 `@apidevtools/swagger-parser` 12.0.0。模型调用使用 Spring 自带 `RestClient`（OpenAI 兼容 Chat Completions，优先验证 DeepSeek Flash，JSON 输出模式）；SSE 使用 Spring MVC `SseEmitter`；JSON 用既有 Jackson；Prompt 渲染用自写 `{{var}}` 替换。**后端与前端均不引入新的运行期依赖**（不使用 Lombok、MapStruct、模板引擎、音频库、WebSocket、Redis、消息中间件、前端动画/状态库）。语音合成为**独立部署**的 CosyVoice + 本计划新增的 Python 网关 `tools/tts-gateway/`（只在 TTS 主机上安装其 Python 依赖与 ffmpeg，不进入 Java/前端依赖树）。

**Spec（本计划实现的规格文档，执行者必须同时阅读）：**
- `docs/V3/01-产品需求文档-PRD-V3.5.md`（§3.2～3.4、§6.1～6.2 流程与结局表、§8.4 FR-SIM-01～08、§9 AGT-01～04、§10 全章：BR-C01～04、BR-P01～06、BR-P12、BR-P13、§11.3 音色映射与共用约束、§11.4～11.5 BR-P08/BR-P10、§12.2 PC-P04 媒体最低要求与量化指标、§13.1 AC-12～16、AC-28～30、§13.2 AP-01～05、AP-10、AP-11、§14 全章演出层）
- `docs/AI反诈情景推演平台_系统架构设计文档_V1.1.md`（§2.3 不变量、§5 前端与媒体、§6 会话与任务、§7 三Agent、§8 风险与结局、§9.1～9.4 流程、§10 保存一致性、§11 状态与时间、§13.2～13.4 权限与临时媒体、§15.2 异常矩阵、§15.3 V-01～V-11、§16 全章）
- `docs/AI反诈情景推演平台_数据库设计文档_V1.1.md`（§1.3 不变量、§5.3～5.9 字段、§6 约束与索引、§7 全章（7.1 开始事务、7.2 阶段、7.3 短事务、7.4 证据、7.5 正式结束、7.6 中断、7.7 计时、7.9 暂停、7.10 最低轮数）、§8 Prompt 版本与 runtime_snapshot、§9.1～9.2 报告行创建、§10.1～10.3 权限快照资源、§12.1 DBV-02～09、DBV-13、DBV-16、DBV-18～20）
- `docs/AI反诈情景推演平台_接口文档_V1.1.md`（§1.2、§2 全章、§3 状态不变量、§4 回执矩阵与时序、§5 SSE 全章、§6 的 API-13～API-21、API-42～API-44、§7 字段字典、§8 错误码、§9.1 计时协议与 `CONNECTION_LOST` 规则、§9.2 TBD 台账、§10.2 联调场景 API-02～API-12、API-17～API-20）
- `openapi.yaml`（Task 1 同步到 V1.1 后作为**字段名、约束、状态码与错误码的最终依据**）
- `README.md` 与 `docs/V3/plan/2026-10-17-phase3-admin-console.md`（前三阶段的实际交付、测试命令、隔离冒烟脚本写法、`AVATAR_STORE` 约定）

---

## 一、本阶段范围与模块边界

### 1.1 本阶段实现的接口与事件（唯一交付范围）

| 编号 | 方法 | 完整路径 | 用途 | 权限 |
|---|---|---|---|---|
| API-42 | GET | `/anti.scam/v1/timing/samples` | 点击计时采样（演绎页加载期间） | USER |
| API-14 | POST | `/anti.scam/v1/simulations` | 开始演绎（点击「开始演绎」时） | USER |
| API-15 | GET | `/anti.scam/v1/simulations/{id}` | 当前演绎状态 | USER（本人） |
| API-16 | GET | `/anti.scam/v1/simulations/{id}/events` | 订阅演绎事件（SSE） | USER（本人） |
| API-17 | POST | `/anti.scam/v1/simulations/{id}/opening/presented` | 开场呈现回执 | USER（本人） |
| API-18 | POST | `/anti.scam/v1/simulations/{id}/messages/{messageId}/presentation` | 消息呈现回执 | USER（本人） |
| API-19 | POST | `/anti.scam/v1/simulations/{id}/rounds/{roundNo}/analysis/presented` | 分析呈现回执 | USER（本人） |
| API-20 | POST | `/anti.scam/v1/simulations/{id}/exit` | 主动退出 | USER（本人） |
| API-21 | GET | `/anti.scam/v1/simulations/{id}/messages/{messageId}/audio` | 临时语音（`audio/mpeg`） | USER（本人） |
| API-43 | POST | `/anti.scam/v1/simulations/{id}/pause` | 设置暂停 | USER（本人） |
| API-44 | POST | `/anti.scam/v1/simulations/{id}/resume` | 继续演绎 | USER（本人） |
| API-13（扩展） | GET | `/anti.scam/v1/avatars/{key}` | 增加「被本人任一演绎快照引用」的授权分支 | USER |

SSE 事件（全部 11 类）：`session.started`、`round.started`、`message.saved`、`analysis.saved`、`round.reading`、`session.finished`、`session.interrupted`、`session.state`、`session.paused`、`session.resumed`、`report.updated`。其中 `report.updated` 本阶段**只定义发布通道与载荷类型，不会被触发**（报告任务属于下一阶段）；`session.state` 中的 `reportView` 按 ReportView 结构返回 `report` 摘要（FINISHED 时为 PENDING「生成中」）、`content=null` 与真实 `riskSeries`。

同时交付：
- V1.1 基线对齐：`openapi.yaml` 同步到接口文档 V1.1（44 项操作、11 类事件）；**移除第三阶段新增的画像永久删除功能**（D-1，已确认）；画像张嘴立绘 `speakingAvatar` / `speakingAvatarKey`（迁移、初始素材、用户端与后台 DTO、后台上传表单）。
- 数据库迁移 V4（张嘴立绘列）、V5（演绎五表：`simulation_session`、`simulation_round`、`simulation_message`、`simulation_report`、`agent_prompt`）、V6（四类 Prompt 第 1 版种子）。
- 前端：配置页「进入演绎」改造、`/simulation` 演绎页（加载→开始→场景介绍→人物卡→舞台→设置→终态）、正式结束后跳转的 `/simulations/:id/report` 复盘入口说明页（显示真实结局与「报告生成中」，报告内容由下一阶段实现）。
- `tools/tts-gateway/`（CosyVoice 网关）、`tools/smoke-simulation.ps1` + `tools/simulation-driver.mjs`（隔离实例端到端验收）、README 更新与真实模型/语音联调记录。

### 1.2 本阶段明确不做（禁止提前实现、禁止预留占位接口）

- **API-22～API-25**（报告读取、报告重试、历史列表、历史详情）与报告生成后台任务、报告领取/超时/迟到隔离：属于第五阶段「分析复盘 + 历史记录」。本阶段只在正式结束事务中**创建 PENDING 报告行**（数据库设计 §1.3 不变量 7 要求同事务），不领取、不调用 REPORT Prompt。`/history` 仍为既有说明页。
- 中断后续演、倍速、回放、音视频保存、用户参与对话的任何输入框；顶部除设置按钮外不放任何控制项（不显示倒计时、轮数控制、跳过按钮）。
- 不新增第 10 张业务表：不建事件日志表、Outbox 表、回执表、暂停历史表、模型调用日志表、任务表。预备区只存在于内存。
- 不提供 Prompt 管理页面或接口；Prompt 切换只走迁移/受控脚本。
- 不实现情绪表情、骨骼动画、音素级口型、字级强制对齐、多模型路由、摘要记忆服务、RAG。
- 不为「满足 600 秒」新增产品规则：不得提前提交「结局未定」、不得附加宽限、不得强制每场 20 轮、不得用固定倍速或更短的固定停留。
- 不在生产配置中启用 `scripted`（脚本模型）或 `silent`（静音合成）提供者；二者只用于 `dev`/`test` 配置与隔离冒烟，生产启动检查必须拒绝。

---

## 二、全局约束（Global Constraints，所有任务默认包含）

以下数值与规则来自四份规格文档，**必须逐字实现，不得「优化」**：

1. **轮数**：一轮 =「骗子一次发言或行动 + 受害者一次回应」，解说不计轮；最少 5 轮、最多 20 轮；禁止建立第 21 轮。第 1～4 轮不得形成 `GOAL_ACHIEVED`/`LOSS_STOPPED`/`NOT_DEFRAUDED`（BR-P12）；第 1～4 轮只可能因时限（完整轮位置 `UNDETERMINED`/`TIME_LIMIT`，或半轮 `TIME_LIMIT` 中断）、故障或退出而终止。
2. **最低轮数预检**：第 1～4 轮，受害者候选回应必须先在预备区由解说 Agent 生成候选分析；候选分析给出明确结局（`candidateOutcome≠null`）时，丢弃候选回应与候选分析，带强化约束重新生成受害者回应；**单轮重新生成不超过 2 次**，仍不合规按 `DIALOGUE_FAILED` 中断；重新生成耗时计入有效时长；被接受回应对应的候选分析即为该轮保存的分析（解说如实判定，不为凑轮改判）。
3. **时长**：`startedAt` = 校准后的点击「开始演绎」时刻（不是请求到达时刻，不是建行时刻）；初始 `deadline_at = started_at + 600 秒`；只在「继续演绎」事务中按本次计入时长顺延；`本次计入 = max(0, min(now − paused_at, 300000 − paused_total_ms))` 毫秒；`paused_total_ms ∈ [0, 300000]`；暂停中的有效截止 = `deadline_at + min(now − paused_at, 300000 − paused_total_ms)`；累计计入达到 300 秒后即使仍在暂停也按实时到期。切换标签页不暂停、不中断。点击前的资源加载不计时；点击后的开场、补充加载、生成、保存、语音、动画、解说、停留、等待全部计时。
4. **阅读停留**：分析呈现确认后 `reading_until = min(确认时间 + 5 秒, 有效截止时间)`；继续演绎时若 `reading_until` 晚于 `paused_at` 则同步顺延。停留到期后由**服务端**建立下一轮并发布 `round.started`，客户端不发任何推进请求。
5. **完整轮结束位置**：当前轮 `phase=COMPLETE` 且双方消息 `COMPLETED`、分析 `analysis_presented_at` 非空。只有在此位置才检查正式结束。到达上限时：已有明确候选结局 → 采用该结局；第 20 轮无结局 → `UNDETERMINED`+`ROUND_LIMIT`（同时到时记 `BOTH`）；未到 20 轮但到时且位于完整轮位置 → `UNDETERMINED`+`TIME_LIMIT`；不在完整轮位置到时 → `INTERRUPTED`+`TIME_LIMIT`。
6. **结局优先级**：`GOAL_ACHIEVED`（同轮随后停止也保留）→ `LOSS_STOPPED`（已实际受骗且明确停止）→ `NOT_DEFRAUDED`（无实际受骗且明确停止）→ 无。风险 0/100 不是结束阈值；「考虑一下/先等等/去核实」不是停止；骗子单方面宣称不能作为受害者行为证据。
7. **三场景关键目标（固定，不落库、不可后台编辑）**：`TASK_REBATE` = 已完成首笔垫付后又实际完成一次追加投入；`FAKE_INVESTMENT` = 已投入投资款后又实际支付一次提现/解冻等额外费用；`IMPERSONATION_LOAN` = 未通过独立渠道核实身份就实际完成借款转账。无金额门槛；承诺/准备不算完成。`focus` 映射：青年群体/中年群体/老年群体。
8. **风险**：只允许 0/25/50/75/100；开场与未评分为 `null`（前端显示「尚未评分」），不补 0；每轮重新定档，不累加、不插值、不平滑；非法分值按 `ANALYSIS_FAILED` 路径（先在预算内透明重试），**不得就近取整**。
9. **保存与发布**：先短事务提交业务事实，再经 SSE 发布；`message.saved` 只在正文已保存、音频已就绪且 `PRESENTING` 已保存后发布；预备区内容在轮到前**不落库、不下发**；正式结束/中断/版本不符/重启时丢弃。外部调用（模型、TTS）不得放在数据库事务内；所有写入先锁会话行，按「会话 → 轮次 → 消息」顺序访问；外部调用前捕获 `state_version`，返回后重新核对，不符或已终态则丢弃结果。
10. **终态**：只允许 `RUNNING→FINISHED` 与 `RUNNING→INTERRUPTED`，不可逆；正式结束与 `simulation_report`（`status=PENDING`、`attempt_no=0`、`queued_at=now`）同事务；中断不建报告行；暂停中发生终态转换时同事务结算计入时长并清空 `paused_at`。
11. **中断码（服务端核定）**：`USER_EXIT`、`DIALOGUE_FAILED`、`ANALYSIS_FAILED`、`TTS_FAILED`、`MEDIA_FAILED`、`PERSISTENCE_FAILED`、`TIME_LIMIT`、`CONNECTION_LOST`、`SERVICE_RESTARTED`；`interruption_detail` 由服务端按码填充固定中文文案，不接受客户端文本，不含堆栈与供应商原始错误。
12. **回执错误码作用域**：开场 FAILED 仅 `TEXT_RENDER_FAILED`/`AVATAR_LOAD_FAILED`/`ANIMATION_FAILED`；消息 FAILED 仅 `TEXT_RENDER_FAILED`/`ANIMATION_FAILED`/`AUDIO_LOAD_FAILED`/`AUDIO_PLAYBACK_FAILED`；分析 FAILED 仅 `TEXT_RENDER_FAILED`；越界 400。COMPLETED 不得带 `errorCode`，FAILED 必须带。回执结果 `effect ∈ {APPLIED, ALREADY_APPLIED, IGNORED_TERMINAL}`；相反结果 409 `PRESENTATION_CONFLICT`；阶段不符/未来轮/非当前消息 409 `STAGE_CONFLICT`；错误归属或父子错配 404；终态新回执 200 `IGNORED_TERMINAL` 且不补写证据。
13. **消息文本**：`content` 只放台词（气泡与 TTS 同源）；`action_text` 为动作说明（舞台展示、不朗读，可作证据）；`internal_note`（骗子内部意图/受害者内部心理）只供解说与报告读取，**不进入对方角色上下文，不出现在任何用户 DTO、SSE、日志**。台词目标约 50 字以内、解说每项与风险依据约 40 字以内（生成约束，不截断已保存内容）。
14. **音色**：按画像性别与年龄段（青年 18—34、中年 35—59、老年 60+）映射预设音色；每类主选+备选；双方映射到同一音色时受害者改用备选；性别文案不是「男」「女」时按年龄段取中性音色；开始时固定在 `runtime_snapshot.media_config`，同场不变；用户与管理员都不选音色。
15. **音频与分句**：服务端按句末与逗号类标点切分分句，逐句合成后拼接为单个 MP3（`audio/mpeg`），记录每句 `startMs/endMs/charStart/charEnd`（字符下标按 Unicode 码点，`charEnd` 不含）与总时长；分句须按顺序覆盖 `content` 全部字符且时间递增；分句时间与音频只存临时目录，终态释放，不入库。`audioUrl/audioDurationMs/segments` 仅对 RUNNING 中当前允许呈现（`PRESENTING`）的消息非空，其余为 `null`。
16. **SSE**：同源 Cookie、原生 EventSource，不带 URL token、Authorization 或 CSRF 头；帧含 `id:`、`event:`、`data:`；`data` 为 `{eventId, sessionId, stateVersion(字符串), data}`；连接建立/重连先发 `session.state`；心跳用注释帧；响应 `Cache-Control: no-store`、`X-Accel-Buffering: no`；不承诺按 `Last-Event-ID` 补发；登出/Session 失效立即关闭对应流；最后一轮先发 `session.finished` 再发 `round.reading(nextAction=REPORT)`；暂停期间不发布 `round.started` 与新的 `message.saved`。
17. **传输约定**：前缀 `/anti.scam/v1`；JSON `lowerCamelCase`；成功 `code="OK"`；封套四字段；ID 与 `stateVersion` 为十进制字符串；时间为 UTC `yyyy-MM-ddTHH:mm:ss.SSSZ`；请求未知字段 400 `UNKNOWN_FIELD`（尤其 `outcome`、`riskScore`、`userId`、`role` 等越权字段）；未登录 401、角色不符 403、跨用户或不存在统一 404（正文一致）；写操作需 Cookie + `X-CSRF-TOKEN`；私有 JSON、SSE、音频 `Cache-Control: no-store`。
18. **开始请求**：同一 `startRequestId` 同含义重发返回原场 200（即使已终态），不同配置 409 `IDEMPOTENCY_CONFLICT`；已有 RUNNING 返回 409 `ACTIVE_SIMULATION_EXISTS` 且 `data.activeSessionId` 为本人活动会话；所选画像停用 409 `PROFILE_UNAVAILABLE`（不自动替换）；`timing` 不可接受 400 `VALIDATION_FAILED`（字段级说明），**不得回退为按接收时间起算**；无法生成有效样本 503 `TIMING_PROTOCOL_NOT_READY`；新建成功 201。
19. **权限**：ADMIN 访问 `/simulations/**`、`/timing/**` 一律 403（`SecurityConfig` 已有 `hasRole("USER")` 规则，保持不变）；归属校验沿 `message→round→session→user`，路径中的 `id`、`messageId`、`roundNo` 必须指向同一演绎。
20. **画像立绘（V1.1）**：每个画像两张同像素尺寸静态 JPG/PNG：闭嘴图 `avatar_key`（兼卡片头像）与张嘴图 `speaking_avatar_key`；单张 ≤5MB；两键均为不可覆盖的内容寻址资源；画像保存时两张都必须存在且尺寸一致，否则 400 `VALIDATION_FAILED`（字段 `speakingAvatarKey`）。

---

## 三、复审重点（Review Focus）

代码复审时逐条核对，每条至少有一个测试名能直接读出它守护的行为：

1. **先保存再发布**：任何 SSE 事件发布前，对应事实已提交；`message.saved` 前 `presentation_status=PRESENTING` 已提交；预备区对象永远不会出现在 DTO、SSE 或数据库中（`PreparedContentNeverPublishedTest`）。
2. **唯一终态与迟到隔离**：正式结束与中断竞争只有一个成功；外部调用返回时 `state_version` 不符或已终态，结果被丢弃且不写库（`LateAgentResultIsDiscardedTest`、`FinishAndInterruptRaceIT`）。
3. **时间口径**：`startedAt` 来自校准点击值；重发不重置；暂停计入上限 300 秒；完整轮到时 → `UNDETERMINED/TIME_LIMIT`，半轮到时 → `INTERRUPTED/TIME_LIMIT`；第 21 轮永不建立（`DeadlineCalculatorTest`、`RoundLimitTest`）。
4. **BR-P12**：第 1～4 轮无正式结局；不合规候选不保存不展示；第 3 次仍不合规 → `DIALOGUE_FAILED`；数据库 CHECK 兜底（`MinimumRoundsPrecheckTest`、DBV-19 冒烟断言）。
5. **信息隔离**：`internal_note` 不出现在任何用户响应；受害者上下文不含骗子内部意图与解说结论，骗子上下文不含受害者内部心理与解说结论（`AgentContextIsolationTest`、`InternalNoteNeverExposedTest`）。
6. **权限**：他人会话的状态、SSE、回执、音频、暂停、退出均 404；ADMIN 全部 403；快照头像只对本人开放（`SimulationPermissionTest`）。
7. **前端单一时钟**：说话期间逐字进度只由 `audio.currentTime` 与分句时间计算；静音不改变时间轴；暂停冻结一切并在继续后从原位置恢复、不重播（`performance-director.spec.ts`）。

---

## 四、文件结构（先定边界，再拆任务）

```
AI-anti-scrm-Carl\
├── coding plan\2026-10-18-phase4-ai-simulation.md               ← 本计划
├── openapi.yaml                                                 ← 修改（Task 1）：同步接口文档 V1.1
├── tools\
│   ├── validate-openapi.mjs                                     ← 修改：44 项操作 + V1.1 Schema 断言
│   ├── generate-avatars.py                                      ← 修改：为五个初始画像生成张嘴帧
│   ├── tts-gateway\                                             ← 新增：CosyVoice 网关（Python，仅 TTS 主机）
│   │   ├── app.py / requirements.txt / voices.example.json / README.md
│   ├── smoke-simulation.ps1                                     ← 新增：隔离 MySQL + 脚本模型 + 静音合成的端到端验收
│   └── simulation-driver.mjs                                    ← 新增：Node 22 驱动 HTTP + SSE 场景
├── backend\src\main\
│   ├── java\com\aiscam\antiscam\
│   │   ├── common\error\ApiException.java                       ← 修改：演绎相关错误工厂
│   │   ├── config\SecurityConfig.java                           ← 修改：仅放行 ASYNC/ERROR 派发（SSE），规则不变
│   │   ├── config\SimulationProperties.java                     ← 新增：app.simulation.* 绑定与生产防护
│   │   ├── config\SimulationExecutorsConfig.java                ← 新增：编排/外部调用/调度三类执行资源
│   │   ├── content\…                                            ← 修改（Task 2）：speakingAvatarKey、尺寸校验、快照头像授权
│   │   ├── admin\…                                              ← 修改（Task 2）：写入请求与后台视图增加张嘴立绘
│   │   ├── timing\                                              ← 新增（Task 4）
│   │   │   ├── TimingSampleStore.java / TimingCalibrator.java / CalibratedStart.java
│   │   │   └── web\TimingController.java / web\dto\TimingSampleView.java
│   │   ├── simulation\
│   │   │   ├── domain\                                          ← 新增（Task 3）：五个实体、枚举、仓库
│   │   │   ├── snapshot\ConfigurationSnapshots.java / RuntimeSnapshot.java
│   │   │   ├── rules\FactCode.java / ScenarioGoalRules.java / OutcomeRules.java / DeadlineCalculator.java
│   │   │   ├── service\SimulationStartService.java              ← API-14
│   │   │   ├── service\SimulationQueryService.java / SimulationStateAssembler.java   ← API-15、SSE 快照
│   │   │   ├── service\SimulationTransitions.java               ← 全部短事务（建轮、存消息、媒体就绪、回执、存分析、结束、中断、暂停、继续）
│   │   │   ├── service\PresentationReceiptService.java          ← API-17/18/19
│   │   │   ├── service\PauseService.java / ExitService.java     ← API-43/44、API-20
│   │   │   ├── engine\SimulationOrchestrator.java               ← 编排入口（每场串行）
│   │   │   ├── engine\SessionLanes.java                         ← 每场串行执行通道
│   │   │   ├── engine\PreparationArea.java / PreparedTurn.java / PreparedAnalysis.java
│   │   │   ├── engine\RoundScheduler.java                       ← 阅读停留到期、有效截止到期
│   │   │   ├── engine\ConnectionMonitor.java                    ← CONNECTION_LOST 三条件
│   │   │   ├── engine\SimulationRecovery.java                   ← 启动收敛 SERVICE_RESTARTED
│   │   │   └── web\SimulationController.java / AudioController.java / web\dto\*.java
│   │   ├── agent\
│   │   │   ├── LlmClient.java / DeepSeekLlmClient.java / ScriptedLlmClient.java
│   │   │   ├── PromptRenderer.java / AgentContextAssembler.java / AgentRunner.java
│   │   │   ├── ScammerTurn.java / VictimTurn.java / NarratorJudgement.java / EvidenceItem.java
│   │   │   └── AgentOutputParser.java / AgentOutputValidator.java / EvidenceValidator.java
│   │   ├── media\
│   │   │   ├── VoiceCatalog.java / VoiceMapper.java / SentenceSegmenter.java
│   │   │   ├── TtsClient.java / CosyVoiceGatewayClient.java / SilentTtsClient.java / SynthesizedAudio.java
│   │   │   └── TempAudioStore.java
│   │   └── sse\SimulationEventHub.java / SimulationEvent.java / AfterCommitPublisher.java
│   └── resources\
│       ├── application.yml / application-dev.yml                ← 修改：app.simulation.*、mvc 异步超时
│       ├── db\migration\V4__add_speaking_avatar_key.sql         ← 新增（Task 2）
│       ├── db\migration\V5__create_simulation_tables.sql        ← 新增（Task 3）
│       ├── prompts\v1\scammer.txt / victim.txt / narrator.txt / report.txt   ← 新增（Task 3/6）
│       └── simulation\scripted\*.json                           ← 新增：脚本模型剧本（仅 scripted 提供者读取）
├── backend\src\main\java\db\migration\V6__seed_agent_prompts.java ← 新增（Task 3）：Flyway Java 迁移，读取 prompts\v1\*.txt
├── backend\src\test\java\com\aiscam\antiscam\
│   ├── timing\TimingCalibratorTest.java
│   ├── simulation\DeadlineCalculatorTest.java / OutcomeRulesTest.java / ScenarioGoalRulesTest.java
│   ├── simulation\SimulationStartApiTest.java / SimulationStateAssemblerTest.java / PresentationReceiptRulesTest.java
│   ├── simulation\OrchestratorFlowTest.java / MinimumRoundsPrecheckTest.java / LateAgentResultIsDiscardedTest.java
│   ├── simulation\PauseResumeTest.java / SimulationPermissionTest.java / InternalNoteNeverExposedTest.java
│   ├── agent\AgentOutputValidatorTest.java / EvidenceValidatorTest.java / AgentContextIsolationTest.java / PromptRendererTest.java
│   ├── media\SentenceSegmenterTest.java / VoiceMapperTest.java / SilentTtsClientTest.java
│   └── sse\SimulationEventHubTest.java
└── frontend\src\
    ├── api\types.ts / http.ts                                   ← 修改：演绎类型、keepalive 退出
    ├── api\simulation.ts / timing.ts                            ← 新增：唯一演绎请求入口
    ├── simulation\                                              ← 新增：纯 TS 逻辑（可单测）
    │   ├── performanceDirector.ts      单一时钟演出状态机
    │   ├── eventInbox.ts               SSE 去重、按对象合并、版本防回退
    │   ├── segmentReveal.ts            分句逐字进度计算
    │   ├── timingSampler.ts            API-42 采样与过期前刷新
    │   ├── audioTrack.ts               HTMLAudioElement 封装（静音同时间轴、暂停/恢复）
    │   ├── assetPreloader.ts           四张立绘预加载与校验
    │   └── liveGuard.ts                刷新识别、pagehide keepalive 退出、路由离开确认
    ├── components\simulation\
    │   ├── OpeningScene.vue + scenes\TaskRebateScene.vue / FakeInvestmentScene.vue / ImpersonationLoanScene.vue
    │   ├── CharacterCards.vue / SimulationStage.vue / StageCharacter.vue / SpeechBubble.vue
    │   ├── NarrationPanel.vue / RiskNodeBar.vue / SettingsOverlay.vue / WaitingHint.vue / TerminalNotice.vue
    ├── views\SimulationView.vue                                  ← 新增：/simulation
    ├── views\ReportEntryView.vue                                 ← 新增：/simulations/:id/report（本阶段说明页）
    ├── views\ConfigurationView.vue                               ← 修改：「进入演绎」
    ├── components\ProfileFormFields.vue / AvatarUploader.vue     ← 修改（Task 2）：两张立绘
    ├── router\index.ts                                           ← 修改：两条 USER 路由
    └── __tests__\simulation-api.spec.ts / timing-sampler.spec.ts / segment-reveal.spec.ts /
                  event-inbox.spec.ts / performance-director.spec.ts / simulation-view.spec.ts /
                  settings-overlay.spec.ts / configuration.spec.ts（修改）/ admin.spec.ts（修改）
```

**结构约束：**
- 依赖方向：`simulation` → `agent`、`media`、`timing`、`sse`、`content`（只读实体与 `AvatarStore`）；`agent`、`media`、`timing`、`sse` 不得依赖 `simulation.service`/`engine`；`content`、`admin` 不得依赖 `simulation`（Task 2 的快照头像授权通过 `content` 定义的 `SnapshotAvatarReferences` 接口反向注入实现，实现类放在 `simulation`）。
- **所有对数据库演绎表的写操作只出现在 `SimulationTransitions`**（及 Task 3 的迁移）；编排、回执、暂停、退出服务只调用它；它的每个公共方法就是数据库设计 §7.3 表中的一个短事务，方法内禁止任何外部调用或等待。
- 编排引擎与预备区是**唯一**调用 `agent`、`media` 的地方；控制器不得直接调用模型或 TTS。
- DTO 只做映射：任何 DTO 构造器都不接收 `internal_note`；`SimulationStateAssembler` 是 SimulationState 的唯一组装点（HTTP 响应与 SSE 共用）。
- 前端：`api/types.ts` 是唯一类型来源，`api/simulation.ts` 是唯一演绎请求入口，组件不得直接 `fetch`/`new EventSource`；`simulation/*.ts` 不引用 Vue，可在 Vitest 中纯逻辑测试；演绎页状态留在视图与其 composable 内，不新增 Pinia store。

---

## 五、任务清单

### Task 0：开工检查（不提交代码）

- [ ] **Step 1：确认基线可构建。** `cd backend && .\mvnw.cmd package`；`cd frontend && npm.cmd ci && npm.cmd test && npm.cmd run build`；`node tools/validate-openapi.mjs`。全部通过后再开始；失败则先回报，不在本阶段顺手修。
- [ ] **Step 2：确认文档版本。** `docs/` 下四份 V1.1/V3.2 文档即本计划依据；README 顶部链接仍指向 V1.0/V3.1，Task 15 统一更新。
- [ ] **Step 3：把第七章 7.1 中已确认的决策 D-1～D-4**（2026-10-18 需求方确认）原样写入 README「第四阶段决策记录」小节。
- [ ] **Step 4：准备外部依赖。** 申请模型 API Key（环境变量 `LLM_API_KEY`，只放 `.env`，已在 `.gitignore`）；确认 CosyVoice 运行主机（开发期本机或 GPU 云主机）与参考音色素材来源（D-3：可自行生成或从网上获取，记录来源）。外部依赖未就绪不阻塞 Task 1～14（全部可用 `scripted`/`silent` 提供者完成），只阻塞 Task 15。
- [ ] **Step 5：新建分支** `git checkout -b phase4-simulation`。

---

### Task 1：OpenAPI 同步到接口文档 V1.1（契约先行）

**Files:**
- Modify: `openapi.yaml`
- Modify: `tools/validate-openapi.mjs`

**Interfaces:**
- Consumes: `docs/AI反诈情景推演平台_接口文档_V1.1.md` 第 5～8 章（以第 7 章字典为准；接口文档 §10.1 已声明 V1.1 新增内容尚未同步到 yaml）
- Produces（yaml 中必须新增/修改）：
  - 路径：`POST /simulations/{id}/pause`（`pauseSimulation`）、`POST /simulations/{id}/resume`（`resumeSimulation`），响应 `PauseResultResponse`，错误码按 API-43/44 表。
  - Schema 新增：`AudioSegment`、`PauseResult`、`PauseResultResponse`、`SessionPausedEvent`、`SessionResumedEvent`（加入 `x-event-schemas`，合计 11 类）。
  - Schema 修改：`SimulationState` 增加必需字段 `nextAction`（若 V1.0 yaml 缺失）、`paused`、`pausedAt`、`pausedCreditMs`（0～300000），`deadlineAt` 描述改为有效截止；`LiveMessage` 增加 `actionText`、`audioDurationMs`（≥1 或 null）、`segments`（`AudioSegment[]` 或 null）；`HistoryMessage` 增加 `actionText`（历史不含音频与内部意图）；`ScammerProfile`/`VictimProfile`/`AdminScammerProfile`/`AdminVictimProfile` 增加必需 `speakingAvatar: AvatarRef`；`ScammerWrite`/`VictimWrite`/`ScammerUpdate`/`VictimUpdate` 增加必需 `speakingAvatarKey: AvatarKey`。
  - 描述修改：API-14（演绎页点击时发出）、API-17（开场回执覆盖场景介绍与人物卡）、API-18（分句逐字、动作说明、嘴部动画）、API-42（演绎页加载期间采样）。
  - **删除**第三阶段新增的 `DELETE /admin/scammer-profiles/{id}` 与 `DELETE /admin/victim-profiles/{id}` 两条路径及仅被它们使用的 Schema/示例（D-1 已确认去掉删除功能，与 PRD §5.3、BR-P09「不永久删除」一致）。
  - `info.version` 改为 `1.1.0`，`info.description` 改为「44项正式HTTP操作、11类SSE事件」。

- [ ] **Step 1：先写失败的契约断言。** 在 `validate-openapi.mjs` 路径列表追加 API-14～API-25、API-42～API-44 全部路径/方法；并追加：

```js
const s = document.components.schemas
for (const f of ['paused', 'pausedAt', 'pausedCreditMs', 'nextAction']) assert.ok(s.SimulationState.required.includes(f), `SimulationState.${f}`)
assert.equal(s.SimulationState.properties.pausedCreditMs.maximum, 300000)
for (const f of ['actionText', 'audioDurationMs', 'segments']) assert.ok(s.LiveMessage.required.includes(f), `LiveMessage.${f}`)
for (const f of ['startMs', 'endMs', 'charStart', 'charEnd']) assert.ok(s.AudioSegment.required.includes(f))
for (const n of ['ScammerProfile', 'VictimProfile', 'AdminScammerProfile', 'AdminVictimProfile']) assert.ok(s[n].required.includes('speakingAvatar'), n)
for (const n of ['ScammerWrite', 'VictimWrite']) assert.ok(s[n].required.includes('speakingAvatarKey'), n)
assert.ok(!('internalNote' in s.LiveMessage.properties) && !('internalNote' in s.HistoryMessage.properties))
assert.equal(Object.keys(document['x-event-schemas'] ?? {}).length, 11)
for (const p of ['/admin/scammer-profiles/{id}', '/admin/victim-profiles/{id}']) assert.ok(!document.paths[p]?.delete, `DELETE ${p} must be removed (D-1)`)
```

（`x-event-schemas` 的实际位置以现有 yaml 为准，先 `grep -n x-event-schemas openapi.yaml` 确认后再写断言。）
- [ ] **Step 2：运行确认失败** `node tools/validate-openapi.mjs` → FAIL（缺 pause 路径与新字段）。
- [ ] **Step 3：修改 yaml。** 逐项对照接口文档第 7 章字典，所有新对象 `additionalProperties: false`；为 API-43/44 与 `message.saved` 补齐示例（示例须通过 Schema 校验）；不改动与 V1.1 无关的既有定义。
- [ ] **Step 4：运行确认通过**，并执行 `cd frontend && npm.cmd run validate:api`。
- [ ] **Step 5：提交** `git commit -m "docs(api): sync openapi.yaml to interface spec V1.1 (pause/resume, segments, speaking avatar)"`

---

### Task 2：V1.1 基线对齐——张嘴立绘、快照头像授权、移除画像永久删除

> 第二、三阶段按 V1.0 实现，画像只有一张头像。演出层要求闭嘴/张嘴两帧（PRD BR-P09、§14.3；数据库 §5.3～5.4、§10.3 第 6 条；DBV-20），必须先补齐，否则演绎页无法实现嘴部开合。

**Files:**
- Modify: `tools/generate-avatars.py`（新增 `portrait(index, speaking=False)`：张嘴帧把嘴部 `arc` 换成同位置的深色椭圆，其余像素一致，尺寸同为 512×512；输出两组键）
- Create: `backend/var/avatars/<sha256>.png` × 5（张嘴帧）
- Create: `backend/src/main/resources/db/migration/V4__add_speaking_avatar_key.sql`
- Modify: `content/domain/ScammerProfile.java`、`VictimProfile.java`（`speakingAvatarKey` 字段与只读访问器、写方法参数）
- Modify: `content/avatar/AvatarStore.java`（新增 `Dimension dimensions(String storedKey)`，复用既有解码校验）
- Modify: `content/web/dto/ScammerView.java`、`VictimView.java`（增加 `AvatarRef speakingAvatar`）
- Modify: `content/service/ContentService.java`（`avatar(key)` 授权：闭嘴或张嘴键被启用画像引用 **或** `SnapshotAvatarReferences.referencedByUser(userId, storedKey)` 为真）
- Create: `content/avatar/SnapshotAvatarReferences.java`（接口；本任务提供「恒为 false」的默认实现 `NoSnapshotAvatarReferences`，Task 3 由 `simulation` 提供真实实现并以 `@Primary` 替换）
- Modify: `content/startup/ContentStartupCheck.java`（校验两张立绘可读且尺寸一致；对两键相同的非种子画像只记 WARN，见下）
- Modify: `admin/web/dto/ScammerWriteRequest.java`、`ScammerUpdateRequest.java`、`VictimWriteRequest.java`、`VictimUpdateRequest.java`（必需 `speakingAvatarKey`）、`AdminScammerView.java`、`AdminVictimView.java`（`speakingAvatar`）
- Modify: `admin/service/AdminProfileService.java`（保存前：两键都能 `storedKey` 解析、都可解码、像素尺寸一致，否则 `ApiException.field("speakingAvatarKey","VALUE_INVALID","两张立绘尺寸必须一致")`）
- Modify: `frontend/src/api/types.ts`（`speakingAvatar`、`speakingAvatarKey`）、`components/ProfileFormFields.vue`、`components/AvatarUploader.vue`（两个上传位：「闭嘴立绘（兼头像）」「张嘴立绘」，各自预览；两张都成功才允许保存）
- Modify（D-1 移除删除功能）：`admin/web/AdminProfileController.java`（删除两个 `@DeleteMapping`）、`admin/service/AdminProfileService.java`（删除 `deleteScammer`/`deleteVictim` 及仅为其服务的仓库方法）、`frontend/src/api/admin.ts`（删除删除调用）、`frontend/src/api/http.ts`（若 `http.delete` 已无调用方则一并删除）、`frontend/src/views/AdminProfilesView.vue` 及相关组件（删除「删除」按钮与确认框，停用/启用保留）、`tools/smoke-admin.ps1`（删除删除用例，改为断言 `DELETE` 不可用且记录仍在）、`README.md` 第三阶段小节（删去删除接口行与说明）
- Test: 修改 `ContentRulesTest`、`AdminRulesTest`、`frontend/src/__tests__/admin.spec.ts`、`configuration.spec.ts`；修改 `tools/smoke-admin.ps1`、`tools/smoke-content.ps1` 的写入载荷与字段断言

**V4 迁移内容（逐字顺序）：**

```sql
ALTER TABLE scammer_profile ADD COLUMN speaking_avatar_key VARCHAR(255) NULL AFTER avatar_key;
ALTER TABLE victim_profile  ADD COLUMN speaking_avatar_key VARCHAR(255) NULL AFTER avatar_key;
-- 五个种子画像：按 avatar_key 精确匹配回填张嘴帧（键值取自 generate-avatars.py 的实际输出）
UPDATE scammer_profile SET speaking_avatar_key = 'avatars/<陈启明张嘴sha>.png' WHERE avatar_key = 'avatars/3e1d7c56…becc.png';
-- ……其余四条同理……
-- 管理员在第三阶段新增的画像没有张嘴帧：临时回填为闭嘴帧本身（尺寸天然一致），由启动检查 WARN 列出，需管理员补传
UPDATE scammer_profile SET speaking_avatar_key = avatar_key WHERE speaking_avatar_key IS NULL;
UPDATE victim_profile  SET speaking_avatar_key = avatar_key WHERE speaking_avatar_key IS NULL;
ALTER TABLE scammer_profile MODIFY speaking_avatar_key VARCHAR(255) NOT NULL;
ALTER TABLE victim_profile  MODIFY speaking_avatar_key VARCHAR(255) NOT NULL;
```

- [ ] **Step 1：写失败测试。**
  - `ContentRulesTest`：用户端画像 JSON 恰好包含 `avatar` 与 `speakingAvatar` 两个 `AvatarRef`，`url` 前缀 `/anti.scam/v1/avatars/`；张嘴键被启用画像引用时 `GET /avatars/{key}` 200；既非启用画像引用又非本人快照引用 404。
  - `AdminRulesTest`：新增/编辑缺 `speakingAvatarKey` → 400 `REQUIRED`；两张尺寸不同 → 400 字段 `speakingAvatarKey`；尺寸相同 → 201/200 且后台视图含 `speakingAvatar`（`/admin/avatars/` 前缀）。
  - `admin.spec.ts`：表单出现两个上传位；只上传一张时保存按钮禁用；保存载荷含两个键；画像列表与编辑区**不再出现「删除」按钮**，停用/启用仍可用。
  - `AdminRulesTest`（D-1）：`DELETE /admin/scammer-profiles/{id}`、`DELETE /admin/victim-profiles/{id}` 不再成功（非 2xx，实际状态码以框架对未映射方法的处理为准并写入测试注释），请求后该画像仍可通过详情接口读取。
- [ ] **Step 2：运行确认失败** `.\mvnw.cmd test "-Dtest=ContentRulesTest,AdminRulesTest"`；`npm.cmd test`。
- [ ] **Step 3：生成素材并实现。** 先运行 `python tools/generate-avatars.py`（需 Pillow，仅开发机）得到五个张嘴键，填入 V4；再改实体、DTO、服务、前端。实体 `speakingAvatarKey` 只加 getter 与既有写方法参数，不加 setter。
- [ ] **Step 4：验证。** 单元测试通过；`pwsh -NoProfile -File tools/smoke-content.ps1` 与 `tools/smoke-admin.ps1`（已同步载荷）在隔离库上通过，确认 V1→V4 在空库上顺序执行成功（如实记录这是首次在空库上跑通全部迁移）。
- [ ] **Step 5：提交** `git commit -m "feat(content): V1.1 speaking avatar frame, snapshot avatar access; remove permanent profile deletion (D-1)"`

---

### Task 3：演绎数据层——V5 五表、V6 Prompt 种子、实体与仓库

**Files:**
- Create: `backend/src/main/resources/db/migration/V5__create_simulation_tables.sql`
- Create: `backend/src/main/java/db/migration/V6__seed_agent_prompts.java`（Flyway `BaseJavaMigration`：读取 `prompts/v1/{scammer,victim,narrator,report}.txt`，插入四行 `version_no=1, is_active=1`；覆写 `getChecksum()` 返回四个文件内容的 CRC32 组合，使文本被改动后 Flyway 校验失败而不是静默漂移）
- Create: `backend/src/main/resources/prompts/v1/*.txt`（内容要求见 Task 6；本任务先放入通过渲染变量检查的完整初版）
- Create: `simulation/domain/`：`SimulationSession`、`SimulationRound`、`SimulationMessage`、`SimulationReport`、`AgentPrompt` 五个实体；枚举 `SimulationStatus`、`RoundPhase`、`SpeakerRole`、`PresentationStatus`、`OutcomeCode`、`LimitReason`、`InterruptionCode`（含固定中文文案）、`ReportStatus`、`PromptType`；仓库五个
- Create: `simulation/snapshot/SnapshotAvatarReferencesImpl.java`（`@Primary` 实现 Task 2 接口）
- Test: `simulation/SimulationSchemaRulesTest.java`（纯单元：枚举与文案映射）；DB 约束在 Task 14 冒烟中以真实 MySQL 断言（DBV-03、DBV-19）

**V5 建表要点（字段、类型、默认值逐字取自数据库设计 §5.5～5.9，下列为必须出现的约束；约束名按 `ck_/uq_/idx_/fk_` 前缀）：**

| 表 | 必须实现的约束/索引 |
|---|---|
| `agent_prompt` | `uq_prompt_type_version(prompt_type,version_no)`；生成列 `active_type = CASE WHEN is_active=1 THEN prompt_type ELSE NULL END` + `uq_prompt_active_type`；`prompt_type IN ('SCAMMER','VICTIM','NARRATOR','REPORT')` |
| `simulation_session` | 外键 7 条（user、scenario、两画像、四 Prompt）全部 `RESTRICT`；`uq_session_start_request(user_id,start_request_id)`；生成列 `active_user_id = CASE WHEN status='RUNNING' THEN user_id ELSE NULL END` + `uq_session_active_user`；`status IN (...)`；`current_round_no BETWEEN 0 AND 20`；`paused_total_ms BETWEEN 0 AND 300000`；`deadline_at = started_at + INTERVAL (600000 + paused_total_ms) * 1000 MICROSECOND`；三种状态的空值组合（数据库 §6.3 逐条）；终态 `paused_at IS NULL`；`status<>'FINISHED' OR outcome_code='UNDETERMINED' OR current_round_no>=5`；`limit_reason` 仅 UNDETERMINED 非空；索引 `idx_session_user_history(user_id, started_at DESC, id DESC)`、`idx_session_status_deadline(status, deadline_at, id)` 及 7 个外键支撑索引 |
| `simulation_round` | `uq_round_session_no(session_id,round_no)`；`round_no BETWEEN 1 AND 20`；`risk_score IS NULL OR risk_score IN (0,25,50,75,100)`；分析字段组「全 NULL」或「全部必填」两种合法组合（含 `evidence_json` 为 ARRAY、`analysis_saved_at`）；`goal_achieved=1 → actual_fraud_occurred=1`；`candidate_outcome` 与 `candidate_reason` 同有同无且只允许三类明确结局；`round_no>=5 OR (candidate_outcome IS NULL AND candidate_reason IS NULL)`；`analysis_presented_at` 非空 → 分析已保存且 `phase='COMPLETE'`；`phase` 白名单 7 值 |
| `simulation_message` | `uq_message_round_role(round_id,speaker_role)`；`speaker_role IN ('SCAMMER','VICTIM')`；`content`/`action_text`/`internal_note` 为 TEXT；`presentation_status` 四值；COMPLETED ⇔ 有完成时间且无错误码；FAILED ⇔ 有错误码且无完成时间；PENDING/PRESENTING 两者皆空 |
| `simulation_report` | 主键即 `session_id`（外键）；四种状态的字段组合（数据库 §6.3「报告字段组合」逐条）；`idx_report_queue(status,queued_at,session_id)`、`idx_report_deadline(status,attempt_deadline_at,session_id)` |

所有 `CHECK` 的条件必填必须写成显式 `IS NOT NULL` 的两种合法组合（数据库 §6.3 末段：`UNKNOWN` 会通过 CHECK）。JSON 列加 `JSON_TYPE(x)='OBJECT'/'ARRAY'` 检查。字符集 `utf8mb4`、排序 `utf8mb4_0900_bin`、引擎 InnoDB。

**实体映射约定：**
- JSON 列映射为 `String`，由 `ConfigurationSnapshots`/`RuntimeSnapshot` 用 Jackson 读写（不使用 Hibernate JSON 类型，避免序列化差异）。
- 生成列 `active_user_id`、`active_type` 用 `@Column(insertable=false, updatable=false)`。
- `state_version` 是应用层版本闸门，**不要**用 JPA `@Version`（会话行已通过悲观锁串行化）。
- 仓库提供 `@Lock(PESSIMISTIC_WRITE) Optional<SimulationSession> lockById(long id)`、`lockByUserAndStartRequest(...)`；`SysUser` 行锁复用 `UserRepository` 新增的 `lockById`；画像共享锁 `@Lock(PESSIMISTIC_READ)` 的 `shareLockById`。
- `SimulationMessage` 不提供 `content`/`actionText`/`internalNote` 的 setter；构造后不可变。`internalNote` 的 getter 包级可见或命名为 `internalNoteForAgents()`，便于复审时检索使用点。

- [ ] **Step 1：写失败测试** `SimulationSchemaRulesTest`：`InterruptionCode` 九个值各有非空中文文案且不含技术词；`OutcomeCode.displayText` 为「诈骗目标达成/受骗后止损/未受骗结束/结局未定」；`ReportStatus` → 「生成中/生成中/已完成/生成失败」。
- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现迁移、实体、仓库。** 启动应用（`dev` 配置连本地库）确认 Flyway V5、V6 执行成功、`ddl-auto: validate` 通过；用 `SHOW CREATE TABLE` 人工核对约束齐全。
- [ ] **Step 4：在空的隔离库上执行一次 V1→V6**（可临时复用 `smoke-admin.ps1` 的启动段，或直接等 Task 14 脚本），并手工执行三条应被拒绝的 SQL：同用户第二条 RUNNING 会话、`round_no=3` 写 `candidate_outcome`、`risk_score=10`，确认均报约束错误。把结果记录到 Task 15 的验收记录草稿。
- [ ] **Step 5：提交** `git commit -m "feat(simulation): schema V5/V6, entities and repositories for simulation tables"`

---

### Task 4：点击计时采样与开始演绎（API-42、API-14）

**Files:**
- Create: `config/SimulationProperties.java`（`@ConfigurationProperties("app.simulation")`，见下方配置表）
- Create: `timing/TimingSampleStore.java`、`timing/TimingCalibrator.java`、`timing/CalibratedStart.java`、`timing/web/TimingController.java`、`timing/web/dto/TimingSampleView.java`
- Create: `media/VoiceCatalog.java`、`media/VoiceMapper.java`（开始时需要固定音色，因此在本任务实现）
- Create: `simulation/snapshot/ConfigurationSnapshots.java`、`simulation/snapshot/RuntimeSnapshot.java`
- Create: `simulation/service/SimulationStartService.java`、`simulation/service/SimulationTransitions.java`（本任务只实现 `createSession`）
- Create: `simulation/web/SimulationController.java`（本任务只有 `POST /simulations`）、`simulation/web/dto/StartRequest.java`、`TimingEvidence.java`
- Modify: `common/error/ApiException.java`（新增 `activeSimulationExists(String activeSessionId)`、`idempotencyConflict()`、`profileUnavailable()`、`timingNotReady()`、`stageConflict()`、`presentationConflict()`、`audioNotReady()`、`audioExpired()`；错误码与 HTTP 状态逐字取自接口文档 §8）
- Modify: `application.yml`、`application-dev.yml`
- Test: `timing/TimingCalibratorTest.java`、`media/VoiceMapperTest.java`、`simulation/SimulationStartApiTest.java`

**配置项（`application.yml`，括号内为默认值；标注 TBD 的为待实测参数，只能改值不能改语义）：**

| 键 | 默认 | 说明 |
|---|---|---|
| `app.simulation.timing.sample-ttl-ms` | 60000 | 样本有效期（TBD-01a） |
| `app.simulation.timing.max-uncertainty-ms` | 1500 | `(receive−send)/2` 上限（TBD-01a） |
| `app.simulation.timing.max-click-to-arrival-ms` | 30000 | 点击到请求到达的最大间隔（TBD-01a） |
| `app.simulation.llm.provider` | `deepseek` | `deepseek` 或 `scripted`（后者仅 dev/test） |
| `app.simulation.llm.base-url` / `model` / `api-key` | `https://api.deepseek.com` / `${LLM_MODEL}` / `${LLM_API_KEY}` | 模型标识部署时按官方文档记录（V-05） |
| `app.simulation.llm.call-timeout-ms` | 20000 | 单次调用上限，实际取 `min(该值, 剩余有效预算)` |
| `app.simulation.llm.transient-retries` | 2 | 未发布内容的透明重试次数（与 BR-P12 的 2 次重新生成分开计数） |
| `app.simulation.tts.provider` | `cosyvoice` | `cosyvoice` 或 `silent`（后者仅 dev/test） |
| `app.simulation.tts.gateway-url` | `${TTS_GATEWAY_URL:http://127.0.0.1:50080}` | 内网地址，不对公网开放 |
| `app.simulation.tts.voices` | 列表 | `{id, ageGroup: YOUTH/MIDDLE/SENIOR, gender: MALE/FEMALE/NEUTRAL, rank: PRIMARY/BACKUP}`，每类至少主选+备选（V-09） |
| `app.simulation.audio-temp-dir` | `var/tmp-audio` | 临时语音目录，终态释放 |
| `app.simulation.sse.heartbeat-ms` / `emitter-timeout-ms` | 15000 / 1800000 | TBD-04 |
| `app.simulation.connection.lost-grace-ms` | 30000 | 心跳容忍窗口（TBD-05） |
| `app.simulation.executors.lanes` / `io` | 8 / 32 | 编排通道线程与外部调用并发（3 场并行实测后锁定） |
| `app.simulation.report-attempt-timeout-ms` | 120000 | 只写入 runtime_snapshot，供下一阶段使用 |

`SimulationProperties` 在 `@PostConstruct` 中校验：非 `dev`/`test` profile 下 `provider` 为 `scripted`/`silent` 时**启动失败**；`deepseek` 下 `api-key` 为空时启动失败（`dev` 下允许并在首次调用时报 `DIALOGUE_FAILED`）。

**接口与算法：**
- `TimingSampleStore.issue(httpSessionId, userId) -> TimingSample(sampleId, serverSampledAt, expiresAt, methodVersion="1.0")`：`sampleId` 为 128 位随机数的 base64url；内存 `ConcurrentHashMap`，过期清理；**服务重启后样本全部失效**（开始请求 400，前端重新采样并请用户再次点击）。
- `TimingCalibrator.calibrate(sample, evidence, receivedAt) -> CalibratedStart(startedAt, receivedAt, timingEvidenceJson)`，校验顺序（接口文档 §7 TimingEvidence）：样本存在且未过期 → 属于当前 HTTP Session 与当前用户 → `send ≤ receive ≤ click` → `uncertainty = (receive − send)/2 ≤ max-uncertainty-ms` → `startedAt = serverSampledAt + (click − (send + receive)/2)` → `startedAt ≤ receivedAt + uncertainty` → `receivedAt − startedAt ≤ max-click-to-arrival-ms` → `startedAt + 600s > receivedAt`。任一失败 `ApiException.field("timing.<字段>", "VALUE_INVALID", 说明)`；**禁止**任何回退到 `receivedAt` 的分支。`timingEvidenceJson` 保存 `method_version`、`sample_id`、三个客户端单调值、`server_sampled_at`、`estimated_offset_ms`、`uncertainty_ms`（数据库 §7.7）。
- `VoiceMapper.map(scammerSnapshot, victimSnapshot) -> VoicePair(scammerVoiceId, victimVoiceId, mappingVersion="1")`：年龄 <35 → YOUTH（含 18 岁以下，见 D-4）、35—59 → MIDDLE、≥60 → SENIOR；`gender` 精确等于「男」→ MALE、「女」→ FEMALE，否则 NEUTRAL；取 PRIMARY；双方相同则受害者改取同类 BACKUP；缺少所需音色时启动检查已失败，不在运行时降级。
- `SimulationStartService.start(userId, httpSessionId, StartRequest) -> StartOutcome(created: boolean, state)`，严格按数据库 §7.1：

```text
tx(READ COMMITTED) {
  lock sys_user(userId)                                   // 串行入口
  existing = session by (userId, startRequestId)
  if existing: 三个 ID 与原快照来源一致 → return (false, state(existing))  // 200，即使已终态
               否则 → 409 IDEMPOTENCY_CONFLICT
  if RUNNING session of user exists → 409 ACTIVE_SIMULATION_EXISTS(activeSessionId)
  calibrated = TimingCalibrator.calibrate(...)            // 400 字段错误
  share-lock scenario, scammer, victim；任一画像 is_enabled=0 或不存在 → 409 PROFILE_UNAVAILABLE
  校验四张立绘可读（AvatarStore.load）
  prompts = 一次查询取四类 is_active=1；每类恰好一个，否则 500 DATA_INCONSISTENT
  insert simulation_session(RUNNING, current_round_no=0, state_version=0,
         started_at, received_at, timing_evidence, deadline_at=started_at+600s,
         三份完整快照, 四个 prompt_id, runtime_snapshot(含 VoicePair、pacing_config))
}
afterCommit: 发布 session.started；orchestrator.onSessionStarted(sessionId)   // Task 8 接入，本任务先留空实现
```

  唯一约束冲突（并发双击）不转成未知错误：回滚后按 `startRequestId` 或活动会话回查并返回对应 200/409。
- `ConfigurationSnapshots`：三份 JSON 按数据库 §10.2 完整字段（含 `speaking_avatar_key`、`row_version`、开始时 `is_enabled`、场景 `focus`），ID 用十进制字符串；提供 `toConfigurationView()` 映射为与 `ScenarioView/ScammerView/VictimView` 相同的用户端结构（头像 URL 用 `/anti.scam/v1/avatars/` 前缀）。
- `runtime_snapshot` 结构：`{schema_version:1, app_build, ruleset_version:"PRD-V3.2", model_config:{provider, model, temperature:{scammer,victim,narrator,report}, max_tokens}, media_config:{scammer_voice, victim_voice, voice_mapping_version, segmentation_version:"1", animation_version:"1", scene_intro_version:"1"}, pacing_config:{min_rounds:5, max_rounds:20, max_regenerations:2, line_target_chars:50, analysis_target_chars:40, scene_intro_max_ms:15000, cards_max_ms:8000, reading_ms:5000}, report_attempt_timeout_ms}`；不含密钥；**不经任何用户接口返回**。
- 控制器：`POST /anti.scam/v1/simulations`，`@RequestBody StartRequest`（Jackson 已 `fail-on-unknown-properties`，未知字段 400 `UNKNOWN_FIELD`），新建 201、幂等 200；`GET /anti.scam/v1/timing/samples` 拒绝任何查询参数，`Cache-Control: no-store`。

- [ ] **Step 1：写失败测试。**

```java
// TimingCalibratorTest（纯单元，注入固定 Clock）
@Test void startedAtIsMappedFromClickNotFromArrival()        // sample@T, send=1000, recv=1200, click=4100 → startedAt = T+3000ms
@Test void rejectsExpiredSample_otherSessionsSample_andOtherUsersSample()
@Test void rejectsOutOfOrderMonotonicValues()                 // send>recv、recv>click → 400 字段 timing.clientReceiveMonotonicMs/clientClickMonotonicMs
@Test void rejectsLargeUncertaintyAndFutureClickAndStaleClick()
@Test void neverFallsBackToReceivedAt()                       // 所有失败路径均抛异常，没有返回值
// VoiceMapperTest
@Test void mapsByAgeBandAndGender()                           // 35岁男→MIDDLE_MALE；66岁女→SENIOR_FEMALE；22岁女→YOUTH_FEMALE
@Test void victimFallsBackToBackupWhenSameVoice()            // 两个 28 岁女性 → 受害者用 BACKUP
@Test void nonBinaryGenderTextUsesNeutralVoiceOfAgeBand()
// SimulationStartApiTest（@WebMvcTest，服务层 mock）+ 服务层单元测试（仓库 mock）
@Test void start_returns201WithRunningStateAndNullRiskAndReport()   // currentRoundNo=0、latestRiskScore=null、outcome/interruption/report=null、paused=false、pausedCreditMs=0
@Test void sameStartRequestId_returns200SameSession_evenWhenFinished()
@Test void sameStartRequestId_differentProfiles_returns409IdempotencyConflict()
@Test void activeRunning_returns409WithActiveSessionId()
@Test void disabledProfile_returns409ProfileUnavailable_noReplacement()
@Test void unknownField_outcomeCode_returns400UnknownField()
@Test void admin_gets403_anonymous_gets401_missingCsrf_gets403()
@Test void runtimeSnapshotAndTimingEvidenceAreNeverInResponse()
```

- [ ] **Step 2：运行确认失败** `.\mvnw.cmd test "-Dtest=TimingCalibratorTest,VoiceMapperTest,SimulationStartApiTest"`。
- [ ] **Step 3：实现。** 注意：`createSession` 是 `SimulationTransitions` 的第一个方法；服务层只编排校验与调用；`Clock` 以 Bean 注入（默认 `Clock.systemUTC()`），后续所有时间判断都用它，测试可替换。
- [ ] **Step 4：运行确认通过**，既有测试全部仍通过。
- [ ] **Step 5：提交** `git commit -m "feat(simulation): timing samples and start simulation with snapshot, voice mapping (API-42, API-14)"`

---

### Task 5：状态读取与 SSE 事件中心（API-15、API-16）

**Files:**
- Create: `simulation/service/SimulationStateAssembler.java`、`SimulationQueryService.java`
- Create: `simulation/web/dto/`：`SimulationStateView`、`LiveRoundView`、`LiveMessageView`、`AudioSegmentView`、`AnalysisView`、`OutcomeView`、`InterruptionView`、`ReportSummaryView`、`ReportViewView`（仅供 `session.state` 使用）、`RiskPointView`
- Create: `sse/SimulationEventHub.java`、`sse/SimulationEvent.java`、`sse/AfterCommitPublisher.java`
- Modify: `simulation/web/SimulationController.java`（`GET /simulations/{id}`、`GET /simulations/{id}/events`）
- Modify: `config/SecurityConfig.java`：在 `authorizeHttpRequests` 最前面加入 `.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()`（SSE 异步派发需要；**不改动**任何 URL 规则）
- Modify: `application.yml`：`spring.mvc.async.request-timeout` 与 `emitter-timeout-ms` 一致
- Test: `simulation/SimulationStateAssemblerTest.java`、`sse/SimulationEventHubTest.java`、`simulation/SimulationPermissionTest.java`（本任务覆盖 GET 与 SSE，后续任务继续追加）、`simulation/InternalNoteNeverExposedTest.java`

**组装规则（`SimulationStateAssembler.assemble(session, currentRound, messages, report, now)`，唯一组装点）：**

| 字段 | 规则 |
|---|---|
| `stateVersion` | `state_version` 十进制字符串 |
| `deadlineAt` | 存储的 `deadline_at`（不把进行中的暂停时长预先加进去；前端暂停时自行冻结） |
| `paused` / `pausedAt` / `pausedCreditMs` | `paused_at != null` / `paused_at` / `paused_total_ms` |
| `configuration` | `ConfigurationSnapshots.toConfigurationView()`，**永不**回查当前画像表 |
| `currentRound` | `current_round_no=0` 时 `null`；否则当前轮：`interactionComplete` = 两条消息都存在；`presentationComplete` = `phase=COMPLETE`；`messages` 按 SCAMMER、VICTIM 排序；`analysis` 仅 `analysis_saved_at` 非空时给出 |
| `LiveMessage.audioUrl/audioDurationMs/segments` | 仅当 `status=RUNNING` 且消息 `PRESENTING` 且临时音频元数据存在时为 `/anti.scam/v1/simulations/{sid}/messages/{mid}/audio`、时长、分句；否则三者均 `null` |
| `latestRiskScore` | 本场 `round_no` 最大且已有分析的那一轮的 `risk_score`；无则 `null` |
| `readingUntil` | 当前轮 `reading_until` |
| `nextAction` | `FINISHED` 且当前轮有 `reading_until` → `REPORT`；`RUNNING` 且当前轮 `COMPLETE` 且有 `reading_until` → `NEXT_ROUND`；其余 `null` |
| `outcome` | 仅 FINISHED：`{code, displayText, reason=outcome_reason, limitReason}` |
| `interruption` | 仅 INTERRUPTED：`{code, message=interruption_detail}` |
| `report` | 仅 FINISHED 且报告行存在：`{status, displayText, canRetry=(status==FAILED), attemptNo, updatedAt, error}`；FINISHED 但缺行 → 500 `DATA_INCONSISTENT` |

`session.state` 的 `data = {state, reportView}`；`reportView = {sessionId, simulationStatus, report, unavailableReason, outcome, content:null, riskSeries}`，`unavailableReason`：RUNNING → `SIMULATION_RUNNING`、INTERRUPTED → `SIMULATION_INTERRUPTED`、FINISHED → `null`；`riskSeries`：仅 FINISHED 时为已评分轮次 `{roundNo, score}` 升序（**缺失不补 0**），RUNNING/INTERRUPTED 为空数组（接口文档 §7 ReportView：无正式报告资格时为空）。

**事件中心：**
- `subscribe(sessionId, userId, httpSessionId) -> SseEmitter`：先在只读事务中校验归属（他人/不存在 404，在发送响应头之前抛出），再创建 emitter、立即发送 `session.state`；响应头 `Content-Type: text/event-stream`、`Cache-Control: no-store`、`X-Accel-Buffering: no`。
- 帧格式：`id: <eventId>`、`event: <type>`、`data: <单行 JSON>`、空行；`eventId` 为 UUID。
- `AfterCommitPublisher.publish(sessionId, type, Supplier<Object> dataSupplier)`：在当前事务注册 `afterCommit`，提交后在**新的只读事务**中构造载荷并广播；无事务时直接发布。`SessionStarted/Finished/Interrupted/Paused/Resumed` 的 `data` 均为完整 `SimulationState`。
- 心跳：每 `heartbeat-ms` 向所有 emitter 发送注释帧 `: ping`。
- 关闭：订阅 `HttpSessionDestroyedEvent`（登出、过期、被新登录挤掉）→ 关闭该 HTTP Session 的全部 emitter；会话进入 INTERRUPTED 后发布完事件即关闭；FINISHED 保持（报告变化留给下一阶段）。
- 连接记录：维护 `sessionId → {activeEmitters, lastDisconnectedAt}`，供 Task 9 的 `ConnectionMonitor` 读取。

- [ ] **Step 1：写失败测试。**
  - `SimulationStateAssemblerTest`：开场（`currentRound=null`、`latestRiskScore=null`）；半轮（只有骗子消息，`interactionComplete=false`，`analysis=null`）；消息 PENDING 时 `audioUrl=null`；PRESENTING 时三项齐全；终态时音频三项全为 `null`；第 3 轮无分析时 `latestRiskScore` 取第 2 轮；`nextAction` 三种取值；FINISHED 缺报告行抛 `DATA_INCONSISTENT`。
  - `InternalNoteNeverExposedTest`：构造 `internal_note="SECRET-INTENT-XYZ"` 的消息，断言 `GET /simulations/{id}` 响应体与 `session.state` 帧文本都不包含该字符串。
  - `SimulationEventHubTest`：订阅后第一帧是 `session.state`；`afterCommit` 前不发送、回滚不发送；同一事件 `eventId` 唯一；心跳是 `:` 开头注释；HTTP Session 销毁后 emitter 完成。
  - `SimulationPermissionTest`（追加）：用户 B 读取用户 A 的状态与 SSE → 404 且正文与不存在一致；ADMIN → 403；匿名 → 401；`/simulations/007` → 400、`/simulations/99999999999999999999` → 404。
- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。** 用 `MockMvc` 的 `asyncDispatch` 验证 SSE；`SecurityConfig` 只加派发类型放行一行。
- [ ] **Step 4：运行确认通过**；手工用浏览器开发者工具确认 SSE 首帧（可在 Task 8 后复验）。
- [ ] **Step 5：提交** `git commit -m "feat(simulation): state assembler and SSE event hub (API-15, API-16)"`

---

### Task 6：Agent 执行层——上下文、Prompt、模型调用、输出校验

**Files:**
- Create: `agent/LlmClient.java`（`String completeJson(AgentRole role, String systemPrompt, String userPrompt, Duration timeout)`）、`DeepSeekLlmClient.java`、`ScriptedLlmClient.java`
- Create: `agent/PromptRenderer.java`、`agent/AgentContextAssembler.java`、`agent/AgentRunner.java`
- Create: `agent/ScammerTurn.java`、`VictimTurn.java`、`NarratorJudgement.java`、`EvidenceItem.java`、`ToneHint.java`
- Create: `agent/AgentOutputParser.java`、`AgentOutputValidator.java`、`EvidenceValidator.java`、`AgentCallException.java`（`retryable` 标志 + 归类 `DIALOGUE`/`ANALYSIS`）
- Create: `simulation/rules/FactCode.java`、`ScenarioGoalRules.java`、`OutcomeRules.java`
- Modify: `backend/src/main/resources/prompts/v1/*.txt`（定稿初版）
- Create: `backend/src/main/resources/simulation/scripted/{not-defrauded-r5,goal-achieved-r6,round-limit-20,precheck-regen-r3,precheck-exceeded-r2,invalid-risk,tts-fail-r2}.json`
- Test: `agent/AgentOutputValidatorTest.java`、`EvidenceValidatorTest.java`、`AgentContextIsolationTest.java`、`PromptRendererTest.java`、`simulation/OutcomeRulesTest.java`、`ScenarioGoalRulesTest.java`

**模型输出 JSON（Prompt 中给出完全相同的示例；解析器拒绝缺字段、多字段、类型错误）：**

```json
// SCAMMER
{"line":"台词，约50字以内","action":"模拟行动说明或null","intent":"本轮内部意图","tone":{"speed":"SLOW|NORMAL|FAST","style":"简短语气提示"}}
// VICTIM
{"line":"台词","action":"已完成/正在进行的模拟行动或null","psychology":"本轮内部心理","tone":{"speed":"SLOW|NORMAL|FAST","style":"简短语气提示"}}
// NARRATOR
{"fraudStage":"","speechAnalysis":"","methodAnalysis":"","victimPsychology":"","riskScore":0,"riskReason":"",
 "actualFraudOccurred":false,"goalAchieved":false,"cooperationStopped":false,
 "evidence":[{"factCode":"INITIAL_PAYMENT_COMPLETED","speaker":"VICTIM","source":"ACTION","roundNo":2,"quote":"原文片段","eventOrder":1}],
 "candidateOutcome":null,"candidateReason":null}
```

**`FactCode`（固定枚举，数据库 §7.4）：** `INITIAL_PAYMENT_COMPLETED`（刷单首笔垫付）、`ADDITIONAL_PAYMENT_COMPLETED`（追加投入）、`INVESTMENT_COMPLETED`（投资款投入）、`EXTRA_FEE_PAID`（提现/解冻等额外费用）、`LOAN_TRANSFER_COMPLETED`（借款转账）、`VERIFICATION_CODE_GIVEN`、`CREDENTIALS_GIVEN`、`ACCOUNT_CONTROL_GRANTED`、`OTHER_DANGEROUS_ACTION_EXECUTED`、`INDEPENDENT_VERIFICATION_COMPLETED`、`COOPERATION_STOPPED`。前九个中除最后两类外均属「实际受骗行为」。

**校验规则（`AgentOutputValidator` + `EvidenceValidator`，失败一律抛 `AgentCallException(retryable=true)`，由预备区在预算内透明重试，耗尽后按 `DIALOGUE_FAILED`/`ANALYSIS_FAILED` 中断）：**
1. 角色台词：`line` 去首尾空白后非空；码点数 ≤ 120（硬上限，见 D-4；目标 50 由 Prompt 约束）；`action` 为 null 或非空且 ≤ 120；`line` 中不得包含括号内的动作叙述（正则 `[（(【\[].*?(转账|付款|点击|输入|发送|打开).*?[）)】\]]` 命中即视为动作混入台词，要求重生）；`intent`/`psychology` 非空。
2. 解说：四项分析与 `riskReason` 非空且各 ≤ 120 码点（目标 40）；`riskScore ∈ {0,25,50,75,100}`，否则失败（**不取整**）；`goalAchieved → actualFraudOccurred`；累计事实单调：上一轮已保存 `actual_fraud_occurred=1` 或 `goal_achieved=1` 时本轮不得为 false。
3. 证据：每项 `quote` 必须是被引用消息 `content` 或 `action_text`（由 `source` 指定）的子串；`roundNo ≤` 当前轮；实际受骗、核实、停止类事实只能引用 `speaker=VICTIM`；`actualFraudOccurred=true` 时至少一条实际受骗事实证据（可引用历史轮）；同一条消息内多个行为用 `eventOrder` 递增区分；同一 `quote` 不得同时计为首笔与追加两次。
4. 场景目标（`ScenarioGoalRules.goalAchieved(code, evidence)`）：`TASK_REBATE` 需要 `INITIAL_PAYMENT_COMPLETED` 先于 `ADDITIONAL_PAYMENT_COMPLETED`（先比 `roundNo` 再比 `eventOrder`）；`FAKE_INVESTMENT` 需要 `INVESTMENT_COMPLETED` 先于 `EXTRA_FEE_PAID`；`IMPERSONATION_LOAN` 需要 `LOAN_TRANSFER_COMPLETED` 且其之前不存在 `INDEPENDENT_VERIFICATION_COMPLETED`。模型给出的 `goalAchieved` 与规则计算结果不一致 → 校验失败（程序不替模型改判，也不静默覆盖）。
5. 候选结局（`OutcomeRules.expected(goal, actualFraud, stopped)`）：`goal→GOAL_ACHIEVED`；`actual∧stopped→LOSS_STOPPED`；`¬actual∧stopped→NOT_DEFRAUDED`；否则 `null`。模型 `candidateOutcome` 与之不一致 → 校验失败；`candidateOutcome≠null` 时 `candidateReason` 必须非空；**不得出现 `UNDETERMINED`**。
6. 第 1～4 轮：校验仍按上述规则如实执行；`candidateOutcome≠null` 不是校验失败，而是交给 Task 8 的 BR-P12 预检处理。

**上下文隔离（`AgentContextAssembler`，三个方法各自只拿需要的数据）：**

| 角色 | 可以看到 | 绝不能看到 |
|---|---|---|
| 骗子 | 场景快照（名称、简介、`scenario_code` 对应的推进目标说明）、本人画像快照、双方已保存的 `content`+`action_text`、当前轮号、剩余有效时长（秒）、`pacing_config`（第 1～4 轮不急于收网的节奏提示、台词长度目标） | 受害者 `internal_note`、任何解说字段与风险、候选结局、其他会话 |
| 受害者 | 本人画像快照（含防骗意识与风险倾向）、本人情境、双方已保存 `content`+`action_text`、本轮骗子 `content`+`action_text`、当前轮号、剩余时长；第 1～4 轮附加 BR-P12 行为约束；重生时附加「上一候选因形成决定性行为被拒绝」的强化约束（不透露解说内容） | 骗子 `internal_note`、诈骗类型标签与关键目标定义、任何解说与风险、其他会话 |
| 解说 | 全部快照、本场全部已保存消息（含双方 `internal_note`）、本轮候选受害者回应、历史各轮已保存的累计事实与证据、PRD 五档与结局判据、场景关键目标、FactCode 定义 | 其他会话、用户账号信息 |

**Prompt 文件要求（`prompts/v1/*.txt`，变量 `{{name}}`；`PromptRenderer` 遇到未提供的变量或多余变量抛异常）：** 每个文件包含：角色职责与禁止行为（AGT-01～03 原文要点）、输入变量块、输出 JSON 示例与「只输出 JSON」声明（DeepSeek JSON 模式要求提示词包含 json 字样）、长度目标；`narrator.txt` 逐字写入 PRD §10.2 五档表与 6 条统一判断规则、§10.3 关键目标表、结局判据与优先关系；`victim.txt` 写入 BR-P12 允许/禁止行为；`report.txt` 写入第五阶段需要的结构骨架（本阶段不调用，但必须有效，因为会话要绑定其 ID）。

**`DeepSeekLlmClient`：** `RestClient` POST `{base-url}/chat/completions`，载荷 `{model, messages:[system,user], response_format:{type:"json_object"}, temperature, max_tokens, stream:false}`，非思考模式参数按部署时官方文档设置（记录在 README）；超时 = `min(call-timeout-ms, 剩余预算)`；HTTP 非 2xx、`content` 为空、`finish_reason=length`、JSON 解析失败 → `AgentCallException(retryable=true)`；日志只记角色、轮号、耗时、用量、错误类别，**不记录提示词与输出正文**。

**`ScriptedLlmClient`：** 按 `simulation/scripted/<剧本>.json` 返回固定输出；剧本键 `{role, roundNo, attempt}`，支持 `"error":"EMPTY"|"TIMEOUT"` 与 `"delayMs"`；剧本名通过会话所选骗子画像姓名映射（例如在冒烟中新增名为「剧本:goal-achieved-r6」的骗子画像），映射规则写在类注释与 README。

- [ ] **Step 1：写失败测试。**

```java
// AgentOutputValidatorTest
@Test void riskScore10_isRejectedNotRounded()
@Test void goalAchievedRequiresActualFraud()
@Test void cumulativeFactsCannotRevertToFalse()
@Test void actionNarrationInsideLineIsRejected()
@Test void undeterminedIsNeverAcceptedAsCandidate()
@Test void candidateMustMatchOutcomeRules_goalBeatsStopInSameRound()
// EvidenceValidatorTest
@Test void quoteMustBeSubstringOfReferencedContentOrAction()
@Test void victimActionEvidenceCannotCiteScammerClaim()
@Test void taskRebateNeedsTwoOrderedPayments_sameMessageUsesEventOrder()
@Test void impersonationLoanFailsGoalWhenVerificationPrecedesTransfer()
// AgentContextIsolationTest
@Test void victimPromptNeverContainsScammerIntentOrNarration()
@Test void scammerPromptNeverContainsVictimPsychologyOrRisk()
@Test void victimPromptOmitsScenarioGoalDefinition()
@Test void rounds1to4VictimPromptContainsMinimumRoundConstraint_round5DoesNot()
// PromptRendererTest
@Test void missingOrExtraVariableFailsFast()
@Test void allFourV1TemplatesRenderWithFullVariableSet()
// OutcomeRulesTest / ScenarioGoalRulesTest：PRD §6.2 结局表与 §10.3 判据逐行一个用例
```

- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。** 校验器与规则类为纯函数，不访问数据库；`AgentRunner` 组合「装配上下文 → 渲染 → 调用 → 解析 → 校验」，不做重试（重试归预备区）。
- [ ] **Step 4：运行确认通过。** 可选：有 API Key 时运行一次 `DeepSeekLlmClientManualIT`（`@Tag("manual")`，默认不执行），只验证连通与 JSON 模式，不作质量结论。
- [ ] **Step 5：提交** `git commit -m "feat(agent): role contexts, prompt v1, LLM client and output/evidence validation"`

---

### Task 7：媒体层——分句、TTS 网关、临时音频（API-21）

**Files:**
- Create: `media/SentenceSegmenter.java`、`media/TtsClient.java`、`media/CosyVoiceGatewayClient.java`、`media/SilentTtsClient.java`、`media/SynthesizedAudio.java`、`media/TempAudioStore.java`
- Create: `simulation/web/AudioController.java`
- Create: `tools/tts-gateway/app.py`、`requirements.txt`、`voices.example.json`、`README.md`
- Test: `media/SentenceSegmenterTest.java`、`media/SilentTtsClientTest.java`、`simulation/AudioAccessTest.java`

**分句（`SentenceSegmenter.split(String content) -> List<Segment(text, charStart, charEnd)>`）：** 按码点遍历；在句末标点 `。！？!?；;…` 与逗号类 `，,、：:` 之后断开，标点归属前一分句；连续标点合并；仅由标点/空白组成的分句并入前一分句；结果按顺序无缝覆盖 `[0, codePointCount)`。`segmentation_version="1"`。

**网关契约（Java ↔ `tools/tts-gateway`，内网 HTTP）：**

```
POST /v1/synthesize   Content-Type: application/json
{"voiceId":"senior_female_a","speed":1.0,"segments":["妈，是我。","我手机坏了，","先用同事的号。"]}
200 {"format":"mp3","audioBase64":"...","segmentDurationsMs":[820,1040,1310],"totalDurationMs":3170}
4xx/5xx {"error":"..."}   → TtsException
GET  /healthz          → 200 {"model":"<CosyVoice版本>","voices":[...]}   （启动检查与 V-09 记录用）
```

- 网关（`app.py`，FastAPI）：启动时加载 CosyVoice 模型与 `voices.json`（每个音色 = 参考音频 + 参考文本，零样本克隆）；逐分句调用 CosyVoice 推理得到 PCM，**按实际采样点数计算每句时长**，拼接后用 ffmpeg（libmp3lame，单声道）转码为 MP3；`speed` 限制在 0.8～1.2；只监听内网地址，不对公网暴露。模型版本、采样率与硬件由 V-09 实测后写入 README，不在代码里假设。
- Java 侧 `CosyVoiceGatewayClient.synthesize(voiceId, ToneHint, segments, timeout) -> SynthesizedAudio(mp3Bytes, List<AudioSegment>, totalMs)`：按 `segmentDurationsMs` 累加得到 `startMs/endMs`，结合分句码点区间生成 `segments`；校验返回分句数与请求一致、时长均 ≥1，否则 `TtsException`。语气提示只映射到 `speed`（SLOW=0.9、NORMAL=1.0、FAST=1.1），不改动文本。
- `SilentTtsClient`（dev/test）：每分句时长 `max(600, 码点数 × 200) ms`；用程序生成的 MPEG-1 Layer III 静音帧拼接（帧头 `FF FB 10 C0`：32kbps、44.1kHz、单声道、无填充，帧长 104 字节，其余字节为 0，每帧 1152 采样 ≈ 26.122ms），帧数 = `ceil(总时长 / 26.122)`；返回真实可解码 MP3。支持剧本注入的失败（`tts-fail-r2`）。
- `TempAudioStore`：`{audio-temp-dir}/{sessionId}/{messageId}.mp3` 与同名 `.json`（`durationMs`、`segments`）；先写临时文件再原子移动；`release(sessionId)` 删除整个会话目录；`releaseAll()` 供启动清理；**不在数据库保存任何音频路径**。

**API-21 判定顺序：** 校验 `id`/`messageId` 格式 → 加载消息并沿 `message→round→session→user` 校验本人（否则 404）→ 会话非 RUNNING → 410 `AUDIO_EXPIRED` → 消息不属于当前轮 → 410 → `PENDING` → 409 `AUDIO_NOT_READY` → `COMPLETED`/`FAILED` → 410 → `PRESENTING` 且文件存在 → 200 `audio/mpeg`、`Cache-Control: no-store`、`X-Content-Type-Options: nosniff`，支持同一条消息的重复 GET（网络重取）；文件缺失 → 410。ADMIN 403。

- [ ] **Step 1：写失败测试。**
  - `SentenceSegmenterTest`：「妈，是我。我手机坏了！」→ 3 段且区间无缝；含 emoji（代理对）时按码点计数；纯标点结尾并入前段；无标点整句一段。
  - `SilentTtsClientTest`：输出以 `FF FB` 开头、长度为 104 的整数倍；`segments` 时间递增、末段 `endMs == totalDurationMs`；剧本失败抛 `TtsException`。
  - `AudioAccessTest`：PRESENTING 200 且头部正确；PENDING 409；COMPLETED 410；他人 404；ADMIN 403；终态 410。
- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现 Java 侧与网关。** 网关在没有 GPU 的开发机上可只做 `--dry-run`（返回正弦提示音）用于联调格式；真实合成留到 Task 15。
- [ ] **Step 4：运行确认通过**；若本机已部署 CosyVoice，手工 `curl` 网关一次并把 `healthz` 输出贴到 README 草稿。
- [ ] **Step 5：提交** `git commit -m "feat(media): sentence segmentation, CosyVoice gateway client, temp audio (API-21)"`

---

### Task 8：编排引擎（一）——预备区流水线、三类回执与正常推进（API-17、API-18、API-19）

**Files:**
- Create: `config/SimulationExecutorsConfig.java`（`lanes`：N 个单线程执行器按 `sessionId % N` 分配，保证同场串行、异场并行；`io`：虚拟线程执行器，只跑模型/TTS 调用；`scheduler`：`ThreadPoolTaskScheduler(2)` 跑停留与截止定时）
- Create: `simulation/engine/SessionLanes.java`、`SimulationOrchestrator.java`、`PreparationArea.java`、`PreparedTurn.java`（台词、动作、内部意图/心理、`SynthesizedAudio`）、`PreparedAnalysis.java`、`RoundScheduler.java`（本任务实现阅读停留到期；截止到期在 Task 9）
- Create: `simulation/service/PresentationReceiptService.java`；`simulation/web/dto/PresentationReceipt.java`、`PresentationResultView.java`
- Modify: `simulation/service/SimulationTransitions.java`（新增：`createFirstRoundOnOpening`、`createNextRound`、`saveMessage`、`markMessagePresenting`、`completeMessage`、`failMessage`、`saveAnalysis`、`completeAnalysisAndCheckFinish`）
- Modify: `simulation/web/SimulationController.java`（三个回执端点）
- Test: `simulation/PresentationReceiptRulesTest.java`、`simulation/OrchestratorFlowTest.java`、`simulation/MinimumRoundsPrecheckTest.java`、`simulation/PreparedContentNeverPublishedTest.java`

**短事务（每个方法：锁会话 → 核对 `status=RUNNING`、期望轮号/阶段、调用方捕获的 `state_version` → 写入 → `state_version+1` → 注册 afterCommit 发布）：**

| 方法 | 前置条件 | 写入 | 提交后发布 |
|---|---|---|---|
| `createFirstRoundOnOpening` | `current_round_no=0` | 插入第 1 轮 `SCAMMER_GENERATING`，`current_round_no=1` | `round.started` → `orchestrator.onRoundStarted` |
| `createNextRound(n)` | 第 n 轮 `COMPLETE`、`reading_until ≤ now`、未暂停、`n<20`、`now <` 有效截止 | 插入第 n+1 轮，`current_round_no=n+1` | `round.started` |
| `saveMessage(round, role, turn)` | 阶段 `SCAMMER_GENERATING`/`VICTIM_GENERATING` 且该角色无消息 | 插入消息 `PENDING`（`content`、`action_text`、`internal_note`），阶段 → `*_PRESENTING` | 无（等媒体就绪） |
| `markMessagePresenting(msgId)` | 消息 `PENDING`、临时音频已写入 | `PRESENTING` | `message.saved`（`LiveMessage` 含 `audioUrl/segments`） |
| `completeMessage(msgId)` | 当前轮当前消息 `PRESENTING` | `COMPLETED`、完成时间；骗子 → 阶段 `VICTIM_GENERATING`，受害者 → `ANALYZING` | 无（编排继续） |
| `saveAnalysis(round, analysis)` | 阶段 `ANALYZING`、双方 `COMPLETED` | 一次写入完整分析字段组、累计事实、`evidence_json`（候选证据中的受害者引用此时映射为真实 `message_id`）、候选结局、`analysis_saved_at`；阶段 → `ANALYSIS_PRESENTING` | `analysis.saved` |
| `completeAnalysisAndCheckFinish(round)` | 阶段 `ANALYSIS_PRESENTING` | `analysis_presented_at`、`reading_until=min(now+5s, 有效截止)`、阶段 `COMPLETE`；**同事务**判定正式结束（全局约束 5、6）：结束则写 `FINISHED`、`outcome_code/reason/limit_reason`、`ended_at`，并插入 `simulation_report(PENDING, attempt_no=0, queued_at=now)` | 结束：`session.finished` 再 `round.reading(REPORT)`；否则 `round.reading(NEXT_ROUND)` 并按 `reading_until` 定时 |

**编排流水线（`SimulationOrchestrator`，所有回调都投递回该场的 lane 执行；每个预备任务携带 `epoch`，会话终态或丢弃时 `epoch` 失效）：**

```text
onSessionStarted        → prepareScammer(1)
onRoundStarted(n)       → 等 scammer(n) 就绪（暂停中则挂起）→ saveMessage → 写临时音频 → markMessagePresenting
                          → prepareVictim(n)                                   // 骗子呈现期间
prepareVictim(n):
   for attempt in 0..2:                                                        // BR-P12：最多重新生成 2 次
       victim  = AgentRunner.victim(context(n, attempt>0 ? 强化约束 : 无))     // 透明重试另计
       judged  = AgentRunner.narrator(context(n, victim))                      // 对候选回应做候选分析
       if n < 5 and judged.candidateOutcome != null: discard(victim, judged); continue
       accept(victim, judged); break
   if 未接受: 标记 victim(n) 失败(DIALOGUE_FAILED)                             // 到阶段时中断
   audio = TTS(victim.line)                                                    // 与下一项并行
   if n < 20 and judged.candidateOutcome == null: prepareScammer(n+1)          // 基于被接受的回应
onScammerCompleted(n)   → 等 victim(n) 就绪 → saveMessage(VICTIM) → 写音频 → markMessagePresenting
onVictimCompleted(n)    → 等 analysis(n) 就绪 → saveAnalysis
onAnalysisCompleted(n)  → （事务已在回执中完成）结束则 discardAll + 释放临时音频；否则 RoundScheduler.at(reading_until, onReadingExpired(n))
onReadingExpired(n)     → 暂停中则等待继续；否则 createNextRound(n)
```

- **透明重试**：模型/TTS 调用失败且 `retryable` 时，在 `transient-retries` 次数与剩余有效预算内重试；每次调用前后都核对 `epoch` 与会话状态；结果只进预备区。
- **轮到时未就绪**：阶段已到但预备未完成 → 不做任何事（前端已因 `round.started`/上一回执显示等待态），完成后立即保存发布；**不得**因等待而跳过台词或缩短语音。
- **轮到时已失败**：按类别中断（Task 9 实现 `interrupt`，本任务先调用接口）：骗子/受害者生成失败 → `DIALOGUE_FAILED`；分析失败 → `ANALYSIS_FAILED`；TTS 失败 → 先 `saveMessage` 保存已通过校验的文字（历史可见），再中断 `TTS_FAILED`。
- **第 20 轮**：永不调用 `prepareScammer(21)`；`createNextRound(20)` 直接拒绝。
- **暂停**：预备计算继续，但 `saveMessage`/`markMessagePresenting`/`saveAnalysis`/`createNextRound` 全部挂起到继续后执行（Task 10 接入暂停标志，本任务预留 `isPaused` 判断点）。

**回执服务（`PresentationReceiptService`，判定顺序固定）：**
1. 请求体校验：`status` 必填；`COMPLETED` 带 `errorCode` 或 `FAILED` 缺 `errorCode` → 400；`errorCode` 超出该回执作用域（全局约束 12）→ 400；未知字段 400。
2. 锁会话并校验归属（404）；路径中的 `messageId`/`roundNo` 必须属于该会话（404）。
3. 会话已终态：若该对象已有相同的已完成事实 → `ALREADY_APPLIED`，否则 `IGNORED_TERMINAL`；均返回 200 + 当前状态，**不写任何字段**。
4. 对象已有相同事实 → `ALREADY_APPLIED`；已有相反事实 → 409 `PRESENTATION_CONFLICT`。
5. 阶段不符、未来轮、非当前消息、消息仍 `PENDING` → 409 `STAGE_CONFLICT`。
6. `COMPLETED` → 对应事务，`APPLIED`；`FAILED` → 消息置 `FAILED`（开场/分析不改消息）并中断 `MEDIA_FAILED`，`APPLIED`。
7. 返回 `{effect, state}`；提交后通知编排器。

- [ ] **Step 1：写失败测试。**

```java
// PresentationReceiptRulesTest（服务层，仓库与编排器 mock）
@Test void openingCompleted_createsRound1_onceOnly_secondIsAlreadyApplied()
@Test void openingFailed_withAudioErrorCode_is400_outOfScope()
@Test void messageCompleted_forNonCurrentMessage_is409StageConflict()
@Test void messageCompleted_whilePending_is409StageConflict()
@Test void completedThenFailed_sameMessage_is409PresentationConflict()
@Test void receiptAfterTerminal_isIgnoredTerminal_andWritesNothing()
@Test void messageFailed_marksFailedAndInterruptsMediaFailed()
@Test void receiptBody_withOutcomeCode_is400UnknownField()
@Test void otherUsersMessageId_is404_mismatchedParent_is404()
// OrchestratorFlowTest（ScriptedLlmClient + SilentTtsClient + 内存假仓库或 Mockito；固定 Clock）
@Test void fiveRoundsThenNotDefrauded_finishesWithPendingReportInSameTransaction()
@Test void goalAchievedAndStopInSameRound_outcomeIsGoalAchieved()
@Test void round20WithoutOutcome_finishesUndeterminedRoundLimit_neverCreatesRound21()
@Test void nextScammerIsPreparedDuringVictimPresentation_butSavedOnlyAfterReading()
@Test void eventsOrder_finishedBeforeRoundReadingReport()
// MinimumRoundsPrecheckTest
@Test void round3CandidateWithOutcome_isDiscardedAndRegenerated_neverSavedNorPublished()
@Test void thirdNonCompliantCandidate_interruptsDialogueFailed()
@Test void round5RefusalFinishesNotDefrauded()
@Test void round2InitialPaymentIsRecordedAsFactWithoutOutcome()
// PreparedContentNeverPublishedTest
@Test void preparedNextRoundIsDiscardedOnFinish_andNeverAppearsInDbOrSse()
```

- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。** 先实现 `SimulationTransitions` 的事务方法（每个都有「版本不符 → 返回 `Stale`」分支，调用方据此丢弃），再实现编排器；所有 `CompletableFuture` 回调用 `lanes.execute(sessionId, ...)` 回到串行通道，禁止在 io 线程直接写库。
- [ ] **Step 4：运行确认通过**；`dev` 配置下以 `scripted`+`silent` 启动后端，用浏览器开发者工具或 `curl -N` 观察一场 5 轮演绎的事件顺序（前端尚未完成，可用 Task 14 的驱动脚本雏形手动发送回执）。
- [ ] **Step 5：提交** `git commit -m "feat(simulation): orchestrator pipeline, preparation area, presentation receipts (API-17/18/19)"`

---

### Task 9：编排引擎（二）——退出、时限、故障、失联与重启收敛（API-20）

**Files:**
- Create: `simulation/service/ExitService.java`、`simulation/web/dto/ExitRequest.java`
- Create: `simulation/engine/ConnectionMonitor.java`、`simulation/engine/SimulationRecovery.java`
- Create: `simulation/rules/DeadlineCalculator.java`
- Modify: `simulation/engine/RoundScheduler.java`（截止定时 + 每秒兜底扫描 `idx_session_status_deadline`）
- Modify: `simulation/service/SimulationTransitions.java`（新增 `interrupt(sessionId, code, expectedVersion|ANY)`、`finishOnDeadline(sessionId)`）
- Modify: `simulation/web/SimulationController.java`（`POST /simulations/{id}/exit`）
- Test: `simulation/DeadlineCalculatorTest.java`、`simulation/LateAgentResultIsDiscardedTest.java`、`simulation/ExitAndDeadlineTest.java`、`simulation/RecoveryTest.java`

**规则：**
- `DeadlineCalculator.effectiveDeadline(session, now)`：未暂停 → `deadline_at`；暂停中 → `deadline_at + min(now − paused_at, 300000 − paused_total_ms)`。`isExpired(session, now) = now ≥ effectiveDeadline`。所有「剩余预算」都由它计算。
- **到时处理 `finishOnDeadline`**（锁会话后重新计算，未到则重新定时并返回）：
  - 当前轮 `phase=COMPLETE`（完整轮位置，含其阅读停留期间）→ `FINISHED`：有候选结局用候选（正常情况下回执时已结束，这里是兜底）；第 20 轮记 `BOTH`；否则 `UNDETERMINED`+`TIME_LIMIT`；同事务建 PENDING 报告；发布 `session.finished` 与 `round.reading(REPORT)`（`reading_until` 截到截止时刻）。
  - 其他任何位置（含 `current_round_no=0` 开场中、新建但尚无消息的轮次，见 D-2）→ `INTERRUPTED`+`TIME_LIMIT`。
  - 第 1～4 轮的完整轮位置到时也是 `UNDETERMINED`/`TIME_LIMIT`（数据库 CHECK 允许）。
- **退出 `ExitService.exit(userId, sessionId, reason)`**：`reason ∈ {NAVIGATION, REFRESH, CLOSE, LOGOUT}`；RUNNING → `interrupt(USER_EXIT)`；FINISHED/INTERRUPTED → 原样返回 200（正式结束不回退）。登出（`HttpSessionDestroyedEvent` 中该用户 RUNNING 会话）按 `USER_EXIT` 收敛；收敛失败不阻止登出。
- **中断 `interrupt`**：原子 RUNNING→INTERRUPTED，写 `interruption_code`、服务端文案、`ended_at=now`；暂停中先结算计入时长再清空 `paused_at`；当前处于 `PRESENTING` 的消息**保持真实状态**（只有收到 FAILED 回执的才置 FAILED）；提交后：丢弃预备区（`epoch` 失效、尝试取消在途请求）、释放临时音频、发布 `session.interrupted`、关闭该场 SSE。
- **迟到结果**：模型/TTS 回调中 `epoch` 失效或会话非 RUNNING → 直接丢弃，不写库、不发布；事务方法版本不符返回 `Stale` → 丢弃；这条路径要有 INFO 级日志（只记 ID 与类别）。
- **保存失败**：任一事务抛出数据库异常 → 停止该场推进 → 尝试 `interrupt(PERSISTENCE_FAILED)`；若仍失败，不发布任何「已中断」事件，标记该场为「待收敛」，由每 10 秒的收敛任务在数据库恢复后核对真实状态再收敛；前端此时只会因心跳/事件缺失显示「状态未知」。
- **失联 `ConnectionMonitor`**（每 5 秒）：仅当同时满足接口文档 §9.1 三条件才 `interrupt(CONNECTION_LOST)`：① 该场无活动 SSE 连接且断开已超过 `lost-grace-ms`；② 断开以来没有收到该场任何回执/暂停/继续/退出请求；③ 已过有效截止，或剩余有效预算小于当前待呈现内容所需时长（当前 `PRESENTING` 消息的 `durationMs`，分析阶段按 1 秒计）。切标签、单次心跳延迟、页面隐藏都不触发。
- **重启收敛 `SimulationRecovery`**（`ApplicationRunner`，最高优先级）：在接受开始请求与启动 lanes 之前：所有 RUNNING 会话 → `INTERRUPTED`+`SERVICE_RESTARTED`（`ended_at=now`，暂停中先结算），即使已有 COMPLETE 轮次也**不**补写正式未定；`TempAudioStore.releaseAll()`；完成前开始请求返回 503 `SERVICE_UNAVAILABLE`。FINISHED 缺报告行的修复属于下一阶段，本阶段只记录 ERROR 日志。

- [ ] **Step 1：写失败测试。**

```java
// DeadlineCalculatorTest
@Test void notPaused_effectiveIsStoredDeadline()
@Test void paused_addsElapsedUpToRemainingCredit()            // 已计入 200s，暂停 150s → 只加 100s
@Test void creditExhausted_pausedSessionExpiresInRealTime()
// ExitAndDeadlineTest（固定可推进 Clock）
@Test void deadlineAtCompleteRound_finishesUndeterminedTimeLimit_withPendingReport()
@Test void deadlineDuringVictimSpeech_interruptsTimeLimit_noReport_halfRoundKept()
@Test void deadlineDuringOpening_interruptsTimeLimit()
@Test void deadlineAtCompleteRound4_isUndeterminedNotInterrupted()
@Test void exitWhileRunning_interruptsUserExit_releasesAudio_closesStream()
@Test void exitAfterFinished_returnsFinishedUnchanged()
@Test void finishAndExitRace_onlyOneTerminalTransitionCommits()
// LateAgentResultIsDiscardedTest
@Test void victimArrivesAfterInterrupt_isNotSavedNorPublished()
@Test void staleStateVersion_transitionReturnsStale_andNothingChanges()
// RecoveryTest
@Test void runningSessionsBecomeServiceRestarted_beforeStartsAreAccepted()
@Test void connectionLost_requiresAllThreeConditions()       // 缺任一条件均保持 RUNNING
```

- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。** 截止定时在会话开始、继续演绎时（Task 10）注册；兜底扫描只查 `status='RUNNING' AND deadline_at <= now`（未暂停会话）和 `paused_at IS NOT NULL` 的少量会话。
- [ ] **Step 4：运行确认通过**；全部既有测试仍通过。
- [ ] **Step 5：提交** `git commit -m "feat(simulation): exit, deadline convergence, failure mapping, connection-lost and restart recovery (API-20)"`

---

### Task 10：设置暂停与继续（API-43、API-44）

**Files:**
- Create: `simulation/service/PauseService.java`、`simulation/web/dto/PauseResultView.java`
- Modify: `simulation/service/SimulationTransitions.java`（`pause`、`resume`）、`simulation/engine/SimulationOrchestrator.java`（挂起/放行发布）、`RoundScheduler.java`（暂停时取消停留与截止定时；继续时按新值重排）
- Modify: `simulation/web/SimulationController.java`（两个端点，无请求体；带请求体 → 400）
- Test: `simulation/PauseResumeTest.java`

**规则（数据库 §7.9、接口 API-43/44）：**
- `pause`：锁会话；终态 → `IGNORED_TERMINAL`（正式结束后的最后停留中打开设置属于此情形）；已暂停 → `ALREADY_APPLIED`；否则写 `paused_at=now`、`state_version+1` → `APPLIED`，提交后发布 `session.paused`，编排器进入挂起，`RoundScheduler` 取消该场停留定时并把截止定时改为 `paused_at + (300000 − paused_total_ms)`（计入额度耗尽时刻，到时按实时截止判断）。
- `resume`：锁会话；终态 → `IGNORED_TERMINAL`；未暂停 → `ALREADY_APPLIED`；否则 `credit = max(0, min(now − paused_at, 300000 − paused_total_ms))`；`paused_total_ms += credit`、`deadline_at += credit`；当前轮 `reading_until` 非空且晚于 `paused_at` 时 `+= credit`；清空 `paused_at`；`state_version+1` → `APPLIED`；提交后发布 `session.resumed`，按新的 `reading_until`、`deadline_at` 重排定时，并依次放行挂起的保存/发布动作。
- 暂停中到达「计入额度耗尽后的实时截止」→ 走 Task 9 的 `finishOnDeadline`（同事务结算并清空 `paused_at`）。
- 暂停中收到的回执照常落库（前端规则是暂停中不发，但服务端不能拒绝合法事实），只是其后的推进动作挂起。
- 暂停不改变消息、分析、风险、结局与 `started_at`；不写暂停历史。

- [ ] **Step 1：写失败测试。**

```java
@Test void pause_then_resumeAfter120s_extendsDeadlineAndReadingUntilBy120s()
@Test void repeatedPause_isAlreadyApplied_versionUnchanged()
@Test void resumeWithoutPause_isAlreadyApplied()
@Test void cumulativeCreditCapsAt300s_acrossMultiplePauses()
@Test void pausedLongerThanRemainingCredit_convergesByDeadlineWhilePaused_pausedAtCleared()
@Test void noRoundStartedOrMessageSavedIsPublishedWhilePaused()
@Test void pauseAfterFinished_isIgnoredTerminal()
@Test void pauseOtherUsersSession_is404_admin403()
```

- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。**
- [ ] **Step 4：运行确认通过。**
- [ ] **Step 5：提交** `git commit -m "feat(simulation): settings pause and resume with capped deadline credit (API-43, API-44)"`

---

### Task 11：前端（一）——演绎接口、「进入演绎」、演绎页加载与开始

**Files:**
- Modify: `frontend/src/api/types.ts`（`SimulationState`、`LiveRound`、`LiveMessage`、`AudioSegment`、`Analysis`、`Outcome`、`Interruption`、`ReportSummary`、`StartRequest`、`TimingEvidence`、`TimingSample`、`PresentationReceipt`、`PresentationResult`、`PauseResult`、`ExitReason`、11 类 SSE 事件联合类型，字段与 yaml 逐一对应）
- Modify: `frontend/src/api/http.ts`（新增 `postKeepalive(path, body)`：`fetch(..., {keepalive:true})`，带内存中的 CSRF 令牌，不等待结果、不抛错）
- Create: `frontend/src/api/simulation.ts`（`start`、`state`、`openStream`（返回封装后的 EventSource）、`presentOpening`、`presentMessage`、`presentAnalysis`、`exit`、`exitKeepalive`、`pause`、`resume`、`audioUrl`）、`frontend/src/api/timing.ts`
- Create: `frontend/src/simulation/timingSampler.ts`、`assetPreloader.ts`、`liveGuard.ts`
- Create: `frontend/src/views/SimulationView.vue`（本任务完成：加载 → 就绪 → 开始 → 订阅 → 进入开场的入口）、`frontend/src/views/ReportEntryView.vue`
- Modify: `frontend/src/views/ConfigurationView.vue`、`frontend/src/router/index.ts`
- Test: `simulation-api.spec.ts`、`timing-sampler.spec.ts`、`simulation-view.spec.ts`（加载与开始部分）、`configuration.spec.ts`（修改）

**行为要求：**
- **配置页**：按钮文案改为「进入演绎」，说明文字改为「进入演绎页后，资源加载完成即可点击开始演绎」；点击时仍按第二阶段逻辑重新核验双方详情（停用项清除并要求重选）；成功后 `router.push({ path: '/simulation', query: { scenarioId, scammerProfileId, victimProfileId } })`；**不发送 POST、不建立记录、不计时**；删除「开始演绎将在下一阶段开放」提示。
- **路由**：`/simulation`（`role: 'USER'`，隐藏 `AppNav`，全屏舞台布局）；`/simulations/:id/report`（`role: 'USER'`，`ReportEntryView`）。缺少或非法 query → 回 `/configuration`。
- **加载阶段（不计时）**：并行执行 ①`GET /scenarios` 取所选场景、`GET /scammer-profiles/{id}`、`GET /victim-profiles/{id}`（任一 404 → 「所选画像已不可用，请返回重新选择」+ 返回配置页按钮）；②`assetPreloader` 预加载四张立绘（`Image` + `decode()`，任一失败显示「人物形象加载失败」+ 重试）；③`timingSampler.sample()`。全部完成后显示「开始演绎」按钮；加载中显示清晰等待态。
- **`timingSampler`**：记录 `performance.now()` 发送/接收值；在 `expiresAt` 前 15 秒（按服务端时间换算）自动重新采样，保证用户长时间停留后点击仍有有效样本；提供 `serverNow()`：`serverSampledAt + (performance.now() − (send+receive)/2)`，供阅读停留与截止的本地换算。
- **开始**：点击即记录 `clientClickMonotonicMs = performance.now()` 与 `startRequestId = crypto.randomUUID()`（该次点击固定，网络重发沿用）；按钮立即禁用；请求结果：
  - 201/200 → 写 `sessionStorage['anti-scam.live-session'] = sessionId`（刷新识别用）、打开 SSE、比对快照四个立绘键与预加载键（不一致则补充加载，计时已开始）、进入开场（Task 12）。
  - 409 `ACTIVE_SIMULATION_EXISTS` → 「你已有一场进行中的演绎（可能在其他窗口或标签页），请先在原页面完成或退出」，提供返回首页；不提供接管或续演。
  - 409 `PROFILE_UNAVAILABLE` → 返回配置页并提示重选。
  - 400 且字段以 `timing.` 开头 → 重新采样，提示「计时校准失败，请再次点击开始演绎」（新点击生成新的 `startRequestId`）。
  - 网络失败/结果未知 → 用**同一** `startRequestId` 与同一 `timing` 重发一次；仍失败提示并停留在就绪态。
  - 503 `TIMING_PROTOCOL_NOT_READY`/`SERVICE_UNAVAILABLE` → 提示稍后再试。
- **`liveGuard`**：
  - 挂载时若 `sessionStorage` 有标记 → 视为刷新：`GET state`，RUNNING 则 `POST exit {reason:'REFRESH'}`；显示终态说明（Task 13 的 `TerminalNotice`）；清除标记。**不恢复演出。**
  - `pagehide` → `exitKeepalive(id, 'CLOSE')`（仅在 RUNNING 且未进入终态时）。
  - `onBeforeRouteLeave`（浏览器后退等站内导航）：RUNNING 时弹出页内确认「离开将中断本次演绎，确定离开吗？」，确认后 `POST exit {reason:'NAVIGATION'}` 再离开；取消则留在页面（计时继续）。
  - 进入终态或正式进入复盘入口时清除标记。
  - 不使用 `visibilitychange` 推断退出；不使用无法携带 CSRF 头的 `sendBeacon`。
- **`ReportEntryView`**：`GET /simulations/{id}`，展示正式结局与依据、报告状态「生成中」，并说明「复盘报告页面将在下一阶段开放」；INTERRUPTED 显示「本次演绎已中断，不生成正式复盘」；非本人或不存在 → 统一「记录不存在或不可访问」。

- [ ] **Step 1：写失败测试。**
  - `configuration.spec.ts`：按钮为「进入演绎」；核验通过后跳转 `/simulation?...` 且**没有**任何 POST 请求。
  - `timing-sampler.spec.ts`（假 `performance.now` 与假定时器）：证据三值满足 `send ≤ receive ≤ click`；临近过期自动重采样；`serverNow()` 换算正确。
  - `simulation-api.spec.ts`：开始请求体恰为五个字段；回执请求体形状；`exitKeepalive` 使用 `keepalive:true` 且带 `X-CSRF-TOKEN`；暂停/继续无请求体。
  - `simulation-view.spec.ts`：资源未就绪时无「开始演绎」按钮；就绪后出现；点击后按钮禁用且只发一次 POST；409 ACTIVE 文案；刷新标记存在时调用 `exit(REFRESH)` 且不播放任何内容。
- [ ] **Step 2：运行确认失败** `npm.cmd test`。
- [ ] **Step 3：实现。**
- [ ] **Step 4：运行确认通过**；`npm.cmd run build`（含 `vue-tsc`）通过。
- [ ] **Step 5：提交** `git commit -m "feat(web): enter-simulation flow, loading, timing sampler and start (API-42, API-14)"`

---

### Task 12：前端（二）——演出控制器、开场与舞台

**Files:**
- Create: `frontend/src/simulation/performanceDirector.ts`、`eventInbox.ts`、`segmentReveal.ts`、`audioTrack.ts`
- Create: `frontend/src/components/simulation/OpeningScene.vue`、`scenes/TaskRebateScene.vue`、`scenes/FakeInvestmentScene.vue`、`scenes/ImpersonationLoanScene.vue`、`CharacterCards.vue`、`SimulationStage.vue`、`StageCharacter.vue`、`SpeechBubble.vue`、`NarrationPanel.vue`、`RiskNodeBar.vue`、`WaitingHint.vue`
- Modify: `frontend/src/views/SimulationView.vue`
- Test: `segment-reveal.spec.ts`、`event-inbox.spec.ts`、`performance-director.spec.ts`

**演出控制器（`performanceDirector.ts`，纯 TS，唯一时钟）：**

| 状态 | 进入条件 | 时钟 | 退出动作 |
|---|---|---|---|
| `OPENING_SCENE` | 开始成功、补充加载完成 | 单调时钟；场景动画自身 8～12 秒，硬上限 15 秒 | → `OPENING_CARDS` |
| `OPENING_CARDS` | 场景结束 | 骗子卡 3.5 秒 + 受害者卡 3.5 秒（合计 ≤8 秒） | 提交开场 COMPLETED → `WAITING` |
| `WAITING` | 收到 `round.started` 或回执后等待下一条内容 | 无 | 收到 `message.saved`/`analysis.saved` |
| `SPEAKING(msg)` | `message.saved`（`PRESENTING`） | `audio.currentTime` | 音频 `ended` 且文字完整、嘴部回闭嘴帧 → 提交消息 COMPLETED → `WAITING` |
| `NARRATING(round)` | `analysis.saved` | 单调时钟 | 解说与风险渲染完成 → 提交分析 COMPLETED → `READING` |
| `READING(until)` | `round.reading` | `serverNow()` 对比 `readingUntil` | `NEXT_ROUND`：到期后转 `WAITING`（等服务端 `round.started`，到期 3 秒仍未收到则 `GET state` 核对）；`REPORT`：到期后跳转 `/simulations/:id/report` |
| `FROZEN(prev)` | 打开设置 | 全部冻结 | 继续演绎后回到 `prev` 原位置 |
| `TERMINAL` | `session.interrupted`，或 FINISHED 且无停留 | — | — |

- 控制器只消费服务端已保存事实形成的事件，确定性地转换为演出指令；不自行推进轮次、不调用模型。
- **暂停期间产生的回执**（例如冻结前刚好完成）排队，继续后再提交；冻结中不提交任何回执。
- **本地截止**：`serverNow() ≥ deadlineAt` 且未暂停 → 立即停止播放与推进，显示「已达到时长上限，正在确认结果…」，每 2 秒 `GET state` 直到收到终态；**不自行显示结局**。

**舞台与呈现（PRD 第 14 章、PC-P04、PC-P06）：**
- 布局：顶部右上角仅一个设置按钮；中部舞台左骗子、右受害者（位置固定、中间视觉分隔）；下方独立解说区 + 五节点风险条。PC 浏览器优先（C-01），最小宽度 1280 下不出现横向滚动。
- `StageCharacter`：显示闭嘴帧；待机为 CSS 轻微上下浮动（约 3 秒周期）；说话时每 120 ms 在闭嘴/张嘴帧间切换并伴随轻微身体位移，当前发言者放大 4% 并提高亮度，非发言者保持待机；说完回到闭嘴帧。两帧都用已预加载的 `<img>` 叠放切换 `opacity`，避免切换时重新解码；任一图片 `error` → `AVATAR_LOAD_FAILED`（开场）或 `ANIMATION_FAILED`（消息）回执。
- `SpeechBubble`：骗子气泡在左、受害者在右；台词按 `segmentReveal` 逐字显示；动作说明以不同样式（斜体、灰色、前缀「动作：」）显示在气泡下方，**不朗读**；超出高度时气泡内滚动、不截断。
- `segmentReveal(currentMs, segments, content) -> visibleCodePoints`：在当前分句内按 `(currentMs − startMs)/(endMs − startMs)` 比例显示该分句码点，之前分句全部显示；`ended` 时强制全部显示。按码点切片（`Array.from`），避免截断代理对。
- `audioTrack`：每条消息一个 `HTMLAudioElement`，`src = audioUrl`，`preload='auto'`；静音用 `muted=true`（同一时间轴，仍以 `ended` 判定完成）；`error` → `AUDIO_LOAD_FAILED`；`play()` 被拒（含自动播放限制）→ `AUDIO_PLAYBACK_FAILED`；播放中 `currentTime` 连续 10 秒不前进且未暂停 → `AUDIO_PLAYBACK_FAILED`。逐字进度监听 `timeupdate` 并在页面可见时叠加 `requestAnimationFrame` 平滑，后台标签不依赖动画帧。「开始演绎」「继续演绎」两次点击都是用户手势，用来解锁播放。
- **气泡保留与清理**：骗子说完保留左气泡；受害者说话时左右同时显示；解说与停留期间都保留；收到下一轮 `round.started` 时只清空前端两个气泡（不调用任何接口）。
- `NarrationPanel`：受害者说完后显示本轮「诈骗阶段 / 手段分析 / 话术分析 / 受害者心理 / 风险依据」五项与「第 N 轮」标签，纯文字；下一轮演出期间保留上一轮内容与轮次标签，直到被新分析替换；不提前展示。
- `RiskNodeBar`：0/25/50/75/100 五节点，高亮当前档位并显示依据；开场显示「尚未评分」（不是 0）；下一轮演出期间保持上一轮档位。
- **开场**：`OpeningScene` 按 `configuration.scenario.code` 选择三段预制场景动画之一（纯 CSS/SVG 关键帧，不依赖外部资源；画面不随名称简介编辑而变），叠加显示快照中的场景名称与简介；动画 `animationend` 未在上限 + 1 秒内触发 → `ANIMATION_FAILED`。`CharacterCards` 依次展示双方半身形象（闭嘴帧）、姓名、性别、年龄、身份（全部取快照）。
- `WaitingHint`：轻量「对方正在组织语言…」等待态，只在 `WAITING` 且超过 600 ms 未收到内容时出现。
- `eventInbox`：按 `eventId` 去重；消息与分析按对象 ID/轮号合并；`stateVersion` 用 `BigInt` 比较，较旧的会话级快照不回退本地状态；`session.state`/`session.paused`/`session.resumed` 以服务端状态覆盖本地暂停态、`deadlineAt`、`readingUntil`。

- [ ] **Step 1：写失败测试。**
  - `segment-reveal.spec.ts`：分句边界严格对齐；中途进度只显示到当前分句内比例位置；emoji 不被截半；`ended` 全显示。
  - `event-inbox.spec.ts`：重复 `eventId` 只处理一次；`stateVersion` "10" 大于 "9"（不按字典序）；旧快照不覆盖新状态。
  - `performance-director.spec.ts`（假音频、假时钟）：开场两段总时长不超过 15+8 秒并恰好提交一次开场回执；骗子 `ended` 前不提交回执；静音时仍以 `ended` 完成且逐字进度与非静音一致；受害者说话时左气泡仍在；`analysis.saved` 后提交分析回执；`round.started`(n+1) 才清空气泡且解说保留并标注第 n 轮；`REPORT` 停留到期跳转；`play()` 被拒 → 提交 `AUDIO_PLAYBACK_FAILED`；本地到时停止推进且不显示结局。
- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。** 组件只读控制器状态并上报 DOM 事件（`ended`、`animationend`、`error`），所有决策在控制器内。
- [ ] **Step 4：运行确认通过**；在 `dev`（`scripted`+`silent`）下人工完整看一场，核对 AC-13、AC-14、AC-28、AC-29 的可见效果并截图存入 `.tools/`（不提交）。
- [ ] **Step 5：提交** `git commit -m "feat(web): performance director, opening sequence, stage, bubbles, narration and risk bar"`

---

### Task 13：前端（三）——设置界面、终态与重连核对

**Files:**
- Create: `frontend/src/components/simulation/SettingsOverlay.vue`、`TerminalNotice.vue`
- Modify: `frontend/src/simulation/performanceDirector.ts`、`frontend/src/views/SimulationView.vue`
- Test: `settings-overlay.spec.ts`、`performance-director.spec.ts`（追加）、`simulation-view.spec.ts`（追加）

**行为要求：**
- **打开设置**：先本地冻结（暂停音频、逐字、嘴部切换、动画、停留倒计时），再 `POST pause`；结果未知时保持冻结并 `GET state` 核对 `paused` 后再决定是否重发；`IGNORED_TERMINAL`（正式结束后的最后停留）只冻结本地跳转倒计时。
- **设置界面**（覆盖在舞台之上）：「声音」开关（只改 `muted`，不调用接口，不算故障）、「继续演绎」、「退出演绎」。
- **继续演绎**：`POST resume` → 用返回的 `deadlineAt`、`readingUntil` 更新本地 → 从冻结位置恢复（`audio.play()` 从原 `currentTime` 继续，不重播已完成台词，不重新开始本轮）→ 提交冻结期间排队的回执。返回 `IGNORED_TERMINAL` → 关闭设置并按终态处理。
- **退出演绎**：页内二次确认「退出后本次演绎将中断且不生成正式复盘」（正式结束后的最后停留中文案改为「将直接进入复盘」）；确认后 `POST exit {reason:'NAVIGATION'}`：返回 INTERRUPTED → 显示 `TerminalNotice`；返回 FINISHED → 跳转复盘入口。
- **服务端在暂停中收敛**（累计计入超过 300 秒后到时）：收到 `session.finished`/`session.interrupted` 时关闭设置界面并按终态处理。
- **`TerminalNotice`**：显示 `interruption.message`；保留舞台上已显示的内容但停止一切播放；提供「重新开始体验」（→ `/configuration`，再次体验将创建新记录）与「返回首页」；不提供续演、重播、下载。
- **SSE 断线**：EventSource 自动重连；`onerror` 时调用 `GET /auth/me`，401 则关闭流并引导登录（不无限重连）；重连后的 `session.state` 用于核对：已 `COMPLETED` 的本轮消息直接完整显示、不重播；当前 `PRESENTING` 且本地正在播放的消息继续；本地未播放的 `PRESENTING` 消息开始播放；会话已终态则显示终态。**刷新/关闭不在此列**（由 `liveGuard` 按退出处理）。
- **登出**：演绎页不提供登出入口；若 Session 过期（401），停止演出并引导登录（服务端按登出收敛为 USER_EXIT）。

- [ ] **Step 1：写失败测试。**
  - `settings-overlay.spec.ts`：三个控件齐全；退出需二次确认；声音开关不发请求。
  - `performance-director.spec.ts`（追加）：说话中打开设置 → 音频暂停、逐字停止、不提交回执；继续后从原 `currentTime` 恢复且回执只提交一次；停留中暂停 → 倒计时冻结、继续后按新的 `readingUntil` 继续；暂停中收到 `session.interrupted` → 关闭设置并显示终态。
  - `simulation-view.spec.ts`（追加）：重连 `session.state` 中已完成消息不重复播放；401 后不再重连。
- [ ] **Step 2：运行确认失败。**
- [ ] **Step 3：实现。**
- [ ] **Step 4：运行确认通过**；`npm.cmd test`、`npm.cmd run build` 全部通过。
- [ ] **Step 5：提交** `git commit -m "feat(web): settings pause/resume, mute, exit confirmation, terminal states and reconnect reconciliation"`

---

### Task 14：隔离实例端到端验收与 3 场并行（脚本模型 + 静音合成）

**Files:**
- Create: `tools/smoke-simulation.ps1`（沿用 `smoke-admin.ps1` 写法：PowerShell 7.5+、MySQL 8.0.45、Java 21；端口 **13310/18083**；`.tools/simulation-smoke-<随机值>` 下创建隔离库、头像目录与临时音频目录；以 `dev` profile + `APP_SIMULATION_LLM_PROVIDER=scripted` + `APP_SIMULATION_TTS_PROVIDER=silent` 启动打包后的 jar；结束关闭自己启动的进程并保留日志；参数 `-IncludeLongCases` 打开 600 秒级用例）
- Create: `tools/simulation-driver.mjs`（Node 22 原生 `fetch`；自写最小 SSE 解析器读取 `text/event-stream`；维护 Cookie 与 CSRF；按剧本发送回执，模拟前端的「收到事件 → 等待音频时长 → 回执」节奏）
- Modify: `README.md`（仅追加运行方式，验收记录在 Task 15 统一写）

**准备：** 脚本先用管理员接口上传立绘并新增若干名为「剧本:<剧本名>」的骗子画像（`ScriptedLlmClient` 据此选择剧本），再注册 4 个普通用户。

**必须覆盖的场景与断言（每条在驱动脚本中是一个具名用例，失败即退出非 0）：**

| 用例 | 断言 | 对应 |
|---|---|---|
| S01 正常 5 轮未受骗 | 事件顺序 `session.state → round.started → message.saved×2 → analysis.saved → round.reading` ×5，末轮 `session.finished` 先于 `round.reading(REPORT)`；库中 5 轮 10 条消息、`outcome=NOT_DEFRAUDED`、报告行 `PENDING/attempt_no=0` | AC-16、AP-02、BR-P07 |
| S02 第 6 轮目标达成后同轮停止 | `GOAL_ACHIEVED`；无第 7 轮；第 7 轮骗子预备内容未入库 | AP-03 |
| S03 20 轮无结局 | `UNDETERMINED`+`ROUND_LIMIT`；`max(round_no)=20` | AP-04、DBV-06 |
| S04 第 3 轮候选形成结局后重新生成 | 被丢弃候选的台词从未出现在任何事件、响应与数据库中；第 3 轮无候选结局 | AP-10、BR-P12 |
| S05 第 2 轮连续 3 次不合规 | `INTERRUPTED/DIALOGUE_FAILED`，无报告行 | AP-10 |
| S06 非法风险分 10 | 透明重试后仍非法 → `ANALYSIS_FAILED`；库中无 10 分 | AP-01、DBV-03 |
| S07 第 2 轮受害者 TTS 失败 | `TTS_FAILED`；该条文字已保存，`presentation_status=PENDING` | AP-05 |
| S08 消息 FAILED 回执 | `MEDIA_FAILED`；该消息 `FAILED` 且有错误码 | AP-05 |
| S09 主动退出 / 刷新退出 | `USER_EXIT`；退出后音频 410、回执 `IGNORED_TERMINAL` | AP-05、API-07 |
| S10 开始幂等与竞争 | 同 `startRequestId` 重发 200 同 ID 且 `startedAt` 不变；换配置 409 `IDEMPOTENCY_CONFLICT`；两个不同请求并发只成功一个、另一个 409 `ACTIVE_SIMULATION_EXISTS` 带 `activeSessionId`；停用所选画像后开始 409 `PROFILE_UNAVAILABLE`；开始与停用并发只出现「拒绝」或「快照包含该画像」两种结果 | AP-05、AP-07、DBV-02、DBV-12 |
| S11 计时证据 | 过期样本、他人样本、乱序单调值 → 400 `timing.*`；成功时 `startedAt` 早于请求到达时刻 | AP-04、V-02 |
| S12 权限 | 用户 B 对 A 的状态、SSE、三类回执、音频、暂停、继续、退出全部 404 且正文一致；ADMIN 403；匿名 401；停用画像后 A 仍能读取其快照立绘、B 404 | AC-03、AC-04、DBV-13 |
| S13 暂停继续 | 暂停 20 秒后继续：`deadlineAt` 与 `readingUntil` 恰好顺延约 20 秒、`pausedCreditMs≈20000`；重复暂停/继续 `ALREADY_APPLIED`；暂停期间无 `round.started`/`message.saved` | AP-11、DBV-18 |
| S14 三场并行 | 3 个用户同时演绎各 6 轮，全部正式结束，事件不串场，任何一场的截止控制未被拖延 | C-04、V-04、DBV-16 |
| S15 重启收敛 | 演绎中结束后端进程并重启：该场 `SERVICE_RESTARTED`、临时音频目录已清空、同用户可开始新演绎 | DBV-08 |
| S16 信息隔离 | 所有 HTTP 响应与 SSE 帧中搜索剧本里的内部意图/心理标记字符串，结果为 0 | 复审重点 5、DBV-20 |
| S17 约束兜底 | 直接 SQL：同用户第二条 RUNNING、第 3 轮写候选结局、第 4 轮 FINISHED 非未定、风险 10、`paused_total_ms=300001` 全部被拒 | DBV-03、DBV-19 |
| L01（长）完整轮到时 | 剧本放慢节奏使 600 秒到达时处于阅读停留：`UNDETERMINED`+`TIME_LIMIT`，`endedAt` 与截止差值记录到日志 | AP-04 |
| L02（长）半轮到时 | 到达 600 秒时受害者正在呈现：`INTERRUPTED/TIME_LIMIT`，半轮保留，无报告 | AP-04 |
| L03（长）暂停超过上限 | 第 2 轮暂停 330 秒不继续：在 `startedAt+600s+300s` 附近按实时到期收敛，`paused_total_ms=300000`、`paused_at=NULL` | AP-11 |
| L04（长）失联 | 断开 SSE 且不再回执：仅在剩余预算不足以完成当前呈现时才 `CONNECTION_LOST`；断开后 30 秒内重连则保持 RUNNING | V-03、TBD-05 |

- [ ] **Step 1：先写驱动脚本与 S01，运行确认在当前代码上可执行**（若发现缺陷，回到对应 Task 修复并单独提交 `fix(...)`，不要在冒烟脚本里绕过）。
- [ ] **Step 2：逐条补齐 S02～S17，全部通过。**
- [ ] **Step 3：`-IncludeLongCases` 并行运行 L01～L04（总耗时约 16 分钟），全部通过。**
- [ ] **Step 4：记录** 实际耗时、`endedAt − 有效截止` 差值、3 场并行时各阶段耗时到 `.tools/` 日志，供 Task 15 填写验收记录。
- [ ] **Step 5：提交** `git commit -m "test(simulation): isolated end-to-end smoke for simulation module incl. long time-limit cases"`

---

### Task 15：真实模型与 CosyVoice 联调验证、文档更新

> 本任务关闭或推进架构 V-01、V-02、V-03、V-05、V-09、V-10、V-11 与接口 TBD-01a、TBD-04、TBD-05、TBD-07、TBD-10、TBD-11。**只记录真实发生的结果**；未执行或未通过的项如实写「未执行/未通过 + 原因」，不得写成已验证。

**Files:**
- Modify: `README.md`（标题改为「第一至四阶段」；设计文档链接改为 `docs/` 下四份 V1.1/V3.2；新增「第四阶段：AI情景演绎」小节：功能、接口表、环境变量、`tts-gateway` 部署、`scripted`/`silent` 仅限开发、冒烟命令、决策记录、验收记录、已知限制）
- Modify: `tools/tts-gateway/README.md`（实测的 CosyVoice 版本、模型、采样率、GPU 型号、显存占用、合成实时率）
- Modify（仅当实测要求调整运行参数）：`application.yml` 中标注 TBD 的配置项值（**只改值，不改语义**；每个改动在 README 写依据）

- [ ] **Step 1：部署 CosyVoice 与网关（V-09/TBD-10）。** 准备音色库（青年/中年/老年 × 男/女，每类主选+备选，另备中性音色）；参考音频可自行生成（例如用现有语音合成工具生成后作为克隆参考）或从网上获取（优先选择明确允许使用的公开素材），在 `tools/tts-gateway/README.md` 逐条记录来源（D-3）；测量 40 字台词的合成耗时与实时率（目标 < 1），以及「生成+合成」能否被上一段播放时间覆盖。
- [ ] **Step 2：真实模型联调（V-01/V-05/V-11）。** 以 `deepseek`+`cosyvoice` 运行：三场景 × 三受害者至少各 1 场（两位骗子交替），共 ≥9 场；逐场记录：轮数、结局、风险序列、是否有违反五档/结局判据/证据规则、第 1～4 轮重新生成次数与是否超限中断、模型调用耗时与用量。发现 Prompt 问题时**新增** `prompts/v2/*.txt` 与迁移 `V7__agent_prompts_v2`（不修改 V6），重新验证。
- [ ] **Step 3：时间预算（V-02/TBD-01a）。** 统计平均每轮时长、开场时长、首轮等待、最后停留；判断 20 轮能否在 600 秒内以完整轮收尾；若不能，只按 PRD §10.4 / 架构 §16.9 调整生成长度目标与节奏提示（例如后期轮次缩短台词），**不得**修改 5 秒停留、600 秒上限或提前未定；锁定计时参数（样本有效期、可接受误差）。
- [ ] **Step 4：浏览器验证（V-03/V-10/TBD-07/TBD-11）。** Chrome 与 Edge 当前版本各完整走一遍：开始后音频正常播放、静音切换、后台标签 2 分钟后回来（不暂停、不错位）、说话中/停留中/结束后停留中暂停与继续、累计暂停超过 300 秒、刷新、关闭标签、浏览器后退；逐字进度误差不超过当前分句；嘴部帧随说话切换；结果逐项记录。
- [ ] **Step 5：反向代理验证（TBD-04）。** 若已有云主机：经 HTTPS 反向代理验证 SSE 不被缓冲、心跳生效、长连接超过 10 分钟不断开；记录代理配置要点。无云主机则写「未执行，阻塞于 C-06」。
- [ ] **Step 6：全量回归。** `.\mvnw.cmd package`、`npm.cmd test`、`npm.cmd run build`、`node tools/validate-openapi.mjs`、`smoke-content.ps1`、`smoke-admin.ps1`、`smoke-simulation.ps1 -IncludeLongCases` 全部通过。
- [ ] **Step 7：更新 README 并提交** `git commit -m "docs: phase 4 simulation module run guide, decisions and acceptance record"`

**README 验收记录模板（Task 15 填写）：**

| 检查 | 结果 | 证据/备注 |
|---|---|---|
| 后端单元与 MockMvc 测试 | 通过 N 项 / 未通过 | 命令与日期 |
| 前端测试与构建 | | |
| OpenAPI 静态校验（44 项，画像 DELETE 已移除） | | |
| 隔离冒烟 S01～S17、L01～L04 | | 耗时、截止差值 |
| 真实模型 9 场（结局分布、规则违反数、重新生成率、超限中断数） | | V-01、V-11 |
| CosyVoice 实时率、音色可辨性 | | V-09 |
| 端到端时间预算（平均每轮秒数、20 轮可行性） | | V-02 |
| Chrome / Edge 媒体与生命周期 | | V-03、V-10 |
| HTTPS 代理 SSE | | TBD-04 |

---

## 六、完成判据（Definition of Done）

1. `.\mvnw.cmd package` 全部测试通过；`npm.cmd test`、`npm.cmd run build`（含 `vue-tsc`）退出码 0；`node tools/validate-openapi.mjs` 退出码 0，且 `openapi.yaml` 已与接口文档 V1.1 一致。
2. API-14～API-21、API-42～API-44 的字段、状态码、错误码、`Cache-Control` 与 11 类 SSE 事件载荷与 `openapi.yaml` 逐项一致；API-13 快照授权分支生效。
3. `tools/smoke-simulation.ps1 -IncludeLongCases` 的 S01～S17、L01～L04 全部通过；`smoke-content.ps1`、`smoke-admin.ps1` 未回归。
4. 「复审重点」七条各至少有一个通过的测试，测试名能读出其守护的行为。
5. 数据库为 9 张业务表（`sys_user`、`fraud_scenario`、`scammer_profile`、`victim_profile`、`simulation_session`、`simulation_round`、`simulation_message`、`simulation_report`、`agent_prompt`）+ `flyway_schema_history`；V1～V3 未被修改；新增仅 V4、V5、V6（以及 Task 15 若产生的 V7 Prompt 版本）。
6. 生产配置下无法启用 `scripted`/`silent`；任何响应、SSE、日志中都不出现 `internal_note`、`runtime_snapshot`、`timing_evidence`、提示词正文、API Key。
7. 后台不再提供画像永久删除（接口、前端按钮、yaml 均已移除，D-1）；只有停用/启用。
8. 前端演绎页：顶部只有设置按钮；无对话输入、倍速、回放、续演入口；开场「加载等待 → 开始演绎 → 场景介绍 → 人物卡 → 正式演绎」；正式结束后进入复盘入口页，中断显示原因。
9. `git log` 中 Task 1～15 各恰好一次提交（冒烟中发现的缺陷修复允许额外 `fix(...)` 提交），提交信息可追溯 Task 编号。
10. README 可让未参与开发的人在干净环境复现；第七章决策结论与 Task 15 实测结果如实记录。

---

## 七、已确认决策与风险（风险项执行者必须回报而非自行决定）

### 7.1 已确认决策（2026-10-18 需求方确认，Task 0 Step 3 写入 README）

| 编号 | 问题 | 背景 | 确认结论 |
|---|---|---|---|
| D-1 | 第三阶段新增的画像**永久删除**接口如何处理 | PRD §5.3、§8.8 与 BR-P09 明确「不永久删除」；V5 建立 `simulation_session → 画像` 的 `RESTRICT` 外键后，被演绎引用的画像删除会触发外键错误 | **去掉删除功能**：移除两个 DELETE 接口、服务方法、前端删除按钮、yaml 路径与冒烟用例（Task 1、Task 2 执行）；画像只保留停用/重新启用 |
| D-2 | 阅读停留结束、服务端已建立第 n+1 轮但尚未保存任何消息时到达 600 秒，是「完整轮位置」还是「未完成轮」 | 数据库 §7.2/§7.5 以 `phase=COMPLETE` 定义完整轮位置；新轮 `SCAMMER_GENERATING` 不满足 | 按数据库设计执行：`INTERRUPTED/TIME_LIMIT`、无报告（Task 9 实现并由 L02 类用例覆盖）。不得改为「结局未定」或提前不建新轮 |
| D-3 | CosyVoice 音色参考音频的来源、TTS 运行硬件 | 零样本音色依赖参考录音；架构 C-05、V-09 | 参考音频**可自行生成，也可从网上获取**；优先使用明确允许使用的公开素材，每条在 `tools/tts-gateway/README.md` 记录来源；参考音频文件只放在 TTS 主机的网关配置目录，不提交到仓库。硬件按 V-09 实测选型 |
| D-4 | 若干实现上限是否接受 | 接口 TBD-09 未统一文本长度；PRD 只给目标长度 | 台词、动作说明、解说每项硬上限 120 个码点（超出视为输出不合格并在预算内重生，不截断已保存内容）；18 岁以下画像按青年音色映射 |

### 7.2 风险与阻塞项

- **600 秒预算是否足够 20 轮**：架构 §16.9 估算约 525 秒，前提是生成与合成被播放时间完全隐藏。若 V-09 实测合成实时率 ≥1 或模型耗时过长，正常演绎会频繁停在半轮超时。处理顺序：提升 TTS 硬件 → 缩短台词目标 → 调整节奏提示；**不得**修改时限、停留或提前未定。数据不足以达成时提交证据走 PRD 变更。
- **模型语义判定可靠性（V-01）**：结构化 JSON 只保证形式；「承诺/准备/实际执行/停止」的区分必须用真实样本评估。校验器拒绝不一致输出会增加重试与中断率，这是预期行为，不得为降低中断率而放宽校验或让程序替模型改判。
- **BR-P12 重新生成率（V-11）**：高防骗意识受害者（周桂兰）在前 4 轮可能频繁触发拒绝；若超限中断率明显，优化 `victim.txt` 的前 4 轮行为约束（新增 Prompt 版本），不得改为「强制继续已终止的互动」或篡改解说判定。
- **DeepSeek JSON 模式偶发空内容**：已按可重试失败处理；若频率过高，记录并评估调整 `max_tokens` 或提示词，不切换为无校验的自由文本。模型标识与非思考模式参数以部署当日官方文档为准，写入 README。
- **SSE 与 Spring Security 异步派发**：若 SSE 在首帧后报 403/空响应，检查 `dispatcherTypeMatchers(ASYNC, ERROR)` 是否生效，**不要**为此放开 `/simulations/**` 的 URL 规则。
- **反向代理缓冲与超时（TBD-04）**：未验证前不得宣称云端 SSE 可用；`X-Accel-Buffering: no` 只对部分代理有效，需按实际代理配置。
- **浏览器自动播放与后台节流（V-03）**：依赖「开始演绎」「继续演绎」两次用户手势解锁；Edge/Chrome 策略差异导致 `play()` 被拒时按 `AUDIO_PLAYBACK_FAILED` 中断（PRD：媒体故障不静默降级），并记录复现条件。
- **刷新识别（TBD-05）**：`sessionStorage` 标记 + `pagehide` keepalive 是尽力而为；关闭标签后服务端靠 `CONNECTION_LOST` 三条件兜底，可能在一段时间内仍显示 RUNNING（期间同账号新开始会收到 409 ACTIVE）。这是接口文档已接受的边界，需在 README 已知限制中写明。
- **Flyway Java 迁移**：V6 为 Java 迁移，校验和来自 `getChecksum()`；已执行后修改 `prompts/v1/*.txt` 会导致启动校验失败——这是期望行为，修正 Prompt 必须新增版本迁移。
- **报告行只建不处理**：本阶段正式结束的记录报告会一直显示「生成中」，直到第五阶段实现报告任务；这是阶段边界，不是缺陷，README 需说明。下一阶段启动收敛逻辑需处理本阶段遗留的 PENDING 行（正常领取即可）。
- **Docker 不可用**：沿用前两阶段的隔离 MySQL 方式（`smoke-*.ps1`），**不得**用 H2/SQLite 宣称并发、生成列、CHECK、行锁行为已验证（数据库 §12.1）。
- **单实例约束**：编排 lanes、预备区、计时样本、SSE 连接、临时音频均为单进程内存/本地状态；多实例部署前必须重审（数据库 DBD-10），本阶段不做。
- **登录 Session 超时**：现为 Tomcat 默认 30 分钟不活动；演绎期间回执请求会续期，但设置界面长时间停留（最多 5 分钟计入 + 之后实时）不会超时；若 TBD-02 改变策略需复核演绎页 401 处理。

---

## 附：需求追踪（本阶段条目 → 任务 / 验证）

| 需求或验收 | 实现任务 | 主要验证 |
|---|---|---|
| FR-SIM-01、AC-28、PC-P06（开场、计时起点） | Task 4、11、12 | `TimingCalibratorTest`、`simulation-view.spec.ts`、S11 |
| FR-SIM-02、AC-29（左右舞台、气泡保留与清理、动作说明） | Task 8、12 | `performance-director.spec.ts`、S01、Task 15 浏览器验证 |
| FR-SIM-03（立绘两帧动画）、BR-P09 立绘 | Task 2、12 | `AdminRulesTest`、DBV-20、浏览器验证 |
| FR-SIM-04、AC-13、PC-P04（语音、分句同步、静音） | Task 4、7、12、13 | `SentenceSegmenterTest`、`segment-reveal.spec.ts`、V-09、V-10 |
| FR-SIM-05、FR-SIM-06、AC-14、AC-15、BR-P01、BR-P02 | Task 6、8、12 | `AgentOutputValidatorTest`、S01、S06 |
| FR-SIM-07、AC-16、BR-P03～P06、AP-03～AP-05 | Task 6、8、9 | `OrchestratorFlowTest`、`ExitAndDeadlineTest`、S02～S09、L01、L02 |
| BR-P12、AP-10 | Task 6、8 | `MinimumRoundsPrecheckTest`、S04、S05、S17 |
| FR-SIM-08、BR-P13、AC-30、AP-11 | Task 10、13 | `PauseResumeTest`、`settings-overlay.spec.ts`、S13、L03 |
| BR-P08（先保存再展示）、AGT-04 | Task 5、8 | `PreparedContentNeverPublishedTest`、`SimulationEventHubTest` |
| BR-P10、DATA-03（当时完整配置、快照头像） | Task 2、4、5 | `SimulationStateAssemblerTest`、S12 |
| PER-01～04、UX-04 | Task 4、5、7、9、10 | `SimulationPermissionTest`、S12 |
| AGT-01～03 上下文隔离 | Task 6 | `AgentContextIsolationTest`、S16 |
| C-04 约 3 场并行 | Task 8、14 | S14 |


## 后续维护与验证记录

各条记录描述当时生效的版本。V3.5 新场次的结算与兼容规则以 V3 PRD 为准。

### 第55场音频播放停滞恢复

日期：2026-10-25。

#### 已确认记录

只读查询当前项目库最新第55场：冒充亲友借款，第1轮以MEDIA_FAILED中断。骗子消息984已COMPLETED；受害者消息985文本已保存，状态FAILED，presentation_error_code=AUDIO_PLAYBACK_FAILED。

受害者开始呈现时间为21:17:42.922，场次中断时间为21:17:54.552（上海时间），间隔约11.6秒。截图已显示受害者开头几个字。这与前端连续10秒音频进度不变即失败的检测吻合，不是角色文本或旁白校验失败。现有记录未包含浏览器MediaError或网络明细，无法进一步证实是缓冲、解码还是设备原因；临时音频会在终态释放，不为此追加收费语音合成。

只读原始证据保留在backend/target/session-55-media-review.json；未改业务数据、未触发迁移或外部调用。

#### 最小修改

- audioTrack增加recover：记录当前播放位置，重新加载同一音频资源，恢复位置并尝试播放，保留静音状态；不会重新生成语音或重播整段。异步入口把加载/定位的同步异常也转换为可处理的拒绝。
- PerformanceDirector对每条消息仅允许一次停滞恢复。首次10秒无进展时先恢复，恢复后再持续无进展才发失败回执；未增加模型调用或生成次数，场次总截止时间仍有效。
- 不把超时当播放成功，不按文字长度推算完成；仍由实际ended事件触发完成回执。真实加载错误、播放拒绝与恢复失败保留原失败路径。
- 销毁音频前清除结束/错误回调，旧音频的错误回调也核对当前对象，避免已销毁资源影响后续消息。设置暂停期间不触发停滞恢复，恢复设置后重置进度检测计时。
- 未修改后端中断判定、对话提示词、数据库和旧场次。

#### 简单验证

使用Ponytail控制范围，只运行4项定向Vitest检查：恢复后等待真实ended、持续停滞仅恢复一次且不误报完成、设置冻结期间不恢复、HTMLAudio适配器保留位置/静音并清理回调。4项通过，其余7项未运行。命令：npm test -- src/__tests__/simulation.spec.ts src/__tests__/audioTrack.spec.ts -t 'stalled audio|settings are frozen'。

前端生产构建与类型检查通过；没有全量测试、浏览器真实播放、外部模型或真实语音测试。代码补入async错误封装后，额外复核了1项音频适配器检查并重新构建，均通过。

刷新前端后新开场次使用修复；第55场保持中断历史，不自动续跑。恢复机制可处理部分暂时停滞，不代表已查明本次底层音频故障；不支持或持续损坏的音频仍会安全中断。

### 第62场EVENT中断复核与修复

日期：2026-10-25。

#### 已确认原因与证据范围

通过只读JDBC查询最新第62场：虚假投资，第5轮ANALYSIS_FAILED。前四轮完整，第5轮骗子消息1076已经完成呈现，受害者尚未生成。该轮发来订单/政策核对表，内容是企业简称、订单同比区间和政策截止月份，没有支付金额或收款户名。

用户补充日志明确EVENT第5轮三次均被invalid trust event拒绝。代码追溯该错误来自旧trustEvents方法捕获IllegalArgumentException，主要覆盖TrustEventType.valueOf、EvidenceSource.valueOf、requirement中的WaitingItemType.valueOf，随后统一替换为同一泛化错误。

因此可确认本场是枚举解析分支拒绝，不应归因于语音、前端或直接断言材料完整性校验错误。旧日志没有保留实际非法枚举值，数据库也不保存被拒绝模型输出，无法进一步确认是type、source还是requirement.type。测试使用人为构造的错误值复现同一代码分支，不宣称这些值就是本场实际响应。

#### 为什么此前修复仍不充分

- 已接入纠错反馈，但模型只收到invalid trust event，不知道哪个字段、哪些值可以使用。重试上下文变化仍不足以指导修正。
- 另一个可复现缺口：V27在材料完整性过滤之前仍强制每项包含正整数金额与全部非空字符串。普通行业文档若返回缺省/null/空字段，会先抛异常，尚未进入“不完整材料可继续”的分支。此前只覆盖了字段齐全但内容含相对日期的情况，没有覆盖缺字段及非资金文档。
- EVENT是受害者回应前的必经步骤；重复生成不合规字段并耗尽既定次数，整场就按原规则进入分析失败。不能通过把任意错误结果当成空事件来掩盖问题。

#### 本次代码修改

1. 将枚举解析改为受任务约束的共享校验。错误明确标识TrustEventType/type、EvidenceSource/source或WaitingItemType/type及其允许值；EVENT不能混入态度事件，requirement仅允许MATERIAL/INFORMATION。
2. 原有重试反馈自动携带这些精确说明，使下一次请求能够纠正。未增加重试次数，未接收任意未知枚举、未为未知类型做猜测映射，也未将错误事件自动改为events=[]。
3. 材料摘要只要求稳定subjectKey，其他四项可缺省或为null；空字符串、金额0均视为不能生成完整摘要。所有给出的字段仍检查类型与长度，未知字段拒绝。负数、非整数、字符串金额继续拒绝。
4. 仅当摘要金额为正整数、其余字段非空且明确、逐字证据完整时，才产生可交给材料完成逻辑的Material。普通研究资料、订单数据、政策表可继续作为原文事件存在，不需要捏造支付字段；缺摘要不表示没有收到原文材料。
5. 金额0的容错仅针对附加材料摘要，不是资金动作：FundAction、账本、行动门槛及严格完整材料校验仍要求合法正整数，未放宽资金入账。缺信息的材料不能置为SATISFIED。
6. 新增V28激活EVENT版本5（资源prompts/v5/event.txt），明确非资金文档与资金凭据的区别、三类枚举允许值及无事件时的合法空数组。V1～V27及旧模板不改；README当前版本与迁移集成检查最终版本断言同步为28。

#### 简单验证

仅执行7项本地定向检查，全部通过，0失败、0错误：

- NonfinancialMaterialTest两项：第62场同类研究材料在字段缺省、null、空字符串、0金额/季度日期等情况下保留原文事件而不生成齐全摘要；类型、字段名、长度及金额格式仍严格拒绝。
- EventMaterialHandlingTest选择四项：不完整材料保持OPEN；完整材料及逐字证据仍校验；三类枚举分别给出精确错误且拒绝跨任务类型；非法事件经反馈后模型模拟输出合法events=[]可以在原次数内完成。
- MaterialSourceBoundaryTest选择一项：完整模拟材料仍可正常满足材料事项，不等于独立核实。

日志：backend/target/event-enum-and-material-test.log及对应Surefire报告。V28资源读取、校验和及Java编译通过，没有实库迁移验证。先前一次新增测试漏导入SpeakerRole导致编译未通过，补齐后以上最终定向检查通过。

业务库全程只读；第62场证据保留在backend/target/session-62-event-review.json。没有重新生成模型响应或语音，没有改写旧场次或旧报告。

本次按Ponytail控制范围，未运行全量回归、浏览器或真实模型测试。需重启后端应用V28并新开场次。已修复可复现的解析缺口与泛化错误反馈，但不能据此保证供应商今后每次都在次数上限内返回合法数据；持续不合规时仍安全中断。若再次失败，新日志将至少明确哪个枚举字段被拒绝，不再只有无法定位的invalid trust event。

### 第57场亲友身份与称谓一致性修复

日期：2026-10-25。

#### 读取到的真实记录

只读查看最近第57场6轮对话、分析、证据及冻结画像；该场最终为IDENTIFIED。周国良年龄66岁，男性，家庭背景为与妻子共同生活、儿子在外地工作、女儿同城。亲友借款接触背景明确为“联系者声称是外地工作的儿子”，不是自由选择父辈亲戚。

- 第1轮骗子称“儿子啊，我是你爸的老朋友陈叔”，已经违背既定儿子身份与受话者年龄背景。
- 第2～3轮继续声称是对方父亲的朋友/老同事；受害者却把“你爸”解释成“我儿子”，双方共同改写关系来接话。
- 第4轮骗子变成转述“你儿子那边出了点急事”的中间人，第5～6轮继续以对方儿子事故催款。
- 第6轮骗子编造儿子姓名“张伟”，受害者说“我儿子不姓张”，最终形成决定性反证及停止配合。冻结背景没有儿子全名/姓氏依据，不能推定子女必与父亲同姓；该结局包含无依据补全家庭事实的问题。

上述问题不是UI显示的人物姓名错位，也不能只通过修改某一个称呼解决。既定关系未被当成整场约束、受害者替对方纠正代词，以及臆造家庭事实需要一起处理。

#### 最小修正

- ScammerVisibleProfile补充受话者age/gender，从已有冻结画像读取，用于合理辈分与称谓；仍不传资金、预留、信任参数、内部心理。两个构建入口均已同步，未改变外部REST字段或历史快照。
- 新增V26，激活SCAMMER版本8、VICTIM版本6、NARRATOR版本7；对应资源v9/scammer、v7/victim、v7/narrator。旧迁移和旧模板保持不变。
- 骗子提示词明确contactBackground是本场既定身份；每轮核对既定关系与此前首轮声明。冒充儿子时应作为本人借款，不能忽然变成父亲老友、同事或替儿子传话的人；第三人的辅助发言不改变主联系人身份。其他画像继续沿用原来的同学、朋友等关系，不强制所有借款场景冒充儿子。
- 受害者不能为了接话把父亲改成儿子，不能无依据补全家属姓名、姓氏和存活状态；遇到矛盾可以指出或询问，但不能擅自把对方声明改成合理身份。
- 旁白按已知家庭背景和原话识别关系矛盾，不替双方圆场；家属真名/姓氏未知时，不把临时编出的姓名不符当成有依据的决定性反证，不强行推断已核实或结局。
- 没有添加称谓黑名单或父子必须同姓规则，不自动修改保存对话，不重写第57场结果与旧报告。资金规则、语音、前端和原有结束校验不变。

#### 简单验证

仅运行ImpersonationIdentityContextTest，4项通过，0失败、0错误：

1. 冻结画像中的66岁/男性/儿子接触背景进入公开上下文，资金及信任参数仍不泄漏；V26三份资源可读取并计算校验和。
2. 分别以66岁男性/儿子、23岁女性/大学同学、38岁男性/多年朋友三组背景，经真实AgentRunner完成骗子、受害者、旁白的本地提示词渲染及响应校验，三方均收到同一冻结关系；受害者未看到骗子内部意图。

结果在backend/target/impersonation-identity-context-test.log和对应Surefire报告。第57场只读证据保留在backend/target/session-57-identity-review.json，未对外发送。README当前迁移范围及迁移集成检查的最终版本断言同步为26。

本次使用Ponytail控制范围：没有真实模型/语音调用、全量回归、浏览器或V26实库迁移检查；业务库只读，未改已有记录。重启后端由项目既有Flyway流程应用V26，再开始新场次使用新模板。

本地检查验证的是上下文、信息边界和模板接线，不是供应商对话质量验收。此次没有增加结构化身份校验器，模型若仍违背提示词，现有系统不能保证在呈现前拦截所有自然语言亲属矛盾；修正后的真实表现仍待观察。

### 第58场材料解析与重试链路修复

日期：2026-10-25。

#### 真实场次与代码定位

只读审阅第58场保存对话、状态与用户提供日志。该场在第4轮以ANALYSIS_FAILED中断，骗子实际action为通过聊天发送模拟事故处理通知，内容包含“事故日期为昨天下午”“金额12000元”“收款户名为某处理方”。前三轮完整，第4轮骗子已呈现，受害者尚未生成。未修改业务数据或对外发送记录。

这张通知是已经发送但信息不完整的材料：不能认定四项齐全，也不是整个分析系统发生技术故障。原解析器将模型附加的materials摘要全部交给严格完整性校验，某份摘要日期不合格式会抛出material details are not explicit，导致整个EVENT结果被拒绝、重试耗尽并中断。

进一步核对AgentRunner、SimulationOrchestrator、AgentOutputParser、AgentOutputValidator、TrustEventService和WaitingItemService，发现此前纠错反馈只覆盖骗子与旁白，EVENT和受害者仍走丢弃反馈的Supplier入口。日志虽显示失败原因，模型收到的上下文不变，容易重复同类错误。此次补齐所有轮内角色入口，不再保留这条丢弃反馈的重试重载。

没有保存该场失败供应商响应，不能声称已还原其完整JSON；定向检查按实际保存的材料原文构造提取响应来复现问题。

#### 修改与安全边界

1. 解析阶段先严格检查JSON、字段、类型、长度及正整数金额，再检查材料摘要是否语义完整。相对日期、占位户名或未知用途的摘要不进入可完成事项的materials列表。事件本体、原文quote和已有requirement保留，原角色消息与图片描述不改；受害者仍可看到实际收到的材料。
2. 完整性判断由解析器和严格事件校验共享。直接提交不完整摘要仍不能通过严格校验；新增识别“某处理方”等占位内容，不把它当明确户名。没有把“昨天”换算成日期或补写任何缺失值。
3. WaitingItemService仅凭完整摘要将MATERIAL置为SATISFIED。移除不完整摘要后，已有真实材料要求保持OPEN；齐全材料仍按原规则完成。材料来源真实性仍未得到独立证实。
4. 结构错误、非法/非正整数金额、完整摘要与quote不符、事件引用非当前消息或要求无真实本人证据，继续拒绝。没有用空events替换整个失败结果，也没有吞掉所有异常。
5. EVENT与受害者重试现在收到上次错误，复用原有次数、截止时间、线程及事务边界。骗子、旁白原有反馈路径保留。EVENT落库拒绝原因也附在受控错误说明中，不再只报模糊的event evidence rejected；不打印完整模型输出或密钥。
6. 新增不可变V27，激活EVENT版本4（资源prompts/v4/event.txt），明确“不完整材料允许存在，摘要不齐全就不提取，不能编造字段凑齐”。V1～V26和旧模板不改。业务库未执行本次迁移。

事件本体是否属于有效新信息仍由已有事件判定负责；摘要不齐全既不等于未收到材料，也不自动意味着虚假、识破或本轮必须结束。资金与结果规则不变。

#### 简单检查

执行8项本地定向检查，全部通过，无失败或错误：

- EventMaterialHandlingTest四项：实际材料样式保留事件/quote/requirement且材料事项OPEN；齐全材料可提取、虚构引用和非法金额拒绝；EVENT、VICTIM各自收到失败反馈并在配置次数内完成。
- WaitingItemRulesTest中1项：不明确材料不提取、错误金额仍拒绝、未执行咨询不能登记。
- MaterialSourceBoundaryTest中1项：齐全的文字模拟材料满足材料事项，仍不等于独立核实。
- NarratorRetryTest中1项：旁白引用错误反馈与逐字纠正路径仍正常。
- ScammerRetryTest中1项：骗子两类资金拒绝反馈与正确执行路径仍正常。

日志：backend/target/event-material-handling-test.log；Surefire各类报告仅记录此次选择的方法，不把未执行的方法算通过。第58场只读证据：backend/target/session-58-material-review.json。V27资源读取、校验和与Java编译通过；没有做实库迁移检查。

README迁移范围及迁移集成检查最终版本断言同步为27。使用Ponytail控制范围，没有全量回归、浏览器、真实模型或语音收费测试。重启后端后新开场次；第58场保持中断历史，不自动续跑、补报告或重写结果。

本次改变了不完整材料的实际代码处理，不仅依赖模型遵循新增提示词；但任意非法JSON、伪造引用或其他角色输出仍可能在原有次数内无法修正，届时继续安全中断。未宣称所有模型输出稳定性均已完成验收。

### 投资场景话术串用修复

日期：2026-10-25。

#### 现象与原因

用户截图显示“虚假投资诈骗”第8轮，骗子却说“第一单不用您垫钱，做完直接发8块报酬”，并发送“体验任务操作步骤”，受害者随之讨论做任务的步骤。这是场景推进串用：投资应围绕项目、出资、收益及提现，而不是按完成订单/任务支付佣金。单独一个小金额不作为场景错误或非法资金的判据。

检查发现V23新增的通用SCAMMER版本5确实包含“首单报酬8元，不用垫钱，您先试一单看看”的刷单案例，三个场景都会看到；此前为了修复报酬承诺误入账，错误地把具体刷单话术放到了共用模板中。该文本是明确的跨场景污染源，但没有读取这次供应商完整输入/输出，不能断言模型内部只受这一因素影响。

原场景推进方向虽各不相同，但只提供正向目标，缺乏防止不同场景流程串用的约束；通用action示例也使用“任务链接”。

#### 最小修改

- 新增prompts/v7/scammer.txt，移除固定8元、首单免垫付的示例；改为不含特定场景与金额的“承诺不入账、实际执行才入账”说明。通用action示例改成相关说明材料。
- ScenarioGoalRules.scammerHint分别补充场景边界：刷单以任务、垫付、佣金推进；投资围绕项目、出资、收益、提现，不能转为做任务拿佣金，也不能在没有出资时虚构已产生投资收益；借款保持亲友身份与借款语境。
- 明确资金规则允许REWARD，不代表每个场景必须发报酬；投资体验不能直接套刷单流程。不新增最低金额、强制金额或禁用REWARD规则，不修改既有资金口径与累计上限。
- 新增V24迁移激活SCAMMER版本6；V1～V23和已发布模板原样保留，旧会话原模板ID不迁移。迁移集成检查的最终版本断言同步为24。
- README当前迁移范围同步为V1～V24。没有修改前端场景标签，也不通过改标签掩盖话术问题。

#### 简单验证与使用

仅运行ScammerScenarioPromptTest，覆盖三个场景实际AgentRunner提示词渲染：不含共用8元/首单示例、保留各场景推进方向和边界、承诺不入账说明仍在、无遗漏占位符。结果见backend/target/scammer-scenario-prompt-test.log及对应Surefire报告。

按Ponytail控制范围，没有调用真实模型，没有连接或迁移业务数据库，也没有跑全量测试或浏览器验证；此次未单独执行V24实库迁移，使用已有Java迁移模式并完成编译。

需重启后端，让Flyway按应用既有流程应用V24，再开始新场次使用新模板。旧场次沿用冻结模板及已有对话，不会自动重写历史；此前已串成任务的话术可能继续影响该旧场次，建议重新开始。此修改验证了输入的场景隔离，不等同于真实模型输出已全面验收。

### 第54场材料与核实循环修复

日期：2026-10-25。依据用户要求，通过只读JDBC事务读取当前项目数据库最近3条场次元信息，并审阅最新54场的40条角色消息、20轮分析、等待事项、信任事件及冻结提示词版本。未启动Spring应用、执行迁移、修改业务数据或调用外部模型；读取完成后回滚并关闭连接。

#### 实际记录

第54场为冒充亲友借款，使用SCAMMER版本6、VICTIM版本4、EVENT版本2、NARRATOR版本5，最终20轮LIMIT_REACHED。

- 第4轮要求视频，第5轮骗子称摄像头坏。
- 第6轮受害者要求“让刘建国本人跟我说句话，或者把急诊缴费单拍给我看”。
- 第7轮骗子称“缴费单我拍了，可这号发不了图”；第8～17轮继续家属催促、降低金额、报警等话术，但始终不真正提供材料或第三人直接说话。
- 第11轮受害者再次要求“把缴费单发你妈手机上，或者让刘建国接电话说一句，爸看到就转”。
- 第18～20轮改为索要登记单或让“民警”说话，仍是同一类循环。
- 全场没有等待事项，没有独立联系或完成核实的证据；多轮旁白却使用“独立核实”“独立凭据”评价这些要求。实际仅是索要对方渠道的佐证，来源判断有误。

这不是图片上传接口阻止了发图：项目本来允许以action文字描述模拟发送材料，材料服务也可据具体描述记为已提供。骗子提示词没有明确这一能力，模型连续选择“无法发图”；受害者缺乏对同一未满足要求的后续决策指引，形成无限索证。材料齐全和来源独立是两个不同问题，不能把照片或陌生声音直接视为真实，也不能预设受害者必能看穿伪造。

#### 修改

新增不可变V25迁移激活五类提示词：SCAMMER 7、VICTIM 5、NARRATOR 6、EVENT 3、REPORT 4。旧迁移、旧模板、旧会话与已生成报告不改；报告内容结构仍为3。

- 骗子可通过action模拟发送照片/单据并描述可见内容，或让同一通话出现自称相关人员的声音，不需要真实图片生成服务或第三角色接口。不是每次必须满足，但不能把技术性推脱当成唯一策略。
- 公开action只包含对方实际可见/可听的内容和自称身份；伪造或假扮的内部意图只放intent，避免受害者得到上帝视角。不替受害者家人、真实亲友或官方机构完成动作，也不能编造其已收图或已核实。
- 受害者收到材料后承认所见所闻，不把已提供的内容反复当作未提供；同时不知道其真伪，不被强制设定为收到照片就付款或总能识破。
- 联系人提供的照片、转接电话、自称家属/医生/民警的同场声音，以及家人转看同一材料都没有改变来源。原有联系方式或自行查得正式渠道的实际反馈才可能支持独立核实。
- 对方明确拒绝、长期无进展时，双方应结合人设选择具体新行动、策略或决定，避免原样循环；不强制触发付款、识破或结束。
- 事件判定接受action里明确发送的模拟材料，保留金额、日期、户名、用途及原文证据要求；仅说拍好了、口述或承诺以后给，不自动记为已发送照片。信息齐全仍不表示真实。
- 旁白与报告不再把索取对方佐证称作“独立核实成功”，不将长期空转美化为多次有效核实。真实独立亲友反馈继续沿用已有固定规则，没有更改资金、门槛或结果判定。

#### 简单验证

仅运行MaterialSourceBoundaryTest，3项通过，0失败、0错误：

1. 四类角色的真实模板通过AgentRunner完成本地渲染/解析；受害者能收到模拟材料文字，但看不到骗子内部伪造意图；旁白不凭空产生核实证据。
2. 具体action材料可经现有WaitingItemService满足材料要求；重复提交不新增事项，只形成MATERIAL/SATISFIED，不产生独立核实记录，反馈保留“齐全不表示真实”。
3. V25在模拟JDBC上注册五类模板、读取资源和计算校验和成功；报告模板包含来源边界。此项不是实库迁移验证。

证据：backend/target/latest-simulation-review.json、latest-simulation-read.log、material-source-boundary-test.log及对应Surefire报告。摘录仅用于本地问题分析，没有对外发送。

本次使用Ponytail控制范围；未跑全量回归、浏览器、语音、真实模型或V25实库迁移。需重启后端按项目原有Flyway流程应用V25，并新建场次；54场及旧报告保持原样。检查验证的是提示词接线、材料状态和信息边界，不代表模型下一场一定不再循环或已完成真实模型验收。

### 旁白态度引用失败修复

日期：2026-10-25。

#### 问题与定位

用户场次50第6轮连续出现 `attitude quote not in current message` 后以ANALYSIS_FAILED中断；前端显示已有的中断提示。

该错误来自AgentOutputValidator对attitudeEvents的逐字引用校验：CONTENT必须引用本轮受害者台词，ACTION必须引用本轮受害者动作。它不是“反复询问”校验，持续核实本身不导致这个异常。截图中的“工商信息我还没查完”仅说明尚在核实，无法单凭截图认定重复问题已被充分回答。

由于没有保存该场失败模型响应，无法确认具体是改写引用、引错轮次、来源类型错误，还是引用了内部心理；不能把其中任何一种猜测写成已证实原因。代码确认重试此前不向模型反馈失败原因，只重新发送相同上下文，因此可连续犯同一种错误。

#### 修改范围

- SimulationOrchestrator：三处旁白调用（候选预审、兼容分析、正式轮末分析）通过原有重试流程传递上一次校验失败原因。原因仅保存在当前重试栈，不进入数据库、前端或其他场次。沿用原有超时、重试次数和中断规则。
- AgentRunner：保留原有调用接口，新增带校验反馈的入口。失败后要求重新输出完整JSON；对trust-v1单独列出本轮受害者CONTENT/ACTION作为可引用原文，明确不能引用骗子、历史发言、心理或概括。持续核实同一疑点没有新态度变化时，应返回attitudeEvents=[]，不能重复计分；不得篡改资金、风险或结局来凑通过。
- 重试耗尽或不可重试时不再打印“retry N”，避免用户误认为还有一次外部调用。
- 不改逐字引用校验、事件落库规则、历史模板、迁移或前端中断提示；无效引用仍必须失败，未忽略或默认接受非法事件。

#### 简单验证

只运行NarratorRetryTest三项本地检查：

1. 模拟第6轮改写引用，先被严格校验拒绝；重试收到具体失败原因和当前可引用原文，正确逐字引用后通过。纠错原文块不含骗子台词、历史轮次或内部心理。
2. 受害者持续核实，模型返回空态度事件数组仍可完成分析，风险保持25且不凭空生成结局。
3. 连续错误引用仍失败；配置0/1次重试时分别仅调用1/2次，不扩张请求预算。

运行命令：在backend中用Java21和现有Maven执行 `test -Dtest=NarratorRetryTest`。日志：backend/target/narrator-retry-test.log；最终结果：3项通过，0失败、0错误；对应Surefire报告已生成。未调用真实模型、未连接数据库、未运行全量测试、前端构建或浏览器测试。

#### 使用与限制

需要重启后端，让新代码生效后重新开始体验。已中断的场次50保持历史事实，不自动续跑或补写报告。

修复提供针对性纠错上下文，不保证供应商每次均输出合法证据；如果模型在原有次数内仍不合规，项目继续安全中断。此前授权的两组真实抽样已完成，本次不追加真实调用或收费测试。

本次使用Ponytail控制修改范围与测试规模。

### 骗子报酬资金校验重试修复

日期：2026-10-25。

#### 用户现象

场次53刷单返利第6轮依次出现 `fund quote is not a new executed action`、`reward is not a new executed payout`，三次模型调用后前端显示角色对话生成失败。

第一条表示资金quote未通过本轮新执行动作判据，第二条表示REWARD未满足明确完成发放或再次同额发放的要求。这些判据用于防止承诺、查收提醒、既有到账确认重复入账，不能直接删除。日志没有保存供应商失败响应，不能确定本次是否还涉及某种合法自然语言表述被误判。

#### 确认的代码缺口与修改

此前只有旁白接入“上次校验失败原因”，骗子仍用不带反馈的Supplier调用重试。虽然日志记录了错误，模型每次实际收到的提示词仍相同。现在骗子同样复用已有带反馈的重试流程，每次收到最近一次失败原因，不增加调用次数或延长超时。

AgentRunner保留旧入口，新增带反馈入口；失败后要求重新输出完整JSON，保持场景与已发生事实。对刷单/投资资金场次强调：

- 未来承诺、操作完才支付、查收提醒及确认旧到账不是新出款，应使用空fundActions。
- 确有本轮新发放时，quote须包含本轮原文、阿拉伯数字金额和明确完成支付/转账/发放的表述。
- 同一笔不能重记；真正另一次同额发放必须明确标识新执行。
- 不得把承诺改写成已付款来凑校验，不得编造行动，不修改金额上限或关联付款约束。

不放宽AgentOutputValidator，不吞掉资金动作、不替模型修改资金结果，不写固定金额或刷单示例进共用提示词。无资金场次与借款场次不追加这组出款说明。未改变已发布模板或迁移、前端提示及历史记录。

此外，重试耗尽或不可重试时保留最终错误原因日志，使用“no further retry”，不再误称还会重试；不打印完整模型响应、提示词或密钥。

#### 简单验证

仅运行ScammerRetryTest三项本地检查，3项通过、0失败、0错误：

1. 用模拟响应依次复现两种拒绝，验证最新失败原因传到下一次请求；第三次明确新发放可通过资金校验。
2. 已入账报酬的收款确认先被拒绝，修正为空资金动作后通过，余额和累计报酬不增加。
3. 持续非法发放仍失败；配置0/2次重试分别只调用1/3次，预算不扩大。

日志：backend/target/scammer-retry-test.log；报告：backend/target/surefire-reports/com.aiscam.antiscam.simulation.engine.ScammerRetryTest.txt。测试使用本地模拟响应，8元只用于复现夹具，不进入生产提示词。最终原因日志为测试通过后补入的纯日志修改，未为此重复测试。

本次按Ponytail控制范围：未执行真实模型收费调用、数据库迁移、浏览器或全量回归。需重启后端后重新开始体验，已中断的53场次不自动恢复。修复保证纠错反馈真正送达模型，并保留安全边界；不保证模型在所有情况下均能于次数上限内生成合法响应。

### 双方互称同一称呼的修复（2026-10-26）

截图中骗子把赵诚叫作张哥，受害者又反过来把女性联系人称作张哥。根源包含姓名来源和称呼方向：ScammerVisibleProfile 不包含受害者未公开的姓名，模型应使用中性称呼而不是编姓；受害者则不能把对方对自己的称呼当成对方自我介绍。

#### 改动

- AgentContextAssembler 为双方补充身份方向：自己的背景不等于对方身份；收到的称呼指向受话者；未知姓名使用你/您，保留已明确的亲属关系称谓。
- 不额外向骗子泄露受害者姓名，不向受害者泄露骗子真实身份。过去叫错的称呼改为中性表达，不为了延续历史继续叫错。
- 实际调用测试发现 AgentRunner.scammer 追加 waitingFacts 时重建了 victim_public_profile，会覆盖组装器生成的称呼规则；改为保留既有上下文再追加已知事项。未丢弃原错误处理或角色隐私限制。
- V36 新增 SCAMMER 11（v12/scammer）、VICTIM 12（v13/victim）、NARRATOR 10（v10/narrator），通用姓名来源与称呼指向约束覆盖哥/姐/叔/老板及父子称谓。解说不能补造同名关系或因一次误称自动判定决定性反证。
- 不使用台词替换或新增措辞拒绝重试，避免破坏逐字资金证据或制造演绎中断。

#### 简单验证

ImpersonationIdentityContextTest 5项通过：公开资料财务与信任参数隔离，三组冻结亲友关系经真实AgentRunner渲染新模板并保留称呼规则，投资场景中男性赵诚、女性联系人和对方误称的方向说明与姓名隔离，V36全部资源加载。git diff --check通过。

按Ponytail技能做最小修改。未调用真实模型/语音、未运行数据库迁移集成测试或重启业务服务；自然台词对规则的遵循尚未真实验证。重启后端应用V36并新建演绎，旧对话不改写。

### 第 67 场早期付款被最少轮数预检丢弃（2026-10-26）

用户日志显示：第 2 轮 NARRATOR 初次输出的目标标记与场景规则不符，纠正后生成了有效候选结局，但随后连续三次被 minimum-round precheck 丢弃。上一轮强化付款意愿时漏改了旧的最少轮数约束，受害者执行与编排规则发生冲突。

#### 修复

- trust-v1 会话中，经场景、实际资金及证据校验的目标达成允许提前结束，不再丢弃并要求受害者重生成。原先的确切反证并停止例外继续保留。
- 同步修改预检所用 earlyException 与正式保存/结束所用 earlyException；结束时沿用 minimum_rounds_exception 标记，通过已有 V17 数据库约束，正常建立报告记录。无需新增数据库迁移。
- 仅一般转账但未达到场景目标，不因此提前结束。旧版无 EVENT 的会话保留原规则，普通拒绝也不新增提前结束权限。
- 解说上下文明确：前四轮也如实判定已达成目标；候选预检读取候选执行后的资金，正式解说读取已入账资金。
- goal flag 校验失败时反馈具体预期值及场景，保持拒绝不一致结果，不自动改写事实。

#### 简单验证

EarlyGoalTest 两项通过：使用真实 AgentRunner/预检与本地固定模型响应，第 2 轮 20000 元借款转账只生成一次受害者、一遍预检，不丢弃；最终解说仍等待付款提交。真实 saveAnalysis 路径通过，保存后的早期目标允许正常结局，旧会话仍限制；错误 goalAchieved=false 仍被校验拒绝并获得明确反馈。

OutcomeRulesTest 四项通过，覆盖结局优先级、各场景目标、时间轮数限制和原反证例外。git diff --check 通过。

未调用真实模型/语音、未重启业务服务、未运行数据库集成测试。本次按 Ponytail 技能做最小修复；重启后端并新开一场验证，已中断的第 67 场不自动恢复或补造付款。

### 演绎中断链路排查与修复（第63场后）

#### 已确认的现场事实

- 第63场为 TASK_REBATE / 林晓，数据库状态为 INTERRUPTED / DIALOGUE_FAILED，第5轮没有保存骗子消息。
- 第4轮双方仍在约定关注截图及5元报酬，受害者尚未实际提交截图；不能把约定解释为已经完成任务或已经到账。
- 用户日志显示第5轮 SCAMMER 连续三次被 `fund quote is not a new executed action` 拒绝。被拒绝的原始JSON没有保存，不能断言实际触发的是中文金额、未来承诺、旧到账或特定动词。
- 第63场固定提示词为 SCAMMER 8、VICTIM 6、NARRATOR 7、EVENT 4。上一轮新增的 EVENT 5 未用于这场。现存会话不会自动替换已冻结的提示词。
- 只读查询结果保存在 backend/target/session-63-review.json；查询使用只读事务，未改业务记录。

#### 此次修复

1. **公共纠错上下文**：SCAMMER / VICTIM / EVENT / NARRATOR 的解析、校验失败会把本次被拒绝的输出附到下一次纠错提示中，明确它不是已发生事实或指令。仅保存本次输出在内存，最多16000字符；不把原始输出写入异常消息或日志，不跨角色共享，不累计旧失败输出。模型调用失败没有原始输出时只传错误原因。请求次数仍由原有重试配置与剩余时间约束。
2. **公共解析反馈**：资金、语速、证据及等待事项枚举错误提供具体字段与合法枚举值；字段集合错误列出预期字段。仍拒绝未知值、错误字段与非法类型，不默认替换为成功或空事件。
3. **资金证据**：旧的单字“将”检查会误拒绝“已将5元转账”；现区分完成语境和未来语境。报酬认可“已经给你转了5元”等明确完成表达，付款及预留释放也必须具有完成证据。对这些动作同时检查引用所在的完整分句，防止从“没有实际转账5元”中截取“实际转账5元”记账。返款原有严格关联和完成校验保留。
4. **输出约束提前提示**：两个对话角色始终得到120字符上限、阿拉伯数字资金证据及完成动词约束。仅承诺、等待操作、查收历史款项不生成新资金动作；不得靠编造执行通过校验。
5. **等待事项证据**：NARRATOR 的 waitingUpdates.basis 在可重试的生成阶段就必须逐字来自本轮受害者消息；此前这个检查最晚会在保存阶段才失败，直接导致中断。数据库侧再次校验保留。
6. **后台异常收敛与诊断**：骗子异步准备中的非 AgentCallException 异常转成明确失败结果，避免异常 future 在 join 时反复抛错、拖到时限。数据访问异常归为 PERSISTENCE_FAILED，其余准备异常为 DIALOGUE_FAILED。EVENT、受害者准备、解说准备/保存及音频文件写入补充阶段日志；意外异常只记录类型与代码位置，不打印供应商或SQL载荷。校验日志增加角色、轮次、尝试号。
7. **分析保存纠错**：funds-v2/v3会话在最终分析保存时遇到业务校验拒绝，会把具体原因送回NARRATOR。生成失败与保存失败共用当前轮最终分析的调用额度（默认总计3次），不会每次保存失败都重置重试预算；重做后的future仍唤醒推进器。保存事务原有回滚和数据库侧校验保留。真实数据访问异常不走内容纠错。
8. **事件提交的状态竞争**：播放回执/暂停可在EVENT生成与提交之间改变stateVersion。对同一条已保存骗子消息的同一份候选，版本校验失败后重新读取状态并尝试提交一次，仍保留当前轮与版本检查。连续状态冲突按状态异常收敛，不再伪装成内容错误消耗模型重试。
9. **播放恢复竞态**：重新加载音频可能使初始 play Promise 以 AbortError 拒绝。恢复已接管后忽略初始 Promise 的过期失败回调，由恢复 Promise 和后续卡顿检查决定结果。仍只允许一次卡顿恢复，仅在真实 ended 后回执完成。

#### 所有现有中断入口的检查结果

| 入口 | 检查结果与处理 |
| --- | --- |
| DIALOGUE_FAILED | 模型网络/空输出/截断、JSON/枚举/长度、资金/行动门槛、最低轮数重生成耗尽、保存时复核失败均可能触发。此次改公共纠错、资金表达、字段反馈及异步异常；持续非法输出仍须停止，不能伪造对话或账目。 |
| ANALYSIS_FAILED | EVENT、NARRATOR 生成与保存，材料、原文证据、结局一致性、等待事项均有校验。保留前次V27/V28修复，并补共同纠错、等待依据前置检查、阶段日志。等待事项缺失或非法状态迁移等保存拒绝现在进入剩余最终分析纠错额度；额度耗尽仍停止，不静默吞掉。 |
| TTS_FAILED | Qwen请求、音频下载/格式、合成时限、临时音频写入、缺失音频均可能触发。已有有限重试与剩余时间约束；本次补写入失败日志。未调用真实语音。 |
| MEDIA_FAILED | 前端开场动画失败、音频加载/播放错误、持续卡顿经FAILED回执触发。补初始播放与恢复的异步竞态；持续媒体错误仍终止，不能发送假COMPLETED。 |
| PERSISTENCE_FAILED | 数据库访问/保存失败必须停止，避免对话、流水、状态分裂。补异步骗子准备的数据访问异常归类。未进行实库故障注入。 |
| CONNECTION_LOST | 检查断流宽限、最近客户端活动与剩余播放时间的联合条件；单次SSE断流不直接中断。未修改规则，未做断网实测。 |
| TIME_LIMIT | 服务端定时器/扫描按剩余有效时间收敛；完整轮次与未完成轮次处理不同。保留规则，未延长时限或无限重试。 |
| USER_EXIT | 主动离开、退出登录或登录会话销毁触发；不是模型生成故障。 |
| SERVICE_RESTARTED | 服务重启后运行中会话失去执行上下文，按既有规则终止并清理临时音频。 |
| FUNDS_EXHAUSTED / CHARACTER_EXIT | 资金真实不足或角色退出的业务终止；不得改成假付款、假继续。 |

报告生成在演绎结束后独立处理，不是第63场第5轮 DIALOGUE_FAILED 的入口。本次未改报告流程或既有迁移文件。

#### 简单验证

- 后台19个定向测试通过：RefundPostingTest 9、AgentCorrectionTest 2、ScammerRetryTest 4、NarratorRetryTest 1、EventMaterialHandlingTest 1、AnalysisCommitRetryTest 2。包含真实共享校验器、伪模型纠错、承诺/截取否定句/重复入账拒绝、普通完成表达通过、等待依据前置检查、异常future收敛、保存纠错共用调用额度、事件版本冲突复用同一候选。
- 前端3个定向测试通过：卡顿恢复成功、持续卡顿失败、恢复后旧play拒绝不误报。TypeScript检查和生产构建通过。
- 新增测试的第一轮分别遇到提示词夹具变量不全及调用了错误的测试入口方法；已修正测试后仅复跑相关检查。
- 没有运行全量测试、真实DeepSeek/Qwen抽样、浏览器真实播放、断网/数据库故障注入或实库迁移验证。

#### 生效与边界

- 后台需要重启加载本次Java修改；启动迁移应用到V28后，新场次使用EVENT 5。前端需要加载更新代码（刷新页面，部署环境需更新构建产物）。本次未重启用户运行服务或改写第63场。
- 资金自然语言判断仍是保守的词法校验，并非完整语义理解；不能保证覆盖所有改写。此次用明确格式、真实失败输出纠错与保留安全检查降低重复失败风险，不声称已经消除所有中断。
- 第63场原始失败输出不可恢复；此次完成表达回归是复现代码缺陷的构造样例，不冒充该场实际输出。
- 按Ponytail原则只修改中断链路相关代码，未引入依赖、增加重试次数或改动业务数据。

### 支付能力与付款意愿混淆修复（2026-10-26）

#### 只读诊断

最新第 73 场（冒充亲友借款）：初始与剩余可用余额均 20000 元，普通预留 120000 元、应急预留 40000 元，累计付款 0；初始与当前信任分均 65，冻结接受/小额/大额门槛为 55/75/90，小额上限 2000 元。模板为 VICTIM 8、NARRATOR 7、SCAMMER 9、EVENT 6。

因此，尚未达到小额付款意愿门槛可以解释未付款，不能解释为真实缺钱。第 3 轮后持续使用拿不出钱的说法，解说也错误地把台词当成本人真实经济情况。诊断为只读查询，没有修改业务会话、资金或管理端参数。

#### 修复

- 受害者上下文分别写明真实余额、预留与合计，以及愿意新增付款的金额。移除“愿意且有能力”的混合标签，明确意愿为零不是余额为零。
- 余额足以支付请求时，不得用拿不出、没钱、账户冻结、家人管钱等虚构原因代替不愿转账。历史已说错时纠正，不为保持前文连续而持续虚构贫困。
- 对方降低金额后，按本轮金额和当前意愿重新判断；符合条件则执行，不能把拒绝大额机械延续到所有小额。
- 解说按系统资金与流水判断能力，不将受害者说没钱当成客观财务事实；保留观点与事实的区别。
- V32 追加 VICTIM 9（v10/victim.txt）、NARRATOR 8（v8/narrator.txt），旧迁移与模板不修改。继续不向骗子披露余额，不向双方披露信任分、分数门槛或系数。

#### 简单验证

TrustInfluenceTest 共 5 项通过：真实余额 20000 与意愿为零同时正确表达，小额门槛达到后意愿变化，角色资金隔离，新模板与迁移资源加载；原大额校验仍拒绝未达门槛的动作。git diff --check 通过。

使用 Ponytail 技能做最小修改，没有新增措辞拒绝规则导致额外模型重试。未调用真实模型/语音、未重启业务服务或执行业务数据库迁移。重启后端应用 V32 后新建演绎使用新模板；第 73 场历史不改写，管理端 55/75/90 门槛未调整。

### 第83场资金证据与结构纠错链（2026-10-26）

用户日志：第5轮SCAMMER前两次资金执行证据校验失败，最后一次字段集合不符合要求，默认三次机会耗尽，演绎中断。现有日志没有原始模型输出，无法确定前两次究竟缺数字、使用了承诺/历史措辞，还是某种合法表述被词法规则误拒；此次不声称已复现第83场原始台词。

#### 修改

- AgentOutputParser.exactFields 在原有严格字段校验基础上，反馈具体 missing fields 与 extra fields，不仅列出应有字段。只输出字段名，不把字段值写进错误日志。
- 资金证据不合规的反馈区分未匹配 amountYuan 的阿拉伯数字、复述历史动作、缺少当前非否定执行分句，保留原有资金语义校验。
- SCAMMER每次请求末尾追加六字段完整结构自检，明确null/空数组字段不能因纠错而省略，intent不能改为psychology，不能只输出修正字段。实际新出款先写action中的完成原文，再逐字引用到quote；承诺不能伪造成到账。
- 默认总调用次数不变，不删除或伪造资金动作，不放宽字段、金额、出款额度、重复入账或执行证据校验。不新增提示词迁移，因为本次是AgentRunner与Parser的运行时纠错规则。

#### 简单验证

共7项本地测试通过：ScammerRetryTest选取2项，其中新用例在相同三次预算内经历中文金额不符合引用格式、intent误写成psychology，再修正为完整合法出款，最终只记账一次；AgentCorrectionTest 3项验证四角色保留原输出供纠错、缺失/多余字段诊断与字段值隐私；RefundPostingTest选取2项确保合法完成表述可用，否定或承诺不能通过截取quote入账。git diff --check通过。

使用Ponytail技能保持最小修改。未调用真实模型、语音或业务数据库，未重启服务；这些测试证明纠错信息与接受/拒绝链路，不保证真实模型必定在三次内输出有效结果。重启后端后生效，无需新增数据库迁移；已中断第83场不会自动恢复或补造款项。

### 亲友借款主事件与独立风险指标（2026-10-26）

用户指出两处问题：冒充亲友借款剧情改成网贷催收，以及风险直接等于信任分。此次修订覆盖此前“风险直接等于当前信任”的实现。

#### 只读诊断

截图对应第 76 场，信任最终为 61。对话第 2 轮是与人争执后赔钱，第 14 轮改称网上借钱还不上，第 16 轮明确变成网贷扣押身份证并威胁骚扰家人。场景代码仍是 IMPERSONATION_LOAN，但主事件已经漂移，不能仅凭仍称呼父亲就合理化为同一件事。诊断只查询已保存记录，没有改写历史。

#### 主事件边界

- ScenarioGoalRules 的亲友借款推进方向明确沿用首次建立的主事件，不从合同或医疗等应急借款跳成网贷、催收、扣证件或赎金，不让受害者本人注册借贷平台。
- 骗子模板约束开局与追加事由，追加应围绕同一事件、同一主联系者，不为继续施压拼接其他场景。
- 受害者不机械复述新背景或替对方补造合理过渡；解说如实指出漂移，不把当前场景改写成网络借贷诈骗。
- V35 追加 SCAMMER 10（v11/scammer）、VICTIM 11（v12/victim）、NARRATOR 9（v9/narrator）。旧提示词与迁移不修改。

#### 独立风险

当前风险 = round(信任分 × 0.6 + 行为风险 × 0.4)。权重是本次程序规则，不新增管理参数。解说对本轮已知行为的辅助风险取原有 0/25/50/75/100；实际受骗时行为项取 100，明确停止配合时行为项优先取 0。原始行为、证据与资金仍严格校验，不由这个计算补造。

同等行为下，信任升高风险单调不减（整数舍入可在相邻点保持一致）；同等信任下，准备操作、实际受骗或止损影响风险。信任不是风险的别名，也不是必须相等的两列。示例：仍在观望（行为25）时，信任60→风险46、信任70→风险52；同样信任70，行为75→风险72、已受骗继续往来→82、明确止损→42。

保留0至100连续保存与指针、复盘曲线。付款门槛和连续态度控制不改；风险仍仅向观看者展示，不传给骗子或受害者。旧风险记录不回算、不改写。风险依据同时说明信任与行为，及时止损不抹除已付金额和损失。

#### 简单验证

共7项本地测试通过：TrustRiskTest 1项（正相关、行为独立影响、止损），EarlyGoalTest 2项（保存新风险及原结局路径），ScammerScenarioPromptTest 3项（各场景渲染和新主事件约束、V35资源），TrustInfluenceTest 选取1项（同区间60/70/71态度变化、付款权限不变）。OpenAPI和git diff --check通过。

此次没有前端实现改动，未重复前端构建；未进行真实模型/语音调用、业务库迁移或服务重启。剧情连贯性通过角色与解说提示词约束，尚未用真实模型确认遵循程度。按Ponytail技能做最小修改。

重启后端应用V35并新建演绎使用新模板；既有第76场不重写。

### 三场景中断检查（2026-11-01）

范围：刷单返利、虚假投资、冒充亲友借款；按当前trust-v3新场次检查生成、规则匹配、资金、事件、解说、保存、语音及连接链路。保留原有未提交修改。未运行真实模型整场验收，不能证明任意模型输出永不中断。

#### 已验证与本次处理

完整后端单元测试354项通过，0失败、0错误（不含MySQL集成测试）。新增三场景参数化回归：首次错误引用仍进入纠错；最后一次只剔除不匹配原文的事件；保留同轮有效事件，不制造引用、不为剔除事件计分。日志使用event omitted，不记录原始人物台词。

| 环节 | 中断条件 | 当前处理与剩余限制 |
|---|---|---|
| 对话结构 | JSON字段缺失、多余、类型错误、台词超长、重复输出 | 反馈被拒输出后重试；持续失败仍DIALOGUE_FAILED，未用固定台词冒充模型成功 |
| 场景规则 | 金额、收款对象、引用、历史请求标识错误 | 校验并纠错；口语金额已有回归。语义未匹配返回空仍可能不触发规则，不等于技术中断 |
| 付款 | 资金不足、超权限、同笔重复、将承诺写成执行 | 资金不足重生成不付款回应；其他错误纠错，持续非法仍中断，不能伪造账本 |
| 骗子出款 | 把受害者入金当返款；无流水声称到账 | 已修明确入金方向；无凭据出款仍禁止；持续不改仍中断 |
| 信任事件原文 | 错角色、错来源、改写或历史引用 | 本次修复：先纠错，最后剔除无依据条目保留有效条目，不再仅因这一错误终止新场次 |
| 事件结构与语义 | 非法枚举、JSON错误、材料摘要或事件档位不合法 | 仍重试并严格验证；最终失败仍ANALYSIS_FAILED。不能把所有错误统一清空当作成功 |
| 等待事项/解说 | 未实际发起核实却OPEN；无原文basis、虚构事实 | 已有针对性纠错；持续失败仍ANALYSIS_FAILED；未放宽核实事实 |
| 事务保存 | 状态变化、资金二次校验、数据库异常 | 轮次状态及事务校验、有限重试；无法保存仍PERSISTENCE_FAILED或对应生成失败 |
| 模型服务 | 超时、空输出、截断、请求失败、密钥缺失 | 有限重试；持续不可用仍中断 |
| 语音与播放 | TTS连续失败、无音频、客户端播放异常 | TTS有限重试；持续失败TTS_FAILED/MEDIA_FAILED |
| 生命周期 | 用户退出、长时间失联、服务重启、旧版本时限或退出 | USER_EXIT/CONNECTION_LOST/SERVICE_RESTARTED等仍为明确中断；当前新场次不因旧资金耗尽逻辑直接结束 |

#### 各场景特有问题

- 刷单返利：独立报酬REWARD、退本金REFUND分别验证；返款截图不能代替到账；重复出款保持拦截。
- 虚假投资：模拟收益不记真实到账；明确的受害者入金不认作骗子返款。155场第4、6轮规则匹配为空，第7轮才开始计数，第8轮仅第二次；此前规则“反复拒绝”条件被模型误作为首次匹配前提。新增V56改为从首次真实请求识别，程序仍按第三次执行。不是后台启用按钮失效，也不能认定启用后模型必然正确匹配。
- 冒充亲友：关系保持与冻结家庭事实一致；未发起核实不创建等待；第三方收款对象、中文金额、真实付款证据仍严格校验。

#### 信任与规则的本次修正

155场实际有模拟收益认可但仅输出了“暂不投入”的INDEPENDENT_DOUBT。生成指导现区分付款意愿与可信度：仅暂不投资/想继续观察不自动扣分；有新进展的接受解释与体验可识别正向支持，有效资料和专业说明仍可加分。真实矛盾和决定性反证保留。未改计分公式或通过关键词直接改分数。

V56只更新指定投资VICTIM规则的触发描述与执行指导，不改启停状态。重启应用迁移后需要新开场次；旧快照不会自动改变。

#### 验收边界与后续定位

本次没有执行运行数据库迁移、没有重启现有服务，也未使用真实DeepSeek和TTS跑三场景完整15轮。单元测试只证明已覆盖输入下的程序行为。真实模型仍须新场次验收：专业资料→模拟体验→实盘、同请求第三次实际行动、明确反证停止、资金账本一致。若仍中断，按stage和reason定位；event omitted表示证据被剔除，可能少计一次信任变化，不能视为模型完全正确。语义判定、持续JSON错误和外部服务故障仍是未消除的风险。

#### 161场请求引用中断修复

161场第5轮为亲友借款，台词沿用前轮转账安排，动作展示8000元押金。日志显示匹配器连续三次未给出合法requestQuote；未保存被拒原始JSON，不能认定具体改写内容。旧接口要求模型识别请求又逐字复制，提示中的历史信息继承容易与本轮引用要求混淆。

新生成接口改为requestSource=CONTENT或ACTION，程序绑定对应本轮原文生成内部requestQuote；不再让模型复制请求。既有保存结构不变，金额、收款对象、历史引用和资金权限仍由事务内校验。选择空动作、历史来源、旧requestQuote字段、重复JSON键等仍被拒绝，不自动补造请求或付款。脚本模型默认输出同步更新。新增回归覆盖台词/动作绑定、空动作、非法来源、旧引用字段及尾随对象，完整后端测试通过。重启后端后新生成调用生效，无新增数据库迁移，历史中断场次不会自动恢复。

#### 163 / 165场修复（2026-11-02）

163场：第5、7、8轮同属100元付款请求链，第9轮模型引用较早记录导致sameRequestRound校验三次失败。程序现对已识别的同一付款请求链选取最新保存记录，用其真实履约状态累计未执行次数；不使用旧轮回应冒充最新回应。金额、用途或已知收款对象改变仍重新计数；已付款链不再授权付款，未知历史ID仍拒绝。非付款语义接受仍保留原证据要求。

165场：数据库无REFUND/REWARD流水，但第4轮受害者称12元已到账；第5轮38元声明的原始被拒JSON未保存，不能认定其为累计金额或误判。双方生成上下文现在明确历史口头到账不能代替账本。最后一次生成仍声称到账、当前无资金动作且账本从未有任何返款/报酬时，程序以固定且可验证的事实纠正“还没有实际出款”，无动作、无出款声明、无新流水，并再次进行基本及资金校验；日志为scammer payout statement corrected。此处为165场最初恢复边界；169场发现部分出款仍会中断后，已扩展为按已保存报酬及本金返款累计值分别说明，本轮有资金动作仍不得使用该恢复路径。该恢复是纠正事实，不是兑现报酬，后续实际付款仍须真实fundActions。

完整后端单元测试356项通过；随后边界测试确认部分已付款不得被错误纠正为从未出款。未连接真实模型复测，未重启服务或变更运行账本。上述代码修复重启后生效，无新迁移。

#### 169场部分出款纠错（2026-11-02）

实际账本仅第4轮REWARD 12元，受害者没有88元付款，亦无126元退款或报酬；第6、7轮126元是尚未兑现的口头安排，不能按88+38自动入账。第10轮原始被拒输出未保存，日志能确认其被识别为126元完成出款声明。

最后一次纠错仍产生无凭据到账声明且fundActions为空时，不再因已有历史12元而直接中断；改为“账本记录：累计报酬12元、本金返款0元；本轮没有新增出款”，清除对应动作及本轮出款声明，不改变已有资金与角色声调，仍经过内容及资金验证。没有历史出款时保留“尚未实际出款”的准确说明。带本轮资金动作时不做此恢复，不新增、删除或补齐流水。

完整后端359项单元测试通过；覆盖部分12元后错误声称126元、零出款纠正及本轮有出款动作时继续严格拒绝。尚未真实模型复测，重启后端生效，无新增迁移。

### 演绎中断与场景调整

#### 本次修复
- 请求金额支持“补交三千五”等常见口语，保留金额原文、收款对象及资金边界校验。
- 付款完成校验失败时提供可执行的纠错说明：实际动作单独成句，意愿与条件另句；不将未执行记成付款。
- 匹配受害者规则后，小额门槛满足且信息与普通资金齐备，复用现有required付款约束，不再仅依赖提示词。未启用/未匹配受害者规则仍沿用原流程。
- 信任事件按受害者认知判定，索要账号不等于怀疑；普通冲突须结合本人反应，决定性反证继续保留。
- V54添加两条可编辑骗子规则：虚假投资先专业资料、再模拟收益、再实盘；亲友借款保持多样关系、避免默认以同住配偶出事为理由。

#### 生效检查
1. 重启后端应用V54，在管理端核对两条规则已启用；无管理员时迁移不创建规则，可按迁移正文手动添加。
2. 三场景分别启用对应VICTIM规则；请求从第一次出现就匹配并保存，无需先陷入僵持。
3. V54同步将亲友借款画像的接触背景与初始信任描述改为开放亲友关系，去除固定儿子/同学/朋友身份。年龄、家庭事实和真实经历保留，场内称谓保持一致。
4. 检查并停用互相冲突的旧规则（例如模拟盘必须收费续期）；不自动删除管理员规则。
5. 新开演绎，旧场次快照保持不变。验收专业资料→模拟体验→明确实盘请求，门槛允许后的账本付款、同笔不重复、反证停止仍有效。

#### 验证边界
程序回归可以验证金额和执行约束；模型语义遵循仍需新场次抽样，不能承诺任意输出永不中断。图一缺少被拒原始JSON，现仅修复纠错指引，未放松完成付款证据。未直接修改运行数据库或旧场次；画像调整随V54迁移在重启后生效。
