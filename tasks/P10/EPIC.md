# P10 多实例部署（按项目路由）：卡片清单

> **重新启动（2026-12-10，人的决定，记录于 `tasks/P6/EPIC.md`「规划卡重新启动」）**：规划卡 `P6-40` 的状态由 `cancelled` 改回 `todo`，按「规划卡一次只做一张」与其它三张依次开工；首期范围（或方向）、展开的卡片、依赖关系与共享文件由它写入本文件。
>
> **两位阶段号（2026-11-24 已支持）**：人决定修改卡号定义并保留 P10。卡号、任务分支与 `Task:` 尾注改为阶段号 0 ~ 99（不带前导零）、编号两位，`P10-01` 与分支 `docs/p10-01-<短描述>` 可以通过校验；阶段与卡号按数字排序（P9 在 P10 之前）。修改见 `tasks/P6/EPIC.md`「规划卡暂缓与新阶段目录」中的「两位阶段号」。

本阶段承接 P6 第二轮候选项“多实例部署”（`tasks/P6/EPIC.md`「第二轮优先级」与「多实例现状」）。P6 卡号已用到 P6-99，所以由规划卡 `P6-40` 在本目录下编写任务卡，而不是接在 P6 后面。

## 来源与已知要点

- 规划卡：`tasks/P6/P6-40-multi-instance-planning.md`（依赖 P6-52、P6-27、P6-21，均已完成）。
- 已经支持多实例的部分：P6-08 outbox 中继、P6-21 webhook 投递、P6-12 投影。
- 只在单实例下成立的部分：P3-03 `ProjectRuntime` 注册表、P3-21 / P6-03 事件订阅、P3-19 Lucene 索引、P6-52 会话注册表与“已删除”检查的缓存、P6-27 上传暂存、Web 会话。

## 候选项（方向由 P6-40 提出，人确认）

| # | 候选项 | 规划时要回答的问题 |
|---|---|---|
| 1 | ADR 草案（状态“提议”） | 项目归属与故障接管、路由（含 SSE 与长轮询）、会话（是否引入 Spring Session）、搜索索引、上传暂存与其它本地文件、运维 |
| 2 | PoC（第一张卡） | 附可量化的通过标准，例如故障接管时间、两实例并发写同一项目时没有双写、归属转移期间编辑的失败率 |
| 3 | 其余实现卡 | 按 ADR 草案的结论拆分 |

约束：不修改 ADR-006；若方案需要改变“单写者”的含义，在新 ADR 中说明与 ADR-006 的关系，由人决定。

## 编号规则

- 卡号：从 `P10-01` 起，取开工时 main 上本目录中的最大编号 + 1，最多到 `P10-99`。
- Flyway 版本号、BS 编号、ADR 编号全局唯一：仍取当时 main 上已分配（含已规划未实现）的最大值 + 1，见 `tasks/P6/EPIC.md`「规划卡的编号规则」。
- 本阶段的卡可以依赖 P6 的卡，`depends_on` 直接写卡号。
- ADR 草案的结论、展开的卡片、依赖关系与共享文件写在本文件，不再写进 `tasks/P6/EPIC.md`。

## 规划结果（P6-40，2026-12-12）

依据：ADR-017（草案，状态“提议”）；ADR-001、ADR-005 ~ ADR-007、ADR-009、ADR-010；`docs/01-rea/write-path.md` 的 WP-1 ~ WP-8。现有代码（核实于 2026-12-12）：`ontology/ProjectRuntimeRegistry`（Caffeine，`ConcurrentAppendException` 后不驱逐过期运行时）、`events/ProjectEventHub` 与 `EventTranslator`（进程内；删除用户时在处理请求的实例上加载该用户的全部项目）、`search/ProjectSearchIndex`（本地目录，落后时在搜索时自动重建；提交后的监听器在写线程上调用 `registry.get`）、`web/security/SecurityConfig` 与 `DeletedAccountFilter`、`DeletedUserSessionListener`（进程内会话注册表与缓存）、`ontology/upload/UploadStaging`（默认在系统临时目录，重启后文件残留）、`projection/ProjectionOutboxConsumer`、`ProjectionRebuilder` 与 `watch/WatchNotificationOutboxConsumer`（对任意项目 `registry.get`）、`migration/MigrationRunner`（无锁）；已支持多实例的 outbox 中继、webhook 与邮件投递、投影写入。开工时 main 上 ADR 最大为 ADR-016、编辑器 Flyway 已分配到 V17（P9-02）、BS 最大为 BS-29；P7 ~ P9 的卡都未开工。

