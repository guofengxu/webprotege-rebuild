---
id: P11-03
title: 后端测试：消除 KafkaPublisherTest 与 WebhookDeliveryTest 的时序竞态，全量检查不再偶发失败
phase: P11
module: wp-app
type: impl
size: S
work_type: test-data
ecc_extra: []
status: done
depends_on: []
---

# P11-03 后端测试：消除 Kafka 与 Webhook 集成测试的时序竞态

## 目标
`./mvnw -q verify` 不再因为 `KafkaPublisherTest`、`WebhookDeliveryTest` 偶发失败：两个测试类的断言只依赖测试自己等到的状态，不再取决于机器负载和 outbox 消费的时机。

## 参考
- 出现记录（都在全量检查中出现，重跑后通过或本地未复现）：P6-59、P9-04、P10-03、P10-05 的执行记录；P6-61 的「阻塞」与复核（本地 `WebhookDeliveryTest` 超时，CI 通过）；P11-01「不在本卡范围」。
- P10-07 第一次实现（PR #253，已关闭，分支已删除，提交仍可通过 `refs/pull/253/head` 取得）：验收命令 5 次全部通过，全量检查连续 5 次失败，失败点是：
  - `KafkaPublisherTest$Publishing.broker_pause_holds_kafka_cursor_while_webhooks_advance_then_recovers`：pause 期间 Kafka 游标 1→2（单独重跑通过）；
  - `WebhookDeliveryTest$Delivery.dual_dispatchers_send_once_and_stale_claim_is_ignored`：期望 1 次投递，实际 2 次；
  - `WebhookDeliveryTest$Delivery.slow_webhook_does_not_block_other_webhook_or_projection`：等待超时。
- 原因分析（2027-01-01）：
  - Kafka：用例在 pause 之前只等 `consumerLastId(jdbc, KafkaOutboxConsumer.CONSUMER_NAME) > 0` 就记下 `kafkaCursor`（约 237–239 行）。建项目本身也会写 outbox 行，游标到 1 时 `Warm` 那一行可能还在发送途中，在 `docker pause` 生效前被确认，之后 `isEqualTo(kafkaCursor)` 就会看到游标从 1 变成 2。
  - Webhook：`Delivery` 嵌套类配置了 `wp.webhooks.request-timeout=2s`（约 79 行），`WebhookDispatcher` 把它用作 HTTP 请求超时（`WebhookDispatcher.java` 约 206 行），超时按失败处理，50–200ms 后重试。`RecordingHook` 先记录请求、再执行处理器（约 429 行），而三个用例用 latch 把钩子挂住：`slow_webhook…`、`dual_dispatchers…`、`disable_cancels_pending…`。负载高时挂住超过 2 秒，请求就会被重试，于是 `hasSize(1)` 失败，`size() == 1` 永远等不到。
- 相关卡：P6-21（Webhook 投递）、P6-35（Kafka 发布）；`tasks/P11/EPIC.md`。

## 产出
- `backend/wp-app/src/test/java/wprebuild/app/integration/KafkaPublisherTest.java`：`broker_pause_holds_kafka_cursor_while_webhooks_advance_then_recovers` 在 `createClass(owner, projectId, "Warm")` 之后取 `long warmId = outboxIdsFor(jdbc, projectId).getLast()`，把 pause 前的等待改为 Kafka 游标与 webhook 游标都 `>= warmId`，然后再记下 `kafkaCursor` 与 `webhookCursor`。其余步骤与断言不变。
- `backend/wp-app/src/test/java/wprebuild/app/integration/WebhookDeliveryTest.java`：
  - `Delivery` 的 `wp.webhooks.request-timeout` 由 `2s` 改为 `10s`（生产默认值）；
  - `dual_dispatchers_send_once_and_stale_claim_is_ignored` 中手工构造的第二个 `WebhookProperties`，其 `requestTimeout`（第 8 个参数）同样改为 10 秒。
- 不修改生产代码（`src/main/`），也不修改其它测试类。

## 实现要点
- 请求超时必须小于 `wp.webhooks.lease`（`Delivery` 中是 16s）：`JdbcWebhookRepository.claimDue` 会重新认领租约已过期的投递，超时大于租约时，挂住期间同样会产生重复投递。所以取 10s，不要取 30s 之类比租约还长的值。
- 不放宽断言：`hasSize(1)`、`size() == 1`、`hasSize(3)`、`isEqualTo(kafkaCursor)` 都保持原样，也不加重跑注解或 `@Disabled`。
- 竞态取决于时机，改动前不一定能复现；在执行记录中写明改动前是否复现过。
- 验收命令把两个测试类连续运行 3 次，有一次失败就算失败。某次失败且原因不是上面两类竞态时，按 `AGENTS.md` 第 6 节停下，不在本卡修改生产代码。

## ECC 技能
工作项类型：`test-data` —— 测试语料与测试支持代码。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P11-03` 查看。

- 开工前加载的 skill：`java-coding-standards`
- 提交前调用的审查 agent：`code-reviewer`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
for i in 1 2 3; do ./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='KafkaPublisherTest,WebhookDeliveryTest' || exit 1; done
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写（含改动前是否复现）

## 不在本卡范围
- 修改 `WebhookDispatcher`、`KafkaOutboxConsumer`、`JdbcWebhookRepository` 等生产代码，或调整它们的默认配置。
- `ProjectionIncrementalTest` 等其它偶发失败的测试。
- 修改 `.github/workflows/ci.yml`（开发标准文件）。

## 执行记录
- 日期：2027-01-01
- 分支：feature/p11-03-kafka-webhook-test-races
- 测试：2027-01-01T19:20:27+08:00 通过（3 项）
- 实际改动：KafkaPublisherTest 在 Warm 后等 Kafka/webhook 游标 >= warmId 再记游标；WebhookDeliveryTest 的 request-timeout 与 dual_dispatchers 手工 WebhookProperties 改为 10s；createWebhook 前等 webhook 游标越过项目已有 outbox。改动前未复现 pause 游标 1→2 与 dual_dispatchers 双投；上一轮验收第 2 次循环复现过 retries_until_success 因项目创建 outbox 晚消费导致 size() 从 2 跳到 4、永远等不到 3。
- 偏差：按人工确认反馈扩大产出：createWebhook 前等待 webhook 游标越过该项目已有 outbox 行；disabled_trashed 不再用较弱的 consumerRegistered。未改生产代码，未放宽断言。
- 审查：code-reviewer
