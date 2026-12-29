---
id: P10-07
title: 事件跨实例转播：删除用户与角色变更经 ClusterBroadcast 转播，权限推送与订阅复核只针对本实例持有的项目
phase: P10
module: wp-app/events
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency]
status: blocked
depends_on: [P10-06, P10-05]
---

# P10-07 事件跨实例转播

## 目标
删除用户这类不按项目路由的操作，其效果在所有实例上生效：持有相关项目的实例向订阅者推送权限变化并复核订阅，所有实例把该用户标记为已删除。处理请求的实例不再为了推送权限事件而加载它并不持有的项目。通知丢失时由定期复核兜底。

## 参考
- ADR-017 第 5 条（事件分类表、转播、发送失败、复核）
- P10-06 的 `ClusterBroadcast`、`ClusterMessageReceived`、`ClusterNotificationsResumed`
- 现有代码：`access/UserService.publishAfterCommit`（删除用户后为该用户所属的每个项目发布 `RoleAssignmentsChanged`）、`UserDeleted` 事件、`events/EventTranslator.onRoleAssignments`（调用 `registry.get`）、`events/SubscriptionRevoker.revoke`、`events/ProjectEventHub.disconnectAll`、`web/security/DeletedUserSessionListener`（P10-05 之后按主体名称删除会话并 `markDeleted`）

## 产出
- `events/ClusterEventRelay`（`enabled=true` 时）：
  - 发送：监听本地、非转播来源的 `RoleAssignmentsChanged` 与 `UserDeleted`（沿用 `UserService` 已在事务提交后发布的时机），编码为 `type = "role-assignments"`（`projectIds`，每条最多 100 个，超出时分多条）与 `type = "user-deleted"`（`userId`），调用 `ClusterBroadcast.publish`；发送失败重试 2 次（间隔 200 毫秒），仍失败记录 ERROR（类型与 ID）并计入 `wp.events.relay.send.failures`；
  - 接收：监听 `ClusterMessageReceived`，按 `type` 在本地重新发布 `RoleAssignmentsChanged(projectId)` 或 `UserDeleted(userId)`，并标记为“已转播”，避免再次广播（做法开工时选择，不修改 `access` 事件类型的签名；例如本地包装事件或线程内标记，在执行记录中说明）；未知类型忽略并计数。
- `events/EventTranslator.onRoleAssignments`：改为 `registry.peek(projectId)`；本实例不持有该项目时直接返回（既不推送也不复核，持有者会处理）。持有时行为不变（推送 `PermissionsChanged`，复核订阅，失败则全部断开）。
- `events/SubscriptionRecheck`：监听 `ClusterNotificationsResumed` 时立即、以及（`enabled=true` 时）每 5 分钟，对本实例持有的每个项目调用 `SubscriptionRevoker.revoke`，单个项目失败则 `disconnectAll` 该项目并记录 WARN；计入 `wp.events.relay.recheck`（timer）。
- 单实例模式（`enabled=false`）：不创建 `ClusterEventRelay` 与定期复核；`onRoleAssignments` 的 `peek` 对已加载的项目返回句柄、对未加载的项目返回空——未加载的项目没有订阅者，跳过不改变行为（测试覆盖）。
- 测试：
  - `ClusterEventRelayTest`（假的 `ClusterBroadcast`）：本地事件被编码发送，150 个项目拆成两条；转播来源的事件不再发送；发送连续失败 → 重试后记录并计数；收到消息后在本地发布对应事件。
  - `RoleChangeFanOutTest`（两个上下文，Testcontainers）：用户 U 是项目 P 的成员并在持有者 A 上订阅 P 的 SSE；在 B 上删除 U → A 上 U 的 SSE 连接在 2 秒内被关闭；B 上没有加载 P 的运行时（`wp.runtime.loaded` 不变）；A 上 `DeletedAccountFilter` 的缓存已把 U 标记为已删除。
  - `SubscriptionRecheckTest`：发布 `ClusterNotificationsResumed` 后对每个持有的项目复核；复核失败的项目被断开，其余不受影响。
  - `EventTranslatorTest`（已有，补充）：未持有项目时 `onRoleAssignments` 不调用 `registry.get`。

## 实现要点
- 只转播 ADR-017 事件分类表中标为“广播”的两类事件；其它事件都在持有者上产生，不需要转播。
- 在本地重新发布事件时不持有项目锁；`SubscriptionRevoker` 的锁顺序沿用现状。
- `events` 依赖 `cluster` 已由 P10-01 登记在模块图中，本卡不修改 `overview.md` 与 `ModularityTest`。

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
- [ ] 产出清单中的每一项都已存在
- [ ] 验收命令全部通过
- [ ] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [ ] 执行记录已填写

## 不在本卡范围
- 广播其它事件（项目设置、回收站、讨论与标签都经项目路由在持有者上处理）
- 通知的持久化与重放（ADR-017「不做」）

## 阻塞
- 日期：2026-12-28
- 原因：全量检查 ./mvnw -q verify 连续 5 次失败，失败点均不在本卡范围：KafkaPublisherTest.broker_pause_holds_kafka_cursor_while_webhooks_advance_then_recovers（pause 期间 kafka 游标 1→2，单独重跑通过）与 WebhookDeliveryTest（dual_dispatchers 期望 1 次投递实为 2；slow_webhook 超时）。卡片验收命令 5 次全部通过。P10-07 产出（ClusterEventRelay、SubscriptionRecheck、EventTranslator.peek、RoleChangeFanOutTest）已实现。建议人在较空闲时重跑 test，或另开卡隔离这两个 integration 竞态；不要在本卡修 kafka/webhook。
