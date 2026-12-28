---
id: P10-06
title: 跨实例通知端口：cluster 模块的 ClusterBroadcast（PostgreSQL LISTEN/NOTIFY），独立监听连接、健康检查与重连
phase: P10
module: wp-app/cluster
type: impl
size: S
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-01]
---

# P10-06 跨实例通知端口

## 目标
`cluster` 模块提供一个与业务无关的跨实例通知端口：任意模块可以向所有实例广播一条带类型的短消息，其它实例收到后在本地发布 Spring 事件。监听连接断开、被连接池回收或静默失效时能被发现并重连，重连后通知订阅方补做复核。

## 参考
- ADR-017 第 5 条（通用端口、监听连接不从连接池取得、健康检查、重连）
- P10-01 的 `ClusterProperties`、实例 ID
- PgJDBC：`PGConnection.getNotifications(int)`、`pg_notify` 的 8000 字节上限

## 产出
- `cluster/ClusterBroadcast`（`enabled=true` 时）：
  - `void publish(String type, String payload)`：`select pg_notify('wp_cluster', ?)`，消息 JSON 为 `{"type", "origin"（本实例 ID）, "payload"}`；编码后超过 7000 字节 → `IllegalArgumentException`（调用方负责拆分）；数据库错误原样抛出，由调用方决定重试；
  - 计入 `wp.cluster.broadcast.sent`（tag `type`）与 `wp.cluster.broadcast.send.failures`。
- `cluster/ClusterListener`（`SmartLifecycle`，`enabled=true` 时）：
  - 监听连接用 `DriverManager.getConnection`（取 `spring.datasource.*` 的 URL、用户名与密码）单独建立，**不从 Hikari 取得**；执行 `LISTEN wp_cluster`，在虚拟线程上循环 `getNotifications(1000)`；
  - 每 30 秒在该连接上执行一次 `select 1`，失败或 `getNotifications` 抛异常 → 关闭连接，指数退避重连（1 秒起，最长 30 秒），重连成功后发布本地事件 `ClusterNotificationsResumed`；
  - 每条通知单独解析与分发：`origin` 是自己时忽略；否则发布本地事件 `ClusterMessageReceived(type, payload, origin)`；单条通知的解析或监听器异常记录 ERROR 并计入 `wp.cluster.broadcast.handler.errors`，不中断循环；
  - 状态 `boolean connected()`，供 P10-10 的 readiness 使用；
  - 指标：`wp.cluster.broadcast.received`（tag `type`）、`wp.cluster.broadcast.reconnects`、`wp.cluster.broadcast.handler.errors`。
- 单实例模式（`enabled=false`）：不创建 `ClusterListener`；提供一个空操作的 `ClusterBroadcast` 实现，`publish` 什么也不做，使调用方不需要判断模式。
- 测试 `ClusterBroadcastTest`（Testcontainers，两个 `ClusterBroadcast` / `ClusterListener` 组合模拟两个实例）：
  - A 发送的消息 B 在 2 秒内收到并发布 `ClusterMessageReceived`，A 自己不发布；
  - 7000 字节以上的消息被拒绝；
  - 一条格式错误的通知（直接 `pg_notify` 写入非 JSON）只计入错误，下一条正常消息照常收到；
  - 用 `pg_terminate_backend` 终止 B 的监听连接后，B 在退避时间内重连并发布 `ClusterNotificationsResumed`，之后的消息照常收到；
  - 监听连接不计入 Hikari 的活动连接数。

## 实现要点
- 本卡不定义任何业务消息类型，不依赖 `access`、`events` 等模块；业务事件的编解码与转播在 P10-07。
- 通知是“尽力而为”：断线期间丢失的通知由订阅方在 `ClusterNotificationsResumed` 时复核弥补，不做持久化重放。
- 通知处理线程上不持有任何项目锁；监听器若需要较长处理，自行转到其它线程。
- 本卡不修改 `application.yaml`。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-06` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ClusterBroadcastTest,ModularityTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 删除用户、角色变更等业务事件的转播（P10-07）
- 通知的持久化与重放（ADR-017「不做」）

## 执行记录
- 日期：2026-12-28
- 分支：feature/p10-06-cluster-broadcast
- 测试：2026-12-28T14:37:58+08:00 通过（3 项）
- 实际改动：cluster 模块增加 ClusterBroadcast / ClusterListener：pg_notify 通用端口、独立 LISTEN 连接、30 秒健康检查与指数退避重连；单实例为空操作。审查修复了 LISTEN 失败漏连接、stop 后 connected 残留、连接超时。
- 偏差：无
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
