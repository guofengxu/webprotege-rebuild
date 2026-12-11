# P8 MCP 写工具与人工确认：卡片清单

> **重新启动（2026-12-10，人的决定，记录于 `tasks/P6/EPIC.md`「规划卡重新启动」）**：规划卡 `P6-48` 的状态由 `cancelled` 改回 `todo`，按「规划卡一次只做一张」与其它三张依次开工；首期范围（或方向）、展开的卡片、依赖关系与共享文件由它写入本文件。

本阶段承接 P6 候选项“MCP 工具”的剩余部分（`tasks/P6/EPIC.md`「第二轮优先级」）：第一轮只做了只读工具（P6-14 ~ P6-16），写操作需要人工确认。P6 卡号已用到 P6-99，所以由规划卡 `P6-48` 在本目录下编写任务卡，而不是接在 P6 后面。

## 来源与已知要点

- 规划卡：`tasks/P6/P6-48-mcp-write-tools-planning.md`（依赖 P6-16、P6-24，均已完成）。
- 现状：`web/mcp/` 提供 API Key 认证的只读工具（会话与密钥绑定、统一结果结构、结果大小限制），说明见 `docs/api/mcp.md`；API Key 没有权限范围（P3-05）；权限只在命令总线上校验（P3-07）。

## 候选项（方向由 P6-48 提出，人确认）

| # | 候选项 | 规划时要回答的问题 |
|---|---|---|
| 1 | ADR 草案（状态“提议”） | 人工确认的形态（MCP elicitation、两阶段“提议 → 在 Web 端由人批准 → 执行”，或两者结合）；API Key 是否增加“只读 / 可写”范围；审计标记；防滥用（速率限制、单次变更规模上限、乐观并发） |
| 2 | PoC（第一张卡） | 一个写工具走完整的确认流程，附可量化的通过标准 |
| 3 | 首批写工具 | 从创建 / 删除实体（P3-14）、修改 Frame（P3-16 ~ P3-18，带乐观并发）、合并实体（P6-24）、回滚（P3-20）中选择，并写明各自的确认要求 |

约束：写工具同样只在命令总线上校验权限，确认机制不能绕过总线；不修改 ADR-007、ADR-010，需要改变其含义时在新 ADR 中说明，由人决定。

## 编号规则

- 卡号：从 `P8-01` 起，取开工时 main 上本目录中的最大编号 + 1，最多到 `P8-99`。
- Flyway 版本号、BS 编号、ADR 编号全局唯一：仍取当时 main 上已分配（含已规划未实现）的最大值 + 1，见 `tasks/P6/EPIC.md`「规划卡的编号规则」。
- 本阶段的卡可以依赖 P6 的卡（例如 `access/Action.java` 或 OpenAPI 串行链上的最后一张），`depends_on` 直接写卡号。
- 确认机制的方向、展开的卡片、依赖关系与共享文件写在本文件，不再写进 `tasks/P6/EPIC.md`。

## 规划结果（P6-48，2026-12-11）

依据：ADR-015（草案，状态“提议”）；`docs/api/mcp.md`；`web/mcp/`（P6-14 ~ P6-16，无状态 Streamable HTTP）；`web/security/ApiKeyAuthenticationFilter`、`SecurityConfig`、`access/ApiKeyService`（P3-05，撤销为硬删除）；`bus/CommandBus`、`CommandContext`（P3-07）；`ontology/ProjectHandle` 与各处理器中的 `pipeline().apply(...)`；`ontology/CreateEntities`、`DeleteEntities`、`Update*Frame`、`MergeEntities`、`RevertRevision`、`ListRevisions`。开工时 main 上 ADR 最大为 ADR-014、编辑器 Flyway 最大为 V14；未完成的卡只有 P7-01 ~ P7-08（不新增 ADR 与 Flyway）。

### 决定（「确认机制的方向」由人在提交前确认；第 5 条中“不传 `scope` 为 `FULL`”与第 13 条已由人于 2026-12-11 决定）

