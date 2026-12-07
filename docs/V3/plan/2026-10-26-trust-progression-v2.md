# Trust Progression V2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让有效对话推动连续信任和真实资金行为，在20轮内支持未付款识破、小额后止损、追加达到大额目标三条自然路径。

**Architecture:** 复用现有事件判定、计分、资金账本、人物快照、提示词版本和轮末结局链路。新增 trust-v2 规则标记及必要的事件进展标识，不建立第二套模拟引擎；资金执行与目标判定仍由程序校验。

**Tech Stack:** Java 21 / Spring Boot / JPA / MySQL / Flyway；Vue 3 / TypeScript；JUnit / Vitest。

**Spec:** 本文“已确认需求”来自本聊天的用户确认；现有 PRD 中冲突的旧要求以该确认覆盖。

本轮仅产出实施计划，尚未修改业务代码。上述模板中的执行技能不是产品依赖；执行时遵守用户选定方式及实际可用工具，不为套用技能增加架构、依赖或强制审批。

## 已确认需求

- 默认门槛：进一步了解40、小额70、大额85；管理员仍可修改。
- 有效推进路径中，易受影响组合第6—8轮达到门槛并完成首次小额付款；谨慎组合第10—12轮达到并完成付款。没有固定等待轮数、自动加分或必付承诺。
- 正常剧情尽量18轮内完整结束，较长博弈落在16—18轮；允许更早形成结局，20轮兜底。保留结果未定，不为凑结局编造漏洞、停止或转账。
- 未付款且有确切反证并停止：识破。小额付款后明确停止追加：止损，不要求先识破。先小额、再实际追加使未收回本金超过人物小额上限：达到大额目标。
- 未收回本金 = 累计付款 - 累计本金退款；不等于现有扣除了奖励的 actualLossYuan。报酬不冒充本金退款。
- 易受影响人物更容易延伸前次顺利体验；谨慎人物重新关注新增金额、费用和条件。对新增顾虑的有效回答才继续计分，人物不预绑定结局。
- 同一区间内分数升降影响主动追问、解释接受度和独立核验意愿；付款权限保持确定性门槛。确切反证优先，主观相信不写成客观核实。
- 合理回答/专业解释+3，缓解明确质疑/相关新材料+4，实际兑现+5，回避且加重疑虑-1，新矛盾-5，决定性反证-10，重复0。同一进展不按多个正向类别重复计分。
- 易受影响组合正/负系数1.2/1.0；谨慎组合1.0/1.2；继续 HALF_UP、分数限0—100。

| 人物 | 刷单返利初始分 | 虚假投资初始分 | 亲友借款初始分 | 易受影响场景 |
|---|---:|---:|---:|---|
| 林晓 | 50 | 40 | 45 | 刷单返利 |
| 赵诚 | 40 | 50 | 45 | 虚假投资 |
| 周国良 | 45 | 40 | 50 | 亲友借款 |

## Global Constraints

- 不覆盖已有工作区修改，不重写已执行迁移，不回填历史分数、资金、报告或结局。
- 新规则按会话运行快照冻结；旧场次继续旧规则和旧模板，不仅仅冻结数字阈值。
- 新默认值仅更新仍匹配旧种子值的配置；管理员自定义内容保留。不可因人物同名覆盖用户新建资料。
- 不向骗子暴露受害者余额、内部信任分、系数或未公开疑虑；后台事件判定器可以读取必要规则及历史。
- 不新增依赖、不建立通用规则编辑器、不自动给每轮奖励、不为完成率预设结局。
- 时间兜底调整保留既有计时校准、暂停补偿、模型调用超时和中断恢复语义。

## Review Focus

- 同一主题的真正进展与改写重复难以区分：任务1覆盖重放、跨类型重复、同主题新增事实；真实模型验收单独观察语义判定。
- 付款预检与正式入账可能得到不同目标：任务3使用同一计算，覆盖候选动作、账本事实和先后次序。
- 报酬、本金退款以及累计拆单容易混算：任务3覆盖等于/超过小额上限、全退后再投和重复同笔付款。
- 改门槛或升级时旧场次可能悄然换规则：任务0及任务4覆盖冻结版本、保留自定义和迁移升级。
- 超限或拒绝可能被误写成识破/目标完成：任务3及任务5覆盖反证缺失、已付款超限和明确止损。

## Task 0: 冻结新规则与配置，保留旧场次

