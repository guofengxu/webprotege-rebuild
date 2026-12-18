---
id: P7-08
title: Web 端：Manchester 标签页的自动检查、错误定位与“创建为…”
phase: P7
module: wp-web
type: impl
size: M
work_type: web
ecc_extra: []
status: done
depends_on: [P7-07]
---

# P7-08 Manchester 检查与错误面板

## 目标
在 Manchester 标签页中停止输入后自动检查，按服务端返回的位置显示并定位错误；未知名称可以当场“创建为”某类型后重新检查。

## 参考
- BS-26、BS-27（检查）、BS-29；P7-05 的检查接口；P7-07 的 `features/manchester/`
- 旧出处：`LEG_CLIENT/frame/ManchesterSyntaxFrameEditorPresenter.java`（停止输入 500 ms 后检查）、`ManchesterSyntaxFrameEditorErrorMessageViewImpl.java`（“创建为…”按钮）

## 产出
- `frontend/wp-web/src/features/manchester/`：
  - `useManchesterCheck.ts`：草稿变化后停止输入 500 ms 发检查；较早请求的结果晚到时丢弃；草稿与服务端文本相同时不发；
  - `ManchesterErrorPanel.vue`：按 BS-29 字段生成本地化文案（行、列、记号、期望类型与关键字、歧义候选、不支持 `[in …]`、嵌套过深、外来公理文本）；“定位”把输入框的光标与选区移到 `offset`；记号非空、期望类型非空、`ambiguousEntities` 为空且有 `EDIT_ONTOLOGY` 时，显示期望类型中属于首期五种的“创建为类 / 对象属性 / 数据属性 / 注解属性 / 个体”按钮；点击后把（名称, 类型）加入临时实体列表并重新检查；同名已在列表中时替换类型（名称在请求中不能重复，BS-26）；有歧义时不提供“创建为…”；
  - `ManchesterTab.vue`：接入检查结果（`CHANGED` 时可 Apply，`ERROR` 时显示面板）与临时实体列表；保存返回的 400 也用错误面板显示；
  - `locales/zh-CN.ts`、`locales/en-US.ts`：本卡新增的键。
- 测试（vitest）：停止输入后检查（假定时器）且旧结果被丢弃；错误文案与定位（`selectionStart` 等于 `offset`）；“创建为…”加入临时实体列表并重新检查、同名替换类型；歧义时不显示“创建为…”；无权限时不显示“创建为…”；外来公理与嵌套过深的文案。

## 实现要点
- 不新增第三方依赖；`offset` 按 UTF-16 码元计，与输入框的 `selectionStart` 一致，不需要换算。
- 错误面板使用 `aria-live`；按钮有可读名称；中英文 i18n 键同步。
- 不修改 `queryKeys.ts`、`useFrameEditor.ts` 或其它功能目录。

## ECC 技能
工作项类型：`web` —— Web 端（Vue 3.5 + Vite 8 + Element Plus）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-08` 查看。

- 开工前加载的 skill：`vue-patterns`、`vite-patterns`、`frontend-design-direction`、`accessibility`、`i18n-sync`、`tdd-workflow`
- 提交前调用的审查 agent：`vue-reviewer`、`typescript-reviewer`、`a11y-architect`
- 可用命令：`/vue-review`
- 构建或测试失败时：agent `build-error-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
pnpm -C frontend --filter wp-web exec vitest run src/features/manchester
pnpm -C frontend --filter wp-web run typecheck
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 代码编辑器组件、语法高亮与补全（第二期）；创建数据类型；后端接口改动；移动端；端到端测试。

## 执行记录
- 日期：2026-12-18
- 分支：feature/p7-08-web-manchester-check
- 测试：2026-12-18T18:35:01+08:00 通过（4 项）
- 实际改动：Manchester tab now live-checks after 500ms idle, shows a localized error panel with locate and create-as (same-name type replace), and maps save 400 syntax/foreign-axiom bodies onto that panel.
- 偏差：无
- 审查：vue-reviewer, typescript-reviewer, a11y-architect
