---
id: P8-06
title: MCP 写工具 propose_update_entity_frame：五种实体 Frame 的修改提议（from / to 乐观并发）与字段差异摘要
phase: P8
module: wp-app/web
type: impl
size: M
work_type: app-service
ecc_extra: [security]
status: done
depends_on: [P8-05]
---

# P8-06 写工具：修改实体 Frame

## 目标
代理可以提议修改一个类、对象属性、数据属性、注解属性或个体的 Frame；批准时由原处理器按 `from` 检查并发冲突，冲突时提议置为 `FAILED(FRAME_CHANGED)`。人能在摘要中看出改了哪些字段。

## 参考
- ADR-015（状态“提议”）第 1、5、6 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 2、3、9 条
- 现有代码：`ontology/UpdateClassFrame`、`UpdateObjectPropertyFrame`、`UpdateDataPropertyFrame`、`UpdateAnnotationPropertyFrame`、`UpdateNamedIndividualFrame` 及其 `Request` 记录；`ontology/frame/AbstractFrameUpdateGenerator`（`FRAME_CHANGED`）；`web/mcp/BrowseTools` 中 `get_entity_frame` 的 `entityType` 取值
- P8-01（`ProposalExecutor`、`ProposalTools`）、P8-03（批准处理器传入 `CommandOrigin`）、P8-05（限额与文本检查在 `CreateChangeProposal` 中统一执行）

## 产出
- `web/mcp/ProposalTools`：工具 `propose_update_entity_frame`，参数 `projectId`、`entityType`（`class`、`object-property`、`data-property`、`annotation-property`、`named-individual`）、`from`、`to`（与对应 REST 请求体 `Update*Frame.Request` 的形状一致）、可选 `description`。用对应 `Update*Frame` 记录的构造函数校验参数后创建提议。
- `web/proposal/UpdateFrameExecutor`：实现 `ProposalExecutor`，只做映射：`toCommand` 按 `entityType` 还原为对应的 `Update*Frame` 命令，`requiredActions` 返回 `EDIT_ONTOLOGY`，`revisionOf` 取命令结果中的修订号；不注入 `CommandBus`。`FRAME_CHANGED` 冲突由 `ApproveChangeProposal` 记为 `FAILED(FRAME_CHANGED)`。
- `web/proposal/FrameDiffSummary`：比较 `from` 与 `to`，生成纯文本摘要，例如“修改类「显示名」（IRI）：新增父类 2 个，删除注解 1 个，修改标签 1 个”。对五种 Frame 的字段逐一计数，只引用显示名与 IRI，不输出原始 JSON。
- `docs/api/mcp.md`：工具表与参数说明。
- 测试 `McpProposeFrameToolTest`：五种实体各一个提议并批准成功（修订描述带 MCP 标记）；提议后另一用户先修改同一实体，再批准 → 409 `FRAME_CHANGED`，提议 `FAILED`，head 不变；`from` 与 `to` 的主体不同 → `VALIDATION_FAILED` 且不创建提议；批准人只有 `CAN_VIEW` → 403，提议从未被认领；摘要的字段计数正确。

## 实现要点
- 参数形状与 REST 完全一致，代理可以先用 `get_entity_frame` 取得 `from`，修改后作为 `to`。
- 不另写冲突检测：沿用各 `Update*Frame` 处理器已有的 `from` 比较。
- 摘要由服务端生成，只用于展示；Web 端预览仍以 `arguments` 为准。
- 限额与文本检查由 P8-05 的 `CreateChangeProposal` 统一执行，工具不另做。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-06` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`security-review`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`security-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='McpProposeFrameToolTest,McpProposalReadToolsTest,McpProposalPocTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 删除实体工具（P8-07）；合并、回滚工具（首期不做）
- 表单数据（`SetEntityFormsData`）与 Manchester 文本（P7）的提议

## 执行记录
- 日期：2026-12-19
- 分支：feature/p8-06-propose-frame-tool
- 测试：2026-12-19T23:02:59+08:00 通过（3 项）
- 实际改动：新增 MCP 工具 propose_update_entity_frame：五种实体 Frame 的 from/to 提议、服务端字段差异摘要，批准时沿用原 Update*Frame 的 FRAME_CHANGED。web 经 Update*Frame.Request 与 JSON 比较，不引用 ontology.frame。
- 偏差：摘要与命令还原走公开 Request/JSON，避免 web 直接依赖未暴露的 ontology.frame（ModularityTest）。
- 审查：java-reviewer, code-reviewer, security-reviewer
