---
id: P10-04
title: /mcp 按请求体中的项目 ID 转发：缓冲 JSON-RPC 请求体，tools/call 的 projectId 由另一实例持有时转发给持有者
phase: P10
module: wp-app/cluster
type: impl
size: S
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-03]
---

# P10-04 `/mcp` 按项目转发

## 目标
MCP 客户端连到任意实例调用工具，读工具与提议工具都在项目的持有者上执行；不需要项目的调用（初始化、`tools/list`、跨项目查询）在收到它的实例上处理。无法路由、在本地遇到“项目在别处”的调用返回可识别的工具错误，而不是笼统的内部错误。

## 参考
- ADR-017 第 2 条（`/mcp`）
- P10-03 的 `ProjectRoutingFilter`、`ClusterDirectory`、`OwnerForwarder`（本卡复用，增加“请求体已缓冲”的入口）
- P8-05 的 `web/mcp/McpRequestSizeFilter`（`wp.mcp.max-request-bytes`，默认 262144，注册在 Spring Security 之前）
- `web/mcp/McpToolErrors`（工具错误的统一出口）；`docs/api/mcp.md`（工具参数中的 `projectId`）

## 产出
- `cluster/McpRoutingFilter`（`enabled=true` 时注册；路径 `/mcp`；方法 POST；顺序在 `McpRequestSizeFilter` **之后**、`ClusterFilterOrder.ROUTING` 允许的范围内、Spring Session 与 Spring Security 之前）：
  - 把请求体读入内存（大小已由 `McpRequestSizeFilter` 限制；本过滤器再以 `wp.mcp.max-request-bytes` 为上限防御，超出 → 413），用 Jackson（已有依赖）解析；
  - 只有当请求体是单个 JSON 对象、`method = "tools/call"`、`params.arguments.projectId` 是 UUID 字符串时才取项目 ID；其它情况（数组、通知、其它方法、没有或格式错误的 `projectId`、JSON 解析失败）→ 用已缓冲的请求体放行，由现有处理返回结果或错误；
  - 取到项目 ID 后与 `ProjectRoutingFilter` 的判断相同（只查询、不抢占）：本地持有、带跳数请求头或没有可转发的持有者 → 放行；`forwardTarget` 有值 → 用已缓冲的请求体转发；
  - 放行时用基于字节数组、可从头读取的 `HttpServletRequestWrapper`（`ContentCachingRequestWrapper` 只缓存已读部分，不满足“下游从头读”）；
  - 因请求体不是可路由形式而在本地处理时，计入 `wp.cluster.mcp.unrouted`（tag `reason` = `batch` / `notification` / `method` / `no_project` / `parse_error`）。
- `cluster/OwnerForwarder`：增加接受字节数组请求体的转发方法，其余行为与失败语义不变。
- `web/mcp/McpToolErrors`：`ProjectOwnedElsewhereException` 与 `ProjectFencedException` 映射为工具错误，结构化内容带 `code`（`PROJECT_OWNED_ELSEWHERE` / `PROJECT_MOVING`）与 `retryAfterSeconds`；`docs/api/mcp.md` 的错误说明同步增加这两个代码。
- 测试 `McpRoutingFilterTest`：
  - `tools/call` 且 `projectId` 由另一实例持有 → 转发，转发的请求体与原始字节完全相同；
  - `projectId` 本地持有 → 放行，下游读到完整请求体；
  - `initialize`、`tools/list`、JSON 数组、非法 JSON、`projectId` 不是 UUID → 放行，下游读到完整请求体，`wp.cluster.mcp.unrouted` 按原因计数；
  - 超过上限 → 413，不解析；
  - 带 `X-WP-Cluster-Hop` → 放行，不查询目录；不调用 `acquire`。
- 测试 `McpOwnedElsewhereErrorTest`：工具处理中抛 `ProjectOwnedElsewhereException` → 工具错误带 `PROJECT_OWNED_ELSEWHERE` 与重试秒数。
- 测试 `ForwardedMcpTest`（两个上下文，Testcontainers，API Key）：连到不持有项目的实例调用一个读工具（例如搜索实体），结果与直接连到持有者一致；持有者上的 `wp.command` 计数增加，非持有者上不增加。

## 实现要点
- 只缓冲 `/mcp`；REST 请求仍由 P10-03 流式转发，不读请求体。
- `web/mcp/` 下只改 `McpToolErrors`；`McpServerConfiguration` 与各工具类不改。过滤器在 `cluster` 中注册，顺序值相对于 `McpRequestSizeFilter` 的注册顺序确定（开工时查看 P8-05 的实现取值，并在测试中断言顺序）。
- MCP 的流式 HTTP 响应（如有 SSE 形式）同样由 `OwnerForwarder` 逐块写回。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-04` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='McpRoutingFilterTest,McpOwnedElsewhereErrorTest,ForwardedMcpTest,ProjectRoutingFilterTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 多实例下的 MCP 部署说明（写进 P10-11 的运维文档）
- JSON-RPC 批量请求的拆分转发（首期在本地处理）

## 执行记录
- 日期：2026-12-27
- 分支：feature/p10-04-mcp-request-routing
- 测试：2026-12-27T15:36:08+08:00 通过（3 项）
- 实际改动：McpRoutingFilter buffers POST /mcp, forwards tools/call by projectId to the lease holder with the original bytes, and maps PROJECT_OWNED_ELSEWHERE / PROJECT_MOVING to MCP tool errors with retryAfterSeconds.
- 偏差：无
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
