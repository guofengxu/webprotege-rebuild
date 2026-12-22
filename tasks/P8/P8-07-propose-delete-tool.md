---
id: P8-07
title: MCP 写工具 propose_delete_entities：删除实体提议（≤ 100 个 IRI，摘要列出实体显示名与类型）
phase: P8
module: wp-app/web
type: impl
size: M
work_type: app-service
ecc_extra: [security]
status: done
depends_on: [P8-06]
---

# P8-07 写工具：删除实体

## 目标
代理可以提议删除一组实体；人在摘要中看到将被删除的实体（显示名与类型）以及提议基于的修订，批准后按 `DeleteEntities` 的语义执行。

## 参考
- ADR-015（状态“提议”）第 5、6 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 2、3、9 条
- 现有代码：`ontology/DeleteEntities` 与 `DeleteEntitiesHandler`（总线只要求 `VIEW_PROJECT`，处理器按找到的实体类型调用 `access.require` 校验 `DELETE_*`，找不到任何实体时不产生修订）；`ontology/dto/EntityNode`；`DisplayNameView`
- P8-06（`ProposalTools`、执行器的写法）

## 产出
- `ontology/DescribeEntities(ProjectId, Set<IRI>)` 查询与处理器：要求 `VIEW_PROJECT`，最多 100 个 IRI；返回项目中存在的每个实体的 `EntityNode`（IRI、类型、显示名；同一 IRI 有多种类型时各一条），不存在的 IRI 不返回。只读，不加锁以外的副作用。
- `web/mcp/ProposalTools`：工具 `propose_delete_entities`，参数 `projectId`、`iris`（1 ~ 100 个绝对 IRI）、可选 `description`。用 `new DeleteEntities(...)` 校验后，经总线执行 `DescribeEntities` 生成摘要，再创建提议。
- 摘要：列出每个实体的显示名（加「」引号、截断到 60 字符）、类型与 IRI（最多列 20 个，其余写“另 N 个”）；项目中不存在的 IRI 计数为“N 个不存在”，不阻止创建提议。
- `web/proposal/DeleteEntitiesExecutor`：实现 `ProposalExecutor`，只做映射：`toCommand` 还原为 `DeleteEntities`，`requiredActions` 返回空集合（删除权限由 `DeleteEntitiesHandler` 按实体类型校验，`PermissionDeniedException` 时批准处理器把提议退回 `PENDING`），`revisionOf` 取命令结果中的修订号；不注入 `CommandBus`。
- `docs/api/mcp.md`：工具表与参数说明。
- 测试：
  - `DescribeEntitiesTest`：类型与显示名；不存在的 IRI 不返回；超过 100 个为 `VALIDATION_FAILED`。
  - `McpProposeDeleteToolTest`：提议并批准后实体被删除、修订描述带 MCP 标记；101 个 IRI → `VALIDATION_FAILED`；批准人只有 `CAN_COMMENT`（没有任何 `DELETE_*`）→ 403 `PERMISSION_DENIED`，提议退回 `PENDING`，随后 `CAN_EDIT` 用户批准成功；摘要列出显示名与类型、截断规则正确。

## 实现要点
- 权限按批准人、按实体类型由原处理器校验，工具与执行器不做额外判断。
- 摘要中写明“提议基于修订 N”；批准时不因 head 变化而拒绝（ADR-015 第 1 条），由批准人判断。
- `DescribeEntities` 放在 `ontology`，只读运行时的签名与显示名视图；不要复用或公开 `DeleteEntitiesHandler` 的私有方法。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-07` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`security-review`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`security-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='DescribeEntitiesTest,McpProposeDeleteToolTest,McpProposalReadToolsTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 合并实体、回滚修订的工具（首期不做）
- 删除前计算受影响公理的“试运行”预览；`DescribeEntities` 的 REST 接口

## 执行记录
- 日期：2026-12-22
- 分支：feature/p8-07-propose-delete-tool
- 测试：2026-12-22T01:03:28+08:00 通过（3 项）
- 实际改动：新增 DescribeEntities 查询与 propose_delete_entities MCP 工具；摘要列出显示名、类型与 IRI，删除权限由原处理器按类型校验，摘要过滤 Unicode 格式字符。
- 偏差：摘要对显示名过滤 Unicode 格式/控制字符，避免干扰批准人看到的 IRI（安全审查 MEDIUM）。
- 审查：java-reviewer, code-reviewer, security-reviewer
