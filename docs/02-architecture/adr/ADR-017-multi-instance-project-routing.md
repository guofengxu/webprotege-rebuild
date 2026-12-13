# ADR-017 多实例部署：数据库租约决定项目归属，写入栅栏保证单写者，网关哈希加应用内转发

- 状态：提议
- 日期：2026-12-12
- 来源：规划卡 P6-40（`tasks/P6/P6-40-multi-instance-planning.md`）；拆出的任务卡见 `tasks/P10/EPIC.md`
- 人已决定（2026-12-12）：项目归属用数据库租约表；路由用网关按项目 ID 哈希、应用内转发兜底；引入 Spring Session JDBC，单实例时同样启用；一次拆出全部任务卡，第一张为 PoC。
- 审查修订（2026-12-12，planner、architect、silent-failure-hunter）：增加追加修订时的写入栅栏；释放租约改为置为过期、不删除行；路由过滤器只查询、不抢占；跨实例通知拆为 `cluster` 的通用端口与 `events` 的转播；转发区分“未送达”与“结果未知”；补充各处失败的日志、指标与测试要求。

## 背景

- ADR-001 决定按**项目**横向扩展（同一项目只在一个实例上加载），MVP 只做单实例。ADR-006 规定每个 `ProjectRuntime` 的两段锁（生成锁 → 写锁），锁都在 JVM 内。写路径的数据库层只有 WP-5：`JdbcRevisionLog.append` 比较期望 head，`revisions` 的主键 `(project_id, rev_no)` 冲突时抛 `ConcurrentAppendException`（409 `CONCURRENT_APPEND`）。
- 已经支持多实例的部分：outbox 中继（每个消费者一行游标，`for update skip locked`）、webhook 与邮件投递（`for update skip locked` 认领 + 租期 + 认领令牌）、投影写入（项目级 `pg_advisory_xact_lock`）、修订提交的全局顺序锁（`JdbcRevisionCommitOutbox`）、首个管理员的创建（锁表）、API Key 与移动端令牌（数据库查摘要，无状态）。
- 只在单实例下成立的部分（核实于 2026-12-12）：

| 部分 | 现状 | 多实例下的问题 |
|---|---|---|
| `ProjectRuntimeRegistry`（P3-03） | Caffeine，按访问 30 分钟过期，最多 20 个 | 任何实例都会加载任何项目；`ConcurrentAppendException` 不驱逐过期的运行时 |
| 事件（P3-21、P6-03） | `ProjectEventHub` 进程内：每个项目最近 200 个修订的环形缓冲、SSE 与长轮询订阅者 | 订阅者只能收到本实例提交的修订；删除用户时在处理请求的实例上为该用户的全部项目调用 `registry.get` |
| Lucene（P3-19） | `${wp.data-dir}/search/<projectId>`；索引修订号落后时在搜索时自动重建；提交后的监听器在写线程上（持有生成锁）调用 `registry.get` | 多个实例共用目录会互相破坏；归属转移后索引可能为空或落后 |
| 删除用户（P6-52） | 进程内 `SessionRegistryImpl`；`DeletedAccountFilter` 的 Caffeine 缓存（30 秒） | 只能让本实例上的会话失效 |
| 上传暂存（P6-27） | `UploadStaging` 进程内映射 + 本机目录（默认在系统临时目录下），30 分钟过期 | 暂存与应用必须落在同一实例；重启后旧文件不会被清理 |
| Web 会话 | servlet `HttpSession` 保存 `SecurityContext` | 换一个实例就是未登录 |
| outbox 消费者 `projection`、`watch-mail` | 对任意项目调用 `registry.get` | 会在不是持有者的实例上加载运行时 |
| `MigrationRunner` | 启动时按 `wp.migrate.package` 导入，无锁 | 两个实例带同一配置启动会同时导入 |
| 运维 | wp-app 没有 actuator；Compose 的健康检查请求 `/api/auth/me` | 网关无法区分“正在排空”的实例 |

## 决策

