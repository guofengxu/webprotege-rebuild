---
id: P8-08
title: Web 端：项目工具栏的待批准提议按钮与抽屉列表（徽标计数、30 秒轮询、Key 已撤销标记、基于修订与当前修订）
phase: P8
module: wp-web
type: impl
size: M
work_type: web
ecc_extra: []
status: done
depends_on: [P8-04, P7-08]
---

# P8-08 Web 端：提议列表

## 目标
项目成员在项目页面的工具栏上看到待批准提议的数量，打开抽屉能看到提议列表：工具、服务端生成的摘要、提议人、所用 Key、时间、状态，以及“提议基于修订 N，当前修订 M”。

## 参考
- ADR-015（状态“提议”）第 1、3 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 3、4、10 条
- P8-04 的接口：`GET /api/projects/{id}/proposals`、`GET .../{proposalId}`（类型来自 `@wp/api-types`）
- 现有代码：`frontend/wp-web/src/features/` 下已有功能目录的 `api.ts`、`register.ts` 写法；`queryKeys.ts`；`locales/`
- 依赖 P7-08 只是为了串行修改 `queryKeys.ts` 等 Web 共享文件（见 `tasks/P8/EPIC.md`「共享文件与迁移号」）

## 产出
- `frontend/wp-web/src/features/proposals/api.ts`：`listProposals(projectId, state, page, size)`、`getProposal(projectId, proposalId)`。
- `ProposalsButton.vue`：项目工具栏按钮，徽标为 `PENDING` 提议数；每 30 秒轮询一次，窗口重新获得焦点时立即刷新。
- `ProposalsDrawer.vue`：抽屉列表，默认筛选 `PENDING`，可切换其它状态。每条显示工具名、摘要、读出状态、提议人、Key 名称（接口返回时）或“Key 已撤销”标记、创建与过期时间、“提议基于修订 N，当前修订 M”（当前修订取自已有的修订查询）。空列表有提示。条目的详情与操作由 P8-09 实现。
- `register.ts`：把按钮注册到项目工具栏。
- `frontend/wp-web/src/queryKeys.ts`：提议列表与详情的键。本卡之后的 Web 卡不再修改它，除非依赖本卡。
- `locales/zh-CN.ts`、`locales/en-US.ts`：工具名、状态名、标记与提示文案。
- 测试 `ProposalsButton.spec.ts`、`ProposalsDrawer.spec.ts`：徽标数量；轮询间隔为 30 秒；含 `<img src=x onerror=alert(1)>` 的摘要按原文显示、不产生元素；Key 已撤销标记；基于修订与当前修订一行；状态筛选；空列表提示。

## 实现要点
- 摘要、提议人、Key 名称一律用文本插值显示，**禁止 `v-html`**。
- 只读显示，不在本卡发起任何写请求。
- 轮询只在抽屉所在的项目页面活动；离开项目后停止。
- 遵循 `.cursor/rules/30-vue-web.mdc`；中英文文案同步。

## ECC 技能
工作项类型：`web` —— Web 端（Vue 3.5 + Vite 8 + Element Plus）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-08` 查看。

- 开工前加载的 skill：`vue-patterns`、`vite-patterns`、`frontend-design-direction`、`accessibility`、`i18n-sync`、`tdd-workflow`
- 提交前调用的审查 agent：`vue-reviewer`、`typescript-reviewer`、`a11y-architect`
- 可用命令：`/vue-review`
- 构建或测试失败时：agent `build-error-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
pnpm -C frontend --filter wp-web exec vitest run src/features/proposals
pnpm -C frontend --filter wp-web run typecheck
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 提议详情、批准、拒绝、撤回、核对（P8-09）
- API Key 范围界面（P8-10）
- WebSocket 或浏览器通知推送

## 执行记录
- 日期：2026-12-22
- 分支：feature/p8-08-web-proposals-list
- 测试：2026-12-22T09:15:32+08:00 通过（4 项）
- 实际改动：项目工具栏增加待批准提议徽标按钮与只读抽屉列表：30 秒轮询、窗口聚焦刷新、Key 已撤销标记、提议基于修订 N / 当前修订 M，以及状态筛选。
- 偏差：无
- 审查：vue-reviewer, typescript-reviewer, a11y-architect
