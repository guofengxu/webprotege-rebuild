# P9 投影约束扩展（必填、基数、枚举取值）：卡片清单

> **重新启动（2026-12-10，人的决定，记录于 `tasks/P6/EPIC.md`「规划卡重新启动」）**：规划卡 `P6-63` 的状态由 `cancelled` 改回 `todo`，按「规划卡一次只做一张」与其它三张依次开工；首期范围（或方向）、展开的卡片、依赖关系与共享文件由它写入本文件。

本阶段承接实例库服务化时留下的缺口（`tasks/P6/EPIC.md`「实例库服务化（P6-34）」决定第 4 条）：首期校验只做定义域 / 值域 / 类与属性存在性，必填属性、基数、枚举取值首期不做。P6 卡号已用到 P6-99，所以由规划卡 `P6-63` 在本目录下编写任务卡，而不是接在 P6 后面。

## 来源与已知要点

- 规划卡：`tasks/P6/P6-63-projection-constraints-planning.md`（依赖 P6-33，已完成）。
- 依据：ADR-013 第 4 节（校验含必填、基数、枚举）；P6-33「不在本卡范围」与 `docs/api/projection.md` 实例库小节；P6-09 ~ P6-13 的投影表与 outbox 增量更新路径；P6-55 的 `contract_version`。

## 候选项（结论由 P6-63 提出，人确认）

| # | 候选项 | 规划时要回答的问题 |
|---|---|---|
| 1 | 结论 | 做 / 延后 / 不做的范围 |
| 2 | ADR 草案（结论为“做”时，状态“提议”） | 约束来源的公理形态、投影表形状、对 `contract_version` 的影响、实例库校验语义（封闭世界）、与 OWL 开放世界的差异说明 |
| 3 | 编辑器：投影抽出与写入 | 从 TBox 抽出约束的规则；全量重建与 outbox 增量更新两条路径 |
| 4 | 实例库：校验 | 规则缓存与契约版本核对（承接 P6-56） |
| 5 | 文档与契约版本递增 | `docs/api/projection.md` 的扩展列（`tasks/P6/EPIC.md`「共享文件与迁移号（服务化）」已登记归 P6-63） |

约束：不修改已接受的 ADR-013，异议写入「阻塞」小节；首期实例库服务化（P6-55 ~ P6-62、P6-64）不依赖本阶段；涉及新依赖的第一张卡为 PoC。

## 编号规则

- 卡号：从 `P9-01` 起，取开工时 main 上本目录中的最大编号 + 1，最多到 `P9-99`。
- Flyway 版本号、BS 编号、ADR 编号全局唯一：仍取当时 main 上已分配（含已规划未实现）的最大值 + 1，见 `tasks/P6/EPIC.md`「规划卡的编号规则」。
- 本阶段的卡可以依赖 P6 的卡（例如 P6-55、P6-56），`depends_on` 直接写卡号。
- 结论、展开的卡片、依赖关系与共享文件写在本文件，不再写进 `tasks/P6/EPIC.md`。

## 规划结果（P6-63，2026-12-11）

依据：ADR-016（草案，状态“提议”）；ADR-013 第 4 节；`docs/api/projection.md`、`docs/api/instances.md`；编辑器 `projection/ProjectionRows`、`ProjectionWriter`、`ProjectionOutboxConsumer`、`AffectedSubjects`；实例库 `rules/ProjectionRuleSource`、`ValidationRules`、`InstanceValidator`、`AttributesJson`、`ValidatingInstanceWriter` 与 `InstanceStore`（`upsert` 整体替换；`retire` 关闭两个方向的链接；批次一个事务、读已提交）。开工时 main 上 ADR 最大为 ADR-015、编辑器 Flyway 已分配到 V16（P8-02）；实例库服务化 P6-55 ~ P6-62、P6-64 已全部完成。

### 决定（「是否扩展投影表及 ADR 方向」由人在提交前确认；第 1 条的范围、第 4 条的版本递增已由人于 2026-12-11 决定）

| # | 议题 | 决定 |
|---|---|---|
| 1 | 结论与范围 | **做**。数据属性与对象属性的必填（最小基数）、最大基数（含函数属性）都做（人已决定首期两者都做）；数据枚举（`DataOneOf` 值域、`DatatypeDefinition` 枚举数据类型）与对象枚举（`ObjectOneOf` 枚举类）都做。 |
| 2 | 约束来源 | 只认 ADR-016 第 2 条的形态：`SubClassOf(命名类, 限制)` 中的 `some` / `min` / `max` / `exactly`（命名属性；填充省略、`owl:Thing`、`rdfs:Literal` 为不限定，命名类或数据类型为限定，其它整条跳过）；两种函数属性；四种枚举公理（同一所有者多条取交集）。其它形态整条跳过并在文档中列出。 |
| 3 | 投影表 | 编辑器 Flyway **V17** 新增 `class_restrictions`、`functional_properties`、`enumeration_members` 三张表，已有表不变。增量更新分别按 `class_iri`、`property_iri`、`owner_iri` 删除再插入；`AffectedSubjects` 不变。 |
| 4 | 契约版本 | **从 1 递增到 2**（人已决定）：两侧常量在同一张卡（P9-07）中修改；编辑器发现保存的版本与当前不一致时改走全量重建；升级顺序为编辑器 → 对实例库项目调用一次管理端重建 → 实例库，从重建到新实例库上线之间实例库返回 503（计划内停写窗口）；实例库规则缓存按 `(rev_no, rebuilt_at)` 刷新。 |
| 5 | 校验语义 | 封闭世界与唯一名称假设的写入门禁，不推理。约束沿命名类祖先闭包继承，每行单独检查。数据属性在 `upsert` 时按整条记录检查（数组为多值，`null` 为 0 个值；数值族数据类型接受 JSON 数字；有枚举的数据类型以枚举取代种类检查）；链接对象与实例都要满足所在枚举类；对象属性在**批末**检查“触及的主体”（`upsert`、`link` / `unlink` 的主体、`retire` 关闭的入向链接的主体，有限定限制时再加 `upsert` 实例的入向链接主体），按主体的类触及即全检（没有实例记录时用本批 `link` 的 `subjectClassIri`，函数属性总是检查）；`ValidatingInstanceWriter` 的单条写入也走批次。新违规码 `MIN_CARDINALITY`、`MAX_CARDINALITY`、`NOT_IN_ENUMERATION`。 |
| 6 | 并发与开销 | 写入之后、计数之前取事务级咨询锁，按哈希键去重、升序加锁（读已提交下正确；死锁不自动重试）；没有对象属性约束时不加锁不查询，有约束时批末固定 3 条语句，有限定限制且有 `upsert` 时 4 条。不新增实例库的表与迁移，P6-62 的门禁不变。 |
| 7 | 与 OWL 的差异 | ADR-016 第 6 条的差异表写进 `docs/api/projection.md`，`docs/api/instances.md` 引用。 |