草案经 planner、architect、silent-failure-hunter 三方审查后修订（2026-12-12）：增加写入栅栏；释放租约改为置为过期、不删除行；路由过滤器只查询、不抢占；跨实例通知拆为 `cluster` 的通用端口与 `events` 的转播；转发区分“未送达”（503）与“结果未知”（502）；补充失败的日志、指标与测试要求；卡片由 10 张调整为 12 张。

### 决定（「ADR 草案的方向」由人在提交前确认；第 1、2、3 条与“一次拆出全部卡、PoC 为第一张”已由人于 2026-12-12 决定）

| # | 议题 | 决定 |
|---|---|---|
| 1 | 项目归属 | **数据库租约表**（人已决定）：`project_leases`（实例、`epoch`、到期时间，行不删除、`epoch` 只增）与 `cluster_instances`（地址、心跳、排空），编辑器 Flyway **V18**。抢占、批量续约、释放都是单条自动提交语句，到期一律用数据库时间。本地有效期 = 最近一次成功语句的发出时刻 + `lease-ttl` − `fence-margin`。**写入栅栏**：`JdbcRevisionLog.append` 在同一事务中经 `AppendFence` 校验 `(project, instance, epoch)` 仍有效（`for share`），不通过 → 503 `PROJECT_MOVING`；单写者由数据库保证，ADR-006 不改，WP-5 仍是最后防线。失去租约 → 发布 `ProjectOwnershipLost`，注册表、事件、搜索各自监听；提交后的监听器不在写线程上调用 `registry.get`。 |
| 2 | 路由 | **网关按项目 ID 一致性哈希 + 应用内转发**（人已决定）：路由过滤器排在 Spring Session 与 Spring Security 之前，只查询、不抢占；只向心跳新鲜、租约有效的持有者转发；JDK `HttpClient` 流式转发（含 SSE 与长轮询，空闲看门狗），最多一跳（`X-WP-Cluster-Hop`），持有者自己认证。连接失败 503 `PROJECT_OWNER_UNAVAILABLE`；已送出未收到响应头 502 `PROJECT_OWNER_RESULT_UNKNOWN`；响应开始后出错则异常中断；不重试。`/mcp` 缓冲请求体，按 `tools/call` 的 `params.arguments.projectId` 转发，本地遇到“项目在别处”返回带错误码的工具错误。不做重定向与主动再平衡。 |
| 3 | 会话 | **引入 Spring Session JDBC**（人已决定），单实例时同样启用；会话表为编辑器 Flyway **V19**；删除 `SessionRegistryImpl`、`HttpSessionEventPublisher` 与 `sessionConcurrency`，删除用户时按主体名称删除全部会话，P6-52 的会话失效跨实例生效；Cookie 名称显式配置；会话反序列化失败按 401 处理。 |
| 4 | 搜索索引 | 每个实例独占 `wp.data-dir`（启动时文件锁，含同 JVM 重叠锁）；归属转移后在新持有者上按修订号增量更新或重建，不共享存储。 |
| 5 | 跨实例通知 | `cluster` 提供通用端口 `ClusterBroadcast` / `ClusterMessageReceived`（PostgreSQL `LISTEN` / `NOTIFY`，通道 `wp_cluster`；监听连接不从连接池取得，30 秒 `select 1` 检查，断线重连）；`events` 负责删除用户与角色变更的转播，发送失败有限重试并记录，重连后与每 5 分钟复核持有项目的订阅。 |
| 6 | 上传暂存与本地文件 | 暂存留在本机磁盘，默认目录移到 `${wp.data-dir}/upload-staging`，启动时清理残留；按项目路由使上传与应用落在同一持有者；转移后返回现有的 404 `UPLOAD_NOT_FOUND`。`MigrationRunner` 导入期间在专用连接上持有会话级咨询锁。 |
| 7 | 后台消费者 | `projection`、`watch-mail` 与投影重建在非持有实例上使用只读的游离运行时（无监听器的工厂变体，不取租约、不进注册表，最多 2 个、空闲 2 分钟），重载与等待有指标和 WARN。 |
| 8 | 运维 | wp-app 引入 actuator（`health`、`metrics`）；readiness 含数据库、本地有效期、通知监听连接与排空状态；`server.shutdown=graceful`，停止时排空 → 发布 `ProjectOwnershipLost` 退役 → 释放租约，未释放的记 ERROR 与指标；`wp.cluster.*` 指标；`compose.cluster.yaml` 与 `docs/ops/multi-instance.md`。 |

