---
id: P12-00
title: 规划卡：Entity Graph（实体关系图）逆向分析、渲染方案实验与拆卡
phase: P12
module: tasks/P12
type: planning
size: S
work_type: planning
ecc_extra: [rea]
status: todo
depends_on: [P10-12]
---

# P12-00 规划卡：Entity Graph

## 目标
把旧系统的 Entity Graph 固定为可测试的行为规格（BS-30、BS-31），用一次实验定下前端渲染依赖与 `shared/graph` 组件的接口，并在 `tasks/P12/` 下展开为可以直接开工的任务卡。

## 参考
- `tasks/P12/EPIC.md`：来源、已确认的方向（决定 1 ~ 5）、候选卡片、编号规则、与 P13 共享的文件
- 旧工程（只读）：`webprotege-server-core/.../server/viz/`、`webprotege-shared/.../shared/viz/`、`webprotege-client/.../client/viz/`、`webprotege-client/.../client/graphlib/`、`webprotege-server/src/main/webapp/WebProtege.jsp`、`WebProtege.css` 的 `.wp-graph` 部分；测试 `EntityGraphBuilder_TestCase`、`EntityGraphFilter_TestCase`、`EntityGraphSettingsRepositoryImpl_IT`
- ADR-005（内存读模型）、ADR-007（REST + 命令总线 + SSE）、ADR-017（多实例：按项目转发）
- 新系统：`wp-kernel` 的 `ProjectOntologies` 与层级视图（P1-17、P1-18）、显示名称（P1-19）；`frontend/wp-web/src/features/workspace/registry.ts` 的 `detailTabs`；表单选择器的简化条件求值（`tasks/P6/EPIC.md` 表单第 2 条决定）
- `AGENTS.md` 第 7 节

## 产出
- `docs/01-rea/behavior-specs.md` 新增：
  - **BS-30 构图规则**：每条规则注明旧工程文件与行号，以及可以移植的旧测试断言；写明与旧系统有意不同的两处（EPIC 决定 1）；
  - **BS-31 过滤与设置**：边条件类型、生效规则、设置的取得顺序、权限；写明首期的条件求值子集与“不支持的节点一律不命中”（EPIC 决定 3）。
- 渲染方案实验（临时目录，代码不提交）：在同一份合成图（500 条边与 1000 条边各一份）上比较 `@dagrejs/dagre` + 自绘 SVG、elkjs、Cytoscape.js 的打包体积（gzip）、布局耗时、增量展开后重新布局的耗时、SVG 导出，以及许可证；结果与选定的库及版本写进 `tasks/P12/EPIC.md`。
- `tasks/P12/EPIC.md` 增加「规划结果」：最终决定、`shared/graph` 组件的输入输出（节点、边、样式类型、事件），卡片表、依赖、共享文件、Flyway 与 BS 编号；旧设置迁移卡的取舍按 EPIC 决定 5（由人提供文档数）。
- 在 `tasks/P12/` 下展开任务卡（从 P12-01 起），每张卡单模块、一天内可完成、有可执行的验收命令；**第一张为内核构图器**，附可量化的性能门禁（例如在 P0-06 的合成语料上，50 万公理规模下边数上限 1000 的构图 p95 的上限，具体数值由本卡实测后给出）。
- 最后一张为端到端验收卡（Playwright）。

## 实现要点
- 规划卡一次只做一张：开工前确认没有其它规划卡处于 `in_progress`；P13-00 依赖本卡。
- 编号：卡号取开工时 main 上本目录最大编号 + 1；Flyway、BS、ADR 编号取当时 main 上已分配（含已规划未实现）的最大值 + 1。规划时预计为 V20、BS-30、BS-31，不新增 ADR。
- 新接口挂在 `/api/projects/{id}/…` 下并且不保存本地状态，由 P10-03 的按项目转发覆盖，不需要集群相关的卡。
- 构图是纯计算：放在 `wp-kernel`，输入为 `ProjectOntologies` 与边条件，不访问数据库；边数上限可配置（默认 1000）。
- 渲染依赖只能由实现卡加入 `frontend/wp-web/package.json`，并在卡片「产出」中写明包名与版本；本卡的实验不修改仓库中的依赖。
- `shared/graph` 组件的接口要能被 P13 的实例关系图复用：节点与边的通用数据结构、按需追加节点后重新布局、节点点击与双击事件由调用方处理。

## ECC 技能
工作项类型：`planning` —— 规划卡（产出任务卡，不写业务代码）；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P12-00` 查看。

- 开工前加载的 skill：`blueprint`、`intent-driven-development`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`planner`、`architect`
- 注意：blueprint 产出的步骤必须转写成 tasks/TEMPLATE.md 的格式，并通过 plan_lint；不要另建 plans/ 目录。
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。

## 验收
```bash
python tools/plan_lint.py --check
```

## 完成判据
- [ ] 产出清单中的每一项都已存在
- [ ] 验收命令全部通过
- [ ] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [ ] 新卡片已通过评审
- [ ] 人已确认渲染方案与 BS-30、BS-31
- [ ] 执行记录已填写

## 不在本卡范围
- 写任何业务代码；向 `frontend/wp-web/package.json` 添加依赖
- 实例库数据的关系图（P13）；完整的 MatchingEngine；移动端
