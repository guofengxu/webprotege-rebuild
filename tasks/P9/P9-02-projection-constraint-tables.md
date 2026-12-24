---
id: P9-02
title: 编辑器投影：V17 约束表，全量与增量两条路径写入，契约版本不一致时改走全量重建
phase: P9
module: wp-app/projection
type: impl
size: M
work_type: db
ecc_extra: [concurrency]
status: done
depends_on: [P9-01, P8-02]
---

# P9-02 投影约束表的迁移与写入

## 目标
P9-01 抽出的三类约束行写进投影库：新增 V17 迁移建表，`ProjectionWriter` 在全量重建与按主体增量更新时删除并重写这些行；投影中保存的 `contract_version` 与当前 `ProjectionContract.VERSION` 不一致时，下一次处理该项目改走全量重建。

## 参考
- ADR-016（状态“提议”）第 3、4 条；`tasks/P9/EPIC.md`「规划结果（P6-63）」「共享文件与迁移号（P9）」
- 现有代码：`projection/ProjectionWriter`（`replaceProject`、`replaceSubjects`、`deleteSubjectRows`、`ProjectState`）、`ProjectionOutboxConsumer.processProject`、`ProjectionRebuilder`；`V5__projection_schema.sql`、`V9__projection_contract_version.sql`
- 测试：`ProjectionWriterTest`、`ProjectionIncrementalTest`、`ProjectionRebuildTest`、`CoreSchemaTest`
- `docs/api/projection.md`

## 产出
- `backend/wp-app/src/main/resources/db/migration/V17__projection_constraints.sql`：ADR-016 第 3 条的三张表与两个索引，逐字照抄其中的列、检查约束与索引。
- `ProjectionWriter`：
  - `replaceProject`：删除并插入三张新表（与已有表同一事务、同一顺序位置）。
  - `replaceSubjects`：`class_restrictions` 按 `class_iri = any(?)`、`functional_properties` 按 `property_iri = any(?)`、`enumeration_members` 按 `owner_iri = any(?)` 删除，再插入快照中的新行。
  - 三个批量插入方法，沿用已有的分批大小常量。
  - `PROJECTION_DATA_TABLES` 加入三张新表（`deleteProjectRows` 与统计刷新 `refreshStatistics` 都由它驱动）；`deleteSubjectRows` 加入三张新表的按主体删除。
  - `ProjectState` 增加 `int contractVersion`，`projectState` 读出该列。
- `ProjectionOutboxConsumer.processProject`：把 `writer.projectRevNo(projectId)` 改为 `writer.projectState(projectId)`；已有的“`stored.isEmpty()` → 全量重建”分支的条件改为 `stored.isEmpty() || stored.get().contractVersion() != ProjectionContract.VERSION`，其余不变（等待运行时到达 `maxRevNo`、调用 `rebuilder.rebuild(projectId)`、返回 `FULL_REBUILD`、受“每批最多一次全量重建”的限制）。后面需要 `rev_no` 的地方改读 `stored.get().revNo()`。
- `ProjectionStatisticsRefreshTest`：`TABLES` / `QUALIFIED_TABLES` 加入三张新表；测试方法 `refreshStatistics_increments_analyze_count_on_all_five_tables` 改名为 `..._on_all_projection_tables`。
- `docs/api/projection.md`：
  - 「Schema」标题加上 V17 文件名；新增三张表的列说明（照 ADR-016 第 3 条）。
  - 新增小节「Constraint extraction」：ADR-016 第 2 条的公理形态表、填充规则、`enumeration_no` 的含义；列出被跳过的形态（ADR-016 第 7 条）。
  - 「Rebuild」一节补充：保存的 `contract_version` 与编辑器当前版本不一致时，下一条修订触发全量重建。
- 测试 `ProjectionConstraintTablesTest`（Testcontainers，写法照 `ProjectionIncrementalTest`）：
  - 全量重建后三张表的内容与 `ProjectionRows.compute` 的结果一致；
  - 增量：添加 `C SubClassOf p min 1` 只增加 `C` 的行；删除该公理后 `C` 的行消失、其它类的行不变；删除 `DatatypeDefinition(D, …)` 后 `D` 的枚举行消失；删除类 `C`（`DeleteEntities`）后 `C` 的限制行与枚举行消失；
  - 同一份修订序列，增量更新后三张新表与全量重建逐行相同（与已有表的同类断言放在一起）；
  - 把保存的 `contract_version` 改为 `ProjectionContract.VERSION + 1`（任何不等于 `VERSION` 的值；`VERSION - 1` 在本卡时为 0，不具代表性）后提交一条修订：本次走全量重建（`rebuilt_at` 变化），之后 `contract_version` 等于 `VERSION`；版本一致时仍走增量（`rebuilt_at` 不变）。
- `CoreSchemaTest`（或同类的迁移测试）：V17 之后三张表存在。

## 实现要点
- 本卡不改 `ProjectionContract.VERSION`（仍为 1）。版本递增与实例库一侧的期望版本在 P9-07 同时修改（ADR-016 第 4 条）。本卡的“不一致改走全量重建”用测试中手工改小的版本号验证。
- 迁移号 V17：按「规划卡的编号规则」接在 P8-02 的 V16 之后，所以本卡依赖 P8-02（**只**为迁移号顺序，不使用 P8 的任何代码）。开工时如果 main 上已有 V17 或更大的迁移，按 AGENTS.md 第 6 节写入「阻塞」。
- 增量更新仍在已有的按项目咨询锁下进行；不新增锁。
- `ProjectionWriter.java` 已有 424 行。新增的插入方法若使文件明显变长，可以把三张约束表的删除与插入提取为包内类 `ProjectionConstraintWriter`，由 `ProjectionWriter` 在同一事务内调用；不改公共方法签名。
- 不修改 `AffectedSubjects`、`ProjectionRows`（P9-01 已完成）。

## ECC 技能
工作项类型：`db` —— 数据库 schema、Flyway 迁移与 JDBC 仓储；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-02` 查看。

- 开工前加载的 skill：`postgres-patterns`、`database-migrations`、`springboot-tdd`
- 提交前调用的审查 agent：`database-reviewer`、`java-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectionConstraintTablesTest,ProjectionConstraintRowsTest,ProjectionWriterTest,ProjectionIncrementalTest,ProjectionRebuildTest,ProjectionStatisticsRefreshTest,CoreSchemaTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- `ProjectionContract.VERSION` 递增与 `docs/api/projection.md` 的「Contract version」「How the instance store uses projection tables」两节（P9-07）
- 实例库读取新表（P9-03）
- 启动时扫描所有项目、主动重建（升级时由人调用管理端重建接口，见 ADR-016 第 4 条）

## 执行记录
- 日期：2026-12-24
- 分支：feature/p9-02-projection-constraint-tables
- 测试：2026-12-24T09:27:36+08:00 通过（3 项）
- 实际改动：V17 新增 class_restrictions / functional_properties / enumeration_members；ProjectionWriter 全量与增量写入这三张表；保存的 contract_version 与 VERSION 不一致时下一条修订走全量重建。VERSION 仍为 1。插入与按主体删除抽到包内类 ProjectionConstraintWriter。
- 偏差：无
- 审查：database-reviewer, java-reviewer, silent-failure-hunter