### 不做

主动再平衡与按负载迁移；同一项目的只读副本分布到多个实例；跨数据中心；数据库高可用；上传暂存与 Lucene 的共享存储；实例间请求的签名或 mTLS；Prometheus 注册表与告警规则；Kubernetes 清单；JSON-RPC 批量请求的拆分转发；通知的持久化重放。

### 展开卡片

| 卡片 | 内容 | 模块 |
|---|---|---|
| P10-01 | **PoC**：V18 租约表、`cluster` 模块（`ProjectOwnership`、`JdbcProjectLeases`、`LeaseKeeper`）、`revision` 的 `AppendFence` 与 `LeaseAppendFence`、注册表接入（加载失败释放、生成锁内禁止 `get`）、搜索提交监听改用 `peek`、503 `PROJECT_OWNED_ELSEWHERE` / `PROJECT_MOVING`、模块图登记；两实例 PoC 报告，附 6 条通过标准（无双写、故障接管时间、强制转移失败率、自我隔离与栅栏、开销、吞吐参照） | wp-app/cluster |
| P10-02 | 租约生命周期：排空与关闭时释放（`SmartLifecycle`，经 `ProjectOwnershipLost` 退役）、失去租约时关闭 SSE / 长轮询并丢弃环形缓冲、关闭索引句柄，数据目录独占锁 | wp-app/cluster |
| P10-03 | 按项目转发：`ClusterDirectory`（只查询）、`ProjectRoutingFilter`、`OwnerForwarder`（流式，含 SSE 与长轮询，响应超时与空闲看门狗），最多一跳，503 / 502 / 异常中断 | wp-app/cluster |
| P10-04 | `/mcp` 按请求体中的项目 ID 转发；未路由计数；`McpToolErrors` 增加集群错误码 | wp-app/cluster |
| P10-05 | Spring Session JDBC：新依赖、V19、删除会话注册表与并发控制、删除用户时删除全部会话、Cookie 名称、反序列化失败 → 401 | wp-app/web |
| P10-06 | 跨实例通知端口：`ClusterBroadcast`、`ClusterListener`（独立连接、健康检查、重连、逐条容错） | wp-app/cluster |
| P10-07 | 事件转播：删除用户与角色变更的编解码与转播；`onRoleAssignments` 在既不持有项目、也没有其订阅者时不加载项目；重连后与定期复核覆盖本实例的全部订阅（2027-01-01 修订，见下文「P10-07 重新规划」） | wp-app/events |
| P10-08 | 后台消费者的只读游离运行时（`createDetached`、`ProjectReadAccess`），投影、投影重建与关注邮件改用它 | wp-app/ontology |
| P10-09 | `MigrationRunner` 咨询锁；上传暂存默认目录移到数据目录下并在启动时清理 | wp-app |
| P10-10 | wp-app 引入 actuator：健康探针（含 `cluster` 指示器：排空、本地有效期、监听连接）、指标端点权限、优雅停止；`compose.yaml` 健康检查改用 readiness | wp-app/web |
| P10-11 | `compose.cluster.yaml`、`nginx.cluster.conf`（按项目哈希、清除跳数请求头、覆盖 `X-Forwarded-For`）、`docs/ops/multi-instance.md`、集群错误码说明，本地启动验证 | root |
| P10-12 | 多实例验收：会话与过滤器顺序、转发、事件、MCP、删除用户、计划内转移、崩溃接管、上传合并跨转移、单实例回归 | wp-app |

