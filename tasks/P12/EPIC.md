# P12 Entity Graph（实体关系图）：卡片清单

> **新开阶段（2027-01-02，人的决定）**：人确认下一阶段的两条主线为 P12 Entity Graph 与 P13 实例数据存储二期，移动端（P5）继续暂停、不纳入。本目录的卡片由规划卡 `P12-00` 细化；`P12-00` 完成前，本文件只记录来源、已确认的方向与编号规则。

本阶段把旧系统的 Entity Graph（`viz/`）纳入新系统。`docs/03-plan/mvp-scope.md` 原先把可视化列为“暂不纳入”，P6-19「不在本卡范围」写明“需要时由人先加入候选清单”；本阶段即由人加入。

## 来源与已知要点

旧工程（`../webprotege`，只读）：

- 服务端：`webprotege-server-core/.../server/viz/`（`EntityGraphBuilder`、`GetEntityGraphActionHandler`、`EdgeMatcherFactory`、`EntityGraphSettingsRepositoryImpl`、`Set/GetUserProjectEntityGraphCriteriaActionHandler`、`SetEntityGraphActiveFiltersActionHandler`）；测试 `EntityGraphBuilder_TestCase`、`EntityGraphSettingsRepositoryImpl_IT`。
- 共享模型：`webprotege-shared/.../shared/viz/`（`EntityGraph`、`Edge`、`IsAEdge`、`RelationshipEdge`、`EntityGraphFilter`、`EntityGraphSettings`、`CompositeEdgeCriteria` 等）；测试 `EntityGraphFilter_TestCase`、`EntityGraphFilter_SerializationTestCase`。
- 客户端：`webprotege-client/.../client/viz/`（`EntityGraphPresenter`、`EntityGraphViewImpl`、`EntityGraphSettingsPresenter`、`VizPanePresenter`）与 `client/graphlib/`（`EntityGraph2Graph`、`Graph2Svg`）；样式 `webprotege-server/src/main/webapp/css/WebProtege.css` 的 `.wp-graph` 部分。
- **实际运行的是 dagre + d3 自绘 SVG**（`WebProtege.jsp:39-43`）；`server/viz/DotRenderer.java` 与 `client/viz/Viz.java`（graphviz）没有被引用，是死代码。`GetProjectEntityGraphDefaultEdgeCriteriaAction` 没有服务端处理器。

初步调研的行为要点（由 P12-00 核实后写入 BS-30、BS-31）：

1. 从根实体出发，只沿**出边**做广度优先的传递闭包，不限深度，有防环。不显示子类、类的实例，也不显示入边（`EntityGraphBuilder.java:176-333`）。
2. 类的边来自 `SubClassOf` 与拆开的 `EquivalentClasses`，父类拆一层交集并忽略 `owl:Thing`：命名类 → `IS_A`；`∃p.C` → 关系边；`p value i` → 关系边并展开个体。逆属性、匿名填充、only、基数、数据限制与并集都忽略。
3. 个体的边：`ClassAssertion(C, i)` → `IS_A`（虚线）；`ObjectPropertyAssertion(p, i, j)` → 关系边并展开 j；只看 i 作为主语的断言。
4. 边数达到上限（`entitygraph.edgelimit`，默认 1000，`WebProtegePropertyName.java:54`）即停止，返回“已截断”；构图时就过滤，被过滤的边的终点不再展开。
5. 过滤器的生效规则：`ALL( ANY(各启用过滤器的包含条件), ALL(NOT 各启用过滤器的排除条件) )`；没有启用的过滤器时显示全部边。
6. 设置按“用户 → 项目默认 → 内置默认 `{filters: [], rankSpacing: 1.0}`”取得；修改项目默认或他人设置需要 `EDIT_DEFAULT_VISUALIZATION_SETTINGS`（项目管理员）。
7. 界面：自下而上布局（`ranksep = 20 × rankSpacing`）；双击跳转、悬停高亮前驱、右键隐藏节点与以此为焦点、缩放平移、下载 SVG；超过 500 条边先确认再绘制。

新系统中已有的相关能力：`features/workspace/registry.ts` 的 `detailTabs`（实体详情标签页扩展点）；P4-14 / P4-29 的修订事件与查询缓存失效；P10-03 对 `/api/projects/{id}/…` 的按项目转发；表单选择器的简化条件求值先例（`tasks/P6/EPIC.md` 表单第 2 条决定）。

## 已确认的方向（人于 2027-01-02 按推荐方案确认）

