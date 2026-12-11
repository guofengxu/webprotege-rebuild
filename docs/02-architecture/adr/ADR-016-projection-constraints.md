# ADR-016 投影约束：必填、基数与枚举取值进入投影表，实例库按封闭世界校验

- 状态：提议
- 日期：2026-12-11
- 来源：规划卡 P6-63（`tasks/P6/P6-63-projection-constraints-planning.md`）；拆出的任务卡见 `tasks/P9/EPIC.md`
- 人已决定（2026-12-11）：首期同时做数据属性与对象属性的必填和基数；数据枚举与对象枚举都支持；投影契约版本从 1 递增到 2。

## 背景

- ADR-013 第 4 节规定：实例库由 TBox 生成校验规则（定义域和值域、必填属性、基数、枚举取值），写入时校验。该 ADR 已接受，本 ADR 不修改它，只给出“必填、基数、枚举”三项的具体做法。
- P6-34 决定第 3、4 条：实例库首期只校验类与属性存在、定义域、值域；必填、基数、枚举首期不做，由 P6-63 出 ADR 草案。实例库服务化（P6-55 ~ P6-62、P6-64）已全部完成。
- 现状：
  - 编辑器的投影表（`V5__projection_schema.sql`、`V9__projection_contract_version.sql`，说明见 `docs/api/projection.md`）只有实体、标签、层级边、属性的定义域与值域（命名类或命名数据类型）。`ProjectionRows.computeFor(runtime, subjects)` 只计算“主体”集合涉及的行；增量更新按 `AffectedSubjects`（变更公理的签名加注解主体）删除再插入。主体不变时，全量重建与增量更新的结果相同。
  - 实例库 `wp-instances` 的 `ProjectionRuleSource` 通过只读账号读取投影表，`CachedRuleSource` 在 `project_state.rev_no` 前进时刷新规则，`contract_version` 与 `ProjectionContract.EXPECTED_VERSION` 不一致时拒绝加载（HTTP 503）。
  - 实例库的写入：`upsert` 整体替换实例的当前版本（`attributes` 是数据属性值的 JSON 对象）；`link` / `unlink` 打开或关闭一条链接；`retire` 关闭实例以及所有提到它的链接（两个方向）。一批操作在一个 JDBC 事务（读已提交）中执行，先逐条做纯内存校验，有任何违规就整批拒绝（422）。链接操作的 `subjectClassIri`、`objectClassIri` 由调用方提供。
  - 数据属性值目前按“一个 JSON 值”处理：数组在声明了数据类型值域时一律判为 `DATATYPE_MISMATCH`。

需要回答：约束从哪些公理抽出、投影表是什么形状、`contract_version` 怎么变、实例库按什么语义校验，以及这些语义和 OWL 开放世界有什么不同。

## 决策

### 1. 结论：做

首期范围：

| 约束 | 数据属性 | 对象属性 |
|---|---|---|
| 必填（最小基数） | 做：只看本次 `upsert` 的 `attributes`，纯内存检查 | 做：批末在写入事务内按主体计数（第 5 条） |
| 最大基数（含函数属性） | 做：同上 | 做：同上 |
| 枚举取值 | 做：`DataOneOf` 值域、`DatatypeDefinition` 定义的枚举数据类型 | 做：枚举类（`ObjectOneOf`），链接对象必须是列出的个体 |

### 2. 约束来源的公理形态

只认下列形态；其它形态在投影中**忽略**（整条公理跳过，不报错），由 `docs/api/projection.md` 列出。

**类上的基数限制**：`SubClassOf(C, R)`，`C` 是命名类且不是 `owl:Thing`（`owl:Thing` 不在 `hierarchy_edges` 中，任何实例的祖先闭包都到不了它，这样的公理跳过），`R` 直接是下面的限制之一（不展开交集、并集，不看 `EquivalentClasses` 中的定义）：