依赖（`A → B` 表示 B 依赖 A）：P6-40 → P10-01 → P10-02 → P10-03 → P10-04；P10-01 → P10-05；P10-01 → P10-06；{P10-06、P10-05、P11-03} → P10-07；P10-01 → P10-08；P10-02 → P10-09；{P10-02、P10-05、P10-06} → P10-10；{P10-10、P10-04、P10-07、P10-08、P10-09} → P10-11 → P10-12。跨阶段：P9-02 → P10-01（**仅** Flyway 版本号顺序，且 P9-02 修改 `ProjectionOutboxConsumer.processProject`，P10-08 在其后）；P8-05 → P10-01（P8 全部合并后：`ProblemDetailsAdvice`、`overview.md` 与 `ModularityTest`、`application.yaml`、`SecurityConfig`、`web/mcp/` 的跨阶段串行，见下文）。

可以并行：P10-01 合并后，P10-02 → P10-03 → P10-04 一条线、P10-05、P10-06、P10-08 四者互不共享文件；P10-02 合并后 P10-09 也可并行。串行的原因：P10-02 → P10-03 → P10-04 依次修改 `LeaseKeeper`（排空）与 `OwnerForwarder`；P10-05 → P10-10 都修改 `pom.xml`、`application.yaml` 与 `SecurityConfig`；P10-07 在 P10-05 之后，使转播的 `UserDeleted` 经 P10-05 的监听器删除数据库会话；P10-10 的 readiness 需要 P10-02 的排空状态与 P10-06 的监听连接状态。约定：P10-02 之后各卡新增的 bean 放在各自新增的配置类中，不修改 P10-01 的 `cluster` 配置类与 `ClusterProperties`。

### 共享文件与迁移号（P10）

- 编辑器 Flyway：P10-01 用 **V18**（租约），P10-05 用 **V19**（会话），接在 P9-02 的 V17 之后；后开工阶段的迁移接在 **P10-05** 之后。不新增 BS 编号（多实例不是旧系统行为，由 ADR-017 约定）；ADR 编号为 **ADR-017**。
- `docs/02-architecture/overview.md` 第 2 节与 `ModularityTest.EXPECTED`：只有 **P10-01**（一次登记 `cluster` 模块，允许依赖 `shared`、`revision`；`ontology`、`events`、`search`、`web`、`migration`、`projection`、`watch` → `cluster`），跨阶段接在 P8-01 之后。
- `web/ProblemDetailsAdvice.java`：只有 **P10-01**（跨阶段接在 P8-04 之后）。转发过滤器自行输出 `ProblemDetail`，不改它。
- `revision/JdbcRevisionLog.java`（`AppendFence` 调用点）、`search/ProjectSearchIndex.java`（`onCommitted` 改用 `peek`）：只有 **P10-01**。`ontology/ProjectHandle.java` 本阶段不改。
- `ontology/ProjectRuntimeRegistry.java`：**P10-01 → P10-02**（排空时同步驱逐）。`ontology/ProjectRuntimeFactory.java`：只有 **P10-08**。
- `cluster/LeaseKeeper.java`：P10-01 → P10-02；`cluster/OwnerForwarder.java`：P10-03 → P10-04。
- `backend/wp-app/pom.xml`、`backend/wp-app/src/main/resources/application.yaml`、`web/security/SecurityConfig.java`：串行 **P10-05 → P10-10**（`application.yaml` 跨阶段接在 P8-05 之后，`SecurityConfig` 接在 P8-02 之后）。P10-01 ~ P10-04、P10-06 ~ P10-09 **不改** `application.yaml`（默认值写在属性类中）。后开工阶段接在 **P10-10** 之后。
- `web/security/DeletedUserSessionListener.java`：只有 P10-05。`web/security/DeletedAccountFilter.java`：只有 P10-07（只读查询 `isMarkedDeleted`）。`web/mcp/McpToolErrors.java` 与 `docs/api/mcp.md`：只有 P10-04（跨阶段接在 P8 之后）。
- `events/ProjectEventHub.java`：P10-02（`forget`）→ P10-07（`subscribedProjectIds`）；`events/EventTranslator.java`：只有 P10-07。
- `projection/ProjectionOutboxConsumer.java`、`projection/ProjectionRebuilder.java`、`watch/WatchNotificationOutboxConsumer.java`：只有 **P10-08**。`migration/MigrationRunner.java`、`ontology/upload/UploadStaging.java` 及其属性类：只有 **P10-09**。
- `compose.yaml`：只有 **P10-10**（健康检查）；`compose.cluster.yaml`、`docker/frontend/nginx.cluster.conf`、`docs/ops/multi-instance.md`：只有 P10-11。`docs/api/README.md`：P10-05（「Sessions」）→ P10-11（集群错误码与链接）。
- `docs/api/openapi.json`、`@wp/api-types`：本阶段**不改**（不新增接口）；P10-01 如因 503 映射导致快照变化，按 `docs/api/README.md` 刷新，跨阶段接在 P8-04 之后。Web 端与移动端不改。

