---
id: P10-02
title: 租约生命周期：排空与关闭时释放，失去租约时关闭事件连接与索引句柄，数据目录独占锁
phase: P10
module: wp-app/cluster
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-01]
---

# P10-02 租约生命周期

## 目标
实例正常停止时先排空、再逐个退役运行时并释放租约，其它实例无需等待租期结束即可接管；失去某个项目的租约时，本实例上该项目的 SSE 与长轮询被关闭、环形缓冲被丢弃、Lucene 索引句柄被关闭；两个实例误用同一个数据目录时第二个启动失败。

## 参考
- ADR-017 第 1 条（失去租约时、释放）、第 4 条（数据目录独占）、第 8 条（排空与滚动发布）
- P10-01 的 `LeaseKeeper`、`ClusterProjectOwnership`、`ProjectOwnershipLost`、`JdbcProjectLeases`；注册表对 `ProjectOwnershipLost` 的监听
- 现有代码：`events/ProjectEventHub.disconnectAll(projectId)`、`search/ProjectSearchIndex.close(projectId)`（目前没有调用方）、`search/DataDirectoryProperties`

## 产出
- `cluster/LeaseKeeper` 实现 `SmartLifecycle`（`enabled=true` 时），停止顺序：
  1. 本地进入排空状态：`acquire` 对未持有的项目返回 `OwnedElsewhere`（地址为空，`retryAfter = 1`）；执行 `update cluster_instances set draining = true where instance_id = ?`，失败时记录 WARN 并继续；
  2. 等待 `drain-delay`；
  3. 对每个持有的项目依次：发布 `ProjectOwnershipLost(projectId, DRAIN)`（同步：注册表在本线程上退役运行时、等正在执行的写入结束，事件与搜索的监听器关闭连接与句柄），然后释放租约；
  4. 删除本实例的 `cluster_instances` 行，停止续约线程。
  - `cluster` 不调用注册表或其它模块，只发布事件（模块依赖见 ADR-017「后果」）。
  - P10-01 中注册表对 `ProjectOwnershipLost` 的处理：`reason = DRAIN` 时同步驱逐，其余原因仍在另一个虚拟线程上驱逐。
  - 生命周期阶段排在 Web 服务器优雅停止之后（`server.shutdown=graceful` 由 P10-10 写入 `application.yaml`；本卡的测试中自行设置）。
  - 超过 Spring 的 `timeout-per-shutdown-phase` 仍未释放的租约：记录 ERROR（数量与项目 ID）并计入 `wp.cluster.drain.unreleased`，按租期自然过期。
- `cluster/DrainState`：`boolean draining()`，供 P10-10 的 readiness 使用。
- `events` 包新类 `OwnershipLostListener`：监听 `ProjectOwnershipLost` → `ProjectEventHub.disconnectAll(projectId)`，并丢弃该项目的环形缓冲（新增 `ProjectEventHub.forget(projectId)`：在 hub 锁内删除 `windows` 中的项），使再次取得租约后从空缓冲开始，客户端重连得到 `resync`。
- `search` 包新类 `OwnershipLostIndexCloser`：监听 `ProjectOwnershipLost` → `ProjectSearchIndex.close(projectId)`；目录保留；关闭失败记录 WARN，不影响其它监听器。
- `cluster/DataDirectoryLock`：启动时对 `${wp.data-dir}/.instance.lock` 用 `FileChannel.tryLock` 取独占锁并持有到进程结束；取不到（返回 `null`）或抛 `OverlappingFileLockException` → 启动失败，消息写明“数据目录已被另一个进程使用，每个实例必须使用独占的 wp.data-dir”。单实例模式同样启用。
- 指标：`wp.cluster.drain`（timer，排空总耗时）、`wp.cluster.drain.unreleased`（counter）。
- 测试：
  - `LeaseDrainTest`（Testcontainers，两个上下文）：A 持有两个项目，关闭 A 的上下文后 `project_leases` 中这两行均已过期、`epoch` 不变，`cluster_instances` 中没有 A；B 随即可以抢占（不等租期）且 `epoch + 1`；关闭期间正在执行的写入成功提交，关闭开始之后新到的写入得到 503；标记 `draining` 的语句失败（注入）时排空照常完成。
  - `OwnershipLostListenerTest`：发布 `ProjectOwnershipLost` 后，该项目的 SSE 订阅者收到完成、长轮询返回；再次订阅时 `Last-Event-ID` 落在旧缓冲内也得到 `resync`；其它项目不受影响。
  - `OwnershipLostIndexCloserTest`：失去租约后索引句柄关闭，再次取得租约后搜索按修订号增量更新或重建，结果正确。
  - `DataDirectoryLockTest`：同一目录第二次加锁失败并给出上述消息（同一 JVM 内的重叠锁也是这条消息）；不同目录互不影响。

## 实现要点
- 排空时退役与释放逐个项目进行；单个项目的退役等待生成锁，排空线程本身不持有任何项目锁。
- `disconnectAll` 与 `forget` 只取 hub 锁，不取项目的生成锁（与 `publish` 的锁顺序“生成锁 → hub 锁”不冲突）。
- 每个 `ProjectOwnershipLost` 监听器自行捕获异常并记录，一处失败不阻止其余监听器与后续释放。
- 单实例模式下没有 `LeaseKeeper`，排空步骤不执行；`DataDirectoryLock` 照常生效。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-02` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='LeaseDrainTest,OwnershipLostListenerTest,OwnershipLostIndexCloserTest,DataDirectoryLockTest,ClusterRuntimeRegistryTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- readiness 与 actuator、`server.shutdown` 写入 `application.yaml`（P10-10）
- 请求转发（P10-03）；上传暂存目录的迁移（P10-09）；主动再平衡（ADR-017「不做」）

## 执行记录
- 日期：2026-12-27
- 分支：feature/p10-02-lease-lifecycle-drain
- 测试：2026-12-27T11:16:34+08:00 通过（3 项）
- 实际改动：实例正常停止时排空并释放租约（无需等租期），失去租约时关闭 SSE/长轮询并丢弃环形缓冲、关闭 Lucene 句柄，启动时对 wp.data-dir 加独占锁。审查后：DRAIN 时注册表先于 forget 同步驱逐、排空期间停止续约、异步驱逐捕获异常。
- 偏差：LeaseKeeper.getPhase() 为 Integer.MAX_VALUE，排空发生在 Tomcat 优雅停止之前，以便 drain-delay 期间仍返回 503；卡片「排在 Web 服务器优雅停止之后」若按 Spring 相位字面会先停 HTTP。
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
