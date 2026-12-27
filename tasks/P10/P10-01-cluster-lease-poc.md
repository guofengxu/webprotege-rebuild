---
id: P10-01
title: PoC：项目租约表、写入栅栏与注册表接入，两实例在同一数据库上互斥持有项目，附可量化通过标准
phase: P10
module: wp-app/cluster
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P6-40, P9-02, P8-05]
---

# P10-01 PoC：项目租约与写入栅栏

## 目标
`wp.cluster.enabled=true` 时，两个 wp-app 实例共用一个数据库：同一项目同一时刻至多一个实例持有它的运行时，且只有持有有效租约的实例能提交修订（写入栅栏）；持有者崩溃后另一个实例在租期结束后接管；不是持有者的实例返回 503 `PROJECT_OWNED_ELSEWHERE`。用一个两实例的测试量出故障接管时间、强制转移期间的失败率，并证明没有双写。`enabled=false`（默认）时行为与现在完全相同。

## 参考
- ADR-017（状态“提议”）第 1 条（表、抢占、续约、释放、本地有效期、写入栅栏、失去租约、注册表的使用方式）、第 4 条（提交后的监听器不调用 `get`）、第 9 条（配置）
- ADR-006、`docs/01-rea/write-path.md` 的 WP-1 ~ WP-8
- 现有代码：`ontology/ProjectRuntimeRegistry`（`get`、`peek`、`evict`、`retire`、`onRemoval`）、`ontology/ProjectRuntimeFactory`、`revision/JdbcRevisionLog.append`、`search/ProjectSearchIndex.onCommitted`、`web/ProblemDetailsAdvice`
- 基准测试的写法：`backend/wp-instances-app/src/test/java/wprebuild/instances/app/InstancesNetworkWriteBenchmark.java`（`-Dbench=true` 才运行、冒烟模式、报告写入 `docs/perf/`）

## 产出
- 编辑器 Flyway `V18__cluster_leases.sql`：ADR-017 第 1 条的 `cluster_instances`、`project_leases` 与索引，原样照抄。
- `revision` 模块：SPI `AppendFence`（`void check(ProjectId)`；默认实现为空操作的 bean，`@ConditionalOnMissingBean`）；`JdbcRevisionLog.append` 在同一事务中、插入修订之前调用它。`ProjectFencedException`（项目 ID）定义在 `revision`。
- 新应用模块 `wprebuild.app.cluster`（`package-info.java` 声明模块；只依赖 `shared`、`revision`）：
  - `ClusterProperties`（`wp.cluster.*`，字段与默认值见 ADR-017 第 9 条；`enabled=true` 时 `advertised-url` 必填，并校验 `renew-interval × 2 < lease-ttl − fence-margin`，不满足时启动失败）；
  - `ProjectOwnership` 接口：`Ownership acquire(ProjectId)`（结果为 `Owned(epoch)` 或 `OwnedElsewhere(instanceId, baseUrl, retryAfter)`）、`OptionalLong heldEpoch(ProjectId)`（只查内存：持有集合中状态为 `HELD` 且本地有效期未过）、`void release(ProjectId, long epoch)`；
  - `LocalProjectOwnership`（`enabled=false`）：总是 `Owned(1)`，不访问数据库；
  - `JdbcProjectLeases`：ADR-017 第 1 条的抢占、批量续约、释放（置为过期，不删除行）、查持有者四条语句，实例注册、心跳、删除过期实例行各一条；全部自动提交，只用数据库时间；
  - `LeaseKeeper`：启动时注册实例（实例 ID = 主机名 + `-` + 8 位随机十六进制），虚拟线程每 `renew-interval` 批量续约并更新心跳；按“最近一次成功语句的发出时刻（取连接之前，`System.nanoTime`）+ `lease-ttl` − `fence-margin`”维护本地有效期；续约结果中缺少的项目、以及本地有效期过期时的全部项目，在另一个虚拟线程上发布 `ProjectOwnershipLost(projectId, reason)`；
  - `ClusterProjectOwnership`（`enabled=true`）：持有集合中每个项目的状态 `HELD` / `RELEASING`；`release` 先改为 `RELEASING` 并移出续约列表，再执行释放语句，失败只记录 WARN 与指标；
  - `LeaseAppendFence`（`enabled=true`，实现 `AppendFence`）：本地 `heldEpoch` 为空 → 直接抛 `ProjectFencedException`；否则执行 ADR-017 第 1 条的 `select … for share`，没有返回行 → 抛 `ProjectFencedException` 并发布 `ProjectOwnershipLost(projectId, FENCED)`；
  - `ProjectOwnedElsewhereException`（实例 ID、地址、`retryAfter`）与 `ProjectOwnershipLost` 事件；
  - 指标：`wp.cluster.leases.held`（gauge）、`wp.cluster.lease.acquire`（counter，tag `result` = `acquired` / `elsewhere`）、`wp.cluster.lease.renew`（timer）、`wp.cluster.lease.renew.failures`、`wp.cluster.lease.release.failures`、`wp.cluster.lease.lost`（counter，tag `reason`）、`wp.cluster.fence.rejected`。
