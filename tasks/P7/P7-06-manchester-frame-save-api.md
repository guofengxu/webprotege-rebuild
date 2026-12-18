---
id: P7-06
title: 后端：保存 Manchester Frame 接口（409 FRAME_CHANGED、400 语法错误与外来公理）
phase: P7
module: wp-app/ontology
type: impl
size: M
work_type: app-service
ecc_extra: [rea]
status: done
depends_on: [P7-05]
---

# P7-06 保存 Manchester Frame 接口

## 目标
客户端可以提交 from / to 两段 Manchester 文本保存实体描述：成功时产生一次修订并返回重新渲染的文本与 head；冲突、语法错误、外来公理、校验失败与缺少权限都有可识别的错误。

## 参考
- BS-27、BS-28、BS-29、BS-05；`docs/01-rea/manchester-syntax.md`
- P7-04：`ManchesterFrameEdit`、`ManchesterFrameChangeGenerator`、`AxiomPlacement` 与两个内核异常；P7-05：`ManchesterFrameController`、`ManchesterFrameResult`、`ManchesterSyntaxErrorBody`、`FreshEntityRequestBody` 与请求层校验
- 现有写法：`wprebuild.app.ontology.frame.UpdateClassFrameHandler`（`handle.pipeline().apply`）；内核异常映射参照 `SetEntityFormsDataHandler`（`FormDataChangedException` → `ConflictException`）与 `ProblemDetailsAdvice` 中的 `MergeEntitiesException`；`wprebuild.app.web.openapi.ResponseSchemasCustomizer`
- 旧出处：`LEG/frame/SetManchesterSyntaxFrameActionHandler.java`

## 产出
- 命令 `UpdateManchesterFrame(projectId, entityType, iri, from, to, freshEntities, message, lang)` → `ManchesterFrameResult`；权限 `EDIT_ONTOLOGY`；Handler 在 `wprebuild.app.ontology.frame`：先在任何读锁之外调用 `handle.pipeline().apply(user, new ManchesterFrameChangeGenerator(edit, runtime, target))`（`target` 取 `ProjectSettingsProvider.newEntitySettings(projectId).targetOntology()`），返回后**另取**读锁重新渲染并读取 head。
- 请求体 `UpdateManchesterFrameRequest(from, to, freshEntities, message, lang)`：Bean Validation 校验 from、to 最多 200 000 字符、`message` 最多 1000 字符；临时实体的检查同 P7-05（构造内核对象之前，400 `VALIDATION_FAILED`）。
- 错误映射：`ManchesterFrameChangedException` → `ConflictException(FRAME_CHANGED)`（409）；`ManchesterSyntaxException` → 400 `MANCHESTER_SYNTAX_ERROR`，problem 中带 BS-29 字段；`ManchesterForeignAxiomException` → 400 `MANCHESTER_FOREIGN_AXIOM`，带 `foreignAxiom` 文本；缺少创建权限沿用既有的 `CreatePermissionDeniedException` → 403。
- `web/ProblemDetailsAdvice.java`：新增上述两个 400 映射；`web/openapi/ResponseSchemasCustomizer.java` 与 `OpenApiResponseSchemasTest`：登记两种 400 problem 的结构。
- REST：`ManchesterFrameController` 新增 `PUT /api/projects/{id}/frames/manchester`；更新 `docs/api/openapi.json` 与 `@wp/api-types`。
- 测试：
  - `BS28_ManchesterFrameSaveApiTest`：改一处 SubClassOf 成功，修订描述为 `Edited description of X.`，带说明时换行追加；不改即保存不产生修订；from 过期 409 且 head 不变；语法错误 400 带行列；外来公理 400；超长、说明超长、临时实体重复时 400 `VALIDATION_FAILED` 而不是 500；临时实体被铸造并以正式名称出现在返回文本中；无 `EDIT_ONTOLOGY` 403；无创建权限 403；提交后照常产生 `EntityFrameChanged` 事件（沿用现有事件翻译，不新增事件类型）；保存请求在超时内返回（防止读锁内调用 `apply` 造成的自锁）。
  - `BS27_ManchesterPlacementParityTest`：在 BS-27 落点的四种情况下，对同一个类分别用 `UpdateClassFrame` 与 Manchester 保存新增同一条 `SubClassOf`，落在同一个本体。

## 实现要点
- 不带期望 head（BS-28，与结构化 Frame 编辑一致）。
- `ReentrantReadWriteLock` 不能从读锁升级为写锁：不得在持有读锁时调用 `pipeline().apply`。
- 重新渲染在提交之后、同一请求内进行；返回的 head 与渲染使用同一读锁内的状态。
- OpenAPI 串行：接在 P7-05 之后；与其它阶段的串行见 `tasks/P7/EPIC.md`「共享文件与迁移号」。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-06` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS28_ManchesterFrameSaveApiTest,BS27_ManchesterPlacementParityTest,BS25_ManchesterFrameReadApiTest,BS27_ManchesterFrameCheckApiTest,OpenApiContractTest,OpenApiResponseSchemasTest,ModularityTest'
pnpm -C frontend --filter @wp/api-types run check
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- Web（P7-07、P7-08）；补全；新的权限动作或事件类型；修改结构化 Frame 接口或其生成器。

## 执行记录
- 日期：2026-12-18
- 分支：feature/p7-06-manchester-frame-save-api
- 测试：2026-12-18T11:33:14+08:00 通过（4 项）
- 实际改动：Added PUT /api/projects/{id}/frames/manchester: apply ManchesterFrameChangeGenerator outside any read lock, then re-render under a fresh read lock. Maps FRAME_CHANGED 409, MANCHESTER_SYNTAX_ERROR / MANCHESTER_FOREIGN_AXIOM 400 (syntax errors resolve EntityNodes via HierarchyQuery), VALIDATION_FAILED, and existing 403 create-deny. Updated OpenAPI snapshot and @wp/api-types.
- 偏差：无
- 审查：java-reviewer, code-reviewer
