---
id: P8-02
title: API Key 范围（V16）：READ / PROPOSE / FULL，认证层拒绝 Key 访问提议操作接口，提议记录所用 Key，Key 撤销后提议作废
phase: P8
module: wp-app/access
type: impl
size: M
work_type: app-security
ecc_extra: []
status: done
depends_on: [P8-01]
---

# P8-02 API Key 范围与提议所用 Key

## 目标
每把 API Key 有一个范围：`READ` 只能读、`PROPOSE` 能读并能通过 MCP 创建提议、`FULL` 保持现有的全部权限。给代理用的 `PROPOSE` Key 不能绕过确认直接调用 REST 写接口；任何范围的 Key 都不能调用提议的批准、拒绝、撤回与核对接口。提议记录所用的 Key；Key 被撤销（含删除用户时的批量撤销）后，它提出的待处理提议不能再批准。

## 参考
- ADR-015（状态“提议”）第 1、2、3 条与「与已接受 ADR 的关系」；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 5、6、13 条
- ADR-010（API Key 只存摘要、免 CSRF）；P3-05（Key 没有范围）；P6-29 / P6-52（删除用户时 `revokeAll`）
- 现有代码：`access/ApiKeyService`、`JdbcApiKeyRepository`、`ApiKeyInfo`、`IssuedKey`；`web/ApiKeyController`；`web/security/ApiKeyAuthenticationFilter`、`SecurityConfig`；`web/mcp/McpUserContext`；P8-01 的 `ProposalTools`、`CreateChangeProposal`、`ApproveChangeProposal`、`ProposalController`
- `docs/api/mcp.md`「Security」一节

## 产出
- `backend/wp-app/src/main/resources/db/migration/V16__api_key_scopes.sql`：`api_keys` 增加 `scope text not null default 'FULL' check (scope in ('READ','PROPOSE','FULL'))`。已有 Key 因默认值成为 `FULL`。
- `access`：
  - `ApiKeyScope` 枚举（`READ`、`PROPOSE`、`FULL`），方法 `allowsUnsafeRest()`（只有 `FULL`）、`allowsProposals()`（`PROPOSE`、`FULL`）。
  - `ApiKeyService.issue(UserId, String name, ApiKeyScope scope)`；原两参数方法删除或委托为 `FULL`（以调用点最少的改法为准）。
  - `ApiKeyService.authenticate` 返回 `Optional<AuthenticatedKey>`（`keyId`、`userId`、`scope`），调用点同步修改。
  - `ApiKeyService.existingKeyNames(Set<UUID> keyIds)`：返回其中仍然存在的 Key 的 `keyId → name`，不限属主；供 `proposal` 判断 Key 是否已撤销（本卡）与显示 Key 名称（P8-04）。
  - `ApiKeyInfo`、`IssuedKey` 增加 `scope`；`JdbcApiKeyRepository` 读写该列。
- `proposal`：
  - `CreateChangeProposal` 增加必填的 `apiKeyId` 并写入 `change_proposal.api_key_id`。
  - `ApproveChangeProposal` 的处理器在认领之前调用 `existingKeyNames`：提议的 `api_key_id` 为空或 Key 已不存在 → 在独立事务中用条件更新把提议从 `PENDING` 置为 `REJECTED`（`failure_code = KEY_REVOKED`，`decided_by` 为本次批准人，`decided_at` 为数据库 `now()`），提交后抛出 409 `PROPOSAL_KEY_REVOKED`。
- `web`：
  - `ApiKeyAuthenticationFilter.ApiKeyAuthentication` 携带 `keyId` 与 `scope`，提供静态方法从当前认证中取出它们。
  - `SecurityConfig`（`/api/**` 过滤链），按以下顺序判断：
    1. API Key 认证的非安全方法请求（`POST`、`PUT`、`PATCH`、`DELETE`）访问 `/api/projects/*/proposals/**`：403 `ProblemDetail`，`code = API_KEY_NOT_ALLOWED`，与 Key 的范围无关（`FULL` 也拒绝）。
    2. API Key 认证且范围不允许非安全方法时，其它 `POST`、`PUT`、`PATCH`、`DELETE`：403 `ProblemDetail`，`code = API_KEY_SCOPE`。
    3. GET、HEAD 不受影响。
  - `ProposalController` 中 P8-01 写的 `API_KEY_NOT_ALLOWED` 判断保留，作为第二道检查。
  - `ApiKeyController`：`POST /api/me/api-keys` 请求体增加可选 `scope`，**不传时为 `FULL`**（人已于 2026-12-11 决定，保持现有客户端兼容）；列表与创建响应返回 `scope`。
  - `McpUserContext` 额外放入 `keyId` 与 `scope`；`ProposalTools` 在创建提议前检查 `scope.allowsProposals()`，不满足时返回 `isError`、`code = API_KEY_SCOPE`；创建提议时传入 `keyId`。
