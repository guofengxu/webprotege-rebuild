---
id: P6-63
title: 规划卡：扩展投影表以支持必填、基数、枚举取值（ADR 草案与拆卡）
phase: P6
module: tasks/P9
type: planning
size: S
work_type: planning
ecc_extra: []
status: done
depends_on: [P6-33]
---

# P6-63 规划卡：投影约束扩展

## 目标
针对 P6-33 / P6-34 列出的缺口（必填属性、基数、枚举取值），决定是否扩展投影表、如何从 TBox 抽出这些约束，并展开为可执行的任务卡；需要时产出状态为「提议」的 ADR 草案（**不**修改已接受的 ADR-013）。拆出的任务卡放在新阶段目录 `tasks/P9/`。

## 参考
- P6-34 / EPIC 决定第 4 条；P6-33「不在本卡范围」与 `docs/api/projection.md` 实例库小节
- ADR-013 第 4 节原文（校验含必填、基数、枚举）
- P6-09 ~ P6-13 投影表与 outbox 增量更新路径
- `tasks/P9/EPIC.md`（本卡拆出的任务卡所在的阶段目录）；`tasks/P6/EPIC.md`「规划卡暂缓与新阶段目录」
- `AGENTS.md` 第 7 节；规划卡编号规则（EPIC）

## 产出
- 在 `tasks/P9/EPIC.md` 记录本卡结论（做 / 延后 / 不做的范围）。
- 若结论为“做”：新增 ADR 草案文件（编号取当时下一个，状态「提议」），至少回答：约束来源公理形态、投影表形状、对 `contract_version` 的影响、实例库校验语义（封闭世界）、与 OWL 开放世界的差异说明。
- 在 `tasks/P9/` 下展开任务卡（编号从 P9-01 起；P6 卡号已用到 P6-99）：编辑器投影抽出与写入、实例库校验、文档与契约版本递增；涉及新依赖的第一张为 PoC。
- 每张新卡单模块、一天内可完成、有可执行验收命令。

## 实现要点
- 规划卡一次只做一张：开工前确认没有其它规划卡 `in_progress`；新卡编号取开工时 main 上 `tasks/P9/` 中的最大编号 + 1（从 P9-01 起），新的 Flyway 版本号、BS 编号与 ADR 编号仍取当时 main 上已分配的最大值 + 1（见 `tasks/P6/EPIC.md`「规划卡暂缓与新阶段目录」）。
- 不得修改已接受的 ADR；异议写入阻塞小节。
- 首期实例库服务化（P6-55 ~ P6-62、P6-64）**不**依赖本卡完成。

## ECC 技能
工作项类型：`planning` —— 规划卡（产出任务卡，不写业务代码）。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P6-63` 查看。

- 开工前加载的 skill：`blueprint`、`intent-driven-development`
- 提交前调用的审查 agent：`planner`、`architect`
- 注意：blueprint 产出的步骤必须转写成 tasks/TEMPLATE.md 的格式，并通过 plan_lint；不要另建 plans/ 目录。

## 验收
```bash
python tools/plan_lint.py --check
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 新卡片已通过评审
- [x] 人已确认是否扩展投影表及 ADR 方向
- [x] 执行记录已填写

## 不在本卡范围
- 写任何业务代码；修改 ADR-013

## 执行记录
- 日期：2026-12-11
- 分支：docs/p6-63-projection-constraints-planning
- 测试：2026-12-11T17:44:35+08:00 通过（2 项）
- 实际改动：新增 ADR-016 草案（提议）：必填、基数、枚举进入投影表 V17 三张表，契约版本 1→2，实例库按封闭世界校验（数据属性写入前检查，对象属性批末按哈希键加锁计数）；拆出 P9-01 ~ P9-08 八张卡并在 P9 EPIC 写入规划结果与共享文件约定；按 planner、architect 审查修订（数值族与枚举数据类型、无实例记录的链接主体、对象改类时的入向主体、锁按哈希键排序、单条写入走批次、P9-05 拆为挂钩与计数两卡）。
- 偏差：审查后将原 P9-05 拆为 P9-05（批末挂钩与触及主体）与 P9-06（对象属性基数检查），原 P9-06/P9-07 顺延为 P9-07/P9-08；带约束本体的网络写入基准重跑不在 P9 范围。
- 审查：planner, architect