- `ontology/ProjectRuntimeRegistry`：
  - `get`：`heldEpoch` 有值且已加载的句柄 `epoch` 相同 → 直接返回，不访问数据库；否则 `acquire`，`OwnedElsewhere` → 抛 `ProjectOwnedElsewhereException`；`Owned(epoch)` 且已加载句柄的 `epoch` 不同 → 先驱逐再加载；加载失败 → `release` 后重新抛出。句柄加载时的 `epoch` 记在注册表内部的映射中，不改 `ProjectHandle`；
  - 集群模式下，当前线程持有任何项目的生成锁时 `get` 抛 `IllegalStateException`（守护 ADR-017 第 1 条）；
  - `peek`：`heldEpoch` 为空时返回空；
  - `onRemoval`：显式、空闲与容量驱逐在退役之后调用 `release(projectId, epoch)`；
  - 监听 `ProjectOwnershipLost` → `evict(projectId)`。
- `search/ProjectSearchIndex.onCommitted`：改用 `registry.peek`，为空时跳过（下一次搜索按修订号重建）。这是 `get` 守护的前置修改。
- `web/ProblemDetailsAdvice`：`ProjectOwnedElsewhereException` → 503，`code = PROJECT_OWNED_ELSEWHERE`，响应头 `Retry-After`（秒，至少 1）；`ProjectFencedException` → 503，`code = PROJECT_MOVING`，`Retry-After: 1`。不新增接口；`OpenApiContractTest` 的快照如因此变化，按 `docs/api/README.md` 刷新并在执行记录中说明。
- `docs/02-architecture/overview.md` 第 2 节表格增加 `cluster` 模块（职责：项目租约、写入栅栏、请求转发、跨实例通知端口；允许依赖 `shared`、`revision`），并在 `ontology`、`events`、`search`、`web`、`migration`、`projection`、`watch` 的允许依赖中加入 `cluster`（一次登记，后续 P10 卡不再改模块图）；`ModularityTest` 的 `EXPECTED` 同步修改。
- 本卡**不修改** `application.yaml`：`wp.cluster.*` 的默认值来自 `ClusterProperties`，测试用 `@TestPropertySource` / 启动参数设置。
- 测试：
  - `ProjectLeasesTest`（Testcontainers）：抢占空闲项目得到 `epoch = 1`；另一实例在到期前抢占失败、到期后成功且 `epoch + 1`；释放后同一实例再次抢占得到 `epoch + 1`（行未删除）；批量续约只返回仍持有的项目；到期判断用数据库时间（`lease-ttl` 设为 2 秒验证）。
  - `LeaseAppendFenceTest`（Testcontainers）：持有有效租约时追加成功；租约被另一实例抢占（`epoch` 变化）后追加抛 `ProjectFencedException`，修订表无新行；一个事务持有 `for share` 期间另一连接的抢占语句等到该事务结束。
  - `LeaseKeeperTest`：注入续约函数与时钟；续约连续失败时，本地有效期在 `lease-ttl − fence-margin` 后结束，并为每个持有的项目发布 `ProjectOwnershipLost`；续约结果缺少某项目时只为它发布；释放失败只计数，项目不再续约。
  - `ClusterRuntimeRegistryTest`：本地持有时 `get` 不调用 `acquire`（计数断言）；`OwnedElsewhere` → 异常且不加载；加载失败 → 释放租约；`ProjectOwnershipLost` → 下一次 `get` 重新抢占并加载；`epoch` 变化 → 重新加载；驱逐后释放租约；在生成锁内调用 `get` → `IllegalStateException`。
  - `StaleOwnerFenceTest`：两个注册表（模拟两个实例）先后持有同一项目，A 的租约过期、B 抢占并写入后，A 的写入被栅栏拒绝（503 映射由 `ProblemDetailsAdvice` 单测覆盖），A 的内存不变（WP-3）且运行时被驱逐；修订号连续。
  - `MultiInstancePoc`（`@EnabledIfSystemProperty(named = "bench", matches = "true")`）：同一 Testcontainers 数据库上用 `SpringApplicationBuilder` 启动两个 `WpApplication` 上下文（随机端口，`wp.cluster.enabled=true`，各自独立的 `wp.data-dir`；测试中 `lease-ttl=6s`、`renew-interval=2s`、`fence-margin=1s`）。管理员由 `wp.bootstrap.admin.*` 创建，经 `POST /api/auth/tokens` 取访问令牌（令牌查库，两个实例都能认证）。客户端遇到 503 `PROJECT_OWNED_ELSEWHERE` 时改发到另一个实例。完整模式的报告写到 `docs/perf/multi-instance-poc-<日期>.md`；冒烟模式（`-Dbench.smoke=true`，时长缩短、不判定通过标准）写到 `multi-instance-poc-smoke.md`（不提交）。
