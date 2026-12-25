---
id: P9-04
title: 实例库：数据属性的必填与基数、数据枚举、链接对象与实例的枚举类校验（写入前的纯内存检查）
phase: P9
module: wp-instances
type: impl
size: M
work_type: db
ecc_extra: []
status: done
depends_on: [P9-03]
---

# P9-04 数据属性基数与枚举校验

## 目标
`upsert` 时按整条记录检查数据属性的必填、最大基数（含函数数据属性）与枚举取值；`link` 时检查对象是否属于每个枚举类；`upsert` 时拒绝给枚举类新建成员。这些都在写入前完成，不读数据库。`attributes` 中的数组按多值处理。

## 参考
- ADR-016（状态“提议”）第 5 条（值的个数、限定填充、检查时机、字面量比较）与第 6 条
- 现有代码：`rules/InstanceValidator`、`AttributesJson`、`Violation`、`ValidatingInstanceWriter`；P9-03 的 `ValidationRules` 新方法
- 测试：`InstanceValidationTest`

## 产出
- `AttributesJson`：新增 `static Map<String, List<AttributeValue>> parseValues(String json)`（包内可见），`AttributeValue(ValueKind kind, String lexical)` 保存标量的种类与文本（字符串为解码后的内容，数字为原文，布尔为 `true` / `false`）。`ValueKind` 沿用现有取值 `STRING`、`INTEGER`、`DECIMAL`、`BOOLEAN`、`NULL`、`OBJECT`、`ARRAY`。顶层 `null` → 空列表（0 个值，不再报 `DATATYPE_MISMATCH`，ADR-016 第 5 条）；标量 → 一个元素；数组 → 每个元素一个；数组中的 `null`、数组、对象 → 保留为 `NULL` / `ARRAY` / `OBJECT` 种类的元素，校验器对它们**一律**报 `DATATYPE_MISMATCH`（不论有没有声明值域）。已有 `parseObject` 保留或改为委托，以调用点最少为准。
- `InstanceValidator.validate(record, rules)`：
  - 数据类型值域检查改为对每个值逐个进行（数组不再整体判为不匹配）；
  - `matchesDatatype` 增加数值族（ADR-016 第 5 条「数据类型匹配与枚举」列出的整数类型接受 `INTEGER`；`xsd:double`、`xsd:float` 接受 `INTEGER` 与 `DECIMAL`），不做范围检查；
  - 值域数据类型 `D` 有 `DATATYPE` 枚举时，`D` 的种类检查由枚举检查取代：值属于 `D` 的枚举即通过，否则只报 `NOT_IN_ENUMERATION`，不报 `DATATYPE_MISMATCH`；其它未知数据类型仍只接受字符串；
  - 对 `rules.restrictionsFor(classIri)` 中每个 `DATA_PROPERTY` 限制：计数（`fillerIri` 非空时只计与该数据类型匹配的值，匹配规则与值域检查相同），小于 `minCount` → `MIN_CARDINALITY`，大于 `maxCount` → `MAX_CARDINALITY`；`attributes` 中没有出现的属性同样参与计数（0 个）；
  - 函数数据属性：值多于 1 个 → `MAX_CARDINALITY`；
  - 数据枚举：每个值必须属于 `rules.enumerations(DATA_PROPERTY, propertyIri)` 的每一组，以及该属性每个值域 `D` 的 `rules.enumerations(DATATYPE, D)` 的每一组（不同所有者的枚举同样取交集），否则 `NOT_IN_ENUMERATION`；比较规则见 ADR-016 第 5 条「字面量比较」；
  - 枚举类封闭：`ancestorClosure(classIri)` 中每个有枚举（`rules.enumerations(CLASS, c)`）的类，实例 IRI 必须属于其每一组 `INDIVIDUAL` 成员，否则 `NOT_IN_ENUMERATION`（`propertyIri` 为空）。
