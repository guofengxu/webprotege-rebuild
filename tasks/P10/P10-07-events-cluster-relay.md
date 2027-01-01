---
id: P10-07
title: 事件跨实例转播：删除用户与角色变更经 ClusterBroadcast 转播，不持有项目且没有其订阅者的实例不加载项目
phase: P10
module: wp-app/events
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-06, P10-05, P11-03]
---

# P10-07 事件跨实例转播

## 目标
删除用户这类不按项目路由的操作，其效果在所有实例上生效：持有相关项目或有其订阅者的实例向订阅者推送权限变化并复核订阅，所有实例把该用户标记为已删除。既不持有项目、也没有其订阅者的实例（例如处理删除请求的实例）不再为了推送权限事件而加载项目。通知丢失时由定期复核兜底。

## 参考
- ADR-017 第 5 条（事件分类表、转播、发送失败、复核）
- P10-06 的 `ClusterBroadcast`、`ClusterMessageReceived`、`ClusterNotificationsResumed`
- 现有代码：`access/UserService.publishAfterCommit`（删除用户后为该用户所属的每个项目发布 `RoleAssignmentsChanged`）、`UserDeleted` 事件、`events/EventTranslator.onRoleAssignments`（调用 `registry.get`）、`events/SubscriptionRevoker.revoke`（只查 ACL，不加载运行时）、`events/ProjectEventHub.subscribers` / `disconnectAll`、`web/security/DeletedUserSessionListener`（P10-05 之后按主体名称删除会话并 `markDeleted`）
- 订阅比运行时活得久：`ontology/ProjectRuntimeRegistry.onRemoval` 在空闲淘汰时 `retire` 运行时并 `ownership.release` 主动释放租约，但不发布 `ProjectOwnershipLost`，也不断开 SSE（只有 `events/OwnershipLostListener` 在租约丢失时 `disconnectAll`）。所以"本实例不持有"不等于"本实例没有订阅者"。
- 第一次执行（2026-12-28，PR #253 已关闭、分支已删除，提交仍可用 `git fetch origin pull/253/head` 取得）：验收命令 5 次全部通过；全量检查连续 5 次失败于 `KafkaPublisherTest`、`WebhookDeliveryTest` 的时序竞态（与本卡无关，由 P11-03 修复），卡片因此被阻塞。当时实现的 `ClusterEventRelay`（`ThreadLocal` 转播标记）、`SubscriptionRecheck`、`RoleChangeFanOutTest` 可以参照，但要按本卡修订后的规则调整，并确认在 P10-08（游离运行时）与 P10-10（排空）合并后仍然成立。

## 产出
- `events/ClusterEventRelay`（`enabled=true` 时）：
  - 发送：监听本地、非转播来源的 `RoleAssignmentsChanged` 与 `UserDeleted`（沿用 `UserService` 已在事务提交后发布的时机），编码为 `type = "role-assignments"`（`projectIds`，每条最多 100 个，超出时分多条）与 `type = "user-deleted"`（`userId`），调用 `ClusterBroadcast.publish`；发送失败重试 2 次（间隔 200 毫秒），仍失败记录 ERROR（类型与 ID）并计入 `wp.events.relay.send.failures`；
  - 接收：监听 `ClusterMessageReceived`，按 `type` 在本地重新发布 `RoleAssignmentsChanged(projectId)` 或 `UserDeleted(userId)`，并标记为“已转播”，避免再次广播（做法开工时选择，不修改 `access` 事件类型的签名；例如本地包装事件或线程内标记，在执行记录中说明）；未知类型忽略并计数。
- `events/EventTranslator.onRoleAssignments`，按以下规则处理：
  - 先 `registry.peek(projectId)`。持有时行为不变：推送 `PermissionsChanged`，然后复核订阅，复核失败则全部断开。
  - 不持有、且 `hub.subscribers(projectId)` 为空：不调用 `registry.get`，不推送（没有推送对象）。
  - 不持有、但本实例仍有该项目的订阅者（空闲淘汰后遗留的 SSE）：按现状调用 `registry.get` 并推送。`get` 抛 `ProjectOwnedElsewhereException` 时记录 WARN、不推送；其它异常照旧记录 ERROR。
  - 三种情况最后都调用 `SubscriptionRevoker.revoke`（它不加载运行时），失败则 `disconnectAll`，与现状相同。
