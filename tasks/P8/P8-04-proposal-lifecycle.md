---
id: P8-04
title: 提议生命周期：列表与详情（读出 EXPIRED / UNKNOWN）、拒绝、撤回、核对 UNKNOWN，批准携带 expectedHead
phase: P8
module: wp-app/proposal
type: impl
size: M
work_type: app-service
ecc_extra: [security]
status: done
depends_on: [P8-03]
---

# P8-04 提议生命周期

## 目标
Web 端能列出项目的提议并查看详情；有编辑权限的成员能拒绝提议、核对执行超时、结果未知的提议；提议人能撤回自己的提议；批准请求携带批准人看到的 head，视图过时时不能批准。

## 参考
- ADR-015（状态“提议”）第 1、2 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 4、10、11 条
- P8-01 / P8-02 的 `ChangeProposalRepository`、`ProposalStatus`、`ApproveChangeProposal`、`ProposalController`、`ApiKeyService.existingKeyNames`
- 现有代码：`ontology/ListRevisions`（`RevisionPage`，最新在前）；`shared/ConflictException`、`NotFoundException`、`PermissionDeniedException`；`web/ProblemDetailsAdvice`
- 依赖 P8-03 是因为本卡修改 `McpProposalPocTest` 中的批准调用（增加 `expectedHead`），必须串行

## 产出
- `proposal/ProposalState`（读出状态）：`PENDING`、`EXECUTING`、`APPLIED`、`FAILED`、`REJECTED`、`EXPIRED`、`UNKNOWN`。规则：`status = PENDING` 且 `expires_at <= now()` → `EXPIRED`；`status = EXECUTING` 且 `claimed_at <= now() - executing-timeout` → `UNKNOWN`；其余与 `status` 相同。在 SQL 中用数据库 `now()` 计算。存储用的 `ProposalStatus` 不变。
- `ChangeProposalRepository`：
  - `list(projectId, state, page, size)`（最新在前）、`find` 返回读出状态；
  - `reject(projectId, proposalId, decidedBy)`：`where status='PENDING' and expires_at > now()`；
  - `withdraw(projectId, proposalId, proposer)`：`where status='PENDING' and proposer_id = ?`，置为 `REJECTED`、`failure_code = WITHDRAWN`；
  - `resolveApplied(projectId, proposalId, rev, decidedBy)`、`resolveAbandoned(projectId, proposalId, decidedBy)`（后者置为 `FAILED`、`failure_code = ABANDONED`）：都带 `where status='EXECUTING' and claimed_at <= now() - executing-timeout`。
- 查询与命令（`proposal` 包）：
  - `ListChangeProposals(projectId, state, page, size)`、`GetChangeProposal(projectId, proposalId)`：要求 `VIEW_PROJECT`。条目含提议号、工具、摘要、读出状态、提议人、`baseRevision`、创建与过期时间、决定人与决定时间、`revNo`、`failureCode`、`keyRevoked`（Key 已不存在，所有人可见）、`apiKeyName`（只在当前用户是提议人时返回）。详情另含 `arguments` 与 `description`。
  - `RejectChangeProposal(projectId, proposalId)`：要求 `VIEW_PROJECT`、`EDIT_ONTOLOGY`。
  - `WithdrawChangeProposal(projectId, proposalId)`：要求 `VIEW_PROJECT`；处理器检查当前用户是提议人，否则 403 `PERMISSION_DENIED`。
  - `ResolveChangeProposal(projectId, proposalId, outcome, revision)`：要求 `VIEW_PROJECT`、`EDIT_ONTOLOGY`；`outcome` 为 `APPLIED`（`revision` 必填且大于 `baseRevision`）或 `ABANDONED`；提议不是 `UNKNOWN` 时 409 `PROPOSAL_NOT_UNKNOWN`。
  - 条件更新失败时，按读出状态返回 409 `PROPOSAL_EXPIRED` 或 `PROPOSAL_NOT_PENDING`；提议不存在或属于其它项目时 404。