- `InstanceValidator.validateLink(...)`：对象 IRI 必须属于 `ancestorClosure(objectClassIri)` 中每个枚举类的每一组成员，否则 `NOT_IN_ENUMERATION`。
- 新包内类 `rules/LiteralMatch`：`static boolean equalsMember(AttributeValue value, EnumerationMember member)`，实现 ADR-016 第 5 条的字符串、数值（`BigDecimal.compareTo`）、布尔比较。
- `Violation` 的 Javadoc 列出新增的 `MIN_CARDINALITY`、`MAX_CARDINALITY`、`NOT_IN_ENUMERATION`；`InstanceValidator` 类 Javadoc 中“基数、必填、枚举不在范围内”一段改为指向 ADR-016。
- 测试 `InstanceConstraintValidationTest`（只用内存中构造的 `ValidationRules`，不启动数据库；需要时给 `ValidationRules` 增加包内可见的测试构造方法）：
  - 必填：缺失、`null`、空数组为 0 个；继承自父类的限制生效；`exactly 2` 的 1、2、3 个值；限定数据类型只计匹配的值；`min > max` 两条违规同时出现；
  - 函数数据属性：数组两个元素 → `MAX_CARDINALITY`；
  - 数据枚举：属性值域 `DataOneOf`、`DatatypeDefinition` 枚举数据类型、两组求交集；字符串逐字、`1` 与 `1.0` 对 `xsd:decimal` 相等、`"1"` 与数字 1 不相等、布尔；数组中一个元素不在枚举内；
  - 对象枚举：值域为枚举类时链接到成员与非成员；对象类是枚举类的子类；
  - 枚举类封闭：`upsert` 枚举类的成员 IRI 通过，其它 IRI 被拒；
  - 数值族：`xsd:int` 接受 `5`、拒绝 `"5"`；`xsd:double` 接受 `1.5` 与 `2`；`DatatypeDefinition(D, DataOneOf(1, 2))` 值域下数字 `1` 通过、`3` 只报 `NOT_IN_ENUMERATION`；
  - `null`：声明了 `xsd:string` 值域的属性值为 `null` 不报违规，按 0 个值计入必填；
  - 数组的逐元素值域检查：`["a", 1]` 对 `xsd:string` 报一条 `DATATYPE_MISMATCH`；数组元素为对象时报 `DATATYPE_MISMATCH`。
- 已有 `InstanceValidationTest` 保持通过；若其中有断言依赖“数组一律不匹配”或“`null` 对数据类型值域不匹配”，按 ADR-016 第 5 条改为逐元素的新语义，并写进执行记录。

## 实现要点
- 所有检查都在 `ValidatingInstanceWriter.applyBatch` 现有的“先校验、有违规整批拒绝”流程中，不改该流程、不读数据库。
- 数据属性约束只在 `upsert` 时按写入的 `attributes` 检查；只有链接操作的主体不重新检查已存的 `attributes`（ADR-016 第 5 条）。
- 对象属性的必填与基数不在本卡（需要计数库中的链接，P9-05、P9-06）。
- 违规消息写明类、属性、期望的 `min` / `max` 与实际个数，或不在枚举内的值；不在消息中拼接整个 `attributes` JSON。
- `InstanceValidator.java` 现有 176 行；若加上新检查超过约 350 行，把基数与枚举检查放进包内类 `ConstraintChecks`。

## ECC 技能
工作项类型：`db` —— 数据库 schema、Flyway 迁移与 JDBC 仓储。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-04` 查看。

- 开工前加载的 skill：`postgres-patterns`、`database-migrations`、`springboot-tdd`
- 提交前调用的审查 agent：`database-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='InstanceConstraintValidationTest,InstanceValidationTest,ConstraintRulesLoadTest,RulesCacheTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 对象属性的必填与基数、函数对象属性（P9-05、P9-06）
- 单条写入方法改走 `applyBatch`（P9-05）
- `docs/api/instances.md` 的违规码与数组语义说明（P9-07）
- 数据类型刻面、`only` / `value` 限制（ADR-016 第 7 条）

## 执行记录
- 日期：2026-12-24
- 分支：feature/p9-04-instances-data-enum-validation
- 测试：2026-12-24T23:49:31+08:00 通过（3 项）
- 实际改动：upsert 时按整条记录检查数据属性必填、最大基数（含函数数据属性）与枚举；link 时检查对象是否属于枚举类；upsert 拒绝给枚举类新建成员。全部为写入前纯内存检查。InstanceValidationTest 没有依赖「数组一律不匹配」或「null 对数据类型值域不匹配」的断言，未改该文件。
- 偏差：java-reviewer 仅 LOW（数值 IRI 列表重复、parseObject 对单元素数组的 summarize）；database-reviewer 的 MEDIUM（JSON 1.0 被标成 INTEGER）是 P6 既有分类，本卡未改。全量检查曾遇到 wp-app 的 KafkaPublisherTest / WebhookDeliveryTest 闪断，重跑后通过。
- 审查：java-reviewer, database-reviewer
