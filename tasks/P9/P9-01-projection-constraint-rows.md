---
id: P9-01
title: 编辑器投影：从 TBox 抽出基数限制、函数属性与枚举成员（纯计算，不写库）
phase: P9
module: wp-app/projection
type: impl
size: M
work_type: app-service
ecc_extra: []
status: done
depends_on: [P6-63]
---

# P9-01 投影约束行的抽出

## 目标
`ProjectionRows` 在已有的实体、标签、层级、定义域与值域之外，再按 ADR-016 第 2 条抽出三类约束行：类上的基数限制、函数属性、枚举成员。全量（`compute`）与按主体（`computeFor`）两条路径结果一致。本卡只做内存计算，不写数据库。

## 参考
- ADR-016（状态“提议”）第 2、3 条；`tasks/P9/EPIC.md`「规划结果（P6-63）」
- 现有代码：`projection/ProjectionRows`、`ProjectionSnapshot`、`AffectedSubjects`；`ProjectionIncrementalTest`（全量与增量一致的断言写法）
- `docs/api/projection.md`（现有表的说明）

## 产出
- `ProjectionSnapshot` 增加三个列表与对应的行记录（构造时 `List.copyOf`，字段非空检查与已有记录一致）：
  - `RestrictionRow(String classIri, String propertyIri, String propertyKind, Integer minCount, Integer maxCount, String fillerIri)`：`propertyKind` 为 `OBJECT_PROPERTY` / `DATA_PROPERTY`；`minCount`、`maxCount` 至少一个非空；`fillerIri` 可空。
  - `FunctionalPropertyRow(String propertyIri, String propertyKind)`。
  - `EnumerationMemberRow(String ownerIri, String ownerKind, int enumerationNo, String memberKind, String member, String datatypeIri)`：`ownerKind` 为 `CLASS` / `DATA_PROPERTY` / `DATATYPE`；`memberKind` 为 `INDIVIDUAL` / `LITERAL`；`datatypeIri` 只对字面量非空。
- 新类 `projection/ProjectionConstraintRows`（包内可见，`final`，只有静态方法）：`static void collect(ProjectOntologies ontologies, Set<IRI> subjects, List<RestrictionRow> restrictions, List<FunctionalPropertyRow> functional, List<EnumerationMemberRow> enumerations)`，规则：
  - `SubClassOf(C, R)`：`C` 是命名类、不是 `owl:Thing`（实例库的祖先闭包不含 `owl:Thing`，这类行永远不会生效，所以跳过；在 P9-02 的文档中列为不支持的形态），且在 `subjects` 中，`R` 为 ADR-016 第 2 条表中的限制之一；属性必须命名；填充为省略 / `owl:Thing` / `rdfs:Literal` 时 `fillerIri = null`，命名类或命名数据类型时记其 IRI，其它情况整条跳过；`min 0` 跳过；`exactly n` 为一行 `min = max = n`（`n = 0` 时 `min = null, max = 0`）。
  - `FunctionalObjectProperty(p)`、`FunctionalDataProperty(p)`：`p` 命名且在 `subjects` 中。
  - 枚举：`DataPropertyRange(p, DataOneOf(…))`（所有者 `p`）、`DatatypeDefinition(D, DataOneOf(…))`（所有者 `D`）、恰好两个操作数的 `EquivalentClasses(C, ObjectOneOf(…))` 与 `SubClassOf(C, ObjectOneOf(…))`（所有者 `C`）；所有者必须在 `subjects` 中；`ObjectOneOf` 含匿名个体时整条跳过。字面量记词法形式与数据类型 IRI，忽略语言标签。
  - `enumerationNo`：同一所有者的各条枚举公理，按“成员排序后连接成的字符串”排序后依次编号（从 1 起），使编号与公理遍历顺序无关。
  - 结果去重并按全部字段排序，使两次计算逐行相同：`RestrictionRow` 按类、属性、`minCount`、`maxCount`、`fillerIri`；`FunctionalPropertyRow` 按属性、种类；`EnumerationMemberRow` 按所有者、`enumerationNo`、成员种类、成员、`datatypeIri`。可空字段（`minCount`、`maxCount`、`fillerIri`、`datatypeIri`）用 `Comparator.nullsFirst`。
- `ProjectionRows.computeFor` 调用 `ProjectionConstraintRows.collect` 并把结果放入快照；`compute` 不变（仍委托 `computeFor`）。
- 构造 `ProjectionSnapshot` 的已有测试按新的构造参数更新（新增列表传 `List.of()`）。
- 测试 `ProjectionConstraintRowsTest`（纯内存，不启动数据库）：
  - ADR-016 第 2 条每种限制各一例（对象与数据属性各自的 `some`、`min`、`max`、`exactly`，含 `exactly 0`、`min 0`）的抽出结果；
  - 填充为 `owl:Thing`、`rdfs:Literal`、命名类、命名数据类型、匿名表达式（跳过）；`ObjectInverseOf`（跳过）；`SubClassOf(owl:Thing, p some X)`（跳过）；`SubClassOf(C, A and (p some X))`（跳过）；`EquivalentClasses(C, p some X)`（跳过）；
  - 两种函数属性；四种枚举形态；同一所有者两条枚举公理的编号与公理插入顺序无关；含匿名个体的 `ObjectOneOf`（跳过）；带语言标签的字面量；
  - 对一份包含以上全部形态的本体，`computeFor(runtime, 全部签名 IRI)` 与 `compute(runtime)` 逐行相等；`computeFor(runtime, {C})` 只含 `C` 的限制行与枚举行。

## 实现要点
- 只认 ADR-016 第 2 条列出的形态；其它形态整条跳过，不记日志、不报错。
- 不修改 `AffectedSubjects`：ADR-016 第 3 条说明了每种公理的签名都包含对应主体；在测试中用一条断言确认（例如删除 `DatatypeDefinition` 时 `AffectedSubjects.of` 含 `D`）。
- 本卡不改 `ProjectionWriter`、不加迁移：写入新行由 P9-02 完成，在此之前新行只在内存中，不影响已有表。
- `ProjectionRows.java` 已有 227 行，新逻辑放在 `ProjectionConstraintRows` 中，不要继续加长 `ProjectionRows`。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-01` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectionConstraintRowsTest,AffectedSubjectsTest,ProjectionIncrementalTest,ProjectionRebuildTest,ProjectionWriterTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- V17 迁移、`ProjectionWriter` 的写入与删除、契约版本不一致时的全量重建（P9-02）
- `docs/api/projection.md`（P9-02、P9-07）
- ADR-016 第 7 条列出的形态（刻面、`only`、`value`、交集中的限制、逆属性等）

## 执行记录
- 日期：2026-12-23
- 分支：feature/p9-01-projection-constraint-rows
- 测试：2026-12-23T21:47:27+08:00 通过（3 项）
- 实际改动：ProjectionSnapshot 增加三类约束行；ProjectionConstraintRows 按 ADR-016 第 2 条从 TBox 抽出基数限制、函数属性与枚举成员；compute 与 computeFor 逐行一致。java-reviewer 的 MEDIUM：记录构造范围检查、枚举编号改为成员列表比较。
- 偏差：无
- 审查：java-reviewer, code-reviewer