**Files:**
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/SimulationTransitions.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/snapshot/ConfigurationSnapshots.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentModels.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/engine/SimulationOrchestrator.java`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/SnapshotRulesTest.java`

**Interfaces:** 新增 `ConfigurationSnapshots.trustV2(SimulationSession): boolean`，只读取 `runtime_snapshot.trust_config.trust_ruleset_version == "trust-v2"`；缺字段是旧规则。AgentScene 增加 `boolean trustV2`，旧构造入口默认false；现有 trustV1 表示信任机制已启用，v2不绕过其安全校验。

- [ ] 在 SnapshotRulesTest 增加旧快照无版本仍走旧规则、新快照保存trust-v2且管理员后续改门槛不影响当前会话的断言。
- [ ] 在backend运行 `./mvnw.cmd -Dtest=SnapshotRulesTest test`，先确认新断言失败。
- [ ] 新会话冻结规则版本、门槛、系数、小额金额上限及最终选定的时间预算；加载AgentScene时从快照传递版本。
- [ ] 重跑上述测试。检查不使用当前政策表重新解释旧会话。

## Task 1: 细化事件并修复计分去重

**Files:**
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/rules/TrustEventType.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/TrustEventService.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/domain/SimulationTrustEvent.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentModels.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentOutputParser.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentOutputValidator.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/WaitingItemService.java`
- Create: `backend/src/main/resources/db/migration/V38__trust_v2_events.sql`
- Create: `backend/src/main/resources/prompts/v15/event.txt`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/TrustEventRulesTest.java`, `TrustRulesTest.java`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/engine/EventMaterialHandlingTest.java`

**Interfaces:** 保留 NEW_EFFECTIVE_EXPLANATION(3)及旧枚举；新增 DOUBT_RESOLVED(4)、PROFESSIONAL_EXPLANATION(3)、RELEVANT_MATERIAL(4)、EVASIVE_RESPONSE(-1)。`TrustEventCandidate` 增加 `String progressKey`，v2必填，旧输出兼容默认subjectKey。`subjectKey`仍表示材料/问题事项，`progressKey`表示该事项的具体新增事实，不使用轮号或随机序号。

- [ ] 添加测试：新有效解释3×1.2四舍五入为4；缓解质疑4×1.2为5；重复重试不加分；同主题的新进展可计分；同一进展从回答换成专业类别不再加分；负面矛盾不会被正向解释吞掉。
- [ ] 运行 `./mvnw.cmd -Dtest=TrustRulesTest,TrustEventRulesTest,EventMaterialHandlingTest test`，确认新增断言失败。
- [ ] V38扩充事件类型约束，增加progress_key；旧记录填充旧subject_key，唯一键扩为session/type/subject/progress。旧场次服务仍按原type+subject去重，v2按新增进展校验。执行前确认V38号未被其他改动占用。
- [ ] v2原文证据、事项与进展键统一校验：历史重复证据不重复计分；同一subject/progress的正向候选取主要事件（基础分最高，平分按原顺序），不叠加；不得简单删除原去重。
- [ ] 新事件提示词加入三场景具体例子、已提疑问、已计进展及来源边界。只有后台判定器读取这些内容，数值仍由程序计算。
- [ ] WaitingItemService接受新解释类事件更新已有INFORMATION事项；材料齐全、真实性、独立核验继续区分。不能把progressKey拿来创建一批重复等待事项。
- [ ] 同一解释后的“我懂了”、付款动作不再额外制造INDEPENDENT_SUPPORT；保留真正独立态度事件的兼容处理。资金兑现仍只由账本确认。
- [ ] 重跑测试，并更新受新事件集合影响的解析/纠错用例及必要scripted夹具。

## Task 2: 让分数变化影响实际行为与追加判断

**Files:**
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentContextAssembler.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentRunner.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/engine/SimulationOrchestrator.java`
- Create: `backend/src/main/resources/prompts/v15/victim.txt`, `v15/scammer.txt`, `v15/narrator.txt`
- Test: `backend/src/test/java/com/aiscam/antiscam/agent/TrustInfluenceTest.java`
- Test: `backend/src/test/java/com/aiscam/antiscam/agent/ScammerScenarioPromptTest.java`

**Interfaces:** 在AgentContextAssembler中增加生成侧 `victimCaution(int score, int previousScore, ActionGate.TrustGate gate): String`；沿用既有victim/scammer/event组装入口传递所需上下文。previousScore取本轮计分前的已保存值，无事件时等于当前值，不增加第二套信任状态。