| # | 议题 | 决定 |
|---|---|---|
| 1 | 确认形态 | **两阶段**：MCP 写工具只创建变更提议（`change_proposal` 表），人在 Web 端批准后才执行；MCP 从不直接写，也不提供批准、拒绝、撤回、核对工具。**不采用 elicitation**（无状态传输无法回调，且服务端无法验证是人确认）。 |
| 2 | 参数与执行主体 | 提议参数是命令 `record` 去掉 `projectId` 后的规范 JSON，项目一律取提议行的 `project_id`。批准时重新构造命令，以**批准人**身份调用 `CommandBus.execute`，权限照常在总线上校验。批准命令的 `requiredActions` = `VIEW_PROJECT` ∪ 执行器能从参数确定的动作，权限不足在认领前返回 403；删除在处理器内按实体类型校验，403 时提议退回 `PENDING`；其它失败 → `FAILED(错误码)`。不新增动作，不改 `access/Action.java`。 |
| 3 | 摘要与说明 | 摘要由**服务端根据参数生成**（名称加「」引号、截断到 60 字符，附数量与 IRI），不用代理的文字；代理的说明（≤ 500 字符）单独保存，界面标明“代理提供的说明（未经核实）”并默认折叠。两者只按纯文本显示；参数创建后不可修改。参数与说明中含 `Cc`（`\n`、`\t` 除外）、`Cf`、U+2028 / U+2029 字符时拒绝。 |
| 4 | 状态与并发 | 存储状态 `PENDING` / `EXECUTING` / `APPLIED` / `FAILED` / `REJECTED`；读出另有 `EXPIRED`（过了 `expires_at`）与 `UNKNOWN`（`EXECUTING` 超过 15 分钟）。认领是条件更新，同一提议只有一个批准请求能执行；写回只在 `EXECUTING` 时生效。`UNKNOWN` 由有编辑权限的成员核对为 `APPLIED(修订号)` 或 `FAILED(ABANDONED)`。 |
| 5 | Key 范围 | `api_keys.scope`：`READ`（REST 只读 + MCP 只读）/ `PROPOSE`（另可创建提议）/ `FULL`（现有语义）。已有 Key 迁移为 `FULL`；`POST /api/me/api-keys` 不传 `scope` 时为 `FULL`（人已决定，保持兼容）；Web 端默认选 `READ`，`FULL` 带警告。范围创建后不可修改。 |
| 6 | Key 撤销 | 提议记录所用 Key 的编号（`api_key_id` 不加外键）。批准时 Key 已撤销（含删除用户时的批量撤销）→ 409 `PROPOSAL_KEY_REVOKED`，提议置为 `REJECTED(KEY_REVOKED)`：泄露的 Key 被撤销后，它留下的提议随之作废。Key 名称只显示给提议人，“Key 已撤销”所有人可见。 |
| 7 | 审计 | 提议记录为准（提议人、Key、批准人、结果修订号）；修订 `user_id` 为批准人。来源由批准处理器经总线**显式**传入 `CommandContext`（`CommandOrigin`），只在 `ProjectHandle.apply` 一处给描述追加 ` [MCP proposal <完整提议号>]`；所有 `pipeline().apply` 调用点改为经它调用，架构测试禁止其它类调用 `ChangePipeline.apply`。不改内核、`revisions` 表与修订编解码，不用 `ScopedValue` / `ThreadLocal`。 |
| 8 | 防滥用 | 有效期 24 小时；执行超时 15 分钟；每个提议人每分钟 30 条（各项目合计）；每人每项目待处理 50 条；参数 64 KiB；`/mcp` 请求体 256 KiB（413）；说明 500 字符；创建 ≤ 50 个名称；删除 ≤ 100 个 IRI。计数查库（软上限），多实例下成立。MCP 只读提议工具只返回调用者当前 Key 提出的提议。 |
| 9 | 首批写工具 | `propose_create_entities`（PoC）、`propose_update_entity_frame`、`propose_delete_entities`。**合并实体与回滚首期不开放**（影响面大、需求不明确），以后只需新增执行器与工具。 |
| 10 | 批准语义 | 批准时不要求 head 等于提议时的修订；界面显示“提议基于修订 N，当前修订 M”，由批准人判断。批准请求携带批准人看到的 `expectedHead`，不一致 → 409 `PROPOSAL_VIEW_STALE`（发现过时视图，不是并发控制）。Frame 提议另有 `from` / `to` 乐观并发（`FRAME_CHANGED`）。 |
| 11 | 拒绝、撤回、核对 | 批准、拒绝、撤回、核对接口只接受会话（受 CSRF 保护）或访问令牌。拒绝与核对要求 `EDIT_ONTOLOGY`；撤回只限提议人（总线校验 `VIEW_PROJECT`，处理器检查作者，与评论相同的写法）。提议人有相应权限时可以批准自己的 Key 提出的提议。 |
| 12 | 模块、事务与时钟 | 新 Modulith 模块 **`proposal`**（依赖 `bus`、`access`、`shared`）：提议表、仓储、生命周期命令、执行器接口 `ProposalExecutor`（只做映射：`toCommand`、`requiredActions`、`revisionOf`，不注入总线）；`web` 实现 MCP 工具、各工具的执行器与 REST 控制器。`proposal` 不依赖 `ontology`：提议时的 head 由 `web` 中的工具经 `ListRevisions` 取得后随命令传入。批准处理器不开事务，认领、退回、写回各自独立提交，执行原命令前断言没有活动事务；处理器经 `ObjectProvider<CommandBus>` 取总线。时间一律用数据库 `now()`。 |
| 13 | 凭据能力的检查位置 | 项目内的操作权限仍只在命令总线上校验（ADR-007）；“这类凭据能做什么”放在认证层与 Web 层：Key 的范围按 HTTP 方法限制 REST 写；认证层对访问 `/api/projects/*/proposals/**` 的 API Key 非安全请求返回 403 `API_KEY_NOT_ALLOWED`（先于范围检查，`FULL` 也拒绝），控制器再检查一次。这是对 ADR-007 / ADR-010 的细化，只收窄、不放宽（人已于 2026-12-11 确认）。以后新增 REST 创建提议的接口也必须检查范围。 |

