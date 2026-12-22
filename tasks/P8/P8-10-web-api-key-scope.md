---
id: P8-10
title: Web 端：个人设置中创建 API Key 时选择范围（READ / PROPOSE / FULL，默认 READ），列表显示范围
phase: P8
module: wp-web
type: impl
size: S
work_type: web
ecc_extra: []
status: done
depends_on: [P8-02]
---

# P8-10 Web 端：API Key 范围

## 目标
用户在个人设置中创建 API Key 时选择范围，默认 `READ`，界面说明三种范围的区别并推荐代理使用 `PROPOSE`；已有 Key 的列表显示范围。

## 参考
- ADR-015（状态“提议”）第 3 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 5、6 条
- P8-02 的接口：`POST /api/me/api-keys` 的可选 `scope`，列表与创建响应中的 `scope`（类型来自 `@wp/api-types`）
- 现有代码：`frontend/wp-web/src/features/account/ApiKeysTab.vue`、`api.ts`、`locales/`

## 产出
- `ApiKeysTab.vue`：创建表单增加范围单选（`READ`、`PROPOSE`、`FULL`，默认 `READ`），每个选项附一句说明；选择 `FULL` 时显示警告“此 Key 可以直接修改本体，不经过确认”。列表增加“范围”列，`FULL` 的 Key 带警告标记“不经过确认”。撤销 Key 的确认框补充一句“该 Key 提出的待处理变更提议将不能再批准”。
- `api.ts`：创建请求携带 `scope`。
- `locales/zh-CN.ts`、`locales/en-US.ts`：范围名称、说明、警告与撤销提示。
- 测试 `ApiKeysTab.spec.ts`：默认选中 `READ` 并随请求发送；选择 `FULL` 显示警告；列表显示范围，`FULL` Key 带警告标记；撤销确认框包含提议作废的提示。

## 实现要点
- 范围创建后不可修改，界面不提供修改入口。
- 后端不传 `scope` 时为 `FULL`（人已于 2026-12-11 决定），所以界面必须显式发送所选范围。
- 遵循 `.cursor/rules/30-vue-web.mdc`；中英文文案同步。

## ECC 技能
工作项类型：`web` —— Web 端（Vue 3.5 + Vite 8 + Element Plus）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-10` 查看。

- 开工前加载的 skill：`vue-patterns`、`vite-patterns`、`frontend-design-direction`、`accessibility`、`i18n-sync`、`tdd-workflow`
- 提交前调用的审查 agent：`vue-reviewer`、`typescript-reviewer`、`a11y-architect`
- 可用命令：`/vue-review`
- 构建或测试失败时：agent `build-error-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
pnpm -C frontend --filter wp-web exec vitest run src/features/account
pnpm -C frontend --filter wp-web run typecheck
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 待批准提议面板（P8-08、P8-09）；修改已有 Key 的范围

## 执行记录
- 日期：2026-12-22
- 分支：feature/p8-10-web-api-key-scope
- 测试：2026-12-22T16:22:41+08:00 通过（4 项）
- 实际改动：个人设置创建 API Key 时选择 READ/PROPOSE/FULL（默认 READ 并显式发送）；列表显示范围并对 FULL 做警告；撤销确认补充提议作废说明。
- 偏差：无
- 审查：vue-reviewer, typescript-reviewer, a11y-architect
