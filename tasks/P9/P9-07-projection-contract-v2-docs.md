---
id: P9-07
title: 投影契约版本递增到 2（编辑器与实例库同时修改），投影与实例库文档、升级说明
phase: P9
module: root
type: impl
size: S
work_type: api-contract
ecc_extra: []
status: done
depends_on: [P9-06]
---

# P9-07 契约版本 2 与文档

## 目标
编辑器写入、实例库期望的投影契约版本同时改为 2，使新版实例库不会读取缺少约束行的旧投影；投影与实例库的接口文档写明新表、校验语义、与 OWL 开放世界的差异和升级顺序。

## 参考
- ADR-016（状态“提议”）第 4、5、6 条；P6-34 决定第 7 条（破坏性投影变更须同一提交递增两侧常量）
- `backend/wp-app/.../projection/ProjectionContract.java`、`backend/wp-instances/.../rules/ProjectionContract.java`
- `docs/api/projection.md`（「Contract version」「How the instance store uses projection tables」两节）、`docs/api/instances.md`（「Batch write」一节）
- `docker/postgres/grant-projection-reader.sql`

## 产出
- `wp-app` 的 `ProjectionContract.VERSION = 2`，Javadoc 记录“2：V17 约束表（P9）”。
- `wp-instances` 的 `ProjectionContract.EXPECTED_VERSION = 2`，Javadoc 同上。
- 测试 `ProjectionContractAlignmentTest`（`wp-instances`）：读取 `../wp-app/src/main/java/wprebuild/app/projection/ProjectionContract.java` 的源码文本（与现有夹具读取 `wp-app` 迁移文件的方式相同），断言其中 `VERSION` 的值等于 `EXPECTED_VERSION`。
- `docs/api/projection.md`：
  - 「Contract version」：当前值 2；版本历史（1：V9；2：V17 约束表）；说明本次为何按破坏性变更处理（ADR-016 第 4 条）；保存的版本不一致时编辑器改走全量重建。
  - 「How the instance store uses projection tables」：表格加入三张约束表与读取的列；语义部分删除“Required properties, cardinality, and enumeration … not in the projection schema yet”，改为 ADR-016 第 5 条的摘要与第 6 条的差异表。
  - 新增「Upgrading to contract version 2」：部署顺序（编辑器 → 对 `wp.instances.project-id` 调用 `POST /api/admin/projections/{projectId}/rebuild` → 实例库）、重建紧接在实例库部署之前进行；从重建完成到新实例库上线之间旧实例库返回 503，这是**计划内的停写窗口**；新实例库的规则缓存按 `(rev_no, rebuilt_at)` 刷新，同一修订上的重建也会生效；核对只读账号能读新表（`select 1 from projection.class_restrictions limit 1`）。
- `docs/api/instances.md`「Batch write」：
  - 违规码表（已有的 `UNKNOWN_CLASS`、`UNKNOWN_PROPERTY`、`DEPRECATED_CLASS`、`DOMAIN_MISMATCH`、`RANGE_MISMATCH`、`DATATYPE_MISMATCH` 与新增的 `MIN_CARDINALITY`、`MAX_CARDINALITY`、`NOT_IN_ENUMERATION`），各一句含义；
  - `attributesJson` 中数组按多值处理，数组元素必须是标量；值为 `null` 按 0 个值处理，不再报 `DATATYPE_MISMATCH`（行为变化）；数值族数据类型接受 JSON 数字；有枚举的数据类型只报 `NOT_IN_ENUMERATION`；
  - 对象属性约束在批末检查、触及即全检（只检查对象属性；只有链接操作的主体不重新检查已存的 `attributes`）、调用方应在同一批中创建实例与必需链接；单条写入同样经过批末检查；死锁（极少见）按 5xx 返回，调用方可重试；
  - 指向 `projection.md` 的差异说明，不重复整张表。

## 实现要点
- 两个常量必须在本卡同一个提交中修改（ADR-016 第 4 条），这是本卡跨 `wp-app` 与 `wp-instances` 两个模块的原因；除两个常量与 Javadoc 外不改生产代码。
- 测试中引用版本号的地方都用常量（`ProjectionWriterTest`、`InstancesWriteApiTest` 等已经如此）；改常量后全部测试应直接通过。若有测试写死了数字 1，改为引用常量并写进执行记录。
- 开工时运行 `grep -rn "insert into projection.project_state" backend` 找出不写 `contract_version` 的测试插入（已知 `ProjectionStatisticsRefreshTest`、`ProjectionWriterTest`）：列默认值仍为 1，版本改为 2 后这些行会被消费者视为版本不一致而触发全量重建。逐个确认测试意图，需要时显式写入 `ProjectionContract.VERSION`，并写进执行记录。
- 不修改 ADR-013；ADR-016 的状态由人决定，本卡不改。

## ECC 技能
工作项类型：`api-contract` —— API 契约（OpenAPI 快照与契约测试）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-07` 查看。

- 开工前加载的 skill：`contract-first`、`api-design`
- 提交前调用的审查 agent：`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectionContractAlignmentTest,RulesCacheTest,InstanceValidationTest'
```
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectionWriterTest,ProjectionConstraintTablesTest'
```
```bash
./mvnw -q -pl :wp-instances-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='InstancesWriteApiTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 任何校验逻辑（P9-04 ~ P9-06）
- 启动时自动重建（ADR-016 第 4 条：升级时人工调用一次重建接口）
- `docs/api/instances-openapi.json`（违规对象的结构不变，`code` 不是枚举）

## 执行记录
- 日期：2026-12-26
- 分支：feature/p9-07-projection-contract-v2-docs
- 测试：2026-12-26T12:22:57+08:00 通过（5 项）
- 实际改动：Bumped wp-app ProjectionContract.VERSION and wp-instances EXPECTED_VERSION to 2 with matching Javadoc; added ProjectionContractAlignmentTest that parses the editor source VERSION; documented contract 2, constraint-table reads, ADR-016 §5/§6, upgrade order, and instance-store violation codes. Inserts omitting contract_version: ProjectionWriterTest still asserts the V9 column default of 1 (intentional; consumers treat that as mismatch → full rebuild); ProjectionStatisticsRefreshTest only needs rev_no ahead so replaceProject returns false — left unchanged. Renamed replace_and_incremental_write_contract_version_one because it already asserted the constant, not the literal 1. No other tests hardcoded version 1.
- 偏差：无
- 审查：code-reviewer