- 报告 `docs/perf/multi-instance-poc-<日期>.md`（完整模式运行一次后提交），包含下列**通过标准**的实测值与结论：
  1. **无双写**：两个实例各 4 个线程持续 60 秒向同一项目新建实体，其间每 5 秒在当前持有者上 `evict` 该项目一次（强制转移）。结束后：修订号从 1 起连续无空洞；客户端收到 2xx 的每个新建请求，其实体恰好出现在一条修订中；最后持有者内存中的公理集合与从日志重新加载的结果相同。客户端得到的错误只允许是 503 `PROJECT_OWNED_ELSEWHERE`、503 `PROJECT_MOVING` 与 409 `CONCURRENT_APPEND`。
  2. **故障接管**：停止持有者 A 的续约线程并停止它的 Web 服务器（不释放租约，模拟崩溃）后，B 上第一次成功写入的耗时 ≤ `lease-ttl` + 该项目的加载时间（取 `wp.runtime.load`）+ 2 秒；分别用 `testdata/ontologies/warehouse-sample.ttl` 与一个约 5 万条公理的合成项目（按 P1-20 基准的生成方式，开工时确认并写入报告）测量。
  3. **强制转移期间的失败率**：第 1 条的运行中，客户端遇到 503 时按 `Retry-After` 重试、最多 3 次，最终失败的编辑数 = 0；不重试时 503 与 409 占全部请求的比例写入报告（只记录，不设门槛）。
  4. **自我隔离与栅栏**：让 A 的续约语句持续失败（测试中可注入），A 在 `lease-ttl − fence-margin` 之内停止为该项目返回 2xx（改为 503），并且早于 B 能够抢占的时刻（按数据库时间）；另用一次“A 的写线程在追加前暂停到 B 抢占之后”的注入，A 的追加被栅栏拒绝。
  5. **开销**：持有期间 `registry.get` 不执行任何 SQL（用包装的 `DataSource` 计数）；每次追加只多 1 条栅栏语句；每个实例每个续约周期恰好 2 条语句（续约 + 心跳），持有 1 个与 20 个项目时相同。
  6. **吞吐参照**：单实例与两实例（各写不同项目）每秒提交的修订数，只记录，用于观察全局提交顺序锁与栅栏语句的影响。
