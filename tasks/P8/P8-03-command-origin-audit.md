---
id: P8-03
title: 命令来源 CommandOrigin 经命令总线显式传递，ProjectHandle 统一为修订描述追加 MCP 提议标记
phase: P8
module: wp-app/bus
type: impl
size: S
work_type: app-service
ecc_extra: []
status: done
depends_on: [P8-02]
---

# P8-03 命令来源与修订审计标记

## 目标
经批准执行的 MCP 提议产生的修订，在修订历史中能看出来源：描述末尾带 ` [MCP proposal <完整提议号>]`。来源由批准处理器经命令总线显式传递到 `CommandContext`，只在 `ontology` 的 `ProjectHandle` 一处拼接；处理器与执行器不自行拼接描述，内核不改。

## 参考
- ADR-015（状态“提议”）第 4 条；`tasks/P8/EPIC.md`「规划结果（P6-48）」决定第 7 条
- ADR-007（命令总线）；现有代码：`bus/CommandBus`、`bus/CommandContext`；`ontology/ProjectHandle`；内核 `wprebuild.kernel.runtime.ChangePipeline`（两个 `apply` 重载）与 `ChangeListGenerator`（`generate`、`describe`、`renameResult`、`silent`）
- 现有的 `pipeline().apply(...)` 调用点（开工时用 `grep -rn "pipeline()" backend/wp-app/src/main/java` 列出全部，注意有跨行写法；规划时有 `CreateEntitiesHandler`、`DeleteEntitiesHandler`、`MergeEntitiesHandler`、`RevertRevisionHandler`、`SetEntityFormsDataHandler`、`ApplyUploadMergeHandler`、`CreateEmptyProjectHandler`、`ImportOntologyFromUploadHandler`、`frame/UpdateClassFrameHandler`、`frame/AbstractPropertyFrameUpdateHandler`，以及 P7 新增的调用点）
- P8-01 / P8-02 的 `ApproveChangeProposal`、`McpProposalPocTest`；依赖 P8-02 是因为两张卡都修改这两个文件，必须串行

## 产出
- `bus/CommandOrigin`：密封接口，实现 `Direct`（单例）与 `McpProposal(UUID proposalId, UserId proposer)`；方法 `String descriptionSuffix()`（`Direct` 为空串，`McpProposal` 为 ` [MCP proposal <完整 proposalId>]`）。
- `bus/CommandContext`：改为 `CommandContext(UserId user, CommandOrigin origin)`；保留单参数构造函数，等价于 `Direct`，避免改动所有处理器测试。
- `CommandBus`：新增 `execute(UserId user, CommandOrigin origin, Command<R> command)`，把来源放进传给处理器的 `CommandContext`；原 `execute(user, command)` 委托为 `Direct`。校验链与计时器不变。
- `ontology/ProjectHandle`：
  - 新增 `apply(CommandContext context, ChangeListGenerator<R> generator)` 与 `apply(CommandContext context, ChangeListGenerator<R> generator, RevisionNumber expectedHead)`，分别委托给 `ChangePipeline` 的两个 `apply` 重载，主体为 `context.user()`。
  - 来源不是 `Direct` 时，用包内的 `OriginDescribedGenerator` 包装生成器：`describe` 返回原描述 + `descriptionSuffix()`，`generate`、`renameResult`、`silent` 原样委托。
- 上面列出的全部 `pipeline().apply(...)` 调用点改为 `handle.apply(context, ...)`（只替换调用，不改生成器与业务逻辑）。不在命令处理器中、拿不到 `CommandContext` 的调用点，用 `new CommandContext(user)`。
- `proposal/ApproveChangeProposal`：执行原命令改为 `bus.execute(approver, new CommandOrigin.McpProposal(proposalId, proposer), command)`。`ProposalExecutor` 接口与 `web/proposal` 下的执行器**不改**。
- 测试：
  - `CommandOriginTest`：`Direct` 与 `McpProposal` 的后缀；总线把传入的来源放进 `CommandContext`，`execute(user, command)` 为 `Direct`；处理器内再次调用总线时内层使用内层传入的来源。
  - `OriginDescribedGeneratorTest`：只改变描述；`generate`、`renameResult`、`silent` 委托；用反射断言它覆盖了 `ChangeListGenerator` 的全部方法（以后接口新增默认方法时测试失败，提醒同步委托）。
  - `ChangePipelineAccessTest`（`wprebuild.app` 包下的架构测试）：用 ArchUnit 断言 `wprebuild.app` 中只有 `ontology.ProjectHandle` 调用 `ChangePipeline.apply`。ArchUnit 经 Spring Modulith 已在测试类路径上（开工时用 `./mvnw -q -pl :wp-app dependency:tree -Dincludes=com.tngtech.archunit` 确认），**不改 pom**；不在类路径上时改为把 `ProjectHandle` 收紧为不对外暴露 `pipeline()`，并在执行记录中说明。
  - `McpProposalPocTest` 增加断言：批准产生的修订描述以 ` [MCP proposal <完整提议号>]` 结尾，修订 `user_id` 为批准人；直接 REST 创建实体的修订描述不变。

## 实现要点
- 来源只携带信息，不参与权限判断；总线的校验链顺序不变（ADR-007）。
- 不用 `ScopedValue` / `ThreadLocal` 一类隐式状态，来源只经 `CommandContext` 显式传递（ADR-015 第 4 条）。
- 内核 `ChangePipeline`、`Revision`、`revisions` 表与修订编解码都不改。
- 本卡跨 `bus`、`ontology`、`proposal` 三个包：来源的产生（批准处理器经总线）与消费（`ProjectHandle`）必须在同一提交生效，否则标记要么丢失、要么没人读取；`ontology` 中的改动是机械替换调用点。超过 200 行时按 AGENTS.md 第 6 节停下拆卡。
- 修订描述来自服务端生成器，标记里只有提议号，不含代理提供的任何文字。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P8-03` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='CommandOriginTest,OriginDescribedGeneratorTest,ChangePipelineAccessTest,CommandBusTest,McpProposalPocTest,ModularityTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 给 `revisions` 表或内核 `Revision` 增加元数据；修订历史接口返回提议详情
- 其它来源（例如 webhook、迁移）的标记
- 修改 `ProposalExecutor` 接口或各执行器

## 执行记录
- 日期：2026-12-19
- 分支：feature/p8-03-command-origin-audit
- 测试：2026-12-19T15:53:22+08:00 通过（3 项）
- 实际改动：命令来源经总线显式传入 CommandContext；批准的 MCP 提议在修订描述末尾追加提议号，只在 ProjectHandle 拼接。
- 偏差：ArchUnit 只导入 wprebuild.app，避免把内核测试中的 ChangePipeline.apply 算作违规。
- 审查：java-reviewer, code-reviewer