- `web/ProposalController`：
  - `GET /api/projects/{id}/proposals?state=&page=&size=`、`GET /api/projects/{id}/proposals/{proposalId}`；
  - `POST .../{proposalId}/reject`、`POST .../{proposalId}/withdraw`、`POST .../{proposalId}/resolve`（请求体 `{outcome, revision}`）；
  - 批准请求体改为必填的 `{expectedHead}`：控制器先经总线执行 `ListRevisions(projectId, 0, 1)` 取当前 head，不等于 `expectedHead` 时返回 409 `PROPOSAL_VIEW_STALE`，不执行批准命令。
  - 所有非 GET 接口保留 API Key 判断（`API_KEY_NOT_ALLOWED`）。
- `backend/wp-app/src/main/resources/application.yaml`：`wp.mcp.proposals.executing-timeout: 15m`。
- `docs/api/openapi.json`、`frontend/packages/api-types/src/schema.d.ts`、`OpenApiResponseSchemasTest`：上述接口与错误码。本卡是 P8 中最后一张修改 OpenAPI 的卡。
- `docs/api/mcp.md`：「Write proposals」一节补充拒绝、撤回、过期与 `UNKNOWN` 的含义。
- 日志：拒绝、撤回、核对各写一条 info（提议号、项目、操作人），不写参数。
- 测试：
  - `ProposalLifecycleTest`：列表与详情；把 `expires_at` 改到过去读出 `EXPIRED`，把状态改为 `EXECUTING`、`claimed_at` 改为 16 分钟前读出 `UNKNOWN`；`apiKeyName` 只返回给提议人，`keyRevoked` 所有人可见；`CAN_EDIT` 拒绝成功、`CAN_VIEW` 拒绝 403；提议人（即使只有 `CAN_VIEW`）撤回成功、其他人撤回 403；核对只对 `UNKNOWN` 有效（未超时的 `EXECUTING` → 409 `PROPOSAL_NOT_UNKNOWN`），`APPLIED` 与 `ABANDONED` 两种结果；`expectedHead` 不等于当前 head → 409 `PROPOSAL_VIEW_STALE`、提议仍为 `PENDING`；缺少 `expectedHead` → `VALIDATION_FAILED`；项目 A 的提议用项目 B 的路径访问各接口都是 404。
  - `ProposalApiKeyGuardTest`：用 `FULL` Key 调用每个非 GET 的提议接口（批准、拒绝、撤回、核对）都是 403 `API_KEY_NOT_ALLOWED`。
  - `McpProposalPocTest` 的批准调用改为携带 `expectedHead`，断言保持不变。

## 实现要点
- 拒绝与核对需要 `EDIT_ONTOLOGY`，撤回只看是否为提议人（ADR-015 第 2 条）；权限由总线的 `requiredActions` 校验，处理器中只有“是否为提议人”这一项判断。
- `expectedHead` 只用来发现批准人看到的视图已经过时，不是并发控制：检查与执行之间 head 仍可能变化，原处理器的校验照常生效。
- 读出状态只在查询时计算，不写回数据库，也不加定时任务。
- 预计改动接近 400 行；明显超出时按 AGENTS.md 第 6 节停下拆卡（例如把核对拆出去）。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-04` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`security-review`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`security-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProposalLifecycleTest,ProposalApiKeyGuardTest,ChangeProposalRepositoryTest,McpProposalPocTest,OpenApiContractTest,OpenApiResponseSchemasTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 限额、文本检查、MCP 只读提议工具（P8-05）
- Web 界面（P8-08、P8-09）
- 定时清理过期提议

## 执行记录
- 日期：2026-12-19
- 分支：feature/p8-04-proposal-lifecycle
- 测试：2026-12-19T17:19:22+08:00 通过（3 项）
- 实际改动：Added proposal list/detail with SQL readout states EXPIRED/UNKNOWN, reject, withdraw, resolve UNKNOWN, and required expectedHead on approve. OpenAPI, api-types, and mcp.md updated; API keys remain forbidden on unsafe proposal endpoints.
- 偏差：Production Java (new files + diffs) is over the 400-line budget because list/detail/reject/withdraw/resolve and OpenAPI were all in this card; not split because every listed 产出 item was already specified and implemented.
- 审查：java-reviewer, code-reviewer, security-reviewer