| 限制 `R` | 抽出 |
|---|---|
| `ObjectSomeValuesFrom(p, F)`、`DataSomeValuesFrom(p, F)` | `min = 1` |
| `ObjectMinCardinality(n, p[, F])`、`DataMinCardinality(n, p[, F])` | `min = n`（`n = 0` 时跳过） |
| `ObjectMaxCardinality(n, p[, F])`、`DataMaxCardinality(n, p[, F])` | `max = n` |
| `ObjectExactCardinality(n, p[, F])`、`DataExactCardinality(n, p[, F])` | `min = n`、`max = n`（`n = 0` 时只有 `max = 0`） |

- `p` 必须是命名属性（`ObjectInverseOf` 跳过）。
- 填充 `F`：省略、`owl:Thing`、`rdfs:Literal` → 不限定（`filler_iri` 为空）；命名类（对象属性）或命名数据类型（数据属性）→ 限定（记入 `filler_iri`）；其它匿名表达式 → 整条跳过。
- 旧版 WebProtégé 的类 Frame 把“关系”写成 `p some X`。按上表，它在实例库中表示“至少一个 `X` 类的 `p` 值”。

**函数属性**：`FunctionalObjectProperty(p)`、`FunctionalDataProperty(p)` → 对任何主体 `max = 1`。

**枚举**：

| 公理 | 所有者 | 成员 |
|---|---|---|
| `DataPropertyRange(p, DataOneOf(l1 … ln))` | 数据属性 `p` | 字面量 |
| `DatatypeDefinition(D, DataOneOf(l1 … ln))` | 数据类型 `D`（`p` 的值域声明为 `D` 时生效） | 字面量 |
| `EquivalentClasses(C, ObjectOneOf(i1 … in))`（恰好两个操作数）、`SubClassOf(C, ObjectOneOf(i1 … in))` | 类 `C` | 命名个体（含匿名个体的公理整条跳过） |

同一所有者有多条枚举公理时取**交集**（与定义域多行取交集一致）。不同所有者的枚举同时适用时也取交集：例如 `p` 自己的 `DataOneOf` 值域与 `p` 的值域数据类型 `D` 的枚举，一个值必须同时是两者的成员。

`ObjectOneOf` 中删掉一个成员会使整条公理被移除再以新成员重新加入；如果编辑过程中某一修订里该类暂时没有枚举公理，这一修订期间它就是开放的类。`projection.md` 说明这一点。

### 3. 投影表形状（编辑器 Flyway `V17__projection_constraints.sql`）

三张新表，全部在 `projection` schema 中，已有表不变：

```sql
create table projection.class_restrictions (
    project_id    uuid not null,
    class_iri     text not null,
    property_iri  text not null,
    property_kind text not null check (property_kind in ('OBJECT_PROPERTY', 'DATA_PROPERTY')),
    min_count     integer check (min_count >= 1),
    max_count     integer check (max_count >= 0),
    filler_iri    text,
    check (min_count is not null or max_count is not null)
);
create index class_restrictions_class on projection.class_restrictions (project_id, class_iri);

create table projection.functional_properties (
    project_id    uuid not null,
    property_iri  text not null,
    property_kind text not null check (property_kind in ('OBJECT_PROPERTY', 'DATA_PROPERTY')),
    primary key (project_id, property_iri, property_kind)
);

create table projection.enumeration_members (
    project_id     uuid not null,
    owner_iri      text not null,
    owner_kind     text not null check (owner_kind in ('CLASS', 'DATA_PROPERTY', 'DATATYPE')),
    enumeration_no integer not null check (enumeration_no >= 1),
    member_kind    text not null check (member_kind in ('INDIVIDUAL', 'LITERAL')),
    member         text not null,
    datatype_iri   text
);
create index enumeration_members_owner on projection.enumeration_members (project_id, owner_iri);
```

