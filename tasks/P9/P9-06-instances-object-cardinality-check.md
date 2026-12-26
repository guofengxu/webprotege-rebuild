---
id: P9-06
title: 实例库：对象属性的必填与基数，批末按触及的主体加锁计数
phase: P9
module: wp-instances
type: impl
size: M
work_type: db
ecc_extra: [concurrency]
status: done
depends_on: [P9-05]
---

# P9-06 对象属性基数（批末检查）

## 目标
一批写入执行之后、提交之前，对“触及的主体”检查对象属性的必填、最大基数与函数对象属性；有违规就抛出 `InstanceValidationException` 并回滚整批。两个并发批次不能合起来把某个主体的链接数改到违反约束；对象的类改变时，链接到它的主体的限定计数也被重新检查。

## 参考
- ADR-016（状态“提议”）第 5 条（检查时机、主体的类、限定填充、并发、开销）
- P9-05 的 `PostWriteCheck`、`TouchedSubjects`、`ValidatingInstanceWriter` 的检查工厂
- P9-03 的 `ValidationRules.restrictionsFor`、`isFunctional`、`enumerations`、`descendantClosure`、`hasObjectCardinalityRules`、`hasQualifiedObjectRestrictions`
- `V1__instances_schema.sql` 的索引 `links_current_subject_property`、`links_current_object_property`、`instances_current_iri`
- 测试：`PostWriteCheckHookTest`、`InstanceStoreTest`

## 产出
- `rules` 包新类 `ObjectCardinalityCheck implements PostWriteCheck`；`ValidatingInstanceWriter` 的默认检查工厂改为用当前 `ValidationRules` 构造它：
  1. `rules.hasObjectCardinalityRules()` 为假或触及的主体为空 → 直接返回，不执行任何语句；
  2. `rules.hasQualifiedObjectRestrictions()` 为真且 `upsertedIris` 非空时，一条语句把它们的入向链接主体并入触及的主体：`select distinct subject_iri from links where object_iri = any(?) and valid_to is null`；
  3. 一条语句加锁，在 SQL 中计算键、去重并**按键升序**加锁：`select pg_advisory_xact_lock(k) from (select distinct hashtextextended(s, 0) as k from unnest(?::text[]) as s order by k) t`；
  4. 一条语句取主体当前的类：`select iri, class_iri from instances where iri = any(?) and valid_to is null`；
  5. 一条语句取这些主体当前打开的链接及对象当前的类：`links` 左连接 `instances`（`valid_to is null`）；
  6. 在内存中计数：主体的类取实例记录的类，没有记录时取 `linkSubjectClasses` 中的类，两者都没有时只检查函数属性；按 `restrictionsFor(主体类)` 的 `OBJECT_PROPERTY` 行与函数对象属性计数：不限定的行计全部链接；`fillerIri = X` 的行只计“对象 IRI 是 `descendantClosure(X)` 中某个枚举类的成员，或对象当前类属于 `descendantClosure(X)`”的链接；小于 `minCount` → `MIN_CARDINALITY`，大于 `maxCount` 或函数属性多于 1 条 → `MAX_CARDINALITY`；
  7. 有违规 → 抛出 `InstanceValidationException`（全部违规，按主体、属性排序）。
- 测试 `ObjectCardinalityTest`（Testcontainers，实例库与投影两个数据源，写法照 `InstanceValidationTest`）：
  - `Pallet ⊑ storedAt some Bin`：同一批新建托盘不带链接 → `MIN_CARDINALITY` 且数据库中没有该托盘；同一批带链接 → 成功；
  - 删除最后一条链接（`unlink`）→ `MIN_CARDINALITY`，链接仍打开；
  - `retire` 托盘所链接的货位 → 托盘被触及并报 `MIN_CARDINALITY`，货位与链接都未关闭；
  - `max 1` 与函数对象属性：第二条链接 → `MAX_CARDINALITY`；主体在实例库中没有记录、只有 `link` 操作时，函数属性与按 `subjectClassIri` 适用的 `max` 仍然生效；
  - 限定填充：对象是 `Bin` 子类的实例计入；对象是其它类的实例、或实例库中不存在的 IRI 不计入；对象是 `Bin` 的枚举子类的成员计入；
  - 对象的类改变：把被托盘链接的货位 `upsert` 成非 `Bin` 类 → 托盘被触及并报 `MIN_CARDINALITY`；
  - 触及即全检：只改托盘的数据属性（`upsert`），托盘缺少必需链接也被拒；
  - 子类继承父类的对象属性限制；
  - 本体没有对象属性约束时，批次不执行加锁语句（用语句计数断言，例如包装 `DataSource` 记录执行的 SQL）；
  - 有约束、无限定限制时，200 个触及主体的批次中批末检查恰好执行 3 条语句；有限定限制且本批有 `upsert` 时恰好 4 条；
  - 单条 `ValidatingInstanceWriter.link` 同样被拒（经 P9-05 的路由）；
  - 并发：托盘有两条 `storedAt` 链接、`min 1`，两个线程同时各 `unlink` 一条（用 `CountDownLatch` 让两个事务都完成写入后再进入检查），恰好一个成功、另一个得到 `MIN_CARDINALITY`，最终仍有一条打开的链接；重复 20 次都成立；
  - 写入事务的隔离级别为 `TRANSACTION_READ_COMMITTED`。
- 已有 `PostWriteCheckHookTest`、`InstanceStoreTest`、`InstanceValidationTest`、`InstanceConstraintValidationTest` 保持通过。

## 实现要点
- 锁在**写入之后、计数之前**获取；正确性依赖读已提交（每条语句取新快照）。在 `withTransaction` 中确认没有把隔离级别改为更高。
- 锁按哈希键排序、去重后一次取齐（按 IRI 排序在哈希冲突时仍可能交叉加锁）。死锁 `40P01` 不自动重试，按服务器错误传出（ADR-016 第 5 条）。
- 不新增表、索引或迁移：已有索引覆盖第 2、4、5 步的查询。
- 不改 `wp-instances-app`：HTTP 层把 `InstanceValidationException` 映射为 422 的现有处理不变。

## ECC 技能
工作项类型：`db` —— 数据库 schema、Flyway 迁移与 JDBC 仓储；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-06` 查看。

- 开工前加载的 skill：`postgres-patterns`、`database-migrations`、`springboot-tdd`
- 提交前调用的审查 agent：`database-reviewer`、`java-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ObjectCardinalityTest,PostWriteCheckHookTest,InstanceStoreTest,InstanceValidationTest,InstanceConstraintValidationTest,ConstraintRulesLoadTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 入向基数、逆属性、子属性计入父属性（ADR-016 第 6、7 条）
- 对已有实例的批量重新校验
- 网络写入基准的重跑与门禁修改（P6-62 的门禁不变；ADR-016 第 5 条「开销」）
- 文档（P9-07）

## 执行记录
- 日期：2026-12-25
- 分支：feature/p9-06-instances-object-cardinality-check
- 测试：2026-12-25T22:29:19+08:00 通过（3 项）
- 实际改动：批末 ObjectCardinalityCheck：写入后按哈希咨询锁计数对象属性必填、最大基数与函数属性；默认接到 ValidatingInstanceWriter；Testcontainers 覆盖并发 unlink。
- 偏差：加锁 SQL 用 MATERIALIZED CTE 并在外层 ORDER BY k，保证 PostgreSQL 按哈希键升序加锁；卡片示例把 ORDER BY 放在子查询里，优化器可能丢掉。
- 审查：java-reviewer, database-reviewer, silent-failure-hunter
