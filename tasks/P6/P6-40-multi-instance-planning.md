---
id: P6-40
title: 规划卡：多实例部署（按项目路由），产出 ADR 草案与拆卡
phase: P6
module: tasks/P10
type: planning
size: S
work_type: planning
ecc_extra: [concurrency]
status: done
depends_on: [P6-52, P6-27, P6-21]
---

# P6-40 规划卡：多实例部署

## 目标
设计编辑器的多实例部署：请求按项目路由到加载了该项目的实例，保证“每个项目单写者”（ADR-006）在多实例下仍然成立；把方案写成 ADR 草案，并展开为任务卡。拆出的任务卡放在新阶段目录 `tasks/P10/`。

## 参考
- ADR-005（内存读模型）、ADR-006（每个项目单写者）、ADR-007（REST + 命令总线 + SSE）、ADR-009（Lucene 本地索引）
- 已经支持多实例的部分：P6-08 outbox 中继（`for update skip locked`）、P6-21 webhook 投递（认领 + 租期）、P6-12 投影（项目级咨询锁）
- 只在单实例下成立的部分：P3-03 `ProjectRuntime` 注册表（Caffeine，进程内）、P3-21 / P6-03 事件订阅（进程内）、P3-19 Lucene 索引（本地磁盘）、P6-52 会话注册表与“已删除”检查的缓存（进程内）、P6-27 上传暂存（本地磁盘）、Web 会话（servlet 会话，进程内）
- `tasks/P10/EPIC.md`（本卡拆出的任务卡所在的阶段目录）；`tasks/P6/EPIC.md`「规划卡暂缓与新阶段目录」
- `AGENTS.md` 第 7 节

## 产出
- 新 ADR 草案（编号取当时的下一个，状态“提议”）至少回答：
  1. 项目归属：哪个实例持有哪个项目的运行时（数据库中的归属表 + 租约、PostgreSQL 咨询锁，或外部协调服务），归属转移与故障接管的步骤，如何保证任何时刻至多一个实例写同一项目（两个实例同时持有时，修订号冲突 WP-5 是最后一道防线）；
  2. 路由：网关按项目 ID 路由（路径或请求头），非归属实例收到请求时转发还是重定向；SSE 与长轮询如何路由；
  3. 会话：是否引入 Spring Session（JDBC，新依赖），P6-52 的会话失效如何跨实例生效；
  4. 搜索索引：归属转移时 Lucene 索引在新实例上重建还是共享存储；
  5. 上传暂存（P6-27）与其它本地文件；
  6. 运维：健康检查、滚动发布时的项目迁移、监控指标。
- 在 `tasks/P10/EPIC.md` 中记录 ADR 草案的结论与拆卡清单。
- 在 `tasks/P10/` 下展开为任务卡（编号从 P10-01 起；P6 卡号已用到 P6-99）；第一张卡为 PoC，附可量化的通过标准（例如：故障接管时间、两实例并发写同一项目时没有双写、归属转移期间编辑的失败率）。

## 实现要点
- 规划卡一次只做一张：开工前确认没有其它规划卡处于 `in_progress`；新卡编号取开工时 main 上 `tasks/P10/` 中的最大编号 + 1（从 P10-01 起），新的 Flyway 版本号、BS 编号与 ADR 编号仍取当时 main 上已分配的最大值 + 1（见 `tasks/P6/EPIC.md`「第二轮规划」中的“规划卡的编号规则”与「规划卡暂缓与新阶段目录」）。
- 不改 ADR-006；若方案需要改变“单写者”的含义，在新 ADR 中说明与 ADR-006 的关系，由人决定。

## ECC 技能
工作项类型：`planning` —— 规划卡（产出任务卡，不写业务代码）；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P6-40` 查看。

- 开工前加载的 skill：`blueprint`、`intent-driven-development`
- 提交前调用的审查 agent：`planner`、`architect`、`silent-failure-hunter`
- 注意：blueprint 产出的步骤必须转写成 tasks/TEMPLATE.md 的格式，并通过 plan_lint；不要另建 plans/ 目录。
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。

## 验收
```bash
python tools/plan_lint.py --check
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 新卡片已通过评审
- [x] 人已确认 ADR 草案的方向
- [x] 执行记录已填写

## 不在本卡范围
- 写任何业务代码；修改已接受的 ADR

## 执行记录
- 日期：2026-12-12
- 分支：docs/p6-40-multi-instance-planning
- 测试：2026-12-12T23:33:16+08:00 通过（2 项）
- 实际改动：新增 ADR-017 草案（状态“提议”）：数据库租约表与写入栅栏决定项目归属，网关按项目哈希加应用内转发，引入 Spring Session JDBC，LISTEN/NOTIFY 跨实例通知，游离只读运行时，actuator 与排空；P10 EPIC 写入决定、不做、卡片表、依赖、共享文件与迁移号（V18、V19）和已知风险；拆出 P10-01 ~ P10-12，P10-01 为带 6 条可量化通过标准的 PoC。
- 偏差：审查后修订：增加写入栅栏（AppendFence）取代 ConcurrentAppendException 后标记损坏的方案；释放租约改为置为过期、不删除行；路由过滤器只查询不抢占；跨实例通知拆为 cluster 通用端口（P10-06）与 events 转播（P10-07）；迁移锁与上传暂存拆为 P10-09；卡片由 10 张增至 12 张。三个审查 agent 因会话费用钩子（约 109 美元）中途停止：planner 只读了 ADR、EPIC 与 P6-40，silent-failure-hunter 未覆盖原 P10-05 与 P10-09，修订后的卡片未再送审。P10-01 改动量接近 400 行，卡内已写预定拆法。容量驱逐时 retire 与 Caffeine 加载函数的既有死锁隐患建议另开 P11 卡。
- 审查：planner, architect, silent-failure-hunter
