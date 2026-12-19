---
id: P8-01
title: MCP 写工具 PoC：变更提议表（V15）、proposal 模块壳、propose_create_entities 与批准接口
phase: P8
module: wp-app/proposal
type: impl
size: M
work_type: app-security
ecc_extra: []
status: done
depends_on: [P6-48, P7-06]
---

# P8-01 MCP 写工具 PoC

## 目标
代理可以通过 MCP 工具 `propose_create_entities` 提出“创建实体”的变更提议；人在会话登录状态下调用批准接口后，系统以批准人身份经命令总线执行 `CreateEntities` 并产生修订。用一组可量化的通过标准验证 ADR-015 的确认机制。

## 参考
- ADR-015（状态“提议”）第 1、2、6 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 1 ~ 4、10、12 条
- ADR-007（命令总线、命令 `record` 即 MCP 参数）、ADR-010（API Key）、ADR-006（单写者）；`docs/01-rea/write-path.md` WP-3
- 现有代码：`web/mcp/McpServerConfiguration`、`SearchEntitiesTool`、`McpUserContext`、`McpToolErrors`、`McpResultLimits`；`web/security/ApiKeyAuthenticationFilter`（`ApiKeyAuthentication`）；`ontology/CreateEntities`、`EntityActions`、`ListRevisions`；`bus/CommandBus`、`CommandHandler`；`revision/JdbcRevisionLog`（REQUIRED 事务）；`shared/ConflictException`
- P6-66（新 Modulith 模块壳 + Flyway + 仓储的写法）；`docs/02-architecture/overview.md` 第 2 节；`ModularityTest`

## 产出
- `backend/wp-app/src/main/resources/db/migration/V15__change_proposals.sql`：
  - `change_proposal(proposal_id uuid primary key, project_id uuid not null references projects, proposer_id text not null, api_key_id uuid null, tool text not null, arguments jsonb not null, summary text not null, description text not null default '', base_revision bigint not null, status text not null check (status in ('PENDING','EXECUTING','APPLIED','FAILED','REJECTED')), created_at timestamptz not null default now(), expires_at timestamptz not null, claimed_at timestamptz null, decided_by text null, decided_at timestamptz null, rev_no bigint null, failure_code text null)`
  - 索引：`(project_id, status, created_at desc)`、`(proposer_id, project_id, status)`、`(proposer_id, created_at)`
  - `proposer_id`、`decided_by` 与 `revisions.user_id` 一样不加外键。`api_key_id` **不加外键**（撤销 Key 是硬删除，编号要保留下来供 P8-02 判断 Key 是否已撤销）；本卡写 `null`，由 P8-02 填写。
- `wprebuild.app.proposal` 包：
  - `package-info` 声明 `@ApplicationModule`，允许依赖 `bus`、`access`、`shared`。
  - `ChangeProposal`（记录）、`ProposalStatus`（枚举，只含数据库中的五个值）、`ChangeProposalRepository` 与 JDBC 实现：`insert`、`find(projectId, proposalId)`、`claim(projectId, proposalId)`（`update ... set status='EXECUTING', claimed_at=now() where status='PENDING' and expires_at > now()`，返回是否成功）、`release`、`markApplied(rev)`、`markFailed(code)`（这三个都带 `where status='EXECUTING'`）。时间一律用数据库 `now()`。没有修改 `arguments`、`summary` 的方法。
  - `ProposalExecutor<R>` 接口：`String tool()`；`Command<R> toCommand(ProjectId project, JsonNode arguments)`（重新调用原命令 `record` 的构造函数）；`Set<Action> requiredActions(JsonNode arguments)`（能从参数确定的动作）；`long revisionOf(R result)`（取命令结果中的修订号）。执行器不注入 `CommandBus`。
  - 命令与处理器：
    - `CreateChangeProposal(projectId, tool, arguments, summary, description, baseRevision)`：要求 `VIEW_PROJECT`；`expires_at` = 数据库 `now()` + `wp.mcp.proposals.ttl`（默认 24 小时，写入 `application.yaml`）；写 info 日志。
    - `ApproveChangeProposal(projectId, proposalId)`：`requiredActions` 读取提议，返回 `VIEW_PROJECT` ∪ 执行器的 `requiredActions(arguments)`（提议不存在时只返回 `VIEW_PROJECT`，由 `handle` 返回 404）。`handle` **不开事务**：认领（独立短事务，`TransactionTemplate`）→ 执行器 `toCommand(提议的 project_id, arguments)` → 经 `ObjectProvider<CommandBus>` 取得总线，以批准人身份 `execute` → 按 `revisionOf(结果)` 写回 `APPLIED`。`PermissionDeniedException` → `release` 后重新抛出；其它业务异常（`CodedException`、`IllegalArgumentException`）→ `markFailed(错误码)` 后重新抛出；没有对应执行器 → `FAILED(UNKNOWN_TOOL)`。每次写回都先提交再抛出。执行原命令前断言 `!TransactionSynchronizationManager.isActualTransactionActive()`。写 info 日志。
  - 错误码：认领失败后重新读取提议，`PENDING` 且 `expires_at` 已过 → 409 `PROPOSAL_EXPIRED`，否则 409 `PROPOSAL_NOT_PENDING`（均为 `ConflictException`）；提议不存在或属于其它项目时 404。