### 1. 项目归属：数据库租约与写入栅栏

**单写者的含义不变**：ADR-006 的两段锁仍然只在持有运行时的那个进程内生效。本 ADR 增加一条前提，并由数据库强制：**只有持有有效租约的实例能提交修订**（写入栅栏，见下文）。ADR-006 不修改；WP-5 保留为最后一道防线。

**表**（编辑器 Flyway `V18__cluster_leases.sql`）：

```sql
create table cluster_instances (
    instance_id  text primary key,
    base_url     text not null,
    started_at   timestamptz not null default now(),
    heartbeat_at timestamptz not null default now(),
    draining     boolean not null default false
);

create table project_leases (
    project_id  uuid primary key,
    instance_id text not null,
    epoch       bigint not null check (epoch >= 1),
    acquired_at timestamptz not null,
    expires_at  timestamptz not null
);
create index project_leases_instance on project_leases (instance_id);
```

- 实例 ID 每次进程启动时生成（主机名加随机后缀），不复用；`base_url` 是其它实例转发时使用的内部地址（`wp.cluster.advertised-url`）。启动时删除心跳早于 `10 × lease-ttl` 的 `cluster_instances` 行；正常停止时删除本实例的行。
- **租约行不删除**，`epoch` 只增不减，可以作为栅栏令牌。项目被彻底删除后行留在表中（每个项目一行，数量有界）。

**抢占**（一条自动提交的语句；到期判断一律用数据库时间）：

```sql
insert into project_leases as l (project_id, instance_id, epoch, acquired_at, expires_at)
values (:project, :me, 1, now(), now() + :ttl)
on conflict (project_id) do update
   set instance_id = excluded.instance_id,
       epoch       = l.epoch + 1,
       acquired_at = now(),
       expires_at  = excluded.expires_at
 where l.expires_at < now()
returning epoch;
```

只有租约已过期（含本实例自己释放过的）才能抢占，每次抢占 `epoch` 加 1。没有返回行表示租约在另一实例手中，再查一次 `project_leases` 联结 `cluster_instances` 得到持有者的地址。

**续约**：每个实例一个后台线程，每 `renew-interval`（默认 10 秒）用一条自动提交的语句批量续约，另一条语句更新心跳：

```sql
update project_leases set expires_at = now() + :ttl
 where instance_id = :me and project_id = any(:held) and epoch = any(:epochs) and expires_at > now()
returning project_id;
```

不在返回结果中的项目视为**已失去**。

**释放**（不删除行）：`update project_leases set expires_at = now() where project_id = ? and instance_id = ? and epoch = ?`。本地先把项目从持有集合中移除（状态 `HELD → RELEASING`），再执行语句；`get` 把 `RELEASING` 视为未持有。释放语句失败只记录 WARN 与指标，租约按租期自然过期，不再续约。

**本地有效期与自我隔离**：实例只在本地有效期内认为自己持有租约。本地有效期 = 最近一次成功的续约（或抢占）语句的发出时刻 + `lease-ttl` − `fence-margin`（默认 30 秒 − 5 秒）。“发出时刻”在取得数据库连接**之前**用单调时钟（`System.nanoTime`）记录；语句必须自动提交（`now()` 是事务开始时间，不能放进更早开始的事务）。因此数据库中的 `expires_at` 不早于本地有效期结束时刻加 `fence-margin`。

**写入栅栏**：`revision` 模块定义 SPI `AppendFence`（默认实现什么也不做）；`JdbcRevisionLog.append` 在同一事务中、插入修订之前调用它。集群模式的实现执行：

```sql
select 1 from project_leases
 where project_id = ? and instance_id = ? and epoch = ? and expires_at > clock_timestamp()
   for share;
```

`epoch` 取本实例持有该项目时的值。没有返回行 → 抛 `ProjectFencedException`（事务回滚，WP-3：内存不变），映射为 503 `PROJECT_MOVING`，并按“失去租约”处理。`for share` 使别的实例的抢占语句（更新同一行）等到本次提交结束，所以检查与提交之间不可能被接管。代价：抢占与续约可能等待正在提交的短事务，可以接受。