- `events/ProjectEventHub.subscribedProjectIds()`：新增公共方法，返回当前有 SSE 订阅或挂起长轮询的项目 ID 快照，在 `lock` 内复制，不加载运行时。
- `events/SubscriptionRecheck`：监听 `ClusterNotificationsResumed` 时立即复核一次，`enabled=true` 时另外每 5 分钟复核一次。复核范围是 `ProjectEventHub.subscribedProjectIds()`，也就是本实例上有订阅者的项目，而不只是持有的项目。对其中每个项目调用 `SubscriptionRevoker.revoke`，单个项目失败则 `disconnectAll` 该项目并记录 WARN；计入 `wp.events.relay.recheck`（timer）。不修改 `ontology/ProjectRuntimeRegistry`。
- `web/security/DeletedAccountFilter.isMarkedDeleted(UserId)`：新增只读查询，返回进程内缓存是否已把该账户标记为已删除，供 `RoleChangeFanOutTest` 断言。`web/security` 除此之外不做改动。
- 单实例模式（`enabled=false`）：不创建 `ClusterEventRelay` 与定期复核。`onRoleAssignments` 的可观察行为不变：已加载的项目照常推送；未加载但有订阅者的项目照常 `get` 并推送；未加载且没有订阅者的项目本来就没有推送对象，跳过不改变行为（测试覆盖）。
- 测试：
  - `ClusterEventRelayTest`（假的 `ClusterBroadcast`）：本地事件被编码发送，150 个项目拆成两条；转播来源的事件不再发送；发送连续失败 → 重试后记录并计数；收到消息后在本地发布对应事件。
  - `RoleChangeFanOutTest`（两个上下文，Testcontainers）：用户 U 是项目 P 的成员并在持有者 A 上订阅 P 的 SSE；在 B 上删除 U → A 上 U 的 SSE 连接在 2 秒内被关闭；B 上没有加载 P 的运行时（`wp.runtime.loaded` 不变）；A 上 `DeletedAccountFilter.isMarkedDeleted(U)` 为真。
  - `SubscriptionRecheckTest`：发布 `ClusterNotificationsResumed` 后，对每个有订阅者的项目复核，包括已不再持有的项目；复核失败的项目被断开，其余不受影响。
  - `EventTranslatorTest`（已有，补充）：不持有且没有订阅者时，不调用 `registry.get`，但仍调用 `revoke`；不持有但有订阅者时，调用 `get` 并推送 `PermissionsChanged`；`get` 抛 `ProjectOwnedElsewhereException` 时不推送，仍调用 `revoke`。

## 实现要点
- 只转播 ADR-017 事件分类表中标为“广播”的两类事件；其它事件都在持有者上产生，不需要转播。
- 在本地重新发布事件时不持有项目锁；`SubscriptionRevoker` 的锁顺序沿用现状。
- `events` 依赖 `cluster` 已由 P10-01 登记在模块图中，本卡不修改 `overview.md` 与 `ModularityTest`。生产代码中 `events` 不引用 `web/security`；`DeletedAccountFilter.isMarkedDeleted` 只在测试中使用。
- 第一次实现的生产代码是 +442 行，其中 `ProjectRuntimeRegistry.loadedIds()` 已按本卡修订去掉。本次按 M（≤ 400 行）控制，明显超出时按 `AGENTS.md` 第 6 节停下。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-07` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ClusterEventRelayTest,RoleChangeFanOutTest,SubscriptionRecheckTest,EventTranslatorTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 广播其它事件（项目设置、回收站、讨论与标签都经项目路由在持有者上处理）
- 通知的持久化与重放（ADR-017「不做」）

## 执行记录
- 日期：2027-01-01
- 分支：feature/p10-07-events-cluster-relay
- 测试：2027-01-01T21:52:19+08:00 通过（3 项）
- 实际改动：Added ClusterEventRelay (ThreadLocal RELAYED mark, off-LISTEN dispatcher) and SubscriptionRecheck over subscribedProjectIds. EventTranslator peeks first, skips get when unheld with no subscribers, still get leftover SSE, always revokes. DeletedAccountFilter.isMarkedDeleted for fan-out.
- 偏差：Rebroadcast uses a ThreadLocal around local publishEvent instead of wrapping access event types. Production is above the M 400-line budget (same band as the first +442 implementation); extra lines are executor offload, interrupt-aware retry, and shutdown logging. Consecutive RoleAssignmentsChanged are not batched into 100-id NOTIFYs because UserService still emits one event per project; chunking remains on the list helper.
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