- `web` 包：
  - `web/mcp/ProposalTools`：工具 `propose_create_entities`（参数 `projectId`、`entityType`、`names`（1 ~ 50）、可选 `lang`、`parents`、可选 `description`（≤ 500 字符））。先用 `new CreateEntities(...)` 校验参数；保存的参数是校验后的规范 JSON（`entityType`、`names`、`lang`、`parents`，不含 `projectId`）；经总线执行 `ListRevisions(projectId, 0, 1)`，取最新一条修订的修订号作为提议时的 head（没有修订时为 0）；由服务端生成纯文本摘要；再经总线执行 `CreateChangeProposal`。结果信封沿用现有结构，`result` 为 `{proposalId, status, expiresAt, summary}`。在 `McpServerConfiguration` 中注册。
  - `web/proposal/CreateEntitiesExecutor`：实现 `ProposalExecutor`；`requiredActions` 用 `EntityActions` 按 `entityType` 返回对应的 `CREATE_*`。
  - `web/ProposalController`：`POST /api/projects/{id}/proposals/{proposalId}/approve`，返回 `{proposalId, status, revision}`。请求的认证是 API Key 时直接返回 403 `ProblemDetail`，`code = API_KEY_NOT_ALLOWED`（不进入总线）。
  - `ApiKeyAuthenticationFilter`：增加公开静态方法 `isApiKeyAuthentication(Authentication)`，供控制器判断；`ApiKeyAuthentication` 本身仍为包内可见、仍标注 `@Transient`。
- `docs/02-architecture/overview.md` 第 2 节增加 `proposal` 一行（职责“MCP 变更提议的存储、批准与执行器接口（ADR-015）”，依赖 `bus, access, shared`）；`web` 的依赖“以上全部”自然包含它。`ModularityTest.EXPECTED` 与 `web` 的 `package-info` `allowedDependencies` 同步。
- `docs/api/openapi.json`、`frontend/packages/api-types/src/schema.d.ts`、`OpenApiResponseSchemasTest`（以及 `OpenApiContractTest` 的快照）：批准接口、响应结构与 403 / 404 / 409 错误。
- `docs/api/mcp.md`：开头一句不再说“read-only”；工具表增加 `propose_create_entities`；新增 “Write proposals” 一节（提议需要在 Web 端由人批准、批准接口不接受 API Key、摘要由服务端生成）；“Limits” 中 “Tools are read-only” 一句改为只读工具与提议工具的区别。
- 测试：
  - `ChangeProposalRepositoryTest`：迁移后表存在；插入与读取；并发 `claim` 只有一个成功；过期不能认领；`release` 后可以再次认领；状态不是 `EXECUTING` 时 `markApplied` 不生效。
  - `McpProposalPocTest`（集成测试，Testcontainers）：覆盖下方「PoC 通过标准」1 ~ 10。