### 不做

elicitation；提议的 SSE / WebSocket 推送（Web 端每 30 秒轮询）；合并 / 回滚工具；按用户或按项目的 Key 范围；修改已有 Key 的范围；“免确认”的工具；MCP 批准、拒绝、撤回、核对工具；移动端批准界面（接口可用，界面不做）；清理历史提议的后台任务；批准前的“试运行”差异预览；按用户限制 Key 数量；按项目合计的待处理上限；Unicode NFC 规范化；提议人重置密码后其待处理提议的处理。

### 展开卡片

| 卡片 | 内容 | 模块 |
|---|---|---|
| P8-01 | **PoC**：提议表 V15、`proposal` 模块壳、`propose_create_entities`、批准接口（拒绝 API Key），附 10 条可量化通过标准 | wp-app/proposal |
| P8-02 | API Key 范围（V16）：`READ` / `PROPOSE` / `FULL`；认证层拒绝 Key 访问提议操作接口，REST 非安全方法按范围限制；提议记录所用 Key，Key 撤销后提议作废 | wp-app/access |
| P8-03 | 命令来源 `CommandOrigin` 经总线显式传递，`ProjectHandle` 统一追加 MCP 提议标记，架构测试限制 `ChangePipeline.apply` 的调用方 | wp-app/bus |
| P8-04 | 提议生命周期：列表与详情（读出 `EXPIRED` / `UNKNOWN`）、拒绝、撤回、核对，批准携带 `expectedHead` | wp-app/proposal |
| P8-05 | 限额与文本检查、`/mcp` 请求体上限、MCP 只读提议工具（只看当前 Key 的提议） | wp-app/proposal |
| P8-06 | 写工具 `propose_update_entity_frame`（五种 Frame，`from` / `to` 乐观并发）与字段差异摘要 | wp-app/web |
| P8-07 | 写工具 `propose_delete_entities`（≤ 100 个 IRI）与只读查询 `DescribeEntities`（摘要列出实体） | wp-app/web |
| P8-08 | Web 端：工具栏待批准提议按钮（徽标、轮询）与抽屉列表 | wp-web |
| P8-09 | Web 端：提议详情（参数预览、折叠的代理说明）与批准 / 拒绝 / 撤回 / 核对 | wp-web |
| P8-10 | Web 端：个人设置中的 API Key 范围选择与显示、撤销提示 | wp-web |
| P8-11 | 端到端验收：PROPOSE Key → MCP 提议 → Web 批准 / 撤回 → 历史中的来源标记；PROPOSE Key 直接写 REST 被拒、调用批准接口被拒；撤销 Key 后提议不能批准 | wp-web |

