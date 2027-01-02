---
id: P13-00
title: 规划卡：实例数据存储二期（多项目隔离、编辑器访问、读接口与界面），产出 ADR 草案与拆卡
phase: P13
module: tasks/P13
type: planning
size: S
work_type: planning
ecc_extra: [concurrency, security]
status: todo
depends_on: [P12-00, P9-08]
---

# P13-00 规划卡：实例数据存储二期

## 目标
把实例库二期的方案写成 ADR 草案（多项目隔离、编辑器访问方式、历史版本保留策略），并在 `tasks/P13/` 下展开为可以直接开工的任务卡。

## 参考
- `tasks/P13/EPIC.md`：现状与缺口、已确认的方向（决定 1 ~ 6）、候选卡片、编号规则
- ADR-013（数据放置，第 4、5 节）、ADR-016（投影约束与实例库校验）、ADR-017（多实例：按项目转发）、ADR-010（认证）
- `tasks/P6/EPIC.md`「实例库服务化（P6-34）」与「P6-36」的结论与触发条件；`tasks/P9/EPIC.md`（约束校验，`ObjectCardinalityCheck` 的咨询锁）
- `docs/api/instances.md`、`docs/api/instances-openapi.json`、`docs/api/projection.md`、`docs/ops/instances.md`
- `docs/perf/instances-poc-2026-11-21.md`（Q1 ~ Q5、W1 的基线）、`docs/perf/instances-network-write-2026-12-04.md`
- `tasks/P12/EPIC.md`「规划结果」中 `shared/graph` 组件的接口（实例关系图复用）
- `AGENTS.md` 第 7 节

## 产出
- 新 ADR 草案 **ADR-018**（编号以开工时 main 为准，状态“提议”，**不修改 ADR-013**），至少回答：
  1. 多项目隔离：`instances` / `links` 的 `project_id` 列，主键与唯一索引，遍历索引，`ObjectCardinalityCheck` 咨询锁的键，按项目的规则缓存，单租户数据的回填与 `wp.instances.project-id` 的兼容期；
  2. Key 与权限：Key 绑定项目，READ / WRITE 范围，管理接口，撤销；
  3. 编辑器访问：wp-app 代理模块的边界（Modulith 依赖矩阵）、服务 Key 的存放、编辑器项目角色与实例库范围的对应、超时与 503 降级、多实例下的无状态要求、readiness 不包含实例库；
  4. 读接口：按类列出（是否包含子类，子类闭包从投影规则取得）、分页方式、版本区间、出入链接、版本历史、追溯结果的上限与分页；
  5. 本体漂移报告：检查范围、触发方式、报告的存放与读取；
  6. 历史版本保留策略（只定策略，不实现）；
  7. 链接属性：记录人的决定（EPIC 决定 5）。
- `tasks/P13/EPIC.md` 增加「规划结果」：ADR 草案的结论、卡片表、依赖、共享文件（含与 P12 共享的文件）、迁移号（实例库 `db/instances` V2、`db/instances-app` V3，以及编辑器是否需要新的 Flyway 版本）。
- 在 `tasks/P13/` 下展开任务卡（从 P13-01 起），**第一张为多项目 PoC**，附可量化的通过标准：
  - 在 P6-32 的规模下（两个项目各一份语料），Q1 ~ Q5 与 W1 的 p95 相对 `docs/perf/instances-poc-2026-11-21.md` 的退化不超过 10%；
  - 两个项目之间的读、写与追溯互不可见；
  - 单租户数据的回填耗时。
- 最后一张为端到端验收卡。

## 实现要点
- 规划卡一次只做一张：依赖 P12-00，开工前确认没有其它规划卡处于 `in_progress`。
- 编号：卡号取开工时 main 上本目录最大编号 + 1；ADR、BS、编辑器 Flyway 编号取当时 main 上已分配（含已规划未实现）的最大值 + 1；实例库的两套 Flyway 各自编号。
- ADR 草案由人确认后才能改为“已接受”；不修改 ADR-013、ADR-016、ADR-017。若方案需要改变 ADR-013 第 4 节的模型，在新 ADR 中说明与它的关系，由人决定。
- 代理首期只读；写入仍只走实例库自己的 API Key，防止经编辑器越权写入。
- 多项目改造涉及主键与咨询锁键的修改，审查时对照 P9-06 的批末加锁计数与 P6-64 的幂等键语义。

## ECC 技能
工作项类型：`planning` —— 规划卡（产出任务卡，不写业务代码）；附加：`concurrency`、`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P13-00` 查看。

- 开工前加载的 skill：`blueprint`、`intent-driven-development`、`security-review`
- 提交前调用的审查 agent：`planner`、`architect`、`silent-failure-hunter`、`security-reviewer`
- 注意：blueprint 产出的步骤必须转写成 tasks/TEMPLATE.md 的格式，并通过 plan_lint；不要另建 plans/ 目录。
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。

## 验收
```bash
python tools/plan_lint.py --check
```

## 完成判据
- [ ] 产出清单中的每一项都已存在
- [ ] 验收命令全部通过
- [ ] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [ ] 新卡片已通过评审
- [ ] 人已确认 ADR 草案的方向
- [ ] 执行记录已填写

## 不在本卡范围
- 写任何业务代码；修改已接受的 ADR
- 实例库的变更流（outbox / Kafka）；Apache AGE、图数据库、RDF、SPARQL；时序平台对接；历史归档的实现；移动端
