# 从零实现一个团队 Agent Memory

按一人每周投入 8–10 小时设计。第 3 周交付个人记忆 MVP，第 5 周交付可共享、可撤回的团队记忆，第 10 周交付包含四类资产的演示版。每周以可重跑的验收为进度依据。

## 一、先定最终演示

以一个虚构的 Atlas 项目为例。用户在会话 A 告诉 Builder「回归报告默认保留 30 天，发布必须让 Reviewer 确认」。清空聊天窗口后，在会话 B 询问保留多久，Builder 回答 30 天并能定位原消息。用户更正为 14 天后，新的会话给出 14 天，历史仍能解释旧答案的来源。

随后将发布经验发布成 Skill v1，把发布说明导入 Wiki，把一个示例仓库索引成 CodeGraph。Reviewer 只获得发布 Skill、Wiki 和 CodeGraph，能查询说明和 `publishRelease` 的调用者。同团队另一个用户看到共享 Wiki，同时搜索和工具读取都遵守个人偏好的私有权限。取消某项资产的绑定或授权后，下一个请求即可观察到变化。

## 二、腾讯源码速读

分析基于 GitHub 默认分支 `feat/server_team` 的提交 `0854b0694f43bbcfc20496f7730b50a9f42c702a`。结论来自源码和文档静态核对。仓库服务、官方评测和客户端接入未在本机运行。本机已验证 Node v24.14.0 的 `node:sqlite` 可以创建 FTS5 表。

