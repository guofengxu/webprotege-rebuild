---
id: P9-05
title: 实例库：批末检查挂钩与触及主体的收集，单条写入改走 applyBatch
phase: P9
module: wp-instances
type: impl
size: M
work_type: db
ecc_extra: []
status: done
depends_on: [P9-04]
---

# P9-05 批末检查挂钩与触及的主体

## 目标
`InstanceStore.applyBatch` 能在同一事务中执行全部写入之后、提交之前调用一个检查，并把“触及的主体”及其在本批中的类信息交给它；检查抛出的异常使整批回滚。`ValidatingInstanceWriter` 的单条写入方法改为构造一条操作的批次，走同一条路径。本卡只建挂钩与收集，**不做**对象属性基数的计数（P9-06）。

## 参考
- ADR-016（状态“提议”）第 5 条「检查时机」中的触及的主体、主体的类、单条写入
- 现有代码：`InstanceStore.applyBatch` / `applyAll` / `doRetire` / `closeLinksMentioning` / `withTransaction` 与单条的 `upsert` / `link` / `unlink` / `retire`；`rules/ValidatingInstanceWriter`；`BatchOp`
- 测试：`InstanceStoreTest`、`InstanceValidationTest`

## 产出
- `wprebuild.instances` 包：
  - 新接口 `PostWriteCheck`：`void verify(Connection connection, TouchedSubjects touched) throws SQLException`，常量 `PostWriteCheck.NONE` 什么也不做；抛出的运行时异常使整批回滚并原样传给调用方。
  - 新的不可变类 `TouchedSubjects`（只读访问方法公开给 `rules` 包）：
    - `Set<String> subjects()`：本批 `Upsert` 的 IRI；`Link` / `Unlink` 的主体；`Retire` 时被关闭的**入向**链接的主体（`closeLinksMentioning` 改用 `returning subject_iri` 取回，排除被 retire 的 IRI 本身）；被 retire 的实例本身不在其中。
    - `Set<String> upsertedIris()`：本批 `Upsert` 的 IRI（P9-06 据此查找入向链接的主体）。
    - `Map<String, String> linkSubjectClasses()`：主体 IRI → 本批中该主体**最后一条** `Link` 操作的 `subjectClassIri`（ADR-016 第 5 条「主体的类」的回退来源）。
  - `InstanceStore.applyBatch(List<WriteOp> ops, Instant at, PostWriteCheck check)`：在同一事务中执行全部写入后调用 `check.verify(connection, touched)`，再提交；已有两参数方法委托为 `PostWriteCheck.NONE`。唯一约束冲突时整批重试一次的策略不变（重试时重新收集、重新检查）。
  - `InstanceStore` 自己的单条 `upsert` / `link` / `unlink` / `retire` 不变，类 Javadoc 写明它们是不校验、不做批末检查的底层接口。
- `ValidatingInstanceWriter`：
  - `applyBatch` 纯内存校验通过后调用三参数的 `store.applyBatch(writes, at, check)`；`check` 由构造时传入的工厂 `Function<ValidationRules, PostWriteCheck>` 按当前规则生成；保留现有构造函数，默认工厂返回 `PostWriteCheck.NONE`（P9-06 换成真实检查）。
  - 单条的 `upsert` / `link`（以及已有的其它单条方法）改为构造一条 `BatchOp` 的列表并调用 `applyBatch`，对调用方的行为与异常类型不变。
- 测试 `PostWriteCheckHookTest`（Testcontainers，写法照 `InstanceStoreTest`，用记录调用的测试检查）：
  - `upsert` + `link` + `unlink` 的批次：`subjects` 含 upsert 的 IRI 与链接主体；同一主体两条 `link` 时 `linkSubjectClasses` 取最后一条的 `subjectClassIri`；
  - `retire` 一个被两个主体链接的实例：两个入向主体在 `subjects` 中，被 retire 的 IRI 不在；它出向链接的对象不在；
  - 检查抛出运行时异常 → 整批回滚（实例与链接都未写入），异常原样传出；
  - 检查在写入之后执行：在 `verify` 中用同一 `Connection` 能读到本批写入的行；
  - 唯一约束冲突重试时检查被再次调用，收到重新收集的主体；
  - `ValidatingInstanceWriter` 的单条 `upsert` / `link` 经过检查（测试工厂计数）。
- 已有 `InstanceStoreTest`、`InstanceValidationTest`、`InstanceConstraintValidationTest` 保持通过。

## 实现要点
- 本卡结束时没有任何真实的批末检查（默认 `NONE`），对外行为不变；P9-06 接上 `ObjectCardinalityCheck`。
- 收集逻辑放进 `TouchedSubjects` 的构建器，`InstanceStore` 只在 `applyAll` 与 `doRetire` 中各加一处调用，避免 `InstanceStore.java`（现有 427 行）明显变长。
- `closeLinksMentioning` 改用 `returning` 不增加语句数。
- 不新增表、索引或迁移；不改 `wp-instances-app`。

## ECC 技能
工作项类型：`db` —— 数据库 schema、Flyway 迁移与 JDBC 仓储。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-05` 查看。

- 开工前加载的 skill：`postgres-patterns`、`database-migrations`、`springboot-tdd`
- 提交前调用的审查 agent：`database-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='PostWriteCheckHookTest,InstanceStoreTest,InstanceValidationTest,InstanceConstraintValidationTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 对象属性的必填、基数与函数对象属性的计数、加锁与并发（P9-06）
- 入向链接主体的收集查询（P9-06，依赖 `upsertedIris`）
- 文档（P9-07）

## 执行记录
- 日期：2026-12-25
- 分支：feature/p9-05-instances-post-write-hook
- 测试：2026-12-25T20:17:17+08:00 通过（3 项）
- 实际改动：InstanceStore.applyBatch 增加 PostWriteCheck 挂钩与 TouchedSubjects 收集；ValidatingInstanceWriter 单条写入改走 applyBatch，默认检查为 NONE。
- 偏差：WriteOp.Link 增加可选 subjectClassIri，以便 InstanceStore 从批次中收集 linkSubjectClasses。
- 审查：database-reviewer, java-reviewer