- [ ] 添加测试：45→55态度/核验指导变化且付款预算仍0；55→45反向恢复谨慎；69不能付、70可小额、84不能大额、85可大额；数字控制不进入角色台词事实。
- [ ] 运行 `./mvnw.cmd -Dtest=TrustInfluenceTest,ScammerScenarioPromptTest test` 确认新断言失败。
- [ ] 根据当前分、相邻门槛的相对位置及升降生成具体指导，保留连续强度，不再只给两个抽象小数或固定付款档位台词。用45/55作验收锚点而非新增硬档位。
- [ ] v2将画像中的一般核验习惯作为偏好而非绝对前置条件；确切反证和资金事实仍不可覆盖。小额后根据画像与新增请求风险重新回应，不按姓名或年龄写死结局。
- [ ] 从已有对话/流水判断尚未付款、已小额、追加博弈、已停止等阶段，不额外存储易失真的剧情状态表。骗子仅收到可观察阶段、公开回应和剩余轮数，不获知内部余额/分数/系数。
- [ ] 6—8、10—12仅为校准窗口；提示词减少复读、回应当前疑问、保留场景语境，不命令角色到某轮付款。已明确停止立即进入结局，不强迫再沟通2—3轮。
- [ ] 重跑测试；同时保留既有材料来源、称呼、借款主事件和付款意愿/能力分离的边界测试。

## Task 3: 统一大额目标与三条结局，避免首次小额提前结束

**Files:**
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/rules/ScenarioGoalRules.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/rules/OutcomeRules.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentRunner.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/agent/AgentOutputValidator.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/SimulationTransitions.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/SimulationStateAssembler.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/report/service/ReportContextAssembler.java`
- Modify: `frontend/src/components/simulation/TerminalNotice.vue`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/OutcomeRulesTest.java`, `engine/EarlyGoalTest.java`
- Test: `frontend/src/__tests__/simulation.spec.ts`, `report.spec.ts`

**Interfaces:** 新增 `ScenarioGoalRules.goalAchieved(FundsContext before, List<FundPosting> candidatePostings): boolean` 用于v2。正式判断传空candidatePostings并检查账本，候选判断使用FundRules.apply产生的已验证postings；共享按顺序累计的判定逻辑。旧重载仅供旧规则。调用方继续对已成立的prior.goalAchieved保持不可回退。

- [ ] 测试三个场景首笔小额均不达成目标；后续付款使未收回本金从上限变为上限+1时达成；仅意向/达85分不达成；返款后再投、报酬到账、拆单、候选与正式结果一致。
- [ ] 运行 `./mvnw.cmd -Dtest=OutcomeRulesTest,EarlyGoalTest test` 确认新断言失败。
- [ ] 按账本顺序识别先小额、后追加超上限；不得用投资必须交额外费用、刷单固定1000元、亲友首笔付款等旧目标覆盖v2。明确首次请求仍以小额为剧情推进方向，达85不能凭空执行大额。
- [ ] 在预检/正式分析/提示词目标描述/程序校验统一接入新目标与小额金额上限。复用实际资金校验，不让解说模型自行裁定目标。
- [ ] 未付款识破必须有反证与停止证据；已付款停止不要求反证；暂时犹豫不是停止。无反证的单纯拒绝不能显示成“已识破”，可复用NOT_DEFRAUDED表示未受骗结束，不能伪造第一条路径。
- [ ] 优先复用现有goalAchieved、stoppedAfterFraud、actualFraudOccurred、limitReason区分展示与报告，不为三条路径新建重复状态字段。超限保留真实付款/损失，明确说明剧情结果未定，不显示成目标完成。
- [ ] 检查新旧OutcomeCode允许范围、历史装配和报告资格分支；仅调整受新v2结果影响的分支。重跑后端上述测试及前端simulation/report测试。

## Task 4: 新默认参数、提示词版本及配置可理解性

