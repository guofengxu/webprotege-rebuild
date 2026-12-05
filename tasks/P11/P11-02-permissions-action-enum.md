---
id: P11-02
title: 后端：/permissions/me 的动作与角色枚举增加守护测试，与 Action、ProjectRole 脱节时测试失败
phase: P11
module: wp-app
type: impl
size: S
work_type: api-contract
ecc_extra: []
status: done
depends_on: [P11-01]
---

# P11-02 后端：权限动作枚举的守护测试

## 目标
`GET /api/projects/{id}/permissions/me` 的 OpenAPI 文档中，`actions` 的枚举与 `Action` 中的项目级动作（`projectScoped()` 为 `true`）按声明顺序完全一致，`role` 的枚举与 `ProjectRole` 完全一致。以后新增、删除或改名动作与角色而忘了改 `MyProjectPermissionsResponse` 的 `allowableValues` 时，测试会失败，并在失败信息中写明怎么改。

## 参考
- P6-28「首次执行记录」（2026-11-25）：P6-27 新增 `UPLOAD_AND_MERGE`、`UPLOAD_AND_MERGE_ADDITIONS` 后没有更新枚举，前端类型对不上。
- 现状（2026-12-04 核对）：P6-67（PR #170，2026-11-28 19:44 合并，晚于本卡建卡）在新增 `EDIT_FORMS` 时一并补上了这两项，P6-93 又补上了 `EDIT_PROJECT_TAGS`。`actions` 的 `allowableValues` 现有 28 项，集合与顺序都与 `Action` 中的 28 个项目级动作一致；`docs/api/openapi.json` 与 `frontend/packages/api-types/src/schema.d.ts` 也已包含这些值。前端的 `ProjectAction`（`frontend/wp-web/src/features/permissions/useProjectPermissions.ts`）由 `schema.d.ts` 推导，P6-28 需要的类型已经存在。
- 仍然缺少的是守护：新增项目级动作的卡（P6-24、P6-27、P6-67、P6-75、P6-85、P6-93）都要靠人记得同时改 `Action` 与注解，P6-27 那次漏了。
- `backend/wp-app/src/main/java/wprebuild/app/web/MyProjectPermissionsResponse.java`：`role` 与 `actions` 两处手写的 `allowableValues`；`from(…)` 按 `Action.values()` 的顺序输出。
- `access/Action.java`（`projectScoped()`）、`access/ProjectRole.java`。
- 契约链条中已有的两环：`web/OpenApiContractTest.java` 保证实时 `/v3/api-docs` 与 `docs/api/openapi.json` 一致（其 `fetchLiveSpec()` 的写法可以借鉴）；`@wp/api-types` 的 `check` 脚本保证 `schema.d.ts` 与 `openapi.json` 一致。本卡补上第一环：`Action` / `ProjectRole` 与实时文档一致。
- P6-01（接口）、P3-23（OpenAPI 快照与 TypeScript 客户端生成）。

## 产出
- `backend/wp-app/src/test/java/wprebuild/app/web/MyProjectPermissionsTest.java`：新增两条用例，不新建测试类：
  - `documented_actions_match_project_scoped_actions()`：请求 `GET /v3/api-docs`，读取 `components.schemas.MyProjectPermissionsResponse.properties.actions.items.enum`，断言它与 `Action.values()` 中 `projectScoped()` 为 `true` 的名称按顺序完全相等。
  - `documented_role_matches_project_roles()`：同一 schema 的 `properties.role.enum` 与 `ProjectRole.values()` 的名称按顺序完全相等。
  - 两条断言的失败信息都写明修复方法：按声明顺序修改 `MyProjectPermissionsResponse` 的 `allowableValues`，再运行 `OpenApiContractTest.UPDATE_COMMAND` 与 `pnpm -C frontend --filter @wp/api-types run gen`。
- 预期不修改 `src/main/`、`docs/api/openapi.json` 与 `schema.d.ts`（三处现在已经一致）。