**失去租约时**（续约结果中缺少该项目、本地有效期过期、或写入栅栏拒绝）：发布进程内事件 `ProjectOwnershipLost(projectId, reason)`。`cluster` 模块不调用其它模块：注册表监听该事件并驱逐运行时（沿用 `retire`：在生成锁内标记为损坏，等正在执行的写入结束），事件模块关闭该项目的 SSE 与长轮询并丢弃环形缓冲，搜索模块关闭索引句柄。

**注册表的使用方式**：

- `ProjectRuntimeRegistry.get(projectId)`：本地有效 → 直接返回，不访问数据库；否则抢占，成功后加载（`epoch` 与已加载句柄记录的不同则先驱逐再加载）；抢占失败 → 抛 `ProjectOwnedElsewhereException`，映射为 503 `PROJECT_OWNED_ELSEWHERE`，带 `Retry-After`。加载失败时释放刚取得的租约并从持有集合中移除。
- `peek(projectId)`：只在本地有效时返回，从不抢占。
- 在持有生成锁的线程上（提交后的监听器）不得调用 `get`：这些监听器使用事件携带的运行时或 `peek`。集群模式下 `get` 在当前线程持有任何生成锁时抛异常，由测试守护。
- Caffeine 因空闲或容量驱逐运行时后释放租约。

**故障接管**：持有者崩溃后，它的租约在 `expires_at`（至多 `lease-ttl`）后可以被抢占；下一个经过认证、需要该项目的请求落到哪个实例，哪个实例就抢占并加载。接管时间 ≈ 剩余租期 + 加载时间（快照 + 重放尾部）。

**单实例模式**：`wp.cluster.enabled=false`（默认）时使用 `LocalProjectOwnership` 与空操作的 `AppendFence`：总是持有，不读写 `cluster_instances` 与 `project_leases`，现有行为与测试不变。

### 2. 路由：网关按项目 ID 哈希，非持有实例在应用内转发

- **网关**（nginx）从路径 `/api/projects/{id}/…` 与 `/api/admin/projections/{projectId}/…` 中取出项目 ID，对它做一致性哈希；没有项目 ID 的请求轮询。哈希只是优化。网关必须清除客户端带来的 `X-WP-Cluster-Hop` 请求头，并**覆盖**（而不是追加）`X-Forwarded-For`。
- **路由过滤器只查询、不抢占**：`ProjectRoutingFilter` 排在 Spring Session 的 `SessionRepositoryFilter` 与 Spring Security **之前**。对带项目 ID 的请求：本地持有 → 放行；另一个心跳新鲜的实例持有**有效**租约 → 转发；其它情况（没有租约、租约已过期、持有者心跳过期）→ 放行，由认证、项目存在检查之后的 `registry.get` 决定抢占或返回 503。持有者查询结果在本实例缓存至多 1 秒。
- **最多一跳**：转发时加 `X-WP-Cluster-Hop: <本实例 ID>`；带这个请求头的请求不再转发，收到它的实例不是持有者时由 `registry.get` 抢占或返回 503 `PROJECT_OWNED_ELSEWHERE`。伪造这个请求头只会让请求不被转发，不能绕过认证。
- **认证在持有者上完成**：转发保留 Cookie、`Authorization`、`X-API-Key` 与 CSRF 请求头，持有者自己认证。非持有者不读写会话、不认证。只向 `cluster_instances` 中心跳新鲜的实例地址转发；实例之间的网络必须是内部网络（部署要求）。
- **失败语义**：
  - 连接失败（请求未送出）→ 503 `PROJECT_OWNER_UNAVAILABLE`，`Retry-After` 取租约剩余秒数（查询失败时为 1）；
  - 请求已送出、未收到响应头（连接中断或超过 `forward-response-timeout`）→ 502 `PROJECT_OWNER_RESULT_UNKNOWN`，不带 `Retry-After`，说明结果未知、写操作可能已生效；
  - 响应开始之后出错 → 异常中断连接（客户端看到连接错误，而不是完整的响应），记录 WARN（项目、持有者、已转发字节数）；
  - 转发不重试。