- `class_restrictions` 每条公理一行（完全相同的行去重），不在编辑器中合并：`exactly n` 是一行 `min = max = n`。
- `enumeration_members`：`enumeration_no` 是同一所有者（`owner_iri` 与 `owner_kind` 一起）的第几条枚举公理（按成员排序后的稳定序号，从 1 起），用来在实例库中求交集；`member` 是个体 IRI 或字面量的词法形式；`datatype_iri` 只对字面量填写（语言标签被忽略）。
- **增量更新的主体**：`class_restrictions` 按 `class_iri`，`functional_properties` 按 `property_iri`，`enumeration_members` 按 `owner_iri` 删除再插入。第 2 条中每种公理的签名都包含对应的主体（`C`、`p`、`D`），所以 `AffectedSubjects` 不用修改，“全量重建与增量更新结果相同”仍成立。
- 只读账号：`docker/postgres/grant-projection-reader.sql` 的默认权限覆盖由同一属主新建的表，新表不需要另外授权；升级说明中提醒核对。

### 4. `contract_version`：从 1 递增到 2

- 新表是增量的，但对读者来说意义变了：新版实例库读到旧投影时，“没有约束行”会被当成“没有约束”而悄悄放行。所以按破坏性变更处理，编辑器的 `ProjectionContract.VERSION` 与实例库的 `ProjectionContract.EXPECTED_VERSION` 在**同一张卡**中一起改为 2（P6-34 决定第 7 条）。
- 编辑器增加一条规则：投影中保存的 `contract_version` 与当前 `VERSION` 不一致时，下一次处理该项目的修订改走**全量重建**，不做增量更新。否则增量更新会把版本号改成 2，而没有被修改过的主体仍缺少约束行。
- 编辑器的 `processProject` 由读 `rev_no` 改为读 `project_state`（含 `contract_version`），版本判断放在已有的“`stored.isEmpty()` → 全量重建”分支中。
- 升级顺序：先部署编辑器（V17 + `VERSION = 2`）；紧接着在实例库部署之前，对实例库配置的唯一项目（`wp.instances.project-id`）调用一次管理端重建接口；再部署实例库（`EXPECTED_VERSION = 2`）。从重建完成（编辑器写入 `contract_version = 2`）到新实例库上线之间，旧实例库按版本不一致返回 503：这是**计划内的停写窗口**，升级说明中写明，应尽量缩短。不会按旧规则误放行。
- 实例库的 `CachedRuleSource` 按 `(rev_no, rebuilt_at)` 判断是否刷新：同一修订上的重建（升级时就是这种情况）也会让实例库重新加载规则。

### 5. 实例库的校验语义（封闭世界的写入门禁）

**适用的约束**：类 `K` 的实例适用 `ancestorClosure(K)`（`K` 本身加上沿 `hierarchy_edges` 向上的全部命名祖先）中每个类的 `class_restrictions` 行，以及全部函数属性。每一行单独检查，不合并；互相矛盾的行（`min > max`）会同时报出。

**值的个数**：

- 数据属性：`attributes` 中没有该属性或值为 `null` → 0 个；标量（字符串、数字、布尔）→ 1 个；数组 → 元素个数。数组元素必须是标量，否则（`null`、对象、嵌套数组）一律为 `DATATYPE_MISMATCH`。数据类型值域与枚举都按元素逐个检查（取代“数组一律不匹配”的现状）。`null` 不再因声明了数据类型值域而报 `DATATYPE_MISMATCH`，只按 0 个值处理（行为变化，`instances.md` 说明）。
- 对象属性：批次执行后，该主体当前打开的 `(subject_iri = S, property_iri = p)` 链接条数。

为此 `AttributesJson` 在保留值的种类之外，还保留标量的词法值与数组的元素。

**限定填充**：数据属性只计与填充数据类型匹配的值（匹配规则与值域检查相同）。对象属性只计这样的对象：对象 IRI 是 `descendantClosure(X)`（`X` 本身加全部命名后代）中某个枚举类的成员；或者对象在实例库中有当前版本，且它的类在 `descendantClosure(X)` 中。实例库中不存在、也不是枚举成员的对象不计入限定计数（计入不限定计数）。

**数据类型匹配与枚举**（值域检查与限定计数共用）：

