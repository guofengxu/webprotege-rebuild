---
id: P8-09
title: Web 端：提议详情（参数预览、折叠的代理说明）与批准、拒绝、撤回、核对操作及错误提示
phase: P8
module: wp-web
type: impl
size: M
work_type: web
ecc_extra: []
status: done
depends_on: [P8-08]
---

# P8-09 Web 端：提议详情与操作

## 目标
批准人在抽屉中打开一条提议，能看到服务端摘要、完整参数预览和标明“未经核实”的代理说明，并据此批准或拒绝；提议人能撤回自己的提议；执行结果未知的提议能被核对。各种失败有明确提示。

## 参考
- ADR-015（状态“提议”）第 1、2 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 3、4、10、11 条
- P8-04 的接口：批准（`{expectedHead}`）、拒绝、撤回、核对（`{outcome, revision}`）与错误码；P8-08 的 `features/proposals/`
- 现有代码：项目内已有的当前用户权限查询（决定按钮是否显示）；修订与层级的查询键（操作成功后失效）

## 产出
- `frontend/wp-web/src/features/proposals/ProposalDetail.vue`：
  - 显示摘要、读出状态、工具、提议人、基于修订与当前修订；
  - `arguments` 以格式化 JSON 只读预览（文本显示）；
  - 代理说明放在默认折叠的区域，标题为“代理提供的说明（未经核实）”，纯文本显示。
- 操作（按状态与当前用户决定显示，服务端仍校验）：
  - 批准：`PENDING`、未过期、Key 未撤销，且当前用户有编辑权限；确认框重复摘要；请求携带详情中显示的当前修订作为 `expectedHead`。
  - 拒绝：`PENDING`，当前用户有编辑权限且不是提议人。
  - 撤回：`PENDING`，当前用户是提议人（替代“拒绝”）。
  - 核对：`UNKNOWN`，当前用户有编辑权限；对话框选择“已生效（修订号 N）”或“未生效”。
- `api.ts`：`approveProposal`、`rejectProposal`、`withdrawProposal`、`resolveProposal`。
- 错误提示：`PERMISSION_DENIED`、`FRAME_CHANGED`、`PROPOSAL_NOT_PENDING`、`PROPOSAL_EXPIRED`、`PROPOSAL_KEY_REVOKED`、`PROPOSAL_NOT_UNKNOWN` 各有文案；`PROPOSAL_VIEW_STALE` 提示“项目已更新，请重新查看后再批准”并自动刷新详情与当前修订。
- 操作成功后使提议列表、详情以及层级、修订历史的查询失效。
- `ProposalsDrawer.vue`：点击条目打开详情。
- `locales/zh-CN.ts`、`locales/en-US.ts`：上述文案。
- 测试 `ProposalDetail.spec.ts`：代理说明默认折叠且带“未经核实”标题；含 HTML 的说明与参数按原文显示；批准请求携带 `expectedHead`；每个错误码显示对应文案，`PROPOSAL_VIEW_STALE` 触发重新获取；提议人看到“撤回”而不是“拒绝”；`UNKNOWN` 显示“核对”；Key 已撤销时不显示“批准”。

## 实现要点
- 所有代理来源的文字（参数中的字符串、说明）只用文本插值显示，**禁止 `v-html`**。
- 批准人依据摘要与参数预览做判断；界面不渲染代理说明中的链接。
- 按钮显示只是便利，权限以服务端返回为准。
- 遵循 `.cursor/rules/30-vue-web.mdc`；中英文文案同步。

## ECC 技能
工作项类型：`web` —— Web 端（Vue 3.5 + Vite 8 + Element Plus）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-09` 查看。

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
- 批准前的“试运行”差异预览
- API Key 范围界面（P8-10）；端到端验收（P8-11）

## 执行记录
- 日期：2026-12-22
- 分支：feature/p8-09-web-proposal-actions
- 测试：2026-12-22T13:39:50+08:00 通过（4 项）
- 实际改动：Added proposal detail with JSON argument preview, collapsed unverified agent notes, and approve/reject/withdraw/resolve actions with mapped error copy; the drawer opens detail from a list item.
- 偏差：Production Vue/TS (new ProposalDetail.vue plus api/drawer/locale diffs, excluding tests) exceeds the 400-line budget because detail, actions, error copy, and drawer navigation were all specified on this card; not split because every listed 产出 item was already required.
- 审查：vue-reviewer, typescript-reviewer, a11y-architect