### 已知风险（首期接受）

- 写入栅栏使每次追加多一条 SQL，`for share` 使抢占与续约可能等待正在提交的短事务（P10-01 报告记录开销）。
- 转发中断时客户端可能得到 502 `PROJECT_OWNER_RESULT_UNKNOWN`，写操作可能已生效，需要客户端先刷新再决定是否重做。
- 归属转移时 SSE 客户端收到 `resync` 并重新加载；未完成的上传合并需要重新上传；“每人最多 3 个暂存”按实例计。
- 实例加入或退出后不主动再平衡，部分请求长期多一跳，靠 `wp.cluster.forward` 指标观察。
- `LISTEN` 连接断开期间的通知会丢失，靠重连后与定期的订阅复核弥补；复核前被删除用户的 SSE 可能多保持几秒。
- 修订提交的全局顺序锁仍是集群范围的串行点（P10-01 报告记录吞吐参照）。
- 会话改存数据库后，升级时所有 Web 用户需要重新登录一次。
- P10-01 改动量接近上限；卡片中已写明超出时的预定拆法（PoC 测试与报告拆为单独一张卡）。
- 项目因空闲被淘汰后，原实例上遗留的 SSE 仍然连着；如果这时项目已由其它实例持有，这些订阅者收不到 `PermissionsChanged`（没有运行时就拿不到修订号），只会被复核按 ACL 断开。它们的下一次写请求会按新权限被拒绝，重连后拿到新权限（P10-07）。

### P10-07 重新规划（2027-01-01）

- 第一次执行（PR #253）验收命令全部通过，但全量检查连续 5 次失败于 `KafkaPublisherTest`、`WebhookDeliveryTest` 的时序竞态，卡片被阻塞。之后分支被删除、PR 被关闭。这两个测试在 P6-59、P9-04、P10-03、P10-05 的全量检查中也出现过，都是重跑后通过。
- 新增修复卡 P11-03 消除这两个竞态，P10-07 依赖 P11-03，合并前不会出现在可以开工的卡中。
- 卡片原来的前提"未加载的项目没有订阅者"不成立：`ProjectRuntimeRegistry.onRemoval` 在空闲淘汰时释放租约，但不断开 SSE。P10-07 因此修订为：不持有、但有订阅者时按现状 `get` 并推送（单实例行为不变）；复核范围改为 `ProjectEventHub.subscribedProjectIds()`；不再给 `ProjectRuntimeRegistry` 加方法；`DeletedAccountFilter.isMarkedDeleted` 写进产出。

### 后续（不在 P10）

- 既有的单实例隐患：容量驱逐时 `retire` 在 Caffeine 的加载函数中等待生成锁，与写线程上的监听器调用 `registry.get` 可能互相等待。P10-01 消除了监听器这条路径；其余修复建议由后续规划卡另开 P11 卡。

本次拆卡用掉 P10-01 ~ P10-12 十二个编号。