- 现有的 `matchesDatatype` 增加数值族：`xsd:int`、`xsd:long`、`xsd:short`、`xsd:byte`、`xsd:nonNegativeInteger`、`xsd:positiveInteger`、`xsd:nonPositiveInteger`、`xsd:negativeInteger`、`xsd:unsignedInt`、`xsd:unsignedLong` 接受 JSON 整数；`xsd:double`、`xsd:float` 接受 JSON 数字。不做范围检查（刻面不在首期范围内）。
- 值域数据类型 `D` 在 `enumeration_members` 中有 `DATATYPE` 行时，`D` 的种类检查由枚举检查**取代**：值是 `D` 的枚举成员即通过，不是则报 `NOT_IN_ENUMERATION`，不再报 `DATATYPE_MISMATCH`。
- 其它未知数据类型仍按现状只接受字符串。

**检查时机**：

- 数据属性的必填、基数、枚举：每次 `upsert` 都按整条记录检查（`upsert` 是整体替换），与现有检查一样在写入之前完成。
- 链接的枚举：`link` 操作的对象 IRI 必须是 `ancestorClosure(objectClassIri)` 中每个枚举类的成员（因此值域为枚举类时，只能链接到列出的个体）。
- 枚举类是封闭的：`upsert` 类 `K` 的实例时，实例 IRI 必须是 `ancestorClosure(K)` 中每个枚举类的成员；不能在实例库中给枚举类新建成员。
- 对象属性的必填、基数与函数属性：**批末检查**。在同一个事务中先执行全部写入，再检查“触及的主体”，有违规就抛出并回滚整批。触及的主体：
  - 本批 `upsert` 的实例；
  - `link` / `unlink` 的主体；
  - 本批 `retire` 时被关闭的入向链接的主体；
  - 本体中存在限定的对象属性限制（`filler_iri` 非空）时，还包括本批 `upsert` 的实例的**入向链接的主体**：对象的类改变或对象首次写入，会改变这些主体的限定计数。
  - 被 `retire` 的实例本身不检查。
- **主体的类**：主体在实例库中有当前版本时用它的类（以实例记录为准）；没有时，用本批中该主体最后一条 `link` 操作的 `subjectClassIri`；两者都没有（例如只因入向链接被关闭而触及、且没有记录的主体）时，只检查函数属性。函数属性与类无关，对所有触及的主体都检查。
- **触及即全检**：触及的主体按它的类检查全部适用的**对象属性**约束，不只检查本次操作涉及的属性。数据属性约束只在 `upsert` 时按写入的 `attributes` 检查，只因链接而触及的主体不重新检查已存的 `attributes`。本体新增约束后，已有实例不回溯检查（P6-34 决定第 3 条），但下一次写入触及它时必须同时满足新的对象属性约束。调用方应在同一批中创建实例和它的必需链接。
- **单条写入**：`ValidatingInstanceWriter` 的单条 `upsert` / `link` 等方法改为构造一条操作的批次，走 `applyBatch`，因此同样执行批末检查。`InstanceStore` 自己的单条方法是不校验的底层接口（现状如此），不执行任何约束检查，文档注明。

**并发**：批末检查前，对触及的主体取事务级咨询锁 `pg_advisory_xact_lock(k)`，`k = hashtextextended(subject_iri, 0)`。在一条语句中计算 `k`、去重，并**按 `k` 升序**依次加锁（按 IRI 排序在哈希冲突时仍可能交叉加锁，导致死锁）。事务使用读已提交：后取得锁的事务，其计数语句能看到先持锁事务已提交的修改，所以两个并发批次各删一条链接、使计数低于下限时，后者被拒绝。哈希冲突只会多串行化，不影响正确性。万一仍发生死锁（`40P01`），实例库不自动重试，该批按服务器错误返回，调用方可以重试。

**开销**：本体中没有适用的对象属性基数约束与对象函数属性时，不加锁、不查询。有约束时，一批固定为三条语句（加锁、主体当前类、链接与对象类）；存在限定的对象属性限制时再加一条（查找 `upsert` 实例的入向链接主体），与批量大小无关。P6-62 的网络写入门禁保持不变；用带约束的本体重跑该基准不在 P9 范围内，需要时另开卡。

**新的违规码**：`MIN_CARDINALITY`、`MAX_CARDINALITY`、`NOT_IN_ENUMERATION`。响应结构不变（422，`{ "violations": [ … ] }`）。