- **SSE 与长轮询**：与普通请求一样流式转发，不受 `forward-response-timeout` 限制；持续 `stream-idle-timeout`（默认 60 秒，事件心跳为 25 秒）没有收到任何字节则中断。持有者失去租约时关闭这些连接；客户端按 `Last-Event-ID` / `after` 重连，到达新持有者，新持有者的环形缓冲为空，返回 `resync`（BS-11 的现有行为）。
- **`/mcp`**：项目 ID 在 JSON-RPC 请求体中（`tools/call` 的 `params.arguments.projectId`）。`McpRoutingFilter` 在请求体上限过滤器之后缓冲请求体，取出项目 ID 后按上面的规则处理；取不到时在本地处理，本地处理遇到 `ProjectOwnedElsewhereException` 时返回带错误码与重试提示的工具错误。
- **没有项目 ID 但会写入项目的操作**：新建项目与上传新建项目在处理它的实例上生成项目 ID，第一次 `registry.get` 时取得租约；`MigrationRunner` 同理。
- **不做主动再平衡**；不使用重定向。

### 3. 会话：引入 Spring Session JDBC

- 新依赖 `spring-boot-starter-session-jdbc`，版本由 Boot BOM 管理（核实时为 Spring Session 4.1.1）。会话表用编辑器 Flyway `V19__spring_session.sql` 创建（照抄所用版本自带的 PostgreSQL 脚本），`spring.session.jdbc.initialize-schema=never`。
- **单实例时同样启用**：只保留一条代码路径。会话在重启后保留，这是行为变化，写进升级说明。会话 Cookie 名称显式配置为现在使用的名称。
- 删除用户时，`DeletedUserSessionListener` 用 `FindByIndexNameSessionRepository.findByPrincipalName` 查出并删除该用户的全部会话，P6-52 的会话失效因此跨实例生效。`SessionRegistryImpl`、`HttpSessionEventPublisher` 与 `sessionConcurrency` 配置随之删除（它们只服务于会话失效，保留会让每个请求多一次会话查询）。
- 会话属性反序列化失败（例如升级后类版本变化）时按“没有会话”处理（401），不返回 500。
- `DeletedAccountFilter` 的缓存保留（兜底）；CSRF 仍用 Cookie；OIDC 登录过程中的授权请求随会话进入数据库。

### 4. 搜索索引：每个实例本地重建，不共享存储

- `wp.data-dir` 必须是**每个实例独占**的目录。启动时对 `${wp.data-dir}/.instance.lock` 取文件锁，取不到（含同一 JVM 内的重叠锁）则启动失败。
- 归属转移后不复制索引：新持有者沿用 ADR-009 的规则，索引修订号与 head 不同则在第一次搜索时重建。失去租约时关闭该项目的索引句柄，目录保留。
- 提交后更新索引的监听器改用事件携带的运行时，不在写线程上调用 `registry.get`（第 1 条）。
- 不采用共享存储。

### 5. 跨实例通知：PostgreSQL `LISTEN` / `NOTIFY`

- `cluster` 模块只提供通用端口：`ClusterBroadcast.publish(type, payload)`（`pg_notify('wp_cluster', …)`）与收到通知时发布的本地事件 `ClusterMessageReceived(type, payload, origin)`；它不认识业务事件类型，不依赖其它模块。
- 监听连接**不从连接池取得**（连接池会按 `maxLifetime` 回收连接，`LISTEN` 随之静默失效），由 `DriverManager` 按数据源配置单独建立；每 30 秒在该连接上执行一次 `select 1`，失败即重连；每条通知单独捕获异常，一条出错不影响后续。断线重连后发布 `ClusterNotificationsResumed`。
- **事件分类**：

