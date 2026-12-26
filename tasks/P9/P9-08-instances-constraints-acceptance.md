---
id: P9-08
title: 实例库约束的接口验收：REST 批量写入的 422 违规码、并发 unlink 与契约版本不一致
phase: P9
module: wp-instances-app
type: impl
size: S
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P9-07]
---

# P9-08 实例库约束的接口验收

## 目标
通过实例库的 REST 接口（`POST /api/projects/{projectId}/instances/batch`）证明 ADR-016 的校验从投影一路生效：违规返回 422 与新的违规码、整批不写入；并发的两个请求不能合起来违反对象属性下限；投影契约版本为 1 时返回 503。

## 参考
- ADR-016（状态“提议”）第 4、5 条
- 现有测试：`InstancesWriteApiTest`（投影夹具、API Key、请求写法、503 的断言）、`InstancesIdempotencyTest`
- `docs/api/instances.md`「Batch write」（P9-07 更新后）

## 产出
- 测试 `InstancesConstraintsApiTest`（写法照 `InstancesWriteApiTest`；投影夹具按 V5、V9、V17 建表，`contract_version = ProjectionContract.EXPECTED_VERSION`，再插入下列约束行）：
  - 本体片段：`Pallet ⊑ storedAt some Bin`、`Pallet ⊑ lotNo exactly 1`（数据属性）、`status` 值域为枚举类 `InventoryStatus = {QUARANTINE, RELEASED, REJECTED}`、`temperatureZone` 值域为 `DataOneOf("COLD_2_8", "AMBIENT")`；
  - 同一批创建托盘、货位与 `storedAt` 链接、`lotNo` 一个值 → 200；
  - 缺 `lotNo` → 422，`violations` 含 `MIN_CARDINALITY`；`lotNo` 为两个元素的数组 → `MAX_CARDINALITY`；不带 `storedAt` 链接 → `MIN_CARDINALITY`；以上每种情况之后读取接口确认没有写入；
  - `status` 链接到 `RELEASED` → 200；链接到不在枚举中的 IRI → 422 `NOT_IN_ENUMERATION`；`upsert` 一个类为 `InventoryStatus` 的新实例 → 422 `NOT_IN_ENUMERATION`；
  - `temperatureZone` 为 `"FROZEN"` → 422 `NOT_IN_ENUMERATION`；
  - 并发：托盘有两条 `storedAt` 链接，两个 HTTP 请求同时各 `unlink` 一条 → 一个 200、一个 422 `MIN_CARDINALITY`，之后读取托盘仍有一条链接；
  - 把投影的 `contract_version` 改为 1 → 503；改回后 200。

## 实现要点
- 本卡只写测试；测试暴露的缺陷若在 `wp-instances` 中，按 AGENTS.md 第 6 节写入「阻塞」并说明，由人决定是否开修复卡，不在本卡修改 `wp-instances` 的生产代码。
- 并发用例：两个请求用 `CountDownLatch` 同时发出，重复 10 次，每次都恰好一个成功；不依赖调度时序断言“确实交错”，只断言结果（两个请求串行执行时结论相同）。
- 夹具中的约束行手工插入（实例库测试不依赖 `wp-app`），列名与取值以 `docs/api/projection.md` 为准。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P9-08` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-instances-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='InstancesConstraintsApiTest,InstancesWriteApiTest,InstancesIdempotencyTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 修改 `wp-instances` 或 `wp-app` 的生产代码
- 编辑器与实例库两个进程的端到端联调（投影由编辑器真实生成）
- 网络写入基准（P6-62）的重跑

## 执行记录
- 日期：2026-12-26
- 分支：feature/p9-08-instances-constraints-acceptance
- 测试：2026-12-26T20:21:26+08:00 通过（3 项）
- 实际改动：Added InstancesConstraintsApiTest: REST 422 codes (MIN/MAX_CARDINALITY, NOT_IN_ENUMERATION), concurrent storedAt unlink (one 200 and one 422 MIN_CARDINALITY, one link left), and contract_version 1 → 503 then restore → 200. No production code changes.
- 偏差：无
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