| 模块 | 持有什么职责 | 第一站 |
| --- | --- | --- |
| `MemoryCore` | 记忆、Skill 和资产元数据的读写，隔离、提炼调度、检索 | [Core v3 API](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/v3-api-memorycore-doc.md) |
| `MemoryProxy` | 客户端身份、会话绑定、上下文注入、上游模型转发、响应归档 | [OpenAI Chat pipeline](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryProxy/src/pipeline/runners/openai-chat.ts#L391) |
| `MemoryPanel` | Team、Agent、Task 和资产的管理界面，聚合 Core、Knowledge API | [Panel README](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryPanel/README.md) |
| `MemoryKnowledge` | 文档加工为 Wiki，代码加工为索引，提供工具查询和构建状态 | [Knowledge README](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryKnowledge/README.md) |

部署脚本启动 `memory-core`、`memory-hub`、`proxy`。Hub 镜像内包含 Panel 和 Knowledge 两个进程。三件套默认使用 SQLite 数据面，MongoDB 是可选实验配置。源码主线使用 TypeScript，Proxy、Panel 后端和 Knowledge 用 Hono，Panel 前端用 React。[部署说明](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/deploy/global-images/README.md)

### 1. 写入和提炼

从代理的 `recordTdaiTurn` 往下读。它提取真实用户提问，避免把客户端附加的运行上下文大量写回。`TdaiClient` 携带 Team、User、Agent、Session 等身份调用 `/v3/conversation/add`。Core 数据面的 handler 在 `v2-router.ts`，因为历史接口共用 handler，v3 有更严格的身份隔离校验。handler 写入 L0，随后通知 pipeline。Skill 会话归档走独立接口。[代理记录器](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryProxy/src/tdai/recorder.ts#L31)、[L0 handler](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/gateway/v2-router.ts#L664)

| 层 | 内容 | Atlas 例子 |
| --- | --- | --- |
| L0 Conversation | 已归档的会话消息和定位信息 | 会话 A 的用户原话 |
| L1 Atom | 可追溯至原消息的事实、偏好、约束、事件 | `report.retention_days = 30` |
| L2 Scenario | 按场景组织的摘要 | Atlas 发布流程、负责人、关键限制 |
| L3 Core / Persona | 稳定的长期工作方式或画像 | 如何给这个用户汇报和呈现决策 |

先读 L1 提取，再读去重、L2、L3，最后看调度。腾讯的 L1 提取携带 `source_message_ids`，去重可输出 `store / update / merge / skip`。场景和画像有各自的生成逻辑，调度涉及计数、空闲时间及后续层的任务推进。读到这里应能说明为什么保留 L0，以及提炼失败后从哪里重跑。[L1 提取](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/record/l1-extractor.ts#L93)、[L1 去重](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/record/l1-dedup.ts#L56)、[调度器](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/utils/pipeline-manager.ts)

### 2. 召回和注入

SQLite 路径有 FTS5/BM25 和 `sqlite-vec`，L0 与 L1 都有各自的索引。写入端和查询端共用中文分词。关键词找精确字面，向量找语义近邻，RRF 按名次加权，避免直接混加 BM25 与余弦分数。SQLite 混合召回里可见 `1/(60 + rank)`，这里 `rank` 从 1 开始。[SQLite 存储](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/store/sqlite/memory-store.ts)、[中文分词](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/store/tokenize.ts)、[混合召回](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/hooks/auto-recall.ts#L644)

Proxy 的注入配置与 Core 的 auto-recall 是两条调用路径。启用对应注入时，Proxy 的 profile injector 放入有长度上限的 L3 正文以及 L2 的路径和摘要。L2 正文、L0/L1 通过工具读取。把大段、每轮变化的历史放进前缀会增加上下文成本，也可能降低提示词缓存命中。[注入注册](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryProxy/src/injection/index.ts#L386)、[Profile Injector](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryProxy/src/injection/injectors/tdai-profile-memory-injector.ts#L75)

### 3. 资产治理和知识工具

Fixed Binding 决定 Agent 装备哪些资产，权限检查判定调用者能做什么。当前 `checkPermission` 对非 owner 的私有资产拒绝访问，包括团队管理员。受限资产对普通成员走显式 ACL，管理员仍有角色默认权限。`canBindAsset` 对固定绑定还有独立限制，例如拒绝 `restricted` 和 `task` 资产。照搬权限术语前，先写出每种角色、动作、可见性的矩阵。[权限代码](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/metadata/service/permission-checker.ts#L43)

Skill 的内容以 `SKILL.md`、资源文件和版本组织，源码支持版本校验和追加。Wiki 把文档提炼成结构化页面，保留来源并构建全文索引、页面链接。CodeGraph 把仓库转成符号及关系索引，腾讯通过适配层接入 `@colbymchenry/codegraph`。两个知识引擎各自构建，工具入口共享 `/v3/tools/list` 和 `/v3/tools/call`。从任务状态和工具路由一起读，可以看出为什么“资产已创建”和“资产可供查询”要用不同状态表达。[Skill 版本](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryCore/src/core/skill/skill-versioning.ts)、[Wiki ingest](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryKnowledge/src/engines/wiki/ingest-v2/index.ts)、[CodeGraph 适配](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryKnowledge/src/engines/code/bridge.ts)、[知识工具](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/MemoryKnowledge/src/routes/tools.ts)

## 三、自己的实现边界

学习版用 TypeScript、Hono、`node:sqlite`、Vitest。先取一个 Web 进程和一个可独立启动的 worker，共用一个本地 SQLite 文件。模块按 `memory`、`retrieval`、`agent`、`assets`、`knowledge` 组织。先写 CLI 和 mock 模型，用真实模型跑少量效果用例。第 6 周开放一个 OpenAI Chat Completions 入口，第 10 周加 React 管理页。Codex 的 Responses 协议可作为毕业后的兼容练习。[腾讯 Codex 接入说明](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/agents/codex/README.md)

```mermaid
flowchart LR
    A[CLI 或 Agent] --> P[代理和会话绑定]
    P --> U[上游模型]
    U --> P
    P --> M[记忆与资产服务]
    M --> D[(SQLite)]
    W[后台 worker] --> D
    H[管理页] --> M
    M --> K[Wiki 和 CodeGraph 查询]
```

| 时点 | 最少需要的数据 |
| --- | --- |
| W1 | `sessions`、`messages`。消息用 `(tenant_id, session_id, external_message_id)` 唯一约束。W1 用预设身份，后面接正式身份和会话绑定。 |
| W2–W3 | `jobs`、`memories`、`memory_sources`、`memory_fts`。记忆包含 `kind`, `subject_key`, `value`, `effective_at`, `status`, `supersedes_id`。向量记录模型标识和维度。 |
| W4–W6 | `profiles`、`teams`、`team_members`、`agents`、`assets`、`asset_grants`、`agent_asset_bindings`。`assets` 保存所有者、类型、可见性、状态和内容引用。团队共享资格和 Agent 的使用资格分别判断。 |
| W7–W9 | `skill_versions`、`wiki_pages`、`wiki_page_links`、`code_symbols`、`code_edges`。Wiki 页面关联来源文档，代码符号关联版本、文件、行号。 |

### 三个要写进代码的约束

1. **重试安全。** 消息与待处理任务同事务写入。任务去重键用输入范围和提取版本，领取带 lease。模型调用在事务外执行。写入结果、来源关系、任务完成状态在同事务提交。lease 过期可重领，过期 worker 的提交需校验领取令牌。崩溃后允许任务重跑，产物依靠唯一键和幂等写入保持一致。
2. **允许记忆被修正。** 相同主体且同作用域的单值事实可以替代旧版，保留新旧来源。`effective_at` 表示事实何时生效，`created_at` 表示何时写入。迟到的旧事件进入历史，普通查询只返回有效版本。相互矛盾且证据不足时标记待确认。撤回源消息时把受影响的派生资料标成待重建或从召回移除，并处理关联索引。
3. **查询范围先于排名。** 从已验证身份导出候选资产。FTS 和向量都在授权范围内取候选，工具执行时重验，取详情也走相同规则。缓存最初只缓存内容，仍按请求判权限。用户撤销授权时，下一次检索和工具调用应立即生效。记忆引用是带来源的输入数据，工具权限由服务端确认。

## 四、十周作业

| 周 | 必交任务 | 验收 |
| --- | --- | --- |
| 1 · L0 | 建 SQLite 数据库和迁移。写 `sessions`、追加和分页读取消息的 API，做 Atlas CLI 夹具。 | 进程重启后可读。提交同一外部消息 ID 两次只有一条。两个不同会话用相同外部 ID 可分别保存。 |
| 2 · L1 | 写 `jobs` 和 worker，先用确定性提取器，再接 LLM JSON 输出。保存 `source_message_ids`，实现同值去重和显式更正。 | 30 → 14 天后普通查询只返回 14，保留两条来源。模拟数据库提交前崩溃、任务重领和非法模型输出，消息与任务仍可恢复。 |
| 3 · 检索与闭环 | SQLite FTS5/BM25、中文分词、授权范围内的向量余弦扫描、RRF。接一个 `ask` 命令，做有记忆和关闭记忆的同题比较。 | 清空客户端历史后新会话仍能命中正确记忆。结果含来源和排序信号。Embedding 不可用时可走关键词。形成第一份检索报告。 |
| 4 · L2/L3 | L2 按项目聚合当前 L1，L3 选择稳定偏好。聚合保存引用和版本。实现独立的上下文装配器与 token 上限。 | 同一会话可以按需读取 L2 正文。上下文超过预算时确定性裁剪。事实更新后重建或立即停止注入过期摘要。 |
| 5 · 团队与权限 | User Key、团队、成员、Agent、任务、会话绑定、记忆可见范围和授权。 | 同名项目互相隔离。管理员读不到别人的私有记忆。撤权或解绑后，下一次搜索和查看原文都无法再读取。 |
| 6 · Proxy | 支持 `/v1/chat/completions` 的 JSON 和文本 SSE，建立会话映射。注入已选记忆，逐块转发响应，收尾后归档并入队。 | Mock 上游的首块无需等整条响应。保持 SSE 事件边界、`[DONE]`、上游错误状态和客户端取消传播。重复请求只归档一次，断流内容不会进入长期提炼。 |
| 7 · Skill | 手工写发布 Skill，定义触发条件、步骤、验证方式和资源。然后接从会话提取草稿、人工发布、手动绑定。 | 创建 v1、发布 v2、回退到 v1 内容。两个 Agent 可固定不同版本。并发发布时，基于旧版本的提交会收到冲突。 |
| 8 · Wiki | 只做 Markdown。文本入库、生成页面、存来源、提取 `[[链接]]`、全文搜索。构建任务跟踪 `pending → processing → ready/failed`。 | 导入三篇相关文档，查询能返回页面及原始来源。修改一份后重新构建，过期内容不再命中，相关页面链接仍可访问。 |
| 9 · CodeGraph | 只做 JS/TS，用 TypeScript Compiler API 提取声明、导入和可解析调用。实现 `search`、`callers`、`callees`、有限深度的 `impact`。 | 给定跨文件调用链，能返回符号、文件/行号和影响路径。测试同名符号、循环依赖和无法静态解析的动态调用。 |
| 10 · Hub 与交付 | React 页面做资产列表、权限、Agent 绑定、构建状态和来源查看。CLI 用统一知识工具接口查 Wiki 和 CodeGraph。 | 从干净数据库按 README 运行 Atlas 演示。提交评测结果和权限矩阵，记录机器、数据量、模型及配置。 |

第 3 周之前把检索和端到端效果做成可单独运行的验收。若阶段超时，先交付单人记忆闭环，再继续后一阶段。团队权限通过用例后再接 Wiki 和 CodeGraph，后两种资产复用已验证的授权路径。

### 当前 Java 项目的第三周验收

MySQL 和 SQLite 保存有效记忆与来源。关键词检索把连续中文字符拆成相邻字对，并对英文和数字词做 BM25 排序。向量检索用 Ollama 生成嵌入，在 Milvus 中按余弦相似度搜索。两路按名次做 RRF 融合，最多给模型三条带编号的事实。Milvus 或 Ollama 不可用时，问答继续走关键词。

1. 启动 Milvus Standalone，默认地址是 `http://127.0.0.1:19530`。使用已有实例时可设置 `MILVUS_URL`、`MILVUS_DATABASE` 和 `MILVUS_TOKEN`。[Milvus Windows 安装说明](https://milvus.io/docs/v2.6.x/install_standalone-windows.md)
2. 在本地 Ollama 安装 `bge-m3`（`ollama pull bge-m3`）。应用默认使用 1024 维嵌入。更换嵌入模型时，同时设置 `OLLAMA_EMBED_MODEL`、`OLLAMA_EMBED_DIMENSION` 和新的 `MILVUS_COLLECTION`，避免在同一集合混用嵌入。应用会自动为已有有效记忆建立索引。[Ollama bge-m3](https://ollama.com/library/bge-m3)
3. 重新打包并启动该分支。窗口 A 发「Atlas 的回归报告保留 14 天」，在「记忆」中确认提取完成。窗口 B 勾选「独立问答」，分别关闭和开启「跨会话记忆」，两次都发「Atlas 的回归报告多久能删？」。
4. 关闭时回复应说明缺少项目内部规定，开启时应答「14 天」。展开回复下方的「来源」，核对窗口 A 的原话，刷新页面后来源仍可查看。要验证降级，可在测试环境停用 Milvus 或以 `MEMORY_VECTOR_ENABLED=false` 重启，重复开启记忆的测试，回复应显示「关键词检索」。

### 当前 Java 项目的第四周验收

「记忆」中的「项目摘要」按项目汇总有效事实，每项可以打开对应的记忆版本和聊天原话。新事实保存时标注所属项目。旧记忆的键若以英文项目名开头且包含项目规则相关词，可按前缀纳入摘要。明确的跨项目偏好在至少两个会话获得来源后，出现在「长期偏好」中。

问答只为问题中明确提及的项目装配摘要，并选取相关事实和稳定偏好。摘要从当前有效版本即时组装。记忆资料默认最多占 3200 个 UTF-8 字节，可通过 `MEMORY_CONTEXT_MAX_BYTES` 调整。超出预算时以完整条目为单位取舍，来源编号与实际装入的条目对应。

1. 在窗口 A 保存「Atlas 回归报告保留 14 天」和「Atlas 发布前要 Reviewer 确认」。到「项目摘要」确认两项规则都能点开查看来源。
2. 在新窗口开启「跨会话记忆」，问「接手 Atlas 发布前，我要知道什么？」。答案应包含报告保留期和审批要求。
3. 把保留期更正为 7 天，等「项目摘要」更新后，用新窗口重问同一个问题。答案应引用 7 天，原记忆详情仍能查看 14 天的历史版本。
4. 新开窗口询问 Orion 的发布流程，结果不应引用 Atlas 的规则。分别在两个会话明确说「我长期希望汇报先给结论」，确认偏好出现后，再问另一个项目的汇报。

### 当前 Java 项目的第五周验收

本周只改后端。运行 `.\mvnw.cmd "-Dtest=TeamApiTest,MilvusMemoryVectorsTest" test` 可在临时库重跑权限和向量过滤测试，无需外部模型。启用团队模式、配置密钥和调用接口见[团队权限说明](WEEK5.md)。

1. 用同一所有者分别在 A、B 两个团队写入 Atlas 保留期，向各自的成员共享并绑定 Agent。在新会话提同一个问题，分别回答 14 天和 30 天，核对每个答案的原话。
2. 用管理员自己的会话请求成员的私有记忆、来源和聊天记录，均应返回 404。
3. 撤销指定授权，再用原会话搜索、打开原文链接和重放之前的请求。搜索为空，原文返回 404，历史回答不再包含受限内容。重新授权后解绑 Agent，重复检查。

## 五、评测作业

建 40 条固定样例。事实回忆、同义改写、时序更正、无答案和权限隔离各 8 条。每条保存查询、调用身份、预期记忆 ID 或预期空结果。加上与目标主题相近的干扰项。查询与目标记忆尽量使用独立写法。

| 评测 | 做法 |
| --- | --- |
| 检索 | 同一批候选与查询分别跑关键词、向量、RRF，报告 `Recall@5` 和 `MRR@5`。纯无答案/权限题单独看拒绝率，避免混入 Recall 分母。 |
| 问答 | 固定模型和提示，分别关闭记忆、开启记忆，比较正确率、引用正确率、无答案题的误答率。LLM 结果单列，离线夹具验证确定性链路。 |
| 可靠性 | 重复消息、任务中止后重领、无效模型 JSON、上游 5xx、客户端断流、索引失败。通过状态和数据核对恢复结果。 |
| 隔离 | 同团队不同 owner、跨团队同名数据、授权撤销、已归档资产、无绑定、直接工具调用、缓存热命中。断言返回内容、来源标识和提示词里均无越权数据。 |
| 开销 | 固定数据量和并发，分别报告 p50/p95 检索耗时、代理增加的首 token 延迟、注入 token、异步提炼成本。 |

教学验收可先定 `Recall@5 ≥ 85%`、隔离题零越权、重复写入零新增。40 条适合定位问题，性能和准确率只对应这批样例。腾讯 README 自报 PersonaMem 48% → 76%，可用来理解它评估了什么，本计划采用自己的数据与基线。[腾讯 Benchmark](https://github.com/TencentCloud/TencentDB-Agent-Memory/blob/0854b0694f43bbcfc20496f7730b50a9f42c702a/README_CN.md#benchmark)

## 六、今天的第一份作业

预计 90–120 分钟。交付 v0.1 的可运行写入、读取和去重测试。

1. 建自己的 Git 仓库，准备 `src/db.ts`、`src/app.ts`、`test/messages.test.ts`。先写 `sessions`、`messages` 的建表 SQL 和唯一约束。
2. 实现 `POST /sessions`、`POST /sessions/:id/messages`、`GET /sessions/:id/messages`。追加接口接收 `id`、`role`、`content`，会话 ID 和身份由服务端确定。同一 ID、相同内容返回已有记录，同一 ID、不同内容返回冲突。
3. 写入 `u1`「Atlas 回归报告保留 30 天」、`a1`「已记录」。再发一次 `u1`。GET 按稳定顺序返回两条。重启服务后重复 GET。
4. 再开会话 B，用相同的 `u1` 写入一条独立消息。会话 A 和 B 的列表互相独立。提交前运行测试，附上两次 GET 的结果。

完成后能回答三个问题：哪张表是事实来源，哪个唯一约束抵御重试，下一周从哪里读取原消息并写回来源关联。
