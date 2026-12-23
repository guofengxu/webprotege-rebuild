---
id: P8-11
title: MCP 写工具端到端验收：PROPOSE Key → MCP 提议 → Web 批准与拒绝 → 修订历史中的来源标记
phase: P8
module: wp-web
type: impl
size: M
work_type: e2e
ecc_extra: []
status: done
depends_on: [P8-07, P8-09, P8-10]
---

# P8-11 MCP 写工具端到端验收

## 目标
用 Playwright 驱动真实浏览器和 `with-web` 打出的单个可执行 jar，走完“创建 `PROPOSE` Key → 代理通过 MCP 提出修改 → 人在 Web 端批准或拒绝 → 修订历史显示来源”的完整流程，并验证 `PROPOSE` Key 不能直接调用 REST 写接口。

## 参考
- ADR-015（状态“提议”）；`tasks/P8/EPIC.md`「规划结果（P6-48）」
- P4-17（`e2e/m4/`、`playwright.m4.config.ts`、`e2e/m4/start-backend.mjs` 的启动方式）
- `docs/api/mcp.md`（工具名、参数、结果信封）

## 产出
- `frontend/wp-web/playwright.mcp.config.ts`：`testDir: "e2e/mcp"`，`webServer` 复用 `node e2e/m4/start-backend.mjs`。
- `frontend/wp-web/e2e/mcp/mcp-proposals.spec.ts`，步骤：
  1. 管理员登录，建项目，在个人设置中创建一把 `PROPOSE` Key（经界面）。
  2. 测试代码用该 Key 直接向 `/mcp` 发 JSON-RPC `tools/call`：`propose_create_entities` 一次、`propose_update_entity_frame` 一次、`propose_delete_entities` 一次。
  3. 界面中工具栏徽标显示 3；打开抽屉，批准“创建”与“修改 Frame”，撤回“删除”（管理员本人是提议人，界面显示“撤回”；“拒绝”由 P8-04、P8-09 的测试覆盖）。
  4. 层级与 Frame 显示新的内容；修订历史中两条新修订的描述带 ` [MCP proposal ` 标记，提交人为批准人；被撤回的提议中的实体仍在。
  5. 用同一把 Key 直接 `POST` 一个 REST 写接口 → 403 `API_KEY_SCOPE`；用该 Key 调用批准接口 → 403 `API_KEY_NOT_ALLOWED`。
  6. 用 MCP `get_change_proposal` 查询三条提议，状态分别为 `APPLIED`、`APPLIED`、`REJECTED`。
  7. 再用该 Key 提出一条 `propose_create_entities`，然后在个人设置中撤销这把 Key：抽屉中该提议显示“Key 已撤销”、没有批准按钮；用会话直接调用批准接口 → 409 `PROPOSAL_KEY_REVOKED`，层级中没有新实体。
- `frontend/wp-web/e2e/mcp/mcpClient.ts`：最小的 MCP HTTP 调用封装（只用 `fetch`，不新增依赖）。

## 实现要点
- 不新增第三方依赖；MCP 调用直接发 JSON-RPC 请求。
- Key 明文只在测试进程内存中使用，不写入快照、日志或报告附件。
- 验收不稳定时按项目已有的 Playwright 约定处理，不使用 e2e-runner 默认推荐的工具。

## ECC 技能
工作项类型：`e2e` —— 端到端测试（Playwright）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-11` 查看。

- 开工前加载的 skill：`e2e-testing`
- 提交前调用的审查 agent：`e2e-runner`、`pr-test-analyzer`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认
- 注意：使用项目自带的 Playwright，不使用 e2e-runner 默认推荐的 Vercel Agent Browser。

## 验收
```bash
docker compose up -d --wait postgres
pnpm -C frontend install
pnpm -C frontend --filter wp-web run build
./mvnw -q -pl :wp-app -am -Pwith-web -DskipTests package
pnpm -C frontend --filter wp-web exec playwright install chromium
pnpm -C frontend --filter wp-web exec playwright test -c playwright.mcp.config.ts e2e/mcp/mcp-proposals.spec.ts
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 修复验收中发现的功能缺陷（写入「阻塞」，由人决定开修复卡）
- 移动端；合并、回滚工具

## 执行记录
- 日期：2026-12-22
- 分支：feature/p8-11-mcp-write-acceptance
- 测试：2026-12-22T21:36:31+08:00 通过（8 项）
- 实际改动：新增 Playwright MCP 写工具端到端验收：PROPOSE Key、提议批准/撤回、修订来源标记、REST 范围拒绝与 Key 撤销。
- 偏差：未复用 M4 的显示语言设置（该助手在本卡环境不稳定），改为用默认显示名并同时接受中英标签。为避免 API Key 明文进入报告附件，playwright.mcp.config.ts 关闭 trace/screenshot/video。默认 playwright.config.ts 增加 testIgnore mcp/**，避免预览服误跑本卡。
- 审查：e2e-runner, pr-test-analyzer