- `docs/api/openapi.json`、`frontend/packages/api-types/src/schema.d.ts`、`OpenApiResponseSchemasTest`：API Key 请求与响应中的 `scope`；批准接口的 403 `API_KEY_NOT_ALLOWED` 与 409 `PROPOSAL_KEY_REVOKED`。
- `docs/api/mcp.md`：「Security」一节改写为三种范围的说明；建议给代理新建 `PROPOSE` Key，并把已有的代理 Key（迁移后都是 `FULL`）换成 `PROPOSE` Key；说明 `FULL` Key 仍能直接调用 REST 写接口、不经过确认；说明撤销 Key 会作废它的待处理提议；删除 “Scoped or read-only API keys are not available yet”。
- 测试：
  - `ApiKeyScopeTest`：迁移后已有 Key 为 `FULL`；创建时不传 `scope` 得到 `FULL`；三种范围分别对一个 GET 接口与一个 POST 接口的结果（`READ` / `PROPOSE` 的 POST 为 403 `API_KEY_SCOPE`，`FULL` 不变）；`READ`、`PROPOSE`、`FULL` 三种 Key 调用批准接口都是 403 `API_KEY_NOT_ALLOWED`（不是 `API_KEY_SCOPE`）；会话与 Bearer 令牌的请求不受影响；`READ` Key 调用 `propose_create_entities` 得到 `API_KEY_SCOPE`，`PROPOSE` Key 成功且提议记录了 `api_key_id`。
  - `ProposalKeyRevocationTest`：`PROPOSE` Key 提议后撤销该 Key，再用会话批准 → 409 `PROPOSAL_KEY_REVOKED`，重新读取提议为 `REJECTED`、`failure_code = KEY_REVOKED`（证明状态已提交），head 不变；删除提议人（`revokeAll`）后同样如此；Key 仍在时批准成功。
  - 已有 `ApiKeyTest`、`McpEndpointTest`、`McpProposalPocTest` 保持通过（PoC 测试中的提议改为经 `PROPOSE` Key 创建）。

## 实现要点
- 本卡只在认证层与 Web 层收窄凭据的能力；项目内的操作权限仍只在命令总线上校验，不要把范围或 Key 编号传进 `AccessService`（ADR-015「与已接受 ADR 的关系」，人已于 2026-12-11 确认）。
- 会话与 Bearer 访问令牌的请求不受范围影响。同时带 Bearer 与 API Key 时以 Bearer 为准（现有过滤器顺序），不改。
- `ApiKeyAuthentication` 仍标注 `@Transient`，不要把范围放进 servlet 会话。
- 范围在创建后不可修改（需要不同范围时新建 Key）；本卡不提供修改接口。
- 范围按 HTTP 方法判断，前提是 `/api/**` 中没有带副作用的 GET。开工时用 `grep -rn "@GetMapping" backend/wp-app/src/main/java` 逐个确认；发现 GET 会改变数据时按 AGENTS.md 第 6 节写入「阻塞」。
- `existingKeyNames` 只返回名称，不返回摘要与属主；日志中不写 Key 明文与摘要。
- P8-01 与本卡之间创建的提议没有 `api_key_id`，按上面的规则同样不能批准（只会出现在开发库中）。
- 检查 Key 与执行之间撤销的极短窗口不处理（ADR-015 第 3 条）。

## ECC 技能
工作项类型：`app-security` —— 认证、授权、令牌与其它安全相关接口。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-02` 查看。

- 开工前加载的 skill：`springboot-security`、`security-review`、`springboot-tdd`、`java-coding-standards`
- 提交前调用的审查 agent：`security-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ApiKeyScopeTest,ProposalKeyRevocationTest,ApiKeyTest,McpEndpointTest,McpProposalPocTest,CoreSchemaTest,OpenApiContractTest,OpenApiResponseSchemasTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- Web 端的范围选择界面（P8-10）
- 修改已有 Key 的范围；按用户或按项目的范围；移动端访问令牌的范围
- 提议列表与详情中显示 Key 名称、Key 是否已撤销（P8-04）；拒绝、撤回、核对接口本身（P8-04）

## 执行记录
- 日期：2026-12-19
- 分支：feature/p8-02-api-key-scopes
- 测试：2026-12-19T14:39:36+08:00 通过（3 项）
- 实际改动：Flyway V16 为 API Key 增加 READ/PROPOSE/FULL；认证层拒绝 Key 访问提议操作与非 FULL 的 REST 写；提议记录 api_key_id，Key 撤销后待处理提议置为 REJECTED/KEY_REVOKED。
- 偏差：无
- 审查：security-reviewer, java-reviewer
