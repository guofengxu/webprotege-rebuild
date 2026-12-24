---
id: P9-03
title: 实例库：从投影读取基数限制、函数属性与枚举成员，放进 ValidationRules
phase: P9
module: wp-instances
type: impl
size: M
work_type: db
ecc_extra: []
status: done
depends_on: [P9-02]
---

# P9-03 实例库读取约束规则

## 目标
实例库加载规则时同时读取 V17 的三张约束表，`ValidationRules` 能回答：某个类的实例适用哪些基数限制（沿祖先闭包汇集）、某个属性是不是函数属性、某个类 / 数据属性 / 数据类型的枚举成员集合，以及一个类的后代闭包。本卡只加载与查询，不增加任何校验。

## 参考
- ADR-016（状态“提议”）第 3、5 条；`tasks/P9/EPIC.md`「规划结果（P6-63）」
- 现有代码：`wp-instances` 的 `rules/ProjectionRuleSource`、`ValidationRules`、`CachedRuleSource`、`PropertyRange`
- P9-02 的 `V17__projection_constraints.sql`
- 测试夹具：`InstanceValidationTest`、`RulesCacheTest`（`wp-instances`），`InstancesWriteApiTest`、`InstancesIdempotencyTest`、`InstancesNetworkWriteBenchmark`（`wp-instances-app`）中的 `applyProjectionSchema`

## 产出
- `rules` 包新增：
  - `PropertyKind` 枚举（`OBJECT_PROPERTY`、`DATA_PROPERTY`）。
  - `ClassRestriction(String classIri, String propertyIri, PropertyKind kind, Integer minCount, Integer maxCount, String fillerIri)`。
  - `EnumerationMember(MemberKind kind, String member, String datatypeIri)`，`MemberKind` 为 `INDIVIDUAL` / `LITERAL`。
  - `OwnerKind` 枚举（`CLASS`、`DATA_PROPERTY`、`DATATYPE`），与 `enumeration_members.owner_kind` 对应。
- `ProjectionRuleSource.load`：在同一连接中再读三张表（每张一条查询，按 `project_id` 过滤），构造 `ValidationRules`。
- `ValidationRules` 新增方法：
  - `List<ClassRestriction> restrictionsFor(String classIri)`：`ancestorClosure(classIri)` 中每个类的限制行，按全部字段排序（类、属性、种类、`minCount`、`maxCount`、`fillerIri`，可空字段用 `Comparator.nullsFirst`），结果确定；
  - `boolean isFunctional(String propertyIri)`；
  - `List<Set<EnumerationMember>> enumerations(OwnerKind kind, String ownerIri)`：按 `(owner_kind, owner_iri)` 取行，按 `enumeration_no` 分组，每组一个集合，按 `enumeration_no` 排序；没有枚举时为空列表；
  - `boolean hasObjectCardinalityRules()`：存在任何 `OBJECT_PROPERTY` 限制行或函数对象属性；
  - `boolean hasQualifiedObjectRestrictions()`：存在 `filler_iri` 非空的 `OBJECT_PROPERTY` 限制行（ADR-016 第 5 条，决定批末是否收集入向链接的主体）；
  - `Set<String> descendantClosure(String classIri)`：自身加上沿层级边向下的全部后代（由 `parentsByChild` 反向构建，只构建一次）。
  - 构造函数增加对应参数；内部集合不可变，与已有字段一致。
- `CachedRuleSource`：刷新判断由只看 `rev_no` 改为看 `(rev_no, rebuilt_at)`（查询多读 `rebuilt_at` 一列）：同一修订上的全量重建（升级时就是这种情况）也让规则重新加载（ADR-016 第 4 条）。
- 测试夹具：上面列出的 5 个测试类的 `applyProjectionSchema` 在 V5、V9 之后再执行 `V17__projection_constraints.sql`（只改夹具这一处，不改断言）。
- 测试 `ConstraintRulesLoadTest`（`wp-instances`，Testcontainers，写法照 `RulesCacheTest`）：向三张表插入行后 `load` 得到的规则；子类继承父类的限制；`exactly` 行；两组枚举成员分组正确；函数属性；`hasObjectCardinalityRules` 与 `hasQualifiedObjectRestrictions` 的真与假；同一 IRI 同时作为 `DATA_PROPERTY` 与 `DATATYPE` 所有者时两者不混；`descendantClosure` 含多层与多父；另一个项目的行不被读入。
- `RulesCacheTest` 增加一例：`rev_no` 不变而 `rebuilt_at` 变化时规则重新加载。

## 实现要点
- 本卡不改 `ProjectionContract.EXPECTED_VERSION`（P9-07）。
- 夹具改动跨到 `wp-instances-app` 的测试代码，属于“读取新表后夹具必须有新表”的连带修改，只增加一条执行 V17 的语句，不改生产代码。
- 除同一修订上的重建外，规则加载次数不变；新增查询按 `project_id` 过滤，不做 N+1。
- `ValidationRules` 现有 106 行；若加上新方法后超过约 250 行，把约束相关的映射与查询放进包内类 `ConstraintRules`，由 `ValidationRules` 持有并委托。

## ECC 技能
工作项类型：`db` —— 数据库 schema、Flyway 迁移与 JDBC 仓储。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-03` 查看。

- 开工前加载的 skill：`postgres-patterns`、`database-migrations`、`springboot-tdd`
- 提交前调用的审查 agent：`database-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ConstraintRulesLoadTest,RulesCacheTest,InstanceValidationTest,InstanceStoreTest'
```
```bash
./mvnw -q -pl :wp-instances-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='InstancesWriteApiTest,InstancesIdempotencyTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 任何新的校验与违规码（P9-04 ~ P9-06）
- `ProjectionContract.EXPECTED_VERSION` 递增（P9-07）
- 编辑器一侧的任何修改

## 执行记录
- 日期：2026-12-24
- 分支：feature/p9-03-instances-constraint-rules
- 测试：2026-12-24T22:30:43+08:00 通过（4 项）
- 实际改动：ProjectionRuleSource 在同一 REPEATABLE READ 快照中读取 V17 三张约束表；ValidationRules 可查询祖先闭包上的基数限制、函数属性、按 enumeration_no 分组的枚举与后代闭包。CachedRuleSource 按 (rev_no, rebuilt_at) 刷新，测试夹具补执行 V17。
- 偏差：无
- 审查：java-reviewer, database-reviewer
