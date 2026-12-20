# 即时聊天与 AI 对话分析 · 开源仓库与二次开发评估

2026-12-16 · 本地基线 `develop/v1.4@a0f6252` · 已拉取并静态核对，尚未集成

**建议保留现有反诈项目作为开发主线。** Box-IM 最值得试用的是语音气泡和右键菜单的交互代码。实时通信可通过 Spring WebSocket 依赖接入。通话保留火山 RTC 作为验证对象。好友授权、可靠消息、分轨转写、风险分析和私人通告由本站掌握。当前没有启动二次开发。

## 1. 拉取结果

[开源代码复用清单](../plan/03-开源代码复用清单.md)已收录全部来源。前四个为复用候选，第五个原由[微信小程序兼容方案](../chat/05-微信小程序兼容方案.md)引用，只用于对照自建成本。提交链接可查看完整版本，目录链接指向本机检出的源码。

| Git 地址 | 固定提交 | 本地检出范围 | 许可文件 |
|---|---|---|---|
| `https://github.com/bluexsx/box-im.git` | [4bb4c0f](https://github.com/bluexsx/box-im/tree/4bb4c0ff5cd2d13077c9178bb1d285ebb2c9c16d) | [box-im](../../../.tools/chat-upstreams/box-im/) 的 Web 源码、4 个 Java 模块及建表 SQL，跳过 Web 静态素材、uni-app 和截图 | [MIT](../../../.tools/chat-upstreams/box-im/LICENSE) |
| `https://github.com/spring-projects/spring-framework.git` | [6214eae](https://github.com/spring-projects/spring-framework/tree/6214eae8bd02c2ed7ab382bb8d16a9cc6de49522) | [spring-websocket](../../../.tools/chat-upstreams/spring-framework/spring-websocket/) 和发行说明文件 | [Apache-2.0](../../../.tools/chat-upstreams/spring-framework/LICENSE.txt) · [NOTICE 模板](../../../.tools/chat-upstreams/spring-framework/framework-docs/src/docs/dist/notice.txt) |
| `https://github.com/volcengine/VolcEngineRTC.git` | [30a9b73](https://github.com/volcengine/VolcEngineRTC/tree/30a9b7352a258368238f407052ce656d7b331035) | [Web/QuickStart_Demo/BasicDemo](../../../.tools/chat-upstreams/VolcEngineRTC/Web/QuickStart_Demo/BasicDemo/) | [示例 BSD-3-Clause 和第三方声明](../../../.tools/chat-upstreams/VolcEngineRTC/Web/QuickStart_Demo/BasicDemo/LICENSE) |
| `https://github.com/volcengine/volcengine-java-sdk.git` | [08b54ed](https://github.com/volcengine/volcengine-java-sdk/tree/08b54ed06e56c20af510b017f70b28e7c18b78a1) | [volcengine-java-sdk-core](../../../.tools/chat-upstreams/volcengine-java-sdk/volcengine-java-sdk-core/) | [Apache-2.0](../../../.tools/chat-upstreams/volcengine-java-sdk/LICENSE.txt) |
| `https://github.com/YunaiV/ruoyi-vue-pro.git` | [f9935c5](https://github.com/YunaiV/ruoyi-vue-pro/tree/f9935c50e054d09960100b82313d61789fe52778) | [script/livekit-poc/mp-gateway](../../../.tools/chat-upstreams/ruoyi-vue-pro/script/livekit-poc/mp-gateway/) | [MIT](../../../.tools/chat-upstreams/ruoyi-vue-pro/LICENSE) |

源码保存在 [`.tools/chat-upstreams/`](../../../.tools/chat-upstreams/)，由主仓库现有忽略规则隔离。5 个独立 Git 仓库均为单提交浅拉取、稀疏检出、分离 HEAD，未下载全部历史或无关模块。逐一核对了 origin、提交号、原文档 12 个不同 GitHub 链接的路径及标注行段。5 个工作区均干净，`git fsck --full --no-dangling` 均通过。其他机器仅拉主项目时不会自动带上这些源码。

本次只阅读源码与许可文件。若后续复制 Box-IM 代码，按清单记录原路径、提交和改动，保留 `Copyright (c) 2022 blue` 及 MIT 许可。图标、字体、音效和商业 SDK 单独核查。

## 2. Box-IM 哪些值得复用

[上游 Web 依赖](../../../.tools/chat-upstreams/box-im/im-web/package.json)与[本站前端](../../../frontend/package.json)都使用 Vue 3 和 TypeScript。上游使用 Pinia 2、Element Plus、Dexie、Sass 等，本站运行依赖仅有 Vue、Vue Router 和 Pinia 3。下面按改造成本排序。

| 位置 | 源码证据 | 二开建议 |
|---|---|---|
| [RightMenu.vue](../../../.tools/chat-upstreams/box-im/im-web/src/components/common/RightMenu.vue#L30-L86) | 脚本仅导入 Vue。打开时调整坐标并延迟绑定外部点击，关闭和卸载时移除监听 | 优先试移植定位和关闭逻辑。改用本站样式，补键盘与触屏操作，菜单权限由当前消息状态决定 |
| [ChatVoiceMessage.vue](../../../.tools/chat-upstreams/box-im/im-web/src/components/chat/ChatVoiceMessage.vue#L43-L82) | 脚本仅导入 Vue，直接用 `new Audio(props.url)`，每个气泡保留自己的播放器 | 借鉴播放和结束状态，再次点击按本站交互停止。改为鉴权读取和共用播放器，撤权、过期或切账号后停止并释放音源 |
| [RtcPrivateAcceptor.vue](../../../.tools/chat-upstreams/box-im/im-web/src/components/rtc/RtcPrivateAcceptor.vue#L18-L41) | 弹层发出接听、拒绝事件，使用上游好友类型、头像、视频模式和图标 | 借用事件划分。是否接听成功由本站根据 callId、版本、设备和会话判定，多标签只允许一端入房 |
| [ChatBox.vue](../../../.tools/chat-upstreams/box-im/im-web/src/components/chat/ChatBox.vue#L837-L870)、会话、好友及历史页 | ChatBox 有 31 条导入，包含群聊、上传、数据库和多份状态。向上翻页按高度差恢复位置 | 只参考翻页定位、气泡、日期分隔和空态。保留本站导航和独立的分析选区，不搬整个页面或聊天数据库 |
| [ChatRecord.vue](../../../.tools/chat-upstreams/box-im/im-web/src/components/chat/ChatRecord.vue#L109-L127) | 弹窗录制，上传文件后传递 URL。本站 [VoiceRecorder.vue](../../../frontend/src/components/VoiceRecorder.vue#L59-L125) 已有麦克风申请、录制和取消流程 | 沿用本站设备处理经验。语音条按住录音、上滑取消、松开发送，发出时不自动调用草稿转写 |

**不建议把 Box-IM 后端作为二开底座。** 其 [Java 工程](../../../.tools/chat-upstreams/box-im/pom.xml)采用 Java 17、Boot 3.3.1，包含独立的 Netty 通信模块、Redis 与 MyBatis-Plus。和本站单体合并的主要成本来自下面四项行为差异。

1. **好友需对方同意。** [FriendServiceImpl.addFriend](../../../.tools/chat-upstreams/box-im/im-platform/src/main/java/com/bx/implatform/service/impl/FriendServiceImpl.java#L103-L117) 直接正反绑定。本站要求先申请，接收者明确接受后才允许通信，对向申请也不能自动通过。
2. **发送与补拉协议不同。** [上游发送入口](../../../.tools/chat-upstreams/box-im/im-web/src/api/privateMessage/index.ts#L5-L21) 是 HTTP POST。[保存与历史查询](../../../.tools/chat-upstreams/box-im/im-platform/src/main/java/com/bx/implatform/service/impl/PrivateMessageServiceImpl.java#L271-L316) 已有 localId 和 seqNo，但序号依赖 Redis，[表结构](../../../.tools/chat-upstreams/box-im/db/im-platform.sql#L36-L51)中会话序号是普通索引。本站按[目标数据模型](../03-数据库设计.md)在同一 MySQL 事务内写序号、消息、幂等回执，提交后才发 WSS ACK。断线重发同一请求只能产生一条消息。
3. **前端不能直接套用缺口判断。** [上游类型](../../../.tools/chat-upstreams/box-im/im-web/src/types/chat.ts#L36-L44)使用 number，[缺口检测](../../../.tools/chat-upstreams/box-im/im-web/src/stores/chat.ts#L362-L374)逐个检查序号。[本站契约](../contracts/openapi.yaml#L396-L397)使用最长 20 位的十进制字符串，转成 JS Number 可能丢精度。按服务端 `throughSeq` 和 `scannedThrough` 推进，隐藏第 51 条后也能正常补完第 52、53 条。
4. **私聊内容不能写进日志。** [上游发送方法](../../../.tools/chat-upstreams/box-im/im-platform/src/main/java/com/bx/implatform/service/impl/PrivateMessageServiceImpl.java#L67-L97)保存前过滤文字，第 96 行记录请求正文。本站日志只保留必要的请求与处理信息。证据须能回到获准的消息原句和说话账号。

## 3. 实时通信和通话的可用范围

**Spring WebSocket 可以按依赖接入。** 固定提交对应 6.2.19，与[本站 Boot 3.5.16](../../../backend/pom.xml) 本机缓存的依赖清单一致。当前项目尚未引入 WebSocket starter。[TextWebSocketHandler](../../../.tools/chat-upstreams/spring-framework/spring-websocket/src/main/java/org/springframework/web/socket/handler/TextWebSocketHandler.java#L37-L45) 拒绝二进制帧，[ConcurrentWebSocketSessionDecorator](../../../.tools/chat-upstreams/spring-framework/spring-websocket/src/main/java/org/springframework/web/socket/handler/ConcurrentWebSocketSessionDecorator.java#L158-L254) 可串行发送并检查积压。仍需将 [LoginSessions](../../../backend/src/main/java/com/aiscam/antiscam/auth/service/LoginSessions.java#L40-L54) 的普通用户会话接到握手，落实 Origin、首帧 CSRF 绑定、失效断开和慢连接补拉。上游 Box-IM 的 accessToken 帧不能替代[本站协议](../04-接口文档.md)。

**通话先验证，暂不确定厂商。**

- Box-IM 的 [WebRTC 客户端](../../../.tools/chat-upstreams/box-im/im-web/src/utils/webrtc.ts#L35-L45) 与 [Java 信令](../../../.tools/chat-upstreams/box-im/im-platform/src/main/java/com/bx/implatform/service/impl/WebrtcPrivateServiceImpl.java#L44-L116) 负责点对点协商。这条链路没有提供本站要求的服务端双人分轨。
- 火山 [rtc-client.js](../../../.tools/chat-upstreams/VolcEngineRTC/Web/QuickStart_Demo/BasicDemo/js/rtc-client.js#L60-L165) 可参考入房、静音和离开。示例默认自动发布并订阅音视频，还显式发布音视频。本站需只启用音频、限制订阅对象并由服务端发短期凭证。示例运行成功也无法证明已分轨或已通过微信真机互通。
- 火山 Java SDK 2.0.43 的 [UniversalApi](../../../.tools/chat-upstreams/volcengine-java-sdk/volcengine-java-sdk-core/src/main/java/com/volcengine/UniversalApi.java#L37-L47) 可复用请求与签名。[UniversalRequest](../../../.tools/chat-upstreams/volcengine-java-sdk/volcengine-java-sdk-core/src/main/java/com/volcengine/UniversalRequest.java#L11-L34) 默认 GET，[重试配置](../../../.tools/chat-upstreams/volcengine-java-sdk/volcengine-java-sdk-core/src/main/java/com/volcengine/retryer/DefaultRetryerSetting.java#L7-L14) 对可重试错误默认最多重试 3 次。接入前要核对 Java 21 下的 OkHttp 2、Gson 和 javax 依赖，统一 SDK 与后台任务的重试次数。
- 对照火山接口文档，`2023-11-01` 版的[开启切片](https://docs.volcengine.com/docs/real-time-communication/start-segment?lang=zh)和[停止切片](https://docs.volcengine.com/docs/real-time-communication/stop-segment?lang=zh)使用 POST。双方授权后显式指定两个 rtcUid，设置 `Align=true`、`Mixed=false`。整窗未发流可能不生成文件，不能把后续音频向前拼接。启动结果不明时，先用原 TaskId [查询任务](https://docs.volcengine.com/docs/real-time-communication/get-segment-task?lang=en)，保留本地记录，查询范围仅含最近 72 小时启动的任务。
- [LiveKit 网关](../../../.tools/chat-upstreams/ruoyi-vue-pro/script/livekit-poc/mp-gateway/src/session-manager.mjs#L323-L389) 创建 Ingress 并为远端启动 Egress，另需 SRS 等运行环境。可参考资源回收与对账。[上游说明](../../../.tools/chat-upstreams/ruoyi-vue-pro/script/livekit-poc/mp-gateway/README.md#L1-L30)明确标为实验，首版不引入。

## 4. AI 对话分析仍需独立实现

这批上游提供聊天交互、传输、媒体示例和请求客户端。复用清单没有指定一套现成的反诈分析引擎。本站可以复用以下已有能力。

| 本站已有源码 | 后续要补齐的能力 |
|---|---|
| [DomainJobRepository](../../../backend/src/main/java/com/aiscam/antiscam/volunteer/submission/DomainJobRepository.java#L87-L136) 已有按类型领取、续租和按代次完成。[VideoJobFence](../../../backend/src/main/java/com/aiscam/antiscam/video/service/VideoJobFence.java#L66-L80) 已示范在同一事务内校验租约并发布结果 | 独立任务类型。领取查询按 kind 过滤，但过期任务回收语句跨类型，需测新旧任务并发。发布前复验授权版本、来源和收件资格，撤权后丢弃迟到结果 |
| [QwenAsrClient](../../../backend/src/main/java/com/aiscam/antiscam/volunteer/submission/QwenAsrClient.java#L51-L108) 一次读取完整文件并返回一段文字。旧 [AudioDuration](../../../backend/src/main/java/com/aiscam/antiscam/volunteer/submission/AudioDuration.java#L35-L43) 未计算 WebM 和 MP4 的时长。[VoiceTranscriptService](../../../backend/src/main/java/com/aiscam/antiscam/volunteer/submission/VoiceTranscriptService.java#L44-L84) 限本人投稿或反向演练草稿，保留 24 小时 | 保留草稿规则。语音条另做真实时长校验。聊天语音按需转写，通话按账号、音轨、毫秒区间和缺口建立可回听的逐句索引。两人共享转写仍需分别鉴权 |
| [LlmClient](../../../backend/src/main/java/com/aiscam/antiscam/agent/LlmClient.java) 请求带演练角色与轮次，[DeepSeekLlmClient](../../../backend/src/main/java/com/aiscam/antiscam/agent/DeepSeekLlmClient.java#L37-L67) 已支持结构化 JSON 传输 | 单独定义分析任务、输入与输出校验。消息选区和整通录音互斥，冻结匿名原句引用。服务端核验证据、评分、趋势及收件人。发起人只凭申请资格不能读对方报告 |
| [场景目录](../../../backend/src/main/java/com/aiscam/antiscam/content/service/ContentService.java#L37-L45)和[社区读取权限](../../../backend/src/main/java/com/aiscam/antiscam/community/CommunityService.java#L74-L80)可用于核对推荐目标 | 场景目录当前固定三种代码，普通用户没有通用的社区案例详情权限。RAG 只检索已获准且有效的摘要，单独管理版本与撤回。私人对话、通话和投稿原文不进入公开知识库 |

## 5. 二开决策前还缺什么证据

1. **聊天**可独立推进。按[消息可靠性设计](../chat/02-即时通信与消息可靠性设计.md)验证双向申请、提交后丢 ACK、隐藏消息补拉及账号切换。若两个局部交互必须引入整套 UI 或本地数据库，就只保留交互参考。
2. **通话**按[选型验证 D0](../plan/04-聊天与AI分析开发计划.md)先测 Web 与微信原生真机互通、两人同时说话、整窗静音、停录截止、凭证回收和实际成本。火山未通过时再验证腾讯 TRTC。浏览器或 H5 的演示不能算原生互通通过。
3. **分析**按[效果评估 F01–F08](../conversation-analysis/06-AI效果评估方案.md)重点验证交换账号后收件人随证据变化、重叠语音归属、缺失片段、撤权和重复提醒。没有实测前不报告识别准确率。

本次未安装依赖、构建、启动示例、调用云服务、修改业务代码或执行验收。以上结论只用于选型。

[返回专题目录](../README.md) · [开发顺序](../plan/04-聊天与AI分析开发计划.md) · [验收矩阵](../plan/05-部署与验收计划.md)
