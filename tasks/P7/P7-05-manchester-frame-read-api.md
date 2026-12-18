---
id: P7-05
title: 后端：取得与检查 Manchester Frame 接口
phase: P7
module: wp-app/ontology
type: impl
size: M
work_type: app-service
ecc_extra: [rea]
status: done
depends_on: [P7-04]
---

# P7-05 取得与检查 Manchester Frame 接口

## 目标
客户端可以取得实体的 Manchester 文本与当前 head，并在不写修订的情况下检查编辑后的文本（未变化 / 已变化 / 错误及位置）。

## 参考
- BS-25、BS-26、BS-27（检查、请求层校验）、BS-29；`docs/01-rea/manchester-syntax.md`
- P7-02 ~ P7-04：`ManchesterFrameRenderer`、`ManchesterFrameCheck`、`ManchesterSyntaxError`、`FreshEntityRequest`
- 现有结构化 Frame 读取：`wprebuild.app.ontology.frame.Get*FrameHandler`、`ClassFrameQuery`（实体不存在时 `NotFoundException`）；`EntityNode` 的组装方式；`ProblemDetailsAdvice` 中 `BindException`、`HandlerMethodValidationException` → 400 `VALIDATION_FAILED`
- 旧出处：`LEG/frame/GetManchesterSyntaxFrameActionHandler.java`、`CheckManchesterSyntaxFrameActionHandler.java`

## 产出
- 命令 `GetManchesterFrame(projectId, entityType, iri)` → `ManchesterFrameResult(EntityNode subject, String text, boolean tooLarge, RevisionNumber revision)`；Handler 在 `wprebuild.app.ontology.frame`，权限 `VIEW_PROJECT`；在读锁内取运行时的 `ontologies()` 与 `DisplayNameView` 调用渲染，同一读锁内读取 head。
- 命令 `CheckManchesterFrame(projectId, entityType, iri, to, freshEntities, lang)` → `{ result: UNCHANGED | CHANGED | ERROR, error?: ManchesterSyntaxErrorBody, foreignAxiom?: string }`（`ERROR` 时二者恰有其一）；权限 `VIEW_PROJECT`；读锁内调用 `ManchesterFrameCheck`。
- 请求体与 DTO：`CheckManchesterFrameRequest(to, freshEntities, lang)`，用 Bean Validation 校验 `to` 最多 200 000 字符；`FreshEntityRequestBody(name, entityType)`；`ManchesterSyntaxErrorBody`（BS-29 字段；`ambiguousEntities` 用 `EntityNode`）。`expectedEntityTypes` 与 `entityType` 使用 `EntityNode.entityType` 的枚举字符串（`CLASS` 等）。Handler 在构造内核对象之前检查：实体类型不在首期五种之内、临时实体名称为空、名称重复（不论类型）、临时实体类型不在首期五种之内 → 400 `VALIDATION_FAILED`；不依赖内核构造器的 `IllegalArgumentException`。实体不在签名中 → 404 `ENTITY_NOT_FOUND`。
- REST：新建 `wprebuild.app.web.ManchesterFrameController`：`GET /api/projects/{id}/frames/manchester?type=&iri=`、`POST /api/projects/{id}/frames/manchester/check`。更新 `docs/api/openapi.json`（`OpenApiContractTest` 快照）、`OpenApiResponseSchemasTest` 的断言与 `@wp/api-types`（`pnpm -C frontend --filter @wp/api-types run gen`）。
- 测试：
  - `BS25_ManchesterFrameReadApiTest`：五种类型取得成功且返回 head；`tooLarge`；数据类型 400；未知实体 404；无 `VIEW_PROJECT` 时 403。
  - `BS27_ManchesterFrameCheckApiTest`：检查三种结果；错误字段（行、列从 1 起，`offset`，期望类型的枚举字符串）；外来公理 → `ERROR` 带 `foreignAxiom`、不带 `error`；`to` 超长、临时实体名称重复（同名不同类型）、临时实体类型为数据类型时 400 `VALIDATION_FAILED` 而不是 500；检查前后 head 不变。

## 实现要点
- 不改 `ProjectController`（EPIC 决定第 10 条）。
- `ontology` 模块已可访问 `ProjectRuntime`；`web` → `ontology` 的模块依赖已存在，`ModularityTest` 的 `EXPECTED` 不变。
- OpenAPI 串行：本卡在 P7-06 之前；与其它阶段的串行见 `tasks/P7/EPIC.md`「共享文件与迁移号」。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-05` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS25_ManchesterFrameReadApiTest,BS27_ManchesterFrameCheckApiTest,OpenApiContractTest,OpenApiResponseSchemasTest,ModularityTest'
pnpm -C frontend --filter @wp/api-types run check
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 保存（P7-06）；Web（P7-07、P7-08）；补全接口；`ProblemDetailsAdvice` 的新映射（P7-06）；请求体的全局大小上限（EPIC 已知风险）。

## 执行记录
- 日期：2026-12-17
- 分支：feature/p7-05-manchester-frame-read-api
- 测试：2026-12-17T15:00:41+08:00 通过（4 项）
- 实际改动：新增 GET/POST Manchester Frame 读取与检查接口（VIEW_PROJECT、读锁内渲染/检查、不写修订），并更新 OpenAPI 快照与 @wp/api-types。审查后将 freshEntities 空元素从 500 改为 400 VALIDATION_FAILED。
- 偏差：无
- 审查：java-reviewer, code-reviewer