| 事件 | 产生的位置 | 处理 |
|---|---|---|
| 修订提交、讨论、标签、项目设置、回收站、显示语言刷新 | 按项目路由的请求，都在持有者上 | 只在本实例处理；监听器对注册表用 `peek` 或事件携带的运行时 |
| 成员变更（`/api/projects/{id}/members`） | 按项目路由，在持有者上 | 同上 |
| 删除用户产生的 `RoleAssignmentsChanged`（每个所属项目一个）与 `UserDeleted` | 管理端请求，不按项目路由 | **广播**：`events` 模块负责编解码与转播；收到后只为本实例持有的项目推送 `PermissionsChanged` 并复核订阅，所有实例标记该用户已删除 |

- 转播的发送失败记录 ERROR 与指标，有限次重试；作为兜底，每个实例每 5 分钟对持有的全部项目复核一次订阅（`SubscriptionRevoker.revoke`），重连后也立即复核一次。
- 不新增依赖：使用 PgJDBC 的 `PGConnection.getNotifications`。

### 6. 上传暂存与其它本地文件

- **上传暂存保留在本机磁盘**，默认目录改为 `${wp.data-dir}/upload-staging`（受第 4 条的独占锁保护）；启动时在取得数据目录锁之后清理残留文件。`/api/projects/{id}/merge-uploads/…` 按项目路由，上传与应用落在同一持有者上；归属在两步之间转移时暂存丢失，应用返回现有的 404 `UPLOAD_NOT_FOUND`，用户重新上传。“每人最多 3 个”按实例计。
- `MigrationRunner`：导入期间在一条专用连接上持有会话级咨询锁（`pg_try_advisory_lock`），取不到时启动失败并说明“另一个实例正在导入”。部署文档要求只在一个实例上配置 `wp.migrate.package`。
- 不做：把暂存移到数据库或对象存储。

### 7. 后台消费者

- `projection` 与 `watch-mail` 两个 outbox 消费者各只有一行全局游标，由取得行锁的那个实例处理全部项目。项目由本实例持有时照常用注册表；否则用**只读的游离运行时**：由 `ProjectRuntimeFactory` 的无监听器变体加载，不取租约、不进入注册表、不触发提交后的监听器，放在独立的小缓存中（默认最多 2 个，空闲 2 分钟）；落后于所需修订时重新加载。重新加载与 `OutboxRetryLater` 都有指标，同一消息反复等待超过阈值时记录 WARN。`ProjectionRebuilder` 同样经这个入口读取。
- outbox 的进程内唤醒（`wake()`）仍只唤醒本实例；其它实例按轮询间隔（1 秒）处理。

### 8. 运维

- **健康检查**：wp-app 增加 `spring-boot-starter-actuator`（`wp-instances-app` 已在使用，对 wp-app 是新依赖）。只暴露 `health`、`metrics`；liveness 只看进程，readiness 要求数据库可连接、本地有效期未过（无论是否持有项目，心跳语句同样刷新它）、通知监听连接正常、实例不在排空状态；状态变化记录 WARN。`/actuator/health/**` 允许匿名访问且不显示细节，`/actuator/metrics/**` 只允许系统管理员。
- **排空与滚动发布**：`server.shutdown=graceful`。停止时先把实例标为 `draining`（readiness 变为 DOWN；标记语句失败时记录并继续），等待 `drain-delay`（默认 5 秒），然后对每个持有的项目发布 `ProjectOwnershipLost`（同步监听器退役运行时、关闭事件连接）并释放租约，最后删除本实例的 `cluster_instances` 行。超时未释放的租约记录 ERROR（数量与项目）并计入指标，按租期自然过期。
- **指标**（Micrometer，前缀 `wp.cluster.`）：持有的项目数、抢占（按结果）、续约耗时与失败、释放失败、失去租约（按原因）、栅栏拒绝、转发（按结果，含 `unknown`、`aborted`）、活跃的转发流、通知的发送失败、处理错误与重连、排空未释放数；`wp.runtime.load` 即加载时间。不引入 Prometheus 注册表。
- **部署示例**：`compose.cluster.yaml` 叠加文件（两个后端各有独立卷、nginx 按项目哈希），说明写在 `docs/ops/multi-instance.md`。

