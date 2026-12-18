---
id: P7-07
title: Web 端：实体详情的 Manchester 标签页（载入、编辑、保存与冲突）
phase: P7
module: wp-web
type: impl
size: M
work_type: web
ecc_extra: []
status: done
depends_on: [P7-06]
---

# P7-07 Manchester 标签页

## 目标
工作区选中类、属性或个体后，可以在详情区的 Manchester 标签页中查看与编辑其描述并保存，保存时处理冲突与服务端错误；无 `EDIT_ONTOLOGY` 或文本超长时只读。

## 参考
- BS-25、BS-27、BS-28；P7-05 / P7-06 的接口与 `@wp/api-types`
- 旧出处：`LEG_CLIENT/frame/ManchesterSyntaxFrameEditorPresenter.java`
- 现有：`features/frames/useFrameEditor.ts`、`useUnsavedGuard`、`features/permissions/useProjectPermissions`、`features/workspace/registry.ts`（`features/**/register.ts` 自动注册详情标签页）、`features/events/applyProjectEvent.ts`、`features/forms` 的目录结构

## 产出
- 功能目录 `frontend/wp-web/src/features/manchester/`：
  - `register.ts`：注册详情标签页（`key: "manchester"`，`labelKey: "manchester.tab"`）；
  - `api.ts`：取得、检查、保存三个请求，类型全部来自 `@wp/api-types`（检查请求供 P7-08 使用）；
  - `ManchesterTab.vue`：Element Plus 多行输入框（等宽字体、有可见标签），复用 `useFrameEditor<string>`：`load` 返回 `text`；`save` 闭包捕获说明与临时实体列表并把响应的 `text` 映射为 `frame`；不修改 `useFrameEditor`。Apply 时可以填写说明（最多 1000 字符）；首期五种之外的实体类型显示“不支持”提示；`tooLarge` 时只读并提示原因；保存返回 400 `MANCHESTER_SYNTAX_ERROR` / `MANCHESTER_FOREIGN_AXIOM` 时保留文本并显示服务端 `message`（详细错误面板在 P7-08）。
  - `locales/zh-CN.ts`、`locales/en-US.ts`：本卡用到的键。
- `src/shared/api/queryKeys.ts`：新增 `manchesterFrame(id, entityType, iri)`，返回 `[...frames(id), "manchester", entityType, iri]`，挂在 `frames(id)` 之下（项目事件到达时 `applyProjectEvent` 让 `frames(id)` 整体失效，别人的修改因此也会刷新本标签页）；保存成功后另使结构化 Frame 查询 `frame(id, entityType, iri)` 失效。
- 测试（vitest）：只读门禁（无权限、`tooLarge`）；保存带 from、to、说明与临时实体；409 时保留文本并提示重新载入；400 时保留文本；保存后用返回文本作为新的 from，并使结构化 Frame 查询失效；被引用实体改名后（文本变、公理不变）出现“服务器已变化”提示；`queryKeys` 新键。

## 实现要点
- 不新增第三方依赖，不引入代码编辑器组件（EPIC 决定第 3 条）。
- 中英文 i18n 键同步；错误提示区域使用 `aria-live`。
- 不修改其它功能目录；标签页通过注册表接入。

## ECC 技能
工作项类型：`web` —— Web 端（Vue 3.5 + Vite 8 + Element Plus）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-07` 查看。

- 开工前加载的 skill：`vue-patterns`、`vite-patterns`、`frontend-design-direction`、`accessibility`、`i18n-sync`、`tdd-workflow`
- 提交前调用的审查 agent：`vue-reviewer`、`typescript-reviewer`、`a11y-architect`
- 可用命令：`/vue-review`
- 构建或测试失败时：agent `build-error-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
pnpm -C frontend --filter wp-web exec vitest run src/features/manchester src/shared/api/queryKeys.spec.ts
pnpm -C frontend --filter wp-web run typecheck
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 停止输入后的自动检查、错误面板、定位与“创建为…”（P7-08）；代码编辑器组件、语法高亮与补全（第二期）；后端接口改动；移动端；端到端测试。

## 执行记录
- 日期：2026-12-18
- 分支：feature/p7-07-web-manchester-tab
- 测试：2026-12-18T14:28:32+08:00 通过（4 项）
- 实际改动：Workspace entity details now have a Manchester tab that loads, edits, and saves description text (commit message, fresh entities, 409/400 handling, tooLarge and permission read-only) and invalidates the structured frame query after a successful save.
- 偏差：无
- 审查：vue-reviewer, typescript-reviewer, a11y-architect