依赖（`A → B` 表示 B 依赖 A）：P6-48 → P8-01 → P8-02 → P8-03 → P8-04 → P8-05 → P8-06 → P8-07；{P8-04、P7-08} → P8-08 → P8-09；P8-02 → P8-10；{P8-07、P8-09、P8-10} → P8-11。跨阶段：P7-06 → P8-01（**仅** OpenAPI、`ProblemDetailsAdvice`、`ResponseSchemasCustomizer` 串行）；P7-08 → P8-08（**仅** `queryKeys.ts` 等 Web 共享文件串行）。可以并行：P8-05 ~ P8-07 与 P8-08、P8-09；P8-10 与 P8-03 之后的后端卡。

后端卡串行的原因：P8-02 → P8-03 → P8-04 都修改 `ApproveChangeProposal` 或 `McpProposalPocTest`；P8-04 → P8-05 都修改 `ChangeProposalRepository`、`application.yaml`、`mcp.md`；P8-05 → P8-06 → P8-07 都修改 `ProposalTools`、`McpServerConfiguration`、`mcp.md`。

### 共享文件与迁移号（P8）

- 编辑器 Flyway：P8-01 用 **V15**（提议表），P8-02 用 **V16**（`api_keys.scope`），串行 P8-01 → P8-02。P7 不新增迁移，V15 / V16 按「规划卡的编号规则」接在 main 上的 V14 之后。后开工阶段的迁移接在 **P8-02** 之后。
- `docs/02-architecture/overview.md` 第 2 节、`ModularityTest.EXPECTED`、`web` 的 `allowedDependencies`：本阶段只有 **P8-01**（一次性登记 `proposal` 及 `web → proposal`）。P8-03 只在已有的 `ontology → bus`、`proposal → bus` 依赖内修改，P8-07 的 `DescribeEntities` 在 `ontology` 内，都不改模块图。
- `docs/api/openapi.json`、`@wp/api-types`、`OpenApiResponseSchemasTest`、`OpenApiContractTest` 的快照：串行 **P8-01 → P8-02 → P8-04**（P8-01 批准接口；P8-02 API Key 的 `scope`、403 `API_KEY_NOT_ALLOWED` 与 409 `PROPOSAL_KEY_REVOKED`；P8-04 列表、详情、拒绝、撤回、核对与 `expectedHead`）；跨阶段接在 P7-06 之后。P8-03、P8-05 ~ P8-07 不改 OpenAPI。后开工阶段接在 **P8-04** 之后。
- `web/ProblemDetailsAdvice.java`、`web/openapi/ResponseSchemasCustomizer.java`：如需修改，按 OpenAPI 串行链 P8-01 → P8-02 → P8-04，接在 P7-06 之后。
- `docs/api/mcp.md`：串行 **P8-01 → P8-02 → P8-04 → P8-05 → P8-06 → P8-07**。
- `web/mcp/McpServerConfiguration.java`、`web/mcp/ProposalTools.java`：串行 **P8-01 → P8-02 → P8-05 → P8-06 → P8-07**（P8-02 只在 `ProposalTools` 中增加范围检查与 `keyId`）。`web/mcp/McpToolErrors.java`：P8-05。
- `web/security/ApiKeyAuthenticationFilter.java`：P8-01（公开 `isApiKeyAuthentication`）→ P8-02（携带 `keyId` 与 `scope`）。`web/security/SecurityConfig.java`、`web/mcp/McpUserContext.java`、`web/ApiKeyController.java`、`access/ApiKeyService.java` 及其仓储：本阶段只有 **P8-02**。后开工阶段修改 `SecurityConfig` 时接在 **P8-02** 之后。
- `proposal/ApproveChangeProposal`：串行 **P8-01 → P8-02 → P8-03**。`McpProposalPocTest`：**P8-01 → P8-02 → P8-03 → P8-04**。`proposal/CreateChangeProposal`：**P8-01 → P8-02 → P8-05**。`proposal/ChangeProposalRepository`：**P8-01 → P8-02 → P8-04 → P8-05**。`web/ProposalController.java`：**P8-01 → P8-04**。
- `bus/CommandBus.java`、`bus/CommandContext.java`、`ontology/ProjectHandle.java` 与各处理器中的 `pipeline().apply(...)` 调用点：只有 **P8-03**（经 P8-01 → P7-06 接在 P7 新增的保存处理器之后）。之后新写的处理器经 `ProjectHandle.apply` 写修订。
- `backend/wp-app/src/main/resources/application.yaml`（`wp.mcp.*`）：P8-01 写 `ttl`，P8-04 写 `executing-timeout`，P8-05 写其余限额与 `max-request-bytes`，串行。后开工阶段接在 **P8-05** 之后。
- `access/Action.java`、`ProjectRole.java`、`BS10_AccessServiceTest`、`backend/wp-app/pom.xml`、`frontend/wp-web/package.json` 与锁文件：本阶段**不改**，不新增依赖（P8-03 的架构测试用 Spring Modulith 已带来的 ArchUnit）。
- Web：`src/features/proposals/` 串行 **P8-08 → P8-09**；`queryKeys.ts` 中提议相关的键只由 P8-08 改（跨阶段接在 P7-08 之后；后开工阶段的 Web 卡修改 `queryKeys.ts` 时接在 **P8-08** 之后）；`src/features/account/` 只由 P8-10 改；`e2e/mcp/` 与 `playwright.mcp.config.ts` 只由 P8-11 新建。
- 不新增 BS 编号（提议机制不是旧系统行为，由 ADR-015 约定）；ADR 编号为 **ADR-015**（P7 不新增 ADR，P8 是第一个新增 ADR 的阶段）。

### 已知风险（首期接受）

- 限额是“先计数后插入”的软上限，并发时可能略超。
- 批准前检查 Key 与执行之间撤销 Key 的极短窗口不处理。
- 执行写入修订后、写回结果前崩溃，提议停在 `EXECUTING`，15 分钟后读出为 `UNKNOWN`，需要人按提议号到修订历史中核对（P8-04、P8-09）。
- `/api/**` 的 JSON 请求体没有全局大小上限（P7 已记为横切风险）；`/mcp` 由 P8-05 限制为 256 KiB，提议参数的 64 KiB 限制在解析之后检查。
- `FULL` Key 仍可直接调用 REST 写接口；已有 Key 迁移后都是 `FULL`，需要用户自行换成 `PROPOSE` Key（`docs/api/mcp.md` 与 Web 端警告会提示）。

本次拆卡用掉 P8-01 ~ P8-11 十一个编号。跨阶段的串行（例如其它阶段的卡也修改 `openapi.json` 或 Flyway）由后开工的规划卡接在本阶段对应共享文件的最后一张卡之后（见上面加粗的卡号）。
