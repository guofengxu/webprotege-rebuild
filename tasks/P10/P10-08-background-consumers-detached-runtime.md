---
id: P10-08
title: 后台消费者：投影、关注邮件与投影重建在非持有实例上用只读游离运行时，不抢占其它实例持有的项目
phase: P10
module: wp-app/ontology
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-01]
---

# P10-08 后台消费者与游离运行时

## 目标
多实例下，`projection` 与 `watch-mail` 两个 outbox 消费者不论在哪个实例上取得游标锁，都能处理全部项目，且不会抢走其它实例持有的项目；投影重建同样如此。反复等待持有者追上的消息能被看到，而不是静默地无限重试。

## 参考
- ADR-017 第 7 条（后台消费者、游离运行时）
- 现有代码：`projection/ProjectionOutboxConsumer.processProject`（`registry.get` 后在读锁内检查 head，不够新时抛 `OutboxRetryLater`）、`projection/ProjectionRebuilder.rebuild`、`watch/WatchNotificationOutboxConsumer`（`registry.get` 后在读锁内匹配）、`ontology/ProjectRuntimeFactory.create`、`ontology/ProjectRuntimeRegistry`
- P10-01 的 `ProjectOwnership.heldEpoch`、注册表的 `peek`

## 产出
- `ontology/ProjectRuntimeFactory`：增加无监听器变体 `createDetached(ProjectId)`：与 `create` 读取相同的快照与修订日志，但不注册提交后的监听器、不发布任何事件。
- `ontology/ProjectReadAccess`（新类，供 `projection` 与 `watch` 使用）：`<T> T readAtLeast(ProjectId projectId, long minRevision, Function<ProjectHandle, T> reader)`：
  - 本实例持有该项目（`registry.peek` 有值；单实例模式下回退到 `registry.get`，行为与现在相同）→ 用注册表的句柄（head 不够新时抛 `OutboxRetryLater`，等持有者的提交追上）；
  - 否则使用**游离运行时**：由 `createDetached` 加载，不取租约、不进入注册表，放在独立的 Caffeine 缓存中（最多 2 个，访问后 2 分钟过期，`wp.runtime.detached-max`、`wp.runtime.detached-idle` 可配，默认值写在属性类中）；head 小于 `minRevision` 时丢弃并重新加载一次，仍不够新则抛 `OutboxRetryLater`；
  - `reader` 在该句柄的读锁内执行；游离句柄只用于读取，Javadoc 写明调用方不得经它写入；
  - 指标：`wp.runtime.detached.load`（timer）、`wp.runtime.detached.reload`（counter）、`wp.runtime.detached.retry_later`（counter）；同一项目连续 10 次 `OutboxRetryLater` 时记录一次 WARN（项目、所需修订号、当前 head）。
- `projection/ProjectionOutboxConsumer`、`projection/ProjectionRebuilder`、`watch/WatchNotificationOutboxConsumer`：把 `registry.get` 改为 `ProjectReadAccess.readAtLeast`（最小修订号取本批消息的最大修订号；`ProjectionRebuilder` 用 `readAtLeast(id, 0, …)`）。
- 测试：
  - `ProjectReadAccessTest`：持有时走注册表（不创建游离运行时）；不持有时创建游离运行时，注册表中没有该项目、`project_leases` 中没有本实例的行；游离运行时落后时重新加载一次；第三个项目使最早的游离运行时被驱逐；游离运行时加载时没有监听器被调用（搜索索引与事件环形缓冲无变化）；连续 `OutboxRetryLater` 达到阈值时记录 WARN。
  - `ProjectionConsumerOnNonOwnerTest`（两个上下文，`wp.projection.enabled=true`）：A 持有项目并写入修订，让 B 取得 `projection` 消费者的游标锁（例如关闭 A 的 outbox 中继），投影表追上 A 的 head，A 仍是持有者。
  - 已有的投影、投影重建与关注邮件测试保持通过。

## 实现要点
- 游离运行时没有租约，它的生成锁与持有者的无关；只读使用不违反 ADR-006 的单写者。不要把它放进 `ProjectRuntimeRegistry`，否则 `ProjectOwnershipLost` 与释放租约的逻辑会作用在它身上。
- 每个实例的运行时内存上限为 `wp.runtime.max-loaded`（持有的项目）+ `detached-max`。
- 本卡不修改 `application.yaml`。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-08` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectReadAccessTest,ProjectionConsumerOnNonOwnerTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 迁移导入的锁与上传暂存（P10-09）
- 按消费者分区游标、修改 outbox 中继本身的认领与退避

## 执行记录
- 日期：2026-12-29
- 分支：feature/p10-08-background-consumers-detached-runtime
- 测试：2026-12-29T15:35:27+08:00 通过（3 项）
- 实际改动：投影、关注邮件与投影重建改为 ProjectReadAccess.readAtLeast：本实例持有时走注册表，否则 createDetached 加载只读游离运行时（FIFO 最多 2 个、访问后 2 分钟过期），不取租约。head 落后时重载一次再 OutboxRetryLater，连续 10 次 WARN。
- 偏差：游离缓存不用 Caffeine maximumSize（TinyLFU 在容量 2 时不是 FIFO），用 LinkedHashSet 做 LRU。审查提出的 rebuild 改用日志 head 未做：卡片指定 readAtLeast(id, 0)。
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