**Files:**
- Create: `backend/src/main/resources/db/migration/V39__trust_v2_defaults.sql`
- Create: `backend/src/main/java/db/migration/V40__seed_trust_v2_prompts.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/admin/web/dto/TrustPolicyViews.java`
- Modify: `frontend/src/views/AdminTrustPolicyView.vue`
- Modify: `frontend/src/api/types.ts`, `openapi.yaml`
- Test: `backend/src/test/java/com/aiscam/antiscam/admin/TrustPolicyApiTest.java`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/V13MigrationUpgradeIT.java`
- Test: `frontend/src/__tests__/admin.spec.ts`

**Interfaces:** TrustPolicy响应保持原阈值及version字段，rulesetVersion允许trust-v1/trust-v2；利用现有admin人物接口读取当前人物初始分/系数，不新建配置中心。界面估算：`ceil(max(0, small - initial) / HALF_UP(3 * positiveFactor))`；单次增量为0时显示无法靠此类事件推进，不除零。

- [ ] 添加迁移测试：旧默认60/80/90变40/70/85；九组匹配旧种子值的初始分/系数变为本文值；已修改配置、新增同名人物、历史快照保留。无法可靠识别种子或修改来源时保留并报告，不按名字批量覆盖。
- [ ] 测试配置提示：初始分已达小额、估算超过剩余预算、正向增量四舍五入为0；估算明确是有效事件次数，不宣称保证第几轮付款。
- [ ] V39保守更新默认值并正确递增row_version；V40追加新模板版本，按各PromptType当前最大版本分配，旧迁移文件和已引用模板不改。
- [ ] 补充三个场景的画像核验偏好/新增风险反应，仅更新可确认的旧默认文本；保留管理员自由编辑内容。行为规则在v2生成侧确定优先级，不能依赖盲目重写画像。
- [ ] 配置页面用现有组件显示当前/待保存门槛对各组合的估算和警告，允许保存合法自定义；不静默重设初始分。同步rulesetVersion类型、OpenAPI和必要校验脚本。
- [ ] 运行 `./mvnw.cmd -Dtest=TrustPolicyApiTest test`；隔离MySQL环境运行 `./mvnw.cmd -Dit.test=V13MigrationUpgradeIT verify`；frontend运行 `npm test -- src/__tests__/admin.spec.ts` 与 `npm run validate:api`。

## Task 5: 剧情预算、回归与真实演绎校准

**Files:**
- Modify: `backend/src/main/java/com/aiscam/antiscam/config/SimulationProperties.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/domain/SimulationSession.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/service/SimulationTransitions.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/timing/TimingCalibrator.java`
- Modify: `backend/src/main/java/com/aiscam/antiscam/simulation/rules/OutcomeRules.java`
- Modify: `tools/smoke-simulation.mjs`
- Modify: `backend/src/main/resources/simulation/scripted/` 下受新版本影响的夹具
- Modify: `docs/V3/05-运维与验收补充.md`、现有PRD/接口/数据库/架构文档中直接冲突的段落
- Create: `docs/2026-10-26-trust-v2-calibration.md`
- Test: `backend/src/test/java/com/aiscam/antiscam/simulation/SimulationRulesTest.java`, `OutcomeRulesTest.java`

**Interfaces:** 新增 `SimulationProperties.maxActiveDurationMs`，用于新v2会话并冻结到pacing_config；已有会话仍使用保存的deadline。首轮工程试跑暂用1_800_000ms作为兜底值，此数值不是用户已确认需求，必须由端到端耗时结果校准后在交付中说明。所有时间消费者读同一预算，不在角色提示词内各写一个期限。

- [ ] 添加测试：第18轮有结局可以结束，无结局不伪造；第20轮完整结束后停止；已付小额超限不变成大额达标；新场次不会被旧600秒常量提前截断，旧deadline及暂停补偿不变。
- [ ] 搜索并处理实际与总时长关联的600_000/600000和用户文案；保留无关媒体毫秒值及单次调用超时。smoke脚本不要把新deadline改回旧600秒。
- [ ] 跑定向测试后跑一次完整回归：backend `./mvnw.cmd test`，frontend `npm test`、`npm run build`、`npm run validate:api`；迁移用隔离库，不改用户业务数据。
- [ ] 用scripted路径覆盖三结局、未付款无反证拒绝、超限兜底、重复进展与追加资金边界；记录预检和正式入账是否一致。
- [ ] 真实模型先覆盖九组组合，每组至少一次；针对窗口外、复读、无依据加分、材料误当核实等异常复跑。初轮九场只能发现问题，不能证明成功概率；不可挑选有利样本掩盖失败。
- [ ] 校准记录保存人物/场景、实际配置快照、逐轮事件与前后分、首次达70轮、首次实际小额轮、后续付款、结局轮、结束原因、总时长。优先使用现有记录/日志，不新增监控平台。
- [ ] 对有持续有效进展的路径检查易受影响6—8轮、谨慎10—12轮；记录不匹配原因。无效解释导致不付款不是窗口失败，需同时检查是否自然形成拒绝/识破或如实兜底。
- [ ] 只根据观察调整相关事件判定、人物表达或参数；不得按轮号偷偷加分。核对管理员改门槛后仍围绕当前问题推进、小额后保留追加博弈。
- [ ] 更新校准结论和直接相关文档。完成 `git diff --check` 并按文件检查没有覆盖其他工作；提交只在用户要求时进行，不打包提交工作区其他修改。

## 交付判定

规则测试/迁移/契约/资金和旧版本回归通过，真实模型观察单独报告。没有真实模型凭据或服务时可以完成代码与确定性验证，但必须明确“真实节奏尚未验收”，不能把提示词字符串测试当成自然演绎成功。

## Self-review

- 已将计分、连续行为、九组参数、三结局、去重、管理员调整、旧数据保护、18/20轮和时间约束分别映射到任务。
- 新进展与等待事项分开，新增版本与模板一起冻结；没有新增概率作弊或压力分数系统。
- 资金目标不使用actualLossYuan替代未收回本金，候选和正式计算共享规则。
- 技术边界尚需实际模型验收；30分钟兜底是待测工程起点，不是已验证的最优时长。


## 后续维护与验证记录

各条记录描述当时生效的版本。V3.5 新场次的结算与兼容规则以 V3 PRD 为准。

### 连续信任、自然态度与风险（2026-10-26）

用户明确区分：付款权限可以有硬门槛，谨慎程度不能在同一付款区间保持不变。60 与 70 即使均未达到 75 的小额付款门槛，70 也应更少主动盘问、更愿意接受解释。此要求覆盖旧的按付款档位生成固定态度和固定风险档的设计。

#### 行为

AgentContextAssembler 将付款决定与表达控制分开。后台根据每一点信任值生成连续表达强度：主动追问强度为 (1-trust/100)^2，接纳解释倾向为其互补值。60 对应 0.1600/0.8400，70 对应 0.0900/0.9100，71 继续变化。

角色生成器收到的是表达控制要求，没有实际信任分、付款分数阈值或信任加减系数；模板明确这些不是人物所知事实，台词及 psychology 不得报数或复述控制要求。追问弱时减少主动索要照片、单据、回拨和重复确认，已解释部分自然接受，优先关切与帮助。明确反证仍如实处理。

付款预算和 ActionGate/FundRules 继续使用冻结门槛；表达放松不会自动增加付款资格，也不会让拒绝付款变成声称没钱或全面怀疑。

#### 风险

正式保存的新 trust-v1 风险为当前信任分（0 至 100 整数），不再按接受/小额/大额门槛跳成 0/25/50/75。已经受骗也不永久锁在 100，当前继续受骗风险可以随信任变化；actualFraudOccurred、goalAchieved、付款流水及历史损失照常保留，不能因降分而撤销。

新风险值来自程序，不由解说模型的辅助五档判断覆盖。旧记录不回填、不重算。前端 RiskNodeBar 显示数值和连续指针，五个节点仅作刻度；颜色与既有 CSS 使用最近的刻度色，复盘折线按保存的真实数值绘制。

V33 仅把 ck_round_risk_score 放宽为 0 至 100；V34 追加 VICTIM 版本 10（v11/victim.txt）。旧迁移与模板不修改。API RiskScore 范围同步为 0 至 100，原有五档记录仍可读取。

#### 简单验证

- TrustInfluenceTest 6 项通过：同区间 60/70/71 的表达控制不同、付款预算仍为零、原门槛和资金规则保留、模板与信任参数隔离。
- TrustRiskTest 1 项：0 至 100 每一点均对应自身风险值。
- EarlyGoalTest 2 项：程序保存连续风险，原早期付款、追加、止损和结局路径仍可运行。
- 前端风险显示测试 1 项：60/70 数值与指针不同，原刻度颜色可用。
- 前端类型检查与生产构建、OpenAPI 校验、git diff --check 通过。

未调用真实模型、语音，未运行数据库迁移集成测试，未重启业务服务。生成模型是否在自然对话中充分遵循连续表达强度仍需观察；测试验证的是控制输入、保存规则和显示。按 Ponytail 技能控制修改范围。

重启后端应用 V33/V34、刷新前端并新建演绎使用新模板。付款门槛仍由管理员设置，旧会话模板与已保存风险不改写。

### 对话、追加剧情与信任风险联动（2026-10-26）

用户最新要求：受害者直接自然回应、称呼辈分一致；小额转账后有继续可能时争取大额；明确止损或识破后停止时结束；复盘逐轮显示信任分；信任分与风险和行为关联。

#### 对话

V31 新增 VICTIM 版本 8（v9/victim.txt）和 SCAMMER 版本 9（v10/scammer.txt）。受害者不以逐句复述作为开头，明确“爸”等是对方称呼自己，不能反向套用。骗子根据已收款及对方公开反应，在合理新事由下争取大额，不推测余额、预留或信任分，不反复索要同笔款项。

#### 继续与结束

- 保留原始 actualFraudOccurred、goalAchieved 和候选结局。目标达成代表已经受骗，不总是立即结束。
- trust-v1 已达目标但尚只有小额付款、仍有资金且没有明确停止时，实际结束判定暂缓，允许继续争取大额。大额口径沿用行动门槛：单笔或累计未返本金超出本场小额上限，或已实际动用应急预留。报酬不抵扣本金。
- 大额付款后可正常结束；小额后明确拒绝追加、止损或识破并停止时也正常结束，不等到资金耗尽。
- 已付款后的明确停止也适用前几轮例外，预检、保存、正式结束一致处理。仍要求真实行为和逐字证据，不把普通疑问判为停止。
- 资金耗尽、时间与轮数上限及角色离开沿用已有处理。旧会话无 EVENT 时保留旧规则。

#### 风险与分数

正式保存本轮解说前，先记录态度事件，再按最终信任分与冻结的接受、小额、大额门槛确定风险：未接受 0、接受但未愿付款 25、小额意愿 50、大额意愿 75；已经实际受骗为 100。保持五档展示，档内小幅增长不改变颜色。风险依据由程序同步生成，不再被模型随意给低分。画像继续主要影响语气和简短顾虑，付款意愿沿用信任驱动的决定。

RiskPoint 增加 nullable trustChange，复用逐轮事件得到的 before/after/delta。复盘页新增逐轮信任分，历史详情每轮解说也显示同样数据。未记录的旧会话明确提示未记录，历史不使用最终分数回填。角色仍不接收信任分、分数阈值或系数。

#### 简单验证

- EarlyGoalTest 2 项：早期真实付款通过预检；小额后继续、大额后结束、明确止损结束、超时仍结束；新称呼模板及 V31 资源可加载。
- TrustRiskTest 1 项：随信任分单调不减，同一行动门槛驱动风险；实际受骗保持最高档。
- TrustDisplayTest 1 项：逐轮净变化、未来轮次隔离、旧记录空值。
- ReportEligibilityTest 3 项：复盘风险序列携带真实逐轮信任分，原有报告范围不变。
- 前端新增复盘展示测试 1 项；前端类型检查与生产构建、OpenAPI 校验、git diff --check 通过。

未调用真实模型/语音、未执行业务库迁移或重启服务、未做浏览器人工演绎。称呼与自然表达使用提示词约束，未增加因措辞而频繁拒绝输出的校验。使用 writing-plans 与 Ponytail 技能规划并控制改动范围。

重启后端应用 V31 并新建演绎，使用新模板与冻结策略。旧演绎不重写对话、资金或风险；已有信任事件的历史复盘可直接展示分数。

### 第84场信任80分仍未付款（2026-10-26）

#### 只读核对

第84场刷单返利：冻结接受/小额/大额门槛为30/60/70，小额限额100元，初始余额3000元，结束余额3136元，累计付款0元。第16轮收到68元、第17轮收到60元报酬后，信任升至80；第20轮普通疑虑使分数变79。余额及门槛均不阻止120元付款，不能再归因于未达到付款门槛。

第17至19轮骗子仍承诺自己承担垫付，没有明确要求受害者出钱，不应凭高分自行付款。第20轮才改成要求受害者先支付120元保证金，与前轮“垫付我全出”直接冲突；受害者又追问未补35元差额，最终拒绝。画像本身允许“疑问未完全解决时也可能尝试”，没有禁止付款。

#### 修订

按用户此前“信任主导行动、画像顾虑可随口表达”的要求，区分普通费用争议与确切身份反证。达到对应付款条件、有明确新请求且金额允许时，未补差额、费用改变或先前垫付承诺只作为可表达的普通顾虑，不能自动覆盖本轮已形成的付款决定。独立渠道明确否认、本人事实冲突等反证，以及明确停止、资金不足或超额仍保留。不通过程序补造付款。

骗子的免费体验承诺限定在当次明确任务范围；不能持续许诺以后所有任务也不用出钱，再对同一任务临时改口收保证金。已付报酬且对方愿意继续时，可清楚说明新安排的用途、金额、收款对象，推动实际出资，不一直替对方垫付直到轮数耗尽。

V37追加SCAMMER 12（v13/scammer）、VICTIM 13（v14/victim），旧模板、历史和门槛不改。

#### 简单验证

针对信任80、门槛30/60/70、余额3136、未补35元争议和新120元请求，使用真实AgentRunner与本地固定输出，付款校验通过，累计付款120元、余额3016元；低于大额门槛时同一120元请求仍被拒绝。确认60/70同区间态度控制仍不同。两项检查分次通过，V37资源及git diff --check通过。

测试验证输入优先级和真实资金校验，不证明模型必然选择付款。没有真实模型/语音调用、业务库迁移或服务重启；按Ponytail技能控制改动范围。重启后端应用V37，新建演绎使用新模板，第84场已保存对话不改写。

### 每轮信任分展示（2026-10-26）

按用户最新要求，观看页解说增加信任分开始值、结束值及净变化，例如“65 → 70，本轮 +5 分”。此项覆盖旧规格中禁止向用户接口披露信任分的限制；阈值、系数和事件明细仍不公开，骗子、受害者的模型输入保持隔离。

#### 实现

- `Analysis.trustChange` 包含 `before`、`after`、`delta`，HTTP 状态、analysis.saved SSE 及共用 Analysis 的历史接口口径一致。
- 从初始信任分与已保存事件按轮次计算，不读取会话最新分数代替历史分数。包含本轮事件判定与最终态度判定；净变化使用裁剪后的实际分差。
- 无事件轮次继承上一轮分数，变化为 0；没有初始信任分的旧会话返回 null；未完成解说时不提前显示本轮分数。
- 页面在原解说区域展示，风险档位仍独立显示，并标明“仅供观看，角色不可见”。未记录信任分时明确提示，不补造数据。
- 不修改任何模型提示词，不增加模型调用、依赖、数据表或迁移。后端重启、前端刷新后生效。

#### 简单验证

- TrustDisplayTest：1 项通过，覆盖多事件净变化、减分、无事件继承、未来轮次隔离、旧记录与未保存解说。
- TrustInfluenceTest 与 V13PromptBoundaryTest：5 项通过，确认角色提示词隔离。
- 前端新增展示用例：1 项通过，覆盖正数、负数、零及未记录状态。
- 前端类型检查与生产构建、OpenAPI 校验、git diff --check 通过。

未启动或重启业务服务，未进行真实模型、语音调用和浏览器人工演绎检查。使用 Ponytail 技能保持改动范围最小。

### 信任分主导受害者行动（2026-10-26）

#### 最新行为要求与原因

用户明确要求：信任分几乎决定行动，画像只轻微影响表达，普通谨慎不应在达标后形成反复核对。旧实现只有“可以考虑”，并紧接“不是必须付款、结合个人边界决定”，使一般谨慎仍可持续覆盖当前意愿。此要求覆盖此前“仅提供弱倾向”的设计。

#### 改动

- 继续使用会话冻结的接受、小额、大额门槛。程序转成自然语言行动决定，角色不知道具体分数、分数阈值、系数。
- 小额和大额分别明确：存在明确金额、用途、收款对象的新请求且金额允许时，本轮执行。谨慎、记账、关心亲属主要表现为简短提问或叮嘱，不以回复、照片、证件尾号、第三人接话为付款前提。
- 资金上下文给出当前愿意且有能力新增支付的上限：小额阶段取未收回本金剩余限额与余额加普通预留的较小值；大额阶段允许余额及两类剩余预留。未达小额阶段为零。保留原 ActionGate/FundRules 的余额、累计限额、预留和执行证据校验。
- 缺少执行必要信息时只问缺项；不存在新请求、同笔已经支付、金额不允许或已确认反证时，不虚构付款或拆单绕过。
- 收到材料不等于客观核实，但尚未独立核实也不再是统一阻断条件。可以主观相信并付款，不能谎称完成核实。
- 前几轮不再因节奏提示推迟已符合条件的付款。
- V30 新增 VICTIM 版本 7（资源 v8/victim.txt），旧迁移和模板不修改。重启后自动迁移，需新建演绎使用新模板及最新管理端配置；旧会话仍固定旧模板/门槛。

#### 简单验证

TrustInfluenceTest（4）、FundRulesV3Test（3）、V13PromptBoundaryTest（2）共 9 项通过；包含谨慎父亲画像、明确借款 12000 元、分数等于大额门槛时合法执行，以及低一分时该大额动作被拒绝。验证了金额上限、预留边界与角色信息隔离。git diff --check 通过。

测试使用本地固定模型响应，证明上下文与校验链路，不代表真实模型已必然服从。未调用真实模型或语音、未运行数据库迁移集成测试、未重启业务服务。本次使用 Ponytail 技能控制修改范围，无额外重试或自动伪造资金入账逻辑。

### 信任分对受害者生成的影响：第64场核查与修复

#### 结论和实际证据

管理员配置确实保存成功，新场次也确实读取了它。缺失的是从后台信任状态到受害者自然心理倾向的连接：旧实现只在FundRules/ActionGate中限制资金动作，没有在受害者生成输入中使用分数和阈值；accept阈值仅冻结保存，未参与生成。

只读业务库核查：当前全局阈值50/60/75，版本1；第61场仍冻结60/80/90，第62、63、64场已冻结50/60/75。第64场为周国良/冒充亲友借款，20轮结束，初始分65、最后100，付款0，结果LIMIT_REACHED。第3轮信任达到75，第6轮达到100，但受害者仍连续索要凭据或核实。这不能证明每一次拒绝都不合理，但确认了调低门槛没有直接改变生成输入的实现问题。

同时发现第64场将“凭证稍后补”“财务下班了”等延期解释标为NEW_EFFECTIVE_EXPLANATION，分数虚高；第18轮从公司事项改口个人急用也被算作正向解释。计分公式本身正常，事件语义判定需要约束。

证据在backend/target/trust-simulation-review.json，查询仅SELECT及回滚，无业务数据修改。没有恢复或重新生成旧场次。

#### 修改

- AgentContextAssembler.victimFunds：仅对funds-v3，根据当前分数和会话冻结的accept/small/large阈值，生成自然倾向：暂不投入、愿意进一步了解、愿意考虑小额行动、愿意考虑更多投入。小额阶段如果累计未退回本金已触及人物边界，提示暂不继续增加投入；报酬不抵消该本金。
- 不把分数、阈值、系数或阶段标签传给受害者；只传自然语言倾向。骗子、普通接口、SSE和报告不增加内部字段。旧资金规则不增加此提示。
- 倾向不是付款命令，也不证明身份真实。人物明确边界、实际用途、经济条件、具体矛盾和确切反证仍参与决定。最终资金动作继续通过既有金额、余额、预留顺序和信任门槛校验。
- 编排仍在本轮EVENT计分提交后获取最新FundsContext生成受害者，因此本轮新事件可以即时影响倾向；阈值取会话快照，不读取管理员后来修改的全局值。
- TrustEventService.priorEventFacts仅向EVENT提供此前事件类型、主题键及原文，不包含分数或系数，帮助模型沿用原主题、防止换键重复加分。
- V29追加EVENT第6版（prompts/v6/event.txt）：区分新增文字与有效解释；催促、降价、延期提供、无法回电不自动加分；关键理由反转应优先识别矛盾；同一事项的line/action及不同措辞不拆成多个正向事件。旧V28/提示词内容不改。

#### 验证

5项本地定向测试通过：TrustInfluenceTest 3、TrustRulesTest 1、TrustEventRulesTest 1。

验证同一分数65在旧阈值下仅愿了解、新阈值下愿考虑小额；75达到新大额门槛；接受/小额/大额的等值边界、分数回落、累计本金边界；真实AgentRunner在同一对话下生成不同提示；自然倾向不泄漏内部数字、不强制付款；历史事件键可进入EVENT提示，计分与去重保持正确。V29资源校验和可读取，git diff --check通过。

没有调用真实DeepSeek或Qwen，没有运行全量测试、实库迁移或重启业务服务。伪模型测试证明生成输入已接通，不证明真实模型一定付款，也不能证明新的事件提示已消除全部语义误判。

#### 生效

重启后端加载代码并应用V29后新开场次，使用新EVENT提示。管理员阈值仍只影响之后开始的场次；不会覆盖历史阈值、重算旧分数或改写旧对话。本次使用Ponytail原则做最小相关修复，未新增依赖、额外Agent或模型调用次数。