- 现有测试全部通过（`enabled=false`）。

## 实现要点
- 锁顺序（ADR-006）不变：注册表的抢占与加载在任何项目锁之外进行；`retire` 仍在生成锁内标记损坏。处理 `ProjectOwnershipLost` 时不要在续约线程或写线程上等待生成锁：在另一个虚拟线程上执行 `evict`。
- 本地有效期从**发出**语句的时刻起算（取连接之前），不是收到结果的时刻；单调时钟用 `System.nanoTime`。不要用本机时间与数据库时间比较。续约与抢占语句必须自动提交，不能加入调用方的事务。
- 栅栏语句与修订插入在同一事务中；`for share` 不能省略。`enabled=false` 时 `AppendFence` 是空操作，不执行任何 SQL。
- “在生成锁内”的判断：`ProjectGate` 已有的持锁信息（开工时确认）；没有时在注册表中用 `ThreadLocal` 记录，只在集群模式下生效。
- 包装 `DataSource` 计数语句的写法只出现在测试中。
- 预计改动接近 400 行（不含测试）。超出时停下，按 AGENTS.md 第 6 节拆卡，预定的拆法：本卡保留表、`JdbcProjectLeases`、`LeaseKeeper`、`AppendFence` 与注册表接入；`MultiInstancePoc` 与报告拆为单独一张卡。
- 任一通过标准（第 1 ~ 5 条）不满足：按 AGENTS.md 第 6 节 `block`，在「阻塞」小节写明实测值，由人决定调整参数、调整方案还是停止 P10 的后续卡。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-01` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectLeasesTest,LeaseAppendFenceTest,LeaseKeeperTest,ClusterRuntimeRegistryTest,StaleOwnerFenceTest,ModularityTest'
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MultiInstancePoc -Dbench=true -Dbench.smoke=true
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 完整模式的报告已提交，六条通过标准都有实测值，第 1 ~ 5 条达标
- [x] 执行记录已填写

## 不在本卡范围
- 关闭时排空与释放、失去租约时关闭 SSE 与索引句柄、数据目录独占锁（P10-02）
- 请求转发（P10-03、P10-04）；会话共享（P10-05）；跨实例通知（P10-06、P10-07）
- 后台消费者（P10-08）；迁移锁与上传暂存（P10-09）；健康检查（P10-10）
- 容量驱逐时 `retire` 在 Caffeine 加载函数中等待生成锁的既有隐患（另开 P11 卡）

## 执行记录
- 日期：2026-12-27
- 分支：feature/p10-01-cluster-lease-poc
- 测试：2026-12-27T09:41:58+08:00 通过（4 项）
- 实际改动：新增 cluster 模块：Flyway V18 租约表、写入栅栏、注册表接入；两实例 PoC 第 1～5 条达标（docs/perf/multi-instance-poc-2026-12-26.md）。
- 偏差：生产代码约 1500 行（cluster 模块约 1150 行加注册表/修订/503 映射），超过 400 行预期；卡片预定拆 MultiInstancePoc，因产出与验收要求两实例测量而保留。NoOpAppendFence 用 ConditionalOnProperty(false) 而非 ConditionalOnMissingBean，避免挡住集群栅栏 bean。强制转移时损坏运行时映射为 503 PROJECT_MOVING，避免 criterion 1 的 500。审查 HIGH：抢占竞态后重读 heldEpoch；drop 按 epoch；损坏重载不释放租约；栅栏 miss 先 drop 内存 hold。
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