**字面量比较**：JSON 字符串与字符串类数据类型（`xsd:string`、`rdf:PlainLiteral`、`rdf:langString` 及值域判断中按字符串处理的类型）的词法形式逐字比较；JSON 数字与数值类数据类型（`xsd:integer`、`xsd:decimal`、`xsd:int`、`xsd:long`、`xsd:double`、`xsd:float` 等）的字面量按数值比较；JSON 布尔与 `xsd:boolean`（`true` / `1`、`false` / `0`）比较。种类不同视为不相等。

### 6. 与 OWL 开放世界的差异

实例库是写入门禁，不是推理机。本 ADR 采用**封闭世界与唯一名称假设**，与 OWL 语义有以下差异，`docs/api/projection.md` 与 `docs/api/instances.md` 照此说明：

| OWL（开放世界、无唯一名称假设） | 实例库 |
|---|---|
| `C ⊑ p some X` 而实例没有 `p` 值：不矛盾，只是值未知 | 违规 `MIN_CARDINALITY` |
| `p max 1` 而有两个不同 IRI 的值：推出两者相同（`sameAs`），除非声明了不同 | 违规 `MAX_CARDINALITY`（不同 IRI 就是不同对象） |
| 枚举类 `{a, b}` 的成员 `c`：推出 `c` 与 `a` 或 `b` 相同 | 违规 `NOT_IN_ENUMERATION` |
| 定义域、值域用于推出类型 | 作为约束检查（P6-33 起已是如此） |
| 子属性的值计入父属性的限制；逆属性、属性链参与推理 | 不考虑属性层级、逆属性与属性链：只数 `p` 本身的值 |
| 限制可以通过 `EquivalentClasses`、交集等任意类表达式继承 | 只沿投影中的命名类层级继承，只认第 2 条列出的公理形态 |

### 7. 不做

数据类型刻面（`DatatypeRestriction`，例如 `minInclusive`）；`only`（全称）与 `value`（`hasValue`）限制；交集、并集与 `EquivalentClasses` 中的限制；逆属性与属性链；入向基数（“一个货位最多放一个托盘”需要以逆属性表达，首期不支持）；`HasKey`；对已有实例的批量重新校验或漂移报告；推理。

## 理由

- 约束随本体一起编辑和版本化，实例库只读派生的投影表，符合 ADR-013“投影只读、可重建”的定位；不让实例库依赖 OWL API。
- 只认少数公理形态，使抽出规则简单、可测、增量安全；其它形态整条跳过，比“部分理解”更容易解释。
- 对象属性基数需要在库中计数，放在写入事务的末尾，用按主体的咨询锁保证并发下的正确性，同时不改变表结构与写入接口。
- 递增契约版本，让“编辑器与实例库的版本不一致”变成可见的 503，而不是悄悄放行。

## 后果

- 编辑器：新增 V17 迁移与三张投影表；`ProjectionRows` 增加约束行的抽出；`ProjectionWriter` 在全量与增量两条路径上写入新表（`PROJECTION_DATA_TABLES`、`deleteProjectRows`、`deleteSubjectRows` 都要加入新表，统计刷新随之覆盖新表）；`ProjectionOutboxConsumer.processProject` 读取 `contract_version`，版本不一致时改走全量重建。
- 实例库：`ProjectionRuleSource` / `ValidationRules` 读取约束；`CachedRuleSource` 按 `(rev_no, rebuilt_at)` 刷新；`InstanceValidator` 增加数据属性的基数与枚举、链接与实例的枚举检查，`matchesDatatype` 增加数值族；`AttributesJson` 保留标量值与数组元素；`InstanceStore.applyBatch` 增加批末检查的挂钩与触及主体的收集；`ValidatingInstanceWriter` 的单条方法改走 `applyBatch`。
- 升级需要按第 4 条的顺序部署，并对实例库的项目执行一次投影重建；重建到新实例库上线之间有计划内的 503 停写窗口。
- 已有实例在本体变严后可能不满足新约束；下一次写入触及它们时会被拒绝，需要调用方在同一批中补齐。