### 不做

数据类型刻面；`only` / `value` 限制；交集、并集与 `EquivalentClasses` 定义中的限制；逆属性、属性链、子属性计入父属性；入向基数；`HasKey`；已有实例的批量重新校验或漂移报告；启动时自动重建；推理。

### 展开卡片

| 卡片 | 内容 | 模块 |
|---|---|---|
| P9-01 | 编辑器：`ProjectionConstraintRows` 抽出三类约束行（纯计算），`ProjectionSnapshot` 增加三种行 | wp-app/projection |
| P9-02 | 编辑器：V17 三张表，`ProjectionWriter` 全量与增量写入，保存的契约版本不一致时改走全量重建；`projection.md` 的表与抽出规则 | wp-app/projection |
| P9-03 | 实例库：`ProjectionRuleSource` 读取三张表，`ValidationRules` 提供限制、函数属性、枚举与后代闭包；测试夹具加 V17 | wp-instances |
| P9-04 | 实例库：数据属性的必填与基数、数据枚举、链接对象与实例的枚举类校验（写入前，纯内存）；数组按多值 | wp-instances |
| P9-05 | 实例库：`InstanceStore` 批末检查挂钩 `PostWriteCheck`、触及主体的收集 `TouchedSubjects`，`ValidatingInstanceWriter` 单条写入改走批次（默认不检查） | wp-instances |
| P9-06 | 实例库：`ObjectCardinalityCheck`，对象属性的必填、基数与函数属性，按哈希键加锁计数，并发测试 | wp-instances |
| P9-07 | 契约版本 2（编辑器与实例库两个常量同一提交）、对齐测试、`projection.md` 与 `instances.md` 的语义与升级说明 | root |
| P9-08 | 实例库接口验收：REST 批量写入的 422 违规码、并发 `unlink`、契约版本不一致返回 503 | wp-instances-app |

依赖（`A → B` 表示 B 依赖 A）：P6-63 → P9-01 → P9-02 → P9-03 → P9-04 → P9-05 → P9-06 → P9-07 → P9-08。跨阶段：P8-02 → P9-02（**仅**为 Flyway 版本号顺序，P9 不使用 P8 的代码）。P9-01 在本卡合并后即可开工，不等 P8。

串行的原因：P9-01 → P9-02 共用 `ProjectionSnapshot` 与 `projection` 包；P9-03 → P9-04 → P9-05 → P9-06 依次修改 `ValidationRules`（P9-04 可能增加测试构造方法）、`Violation` 的违规码与 `rules` 包的测试；P9-07 必须在全部校验完成之后才把契约版本改为 2，否则会出现“版本是 2 而校验不全”的中间状态；P9-08 验收 P9-07 之后的完整行为。

### 共享文件与迁移号（P9）

- 编辑器 Flyway：只有 **P9-02** 用 **V17**（接在 P8-02 的 V16 之后）。后开工阶段的迁移接在 P9-02 之后。实例库（`db/instances`、`db/instances-app`）不新增迁移。
- `docs/api/projection.md`：P9-02（表与抽出规则、重建）→ P9-07（契约版本、实例库如何使用、升级）。`docs/api/instances.md`：只有 P9-07。
- `projection/ProjectionContract.java`（`wp-app`）与 `rules/ProjectionContract.java`（`wp-instances`）：只有 **P9-07**。
- 实例库测试夹具中的 `applyProjectionSchema`（`InstanceValidationTest`、`RulesCacheTest`、`InstancesWriteApiTest`、`InstancesIdempotencyTest`、`InstancesNetworkWriteBenchmark`）：只有 P9-03 修改（加执行 V17）。
- `InstanceStore.java`：只有 P9-05。`ValidatingInstanceWriter.java`：P9-05（挂钩与单条路由）→ P9-06（默认检查工厂）。`rules/CachedRuleSource.java`：只有 P9-03。`InstanceValidator.java`、`AttributesJson.java`：只有 P9-04。
- 本阶段不改 OpenAPI（编辑器与实例库都不改）、`docs/02-architecture/overview.md`、`ModularityTest`、Web 端与移动端。