### 9. 配置（`wp.cluster.*`）

| 属性 | 默认 | 说明 |
|---|---|---|
| `enabled` | `false` | 关闭时为单实例模式 |
| `advertised-url` | — | 启用时必填：其它实例转发到本实例的地址 |
| `lease-ttl` | `30s` | 租约时长 |
| `renew-interval` | `10s` | 续约周期；启动时校验 `renew-interval × 2 < lease-ttl − fence-margin` |
| `fence-margin` | `5s` | 本地有效期比数据库租期提前结束的时间 |
| `drain-delay` | `5s` | 排空时等待网关摘除的时间 |
| `forward-connect-timeout` | `2s` | 转发的连接超时 |
| `forward-response-timeout` | `120s` | 非流式转发等待响应头的上限 |
| `stream-idle-timeout` | `60s` | 转发的 SSE / 长轮询连续没有字节的上限 |

## 理由

- 租约表只用已有的 PostgreSQL，抢占、续约、释放都是单条语句，状态可以直接查询，故障可以在测试中注入；用数据库时间判断到期，不依赖实例间的时钟同步。
- 只靠请求入口检查租约时，一个在锁、连接池或 GC 停顿中等待的旧持有者可能在租约过期后提交，新持有者因此悄悄落后。写入栅栏把“持有有效租约”放进提交修订的同一事务，单写者由数据库保证；WP-5 仍是最后一道防线。
- 会话级咨询锁的代码更少，但网络分区时连接可能长时间不断开，难以观测；外部协调服务多一个需要运维的组件。
- 网关哈希让大部分请求不需要转发；应用内转发保证网关配置不精确、成员变化或 `/mcp` 这类无法按路径路由的请求仍然正确。转发只有一跳，由持有者认证，不扩大信任范围；过滤器不抢占，未认证的请求不会占用租约。
- Spring Session JDBC 是让任何实例都能认证 Web 会话的最小改动，同时修好了 P6-52 只能让本实例会话失效的问题。

## 后果

- 新增 `cluster` 应用模块（依赖 `shared`、`revision`：实现 `AppendFence`）；`ontology`、`events`、`search`、`web`、`migration`、`projection`、`watch` 依赖它；`overview.md` 第 2 节与 `ModularityTest` 随之修改。`revision` 增加 `AppendFence` SPI。
- 编辑器 Flyway 新增 V18（租约）、V19（会话）。
- 新依赖：`spring-boot-starter-session-jdbc`、wp-app 的 `spring-boot-starter-actuator`。
- 归属转移时：该项目的 SSE 客户端收到 `resync` 并重新加载；未完成的上传合并需要重新上传；新持有者的第一次搜索可能需要重建索引；栅栏拒绝的写入得到 503 `PROJECT_MOVING`；转发中断的写入可能得到 502 `PROJECT_OWNER_RESULT_UNKNOWN`。
- 每个实例的运行时内存 = 持有的项目（`wp.runtime.max-loaded`）+ 游离运行时（默认 2 个）。
- 修订提交的全局顺序锁（`JdbcRevisionCommitOutbox`）仍是集群范围的串行点；多实例下的写入吞吐由 P10-01 的 PoC 一并记录。
- 现有的单实例隐患（不在本 ADR 范围）：容量驱逐时 `retire` 在 Caffeine 的加载函数中等待生成锁，与写线程上的监听器调用 `registry.get` 可能互相等待。本 ADR 要求监听器不在写线程上调用 `get`，消除了这条路径；其余修复另开 P11 卡。

## 不做

主动再平衡与按负载迁移项目；把同一项目的只读副本分布到多个实例；跨数据中心部署；数据库高可用；上传暂存与 Lucene 的共享存储；实例间请求的签名或 mTLS（依赖内部网络）；Prometheus 注册表与告警规则；Kubernetes 清单；JSON-RPC 批量请求的拆分转发；通知的持久化重放。