| # | 议题 | 决定 |
|---|---|---|
| 1 | 首期语义 | 与旧系统一致：只沿出边的闭包、过滤器、项目默认与个人设置、SVG 导出。**有意不同的两处**：不照搬 `EquivalentClasses` 反向一对产生的自环；个人设置只保存用户改过的部分，并提供“恢复项目默认”（旧系统切换过滤器时会整份复制设置，此后项目默认的修改再也传不到该用户）。入边或子类、限制深度、PNG 导出作为后续候选项 |
| 2 | 渲染依赖 | 倾向 `@dagrejs/dagre`（只做布局）+ Vue 自绘 SVG；备选 elkjs、Cytoscape.js。由 P12-00 用一次实验定稿（打包体积、500 与 1000 条边的布局耗时、增量展开、SVG 导出）。只新增一个前端依赖，记在本文件，不另开 ADR |
| 3 | 过滤条件子集 | 条件树全量以 jsonb 保存；只对边条件全集，以及 `Head/TailNodeMatches` 中的 `EntityTypeIsOneOf`、`SubClassOf` 求值；树中出现不支持的节点时该条件一律“不命中”（包含条件不命中 → 该过滤器不放行；排除条件不命中 → 不排除）。完整 MatchingEngine 不在首期 |
| 4 | 渲染组件复用 | 通用渲染组件放在 wp-web 的 `shared/graph/`，P13 的实例关系图复用它；P12-00 要定下它的输入输出接口 |
| 5 | 旧设置迁移（可选卡） | 由人先查迁移用数据副本中 Mongo `EntityGraphSettings` 集合的文档数；为零则不拆迁移卡 |

## 候选卡片（由 P12-00 细化；编号、依赖与规模以规划卡为准）

| 草拟 | 内容 | 模块 |
|---|---|---|
| 1 | 内核：EntityGraph 模型与构图器（BS-30），附性能门禁 | wp-kernel |
| 2 | 内核：边条件、匹配器与设置合并（BS-31） | wp-kernel |
| 3 | 设置表（编辑器 Flyway V20）、JDBC 仓储、新动作 `EDIT_DEFAULT_VISUALIZATION_SETTINGS`（归 `CAN_MANAGE`） | wp-app |
| 4 | 关系图与设置接口（例如 `GET /api/projects/{id}/entity-graph`、`…/settings/entity-graph`、`…/entity-graph/my-settings`），OpenAPI 与 `@wp/api-types` | wp-app |
| 5 | Web：`shared/graph` 渲染组件（布局、SVG、缩放平移、悬停高亮、SVG 导出） | wp-web |
| 6 | Web：关系图详情标签页（双击跳转、隐藏节点、以此为焦点、大图确认、截断提示、随修订刷新） | wp-web |
| 7 | Web：过滤栏与设置对话框（我的设置 / 项目默认，按权限显示） | wp-web |
| 8（可选） | 迁移工具导出与后端导入旧 EntityGraphSettings（见决定 5） | wp-legacy-migrator、wp-app |
| 9（可选） | MCP 只读工具 `get_entity_graph`（沿用 P6-15 的结果大小限制） | wp-app |
| 10 | 端到端验收（Playwright）：浏览、过滤、项目默认设置、两个浏览器上下文下的实时刷新 | wp-web |

## 编号规则

- 卡号：从 `P12-01` 起，取开工时 main 上本目录中的最大编号 + 1。
- Flyway 版本号、BS 编号、ADR 编号全局唯一，取当时 main 上已分配（含已规划未实现）的最大值 + 1（见 `tasks/P6/EPIC.md`「规划卡的编号规则」）。本阶段规划时（2027-01-02）：编辑器 Flyway 已到 V19，预计本阶段使用 **V20**；BS 已到 BS-29，预计使用 **BS-30、BS-31**；不新增 ADR。
- 规划卡一次只做一张：P12-00 完成后才开始 P13-00（`tasks/P13/`）。

## 与 P13 共享的文件（串行修改）

- `frontend/wp-web/package.json` 与锁文件：P12 引入渲染依赖的卡先于 P13 的 Web 卡。
- `docs/api/openapi.json`、`frontend/packages/api-types/src/schema.d.ts`：P12 的接口卡先于 P13 的编辑器代理卡。
- `access/Action.java`、`access/ProjectRole.java`、`BS10_AccessServiceTest`：P12 的设置表卡先于 P13 的编辑器代理卡。
- `frontend/wp-web/src/shared/api/queryKeys.ts`：P12 的详情标签页卡先于 P13 的 Web 卡。

## 不做

移动端（P5）；完整的 MatchingEngine；入边、子类与深度限制（后续候选项）；实例库数据的关系图（P13）。