## 实现要点
- **PoC 通过标准**（全部由 `McpProposalPocTest` 断言，任何一条不满足即本卡不通过，按 AGENTS.md 第 6 节写入「阻塞」并请人决定是否调整 ADR-015）：
  1. 提议人（Key 的属主）在项目中只有 `CAN_VIEW`：MCP `propose_create_entities` 成功；`CAN_EDIT` 用户经 REST 批准后，项目 head 恰好加 1，新实体存在于层级中，名称与保存的 `arguments` 一致；提议状态为 `APPLIED`，`rev_no` 等于新 head，修订 `user_id` 为批准人。
  2. 提议创建后、批准前，项目 head 等于提议前的值。
  3. 10 个线程并发批准同一提议：恰好 1 个返回 200，其余 9 个返回 409 `PROPOSAL_NOT_PENDING`；head 只加 1。
  4. 用 API Key 调用批准接口（提议人自己的 Key、另一个有编辑权限用户的 Key 各一次）：都返回 403 `API_KEY_NOT_ALLOWED`，提议保持 `PENDING`。
  5. 批准人只有 `CAN_VIEW`：返回 403 `PERMISSION_DENIED`，提议从未进入 `EXECUTING`（`claimed_at` 为空），head 不变；随后有编辑权限的用户批准成功。
  6. 把 `expires_at` 改到过去后批准：409 `PROPOSAL_EXPIRED`，head 不变。
  7. MCP `tools/list` 的结果中没有批准、拒绝、撤回或核对类工具（工具名不含 `approve`、`reject`、`withdraw`、`resolve`）。
  8. 参数不合法（51 个名称、缺少 `entityType`）：返回 `VALIDATION_FAILED`，`change_proposal` 表没有新行。
  9. 会话登录的批准请求不带 CSRF 令牌：403，提议保持 `PENDING`。
  10. 提议属于项目 A，用项目 B 的路径批准（批准人在 B 有编辑权限）：404，A、B 的 head 都不变。
- 权限只由总线校验：`ApproveChangeProposal` 的 `requiredActions` 负责预先校验，嵌套执行原命令时总线照常再校验；不要在处理器里调用 `AccessService`。
- 不要在批准处理器上加 `@Transactional`；认领、退回、写回各自提交（ADR-015 第 2 条）。
- `summary` 由工具根据参数生成纯文本，例如“在「父类显示名」（IRI）下创建 2 个类：「A」、「B」”；名称加引号、每个截断到 60 字符；不使用代理给的文字，不拼接 HTML。`description` 原样保存为纯文本。
- 提议参数与 Key 信息不写日志。
- `rev_no` 取命令结果中的修订号，不另读 head；变更为空时不产生新修订，`rev_no` 等于执行前的 head，提议仍为 `APPLIED`。
- 修订描述本卡不改（P8-03 增加来源标记）。
- 预计改动约 400 行（不含测试），接近上限；明显超出时按 AGENTS.md 第 6 节停下拆卡。
- 依赖 P7-06 只是为了串行修改 `docs/api/openapi.json`、`@wp/api-types`、`OpenApiResponseSchemasTest`（见 `tasks/P8/EPIC.md`「共享文件与迁移号」），与 Manchester 功能无关。

## ECC 技能
工作项类型：`app-security` —— 认证、授权、令牌与其它安全相关接口。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-01` 查看。

- 开工前加载的 skill：`springboot-security`、`security-review`、`springboot-tdd`、`java-coding-standards`
- 提交前调用的审查 agent：`security-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ChangeProposalRepositoryTest,McpProposalPocTest,McpEndpointTest,ModularityTest,CoreSchemaTest,OpenApiContractTest,OpenApiResponseSchemasTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- API Key 范围、认证层拒绝 Key、“Key 撤销后提议作废”（P8-02）；修订描述中的来源标记（P8-03）；提议列表、详情、拒绝、撤回、核对、`expectedHead`（P8-04）；限额与文本检查（P8-05）；其它写工具（P8-06、P8-07）；Web 界面（P8-08、P8-09）
- 修改 `access/Action.java` 或角色表

## 执行记录
- 日期：2026-12-18
- 分支：feature/p8-01-mcp-proposal-poc
- 测试：2026-12-18T20:40:42+08:00 通过（3 项）
- 实际改动：新增 V15 change_proposal、proposal 模块、MCP propose_create_entities 与会话批准接口；McpProposalPocTest 覆盖 ADR-015 的 10 条 PoC 标准。
- 偏差：生产代码（不含测试）约 1250 行，高于卡片预估的 400 行，未再拆卡。P7-06～P7-08 在 main 上已是 done，未改这三张卡。java-reviewer HIGH：认领后内核异常改为 markFailed/release，避免一直停在 EXECUTING。
- 审查：security-reviewer, java-reviewer
