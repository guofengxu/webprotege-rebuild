---
id: P8-05
title: 提议限额与文本检查：按提议人限速、待处理上限、参数大小、不可见字符拒绝、/mcp 请求体上限，MCP 只读提议工具
phase: P8
module: wp-app/proposal
type: impl
size: M
work_type: app-service
ecc_extra: [security]
status: done
depends_on: [P8-04]
---

# P8-05 提议限额、文本检查与只读提议工具

## 目标
代理不能用大量提议、超大参数或不可见字符干扰审批人；`/mcp` 拒绝超大请求体。代理可以通过 MCP 查询自己用当前 Key 提出的提议的状态。

## 参考
- ADR-015（状态“提议”）第 1、3、5 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 3、8 条
- P8-01 / P8-02 / P8-04 的 `CreateChangeProposal`、`ChangeProposalRepository`（索引 `(proposer_id, created_at)`、`(proposer_id, project_id, status)`）、`ProposalState` 读出规则、`ProposalTools`
- 现有代码：`web/mcp/McpServerConfiguration`、`McpToolErrors`、`McpResultLimits`；`shared` 中的业务异常基类；`application.yaml` 中 `wp.mcp.*`

## 产出
- `proposal/ProposalProperties`（`@ConfigurationProperties("wp.mcp.proposals")`）：`ttl`（24h）、`executingTimeout`（15m）、`ratePerMinute`（30）、`maxPending`（50）、`maxArgumentBytes`（65536）。P8-01、P8-04 中读取 `ttl` 与 `executing-timeout` 的地方改为使用它。
- `CreateChangeProposal` 处理器在写入前依次检查：
  - 序列化后的 `arguments` 超过 `maxArgumentBytes` → `VALIDATION_FAILED`；
  - `ProposalTextPolicy` 不通过 → `VALIDATION_FAILED`；
  - 同一提议人在最近一分钟内创建的提议数（全部项目合计，用数据库 `now()`）达到 `ratePerMinute` → `ProposalRateLimitedException`（`code = PROPOSAL_RATE_LIMITED`，在 `proposal` 中定义，继承现有业务异常基类）；
  - 同一提议人在该项目中未过期的 `PENDING` 提议数达到 `maxPending` → 409 `PROPOSAL_PENDING_LIMIT`（`ConflictException`）。`EXECUTING`、`UNKNOWN`、已过期的提议不计入。
- `proposal/ProposalTextPolicy`：递归检查 `arguments` 中的全部字符串值与 `description`；含 Unicode 类别 `Cc`（`\n`、`\t` 除外）、`Cf`、U+2028、U+2029 的字符时拒绝。
- `proposal/ListOwnKeyProposals(projectId, apiKeyId, state)` 查询：要求 `VIEW_PROJECT`；只返回 `proposer_id` 为当前用户且 `api_key_id` 为给定 Key 的提议，最新 50 条；结果含提议号、工具、摘要、读出状态、`rev_no`、`failure_code`、创建与过期时间，不含参数与说明。
- `web/mcp/ProposalTools`：只读工具 `list_change_proposals`（`projectId`、可选 `state`）与 `get_change_proposal`（`projectId`、`proposalId`），Key 编号取自 `McpUserContext`；其它 Key 或其它用户的提议一律按不存在处理。
- `web/mcp/McpToolErrors`：`ProposalRateLimitedException` → `isError`，`code = PROPOSAL_RATE_LIMITED`。
- `web/mcp/McpRequestSizeFilter`：`/mcp` 请求体超过 `wp.mcp.max-request-bytes`（默认 262144）时返回 413；先看 `Content-Length`，没有时包装输入流计数，读到上限即中止。在 `McpServerConfiguration` 中用 `FilterRegistrationBean` 注册，顺序在 Spring Security 过滤链之前（未认证的超大请求也不读完）。
- `backend/wp-app/src/main/resources/application.yaml`：上述默认值。
- `docs/api/mcp.md`：「Limits」一节写明各项限额与错误码；工具表增加两个只读提议工具。
- 测试：
  - `ProposalLimitsTest`：同一提议人一分钟内第 31 个提议 → `PROPOSAL_RATE_LIMITED`，另一提议人不受影响；同一项目第 51 个待处理提议 → 409 `PROPOSAL_PENDING_LIMIT`，把其中一个改为过期后可以再创建；65537 字节的参数 → `VALIDATION_FAILED`；被拒绝的请求都不写入 `change_proposal`。
  - `ProposalTextPolicyTest`：U+202E、U+200B、U+0007、U+2028 被拒绝（名称、IRI 以外的字符串与 `description` 各一例）；`\n`、`\t`、中文与表情符号通过。
  - `McpRequestSizeFilterTest`：262145 字节的 `/mcp` 请求（带与不带 `Content-Length`、不带 Key）→ 413；正常请求不受影响。
  - `McpProposalReadToolsTest`：Key A 能查到自己的提议与读出状态；同一用户的 Key B、其他用户都查不到 A 的提议；`tools/list` 含两个只读工具，仍然没有批准、拒绝、撤回或核对类工具。

## 实现要点
- 限额是软限额：计数与写入之间不加锁，并发时可能略超（ADR-015 第 5 条）；不要为此加表锁或咨询锁。
- 文本检查放在 `CreateChangeProposal`，所有写工具共用，工具里不重复实现；摘要由服务端生成，不受影响。
- 只读工具复用 P8-04 的状态读出规则，不另写一套。
- 413 由过滤器直接返回，不进入 MCP SDK，也不经过 `McpToolErrors`。
- 本卡不改 OpenAPI（没有新的 REST 接口）。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-05` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`security-review`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`security-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProposalLimitsTest,ProposalTextPolicyTest,McpRequestSizeFilterTest,McpProposalReadToolsTest,McpProposalPocTest,McpEndpointTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 按用户限制 Key 数量；按项目合计的待处理上限；Unicode NFC 规范化
- `/api/**` 的请求体大小限制
- 其它写工具（P8-06、P8-07）

## 执行记录
- 日期：2026-12-19
- 分支：feature/p8-05-proposal-limits
- 测试：2026-12-19T21:34:49+08:00 通过（3 项）
- 实际改动：按提议人限速、待处理上限、参数字节与不可见字符检查写入前拒绝；/mcp 超大请求体在认证前 413；MCP 增加 list_change_proposals 与 get_change_proposal，仅返回当前用户当前 Key 的提议。
- 偏差：更新 McpHistoryToolsTest 的 EXPECTED_TOOLS，使其与 mcp.md 及 tools/list 中新增的两个只读工具一致。
- 审查：java-reviewer, code-reviewer, security-reviewer
