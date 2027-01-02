# P13 实例数据存储二期：卡片清单

> **新开阶段（2027-01-02，人的决定）**：与 P12 同时由人确认，移动端（P5）继续暂停、不纳入。本目录的卡片由规划卡 `P13-00` 细化（ADR 草案与拆卡）；`P13-00` 依赖 `P12-00`，规划卡一次只做一张。

目标：在不改变 ADR-013 基本决定的前提下，把实例库从“单租户、只有写入与追溯接口的服务”推进到“多项目、编辑器可浏览、可视化的实例库”。ADR-013 的基本决定：运行期实例不进编辑器的修订模型，使用独立服务与独立数据库，数据库为 PostgreSQL。

## 现状（核实于 2027-01-02）

已有：P6-31 ~ P6-34、P6-53 ~ P6-64、P9-03 ~ P9-08。

- 模型：`instances(iri, class_iri, attributes jsonb, valid_from, valid_to, source, ontology_rev)` 与 `links(subject_iri, property_iri, object_iri, valid_from, valid_to)`。区间为半开区间，时间由调用方提供，不做物理删除（`backend/wp-instances/src/main/resources/db/instances/V1__instances_schema.sql`）。
- 服务（`backend/wp-instances-app`）：
  - 独立 API Key（`db/instances-app/V1`），幂等键（`V2`）；
  - 批量写入（≤ 1000 条、≤ 1 MiB）；
  - 按 IRI 的时点读取，`trace/reachable`（≤ 5 跳）与 `trace/follow`（≤ 8 步）；
  - 按投影契约版本 2 校验（未知 / 弃用、定义域 / 值域、数据类型、基数、必填、函数属性、枚举）。
- 性能：P6-32 重跑与 P6-62 全部达标，数据见 `docs/perf/instances-poc-2026-11-21.md`、`docs/perf/instances-network-write-2026-12-04.md`。

缺口：

1. 没有 Web 界面，编辑器与实例库之间没有连接。
2. 单租户：没有 `project_id`，由 `wp.instances.project-id` 指定唯一项目（P6-34 决定 2：“多项目隔离……留给后续卡”）。
3. 读接口不足：不能按类列出或分页，响应中没有版本区间，不能取出入链接，追溯结果没有上限也不分页。
4. 本体演化后没有漂移报告（P6-34 决定 3、ADR-016：“另开卡”）。
5. 没有历史版本的保留与归档策略。
6. 所有 Key 权限相同，不按项目绑定，没有 Key 管理接口。
7. 没有经 HTTP 的并发写入基准，没有 CI 任务。
8. ADR-013「后果」要求的建模规范与时序引用约定尚未编写。

## 已确认的方向（人于 2027-01-02 按推荐方案确认）

| # | 议题 | 决定 |
|---|---|---|
| 1 | 多项目隔离 | 表增加 `project_id` 列：主键、当前版本唯一索引、遍历索引都带上 `project_id`；校验规则缓存按项目分开；迁移时把现有数据回填为 `wp.instances.project-id`。不采用“每个项目一个 schema 或一个库” |
| 2 | 编辑器访问 | 由 **wp-app 作为后端代理**：新增 Modulith 模块，用 JDK `HttpClient` 调用 wp-instances-app（不新增依赖），使用按项目绑定的服务 Key；用户权限沿用编辑器的项目角色（新增动作 `VIEW_INSTANCES` 归 `CAN_VIEW`）；浏览器不持有实例库的 Key；首期代理只读；实例库不可用时返回 503，界面降级显示，编辑器的 readiness 不包含实例库 |
| 3 | 首期范围 | 多项目隔离；Key 绑定项目，READ / WRITE 范围，Key 管理接口；读接口补齐；编辑器代理；Web 的“运行期实例”标签页、实例详情与版本时间线、实例关系图（复用 P12 的 `shared/graph`）；本体漂移报告（只读，不改写数据）；建模规范与时序引用约定文档；经 HTTP 的并发写入基准与多项目回归基准；CI 任务 |
| 4 | 历史版本保留 | 只在 ADR 中定策略，首期不实现；有真实的数据增长数字后再开卡 |
| 5 | 链接属性 | 由 P13-00 向人确认业务是否需要（例如托盘与批次之间的数量）；不需要时保持现状 |
| 6 | 继续不做 | 实例库自己的变更流（outbox / Kafka）；Apache AGE、图数据库、RDF、SPARQL 与推理（保持 P6-36 的结论与触发条件）；时序平台对接 |

## 候选卡片（由 P13-00 细化；编号、依赖与规模以规划卡为准）

| 草拟 | 内容 | 模块 |
|---|---|---|
| 1 | **PoC**：多项目表结构（实例库 `db/instances` V2）与回填，规则缓存按项目分开；附可量化通过标准 | wp-instances |
| 2 | Key 绑定项目，READ / WRITE 范围，Key 管理接口（`db/instances-app` V3） | wp-instances-app |
| 3 | 读接口（一）：按类分页列出当前实例（可选包含子类）、实例详情带版本区间 | wp-instances-app |
| 4 | 读接口（二）：出入链接、版本历史、追溯结果的上限与分页；更新 `docs/api/instances-openapi.json` | wp-instances-app |
| 5 | 编辑器代理模块、`VIEW_INSTANCES`、503 降级、编辑器 OpenAPI 与 `@wp/api-types` | wp-app |
| 6 | Web：类详情的“运行期实例”标签页（实例数与分页列表） | wp-web |
| 7 | Web：实例详情、版本时间线、按时点查看 | wp-web |
| 8 | Web：实例关系图（复用 `shared/graph`，按需展开出入链接，有节点上限） | wp-web |
| 9 | 本体漂移报告（后台任务与报告接口） | wp-instances、wp-instances-app |
| 10 | 文档：设计期与运行期个体的建模规范、`attributes` 中的时序点位引用约定 | root |
| 11 | 经 HTTP 的并发与多条一批写入基准、多项目回归基准 | wp-instances-app |
| 12 | CI：实例库任务 | root |
| 13 | 端到端验收：外部系统写入 → 编辑器中浏览、查看历史、查看实例图；权限与降级 | wp-web |

## 编号规则

- 卡号：从 `P13-01` 起，取开工时 main 上本目录中的最大编号 + 1。
- ADR、BS、编辑器 Flyway 编号全局唯一，取当时 main 上已分配（含已规划未实现）的最大值 + 1。规划时（2027-01-02）ADR 已到 ADR-017，预计本阶段使用 **ADR-018**；编辑器 Flyway 的 V20 预计由 P12 使用。
- 实例库的两套 Flyway 各自独立编号：内核 `db/instances` 下一个为 V2，服务 `db/instances-app` 下一个为 V3；在本文件登记。

## 与 P12 共享的文件

见 `tasks/P12/EPIC.md`「与 P13 共享的文件」：`frontend/wp-web/package.json`、`docs/api/openapi.json` 与 `@wp/api-types`、`access/Action.java` 与 `BS10_AccessServiceTest`、`src/shared/api/queryKeys.ts`，一律 P12 的卡在前。

## 不做

移动端（P5）；见上表决定 6。