## 实现要点
- **断言实时文档，不用反射读注解。** 实时文档是客户端真正拿到的契约。另外，`@ArraySchema` 的 `@Target` 不含 `RECORD_COMPONENT`（swagger-annotations 2.2.30），`RecordComponent.getAnnotation(ArraySchema.class)` 返回 `null`；如果改用反射，只能从字段 `actions` 或访问器 `actions()` 上读。
- **按顺序完全相等（`containsExactlyElementsOf`），不用“包含”。** “包含”抓不到删除或改名后残留的旧值，也抓不到应用级动作（例如 `CREATE_EMPTY_PROJECT`）被误加进来；`from(…)` 按 `Action` 的声明顺序输出，文档也应同序。
- 枚举现在已经一致，守护测试写完就会通过。为了证明它确实会失败：在本地临时删掉 `actions` 的 `allowableValues` 中的一项（例如 `EDIT_PROJECT_TAGS`），运行验收的第一条命令，确认新用例失败且失败信息可读，然后恢复。失败输出的摘要写进执行记录，这次临时改动不提交。
- 如果守护测试在未做任何改动时就失败（说明 `main` 上又出现了脱节），按 `Action` 的声明顺序补齐 `allowableValues`，再按 P3-23 的流程重新生成：`./mvnw -pl :wp-app -Dwp.openapi.update=true test -Dtest=OpenApiContractTest`，然后运行 `pnpm -C frontend --filter @wp/api-types run gen`，不手工编辑生成结果。补了哪几项写进执行记录。
- `/v3/api-docs` 不需要登录（`OpenApiContractTest` 直接请求它）。`MyProjectPermissionsTest` 已经注入了 `MockMvc` 与 `JsonMapper`，不需要新增依赖或测试支持代码。
- 不改权限计算、角色授予与前端代码。

## ECC 技能
工作项类型：`api-contract` —— API 契约（OpenAPI 快照与契约测试）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P11-02` 查看。

- 开工前加载的 skill：`contract-first`、`api-design`
- 提交前调用的审查 agent：`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='MyProjectPermissionsTest,OpenApiContractTest'
pnpm -C frontend install
pnpm -C frontend --filter @wp/api-types run check
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写（含临时删掉一项枚举时守护测试的失败输出）

## 不在本卡范围
- P6-28 的前端实现。
- 用 springdoc 定制器从 `Action` 自动生成枚举、去掉手写列表（要改生产代码，需要时另开卡）。
- 其它 DTO 中手写的 `allowableValues`（`DiscussionSchemas`、`SettingsSchemas`、`WatchSchemas` 中的字符串字段，不对应 Java 枚举）。
- 修改已完成的卡（P6-27、P6-67、P6-75、P6-85、P6-93）的内容。

## 修订（2026-12-04）
- 原卡（2026-11-28 12:06 建卡）要求补上 `UPLOAD_AND_MERGE` 两项，并重新生成 OpenAPI 与 `@wp/api-types`。同日 19:44 合并的 P6-67 已经补上，三处现已一致，本卡改为只加守护测试：
  - `module` 由 `wp-app, packages/api-types` 改为 `wp-app`；
  - 守护断言由“包含”改为“按顺序完全相等”，并改为断言实时文档而不是用反射读注解；
  - 增加 `role` 枚举的守护（同一个 DTO 中另一处手写的枚举）；
  - “先写失败的测试”改为“临时删掉一项枚举，证明守护会失败”；
  - 验收去掉与本卡无关的 `OpenApiResponseSchemasTest`。

## 执行记录
- 日期：2026-12-04
- 分支：feature/p11-02-permissions-action-enum
- 测试：2026-12-04T22:35:26+08:00 通过（5 项）
- 实际改动：在 MyProjectPermissionsTest 增加两条守护用例，断言实时 /v3/api-docs 中 MyProjectPermissionsResponse 的 actions.items.enum 与 Action.projectScoped() 声明顺序完全一致、role.enum 与 ProjectRole 声明顺序完全一致。未改 src/main、openapi.json 与 schema.d.ts。临时从 allowableValues 去掉 EDIT_PROJECT_TAGS 后 documented_actions_match_project_scoped_actions 失败：Expecting actual […EDIT_FORMS] to contain exactly […EDIT_FORMS, EDIT_PROJECT_TAGS] but could not find ["EDIT_PROJECT_TAGS"]；失败信息含 allowableValues 修复步骤与 OpenApiContractTest.UPDATE_COMMAND、pnpm gen。恢复后通过。
- 偏差：无
- 审查：code-reviewer
