# P7 Manchester 语法编辑：卡片清单

> **重新启动（2026-12-10，人的决定，记录于 `tasks/P6/EPIC.md`「规划卡重新启动」）**：规划卡 `P6-47` 的状态由 `cancelled` 改回 `todo`，按「规划卡一次只做一张」与其它三张依次开工；首期范围（或方向）、展开的卡片、依赖关系与共享文件由它写入本文件。

本阶段承接 P6 第二轮候选项“Manchester 语法编辑”（`tasks/P6/EPIC.md`「第二轮优先级」）。P6 卡号已用到 P6-99，所以由规划卡 `P6-47` 在本目录下编写任务卡，而不是接在 P6 后面。

## 来源与已知要点

- 规划卡：`tasks/P6/P6-47-manchester-rea-planning.md`（依赖 P4-09，已完成）。
- 逆向结论写在 `docs/01-rea/manchester-syntax.md`，行为规格追加到 `docs/01-rea/behavior-specs.md`，均由 `P6-47` 产出。
- P6-19 调研的已知要点（待 `P6-47` 核实）：旧系统基于 OWL API 的 Manchester 解析器；保存时把新旧文本都解析为（本体, 公理）对，旧有新无为删除、新有旧无为新增；检查返回未变化 / 已变化 / 解析错误；权限为检查 `VIEW_PROJECT`、保存 `EDIT_ONTOLOGY`。新系统可以使用 OWL API 5 自带的 Manchester 解析与渲染（ADR-003）。
  - 核实结果（P6-47，2026-12-11）：以上几点属实；另发现旧系统保存不校验 from、同名实体取 `findFirst`、实体补全自 2020-07 起失效，OWL API 5 的帧渲染器只能渲染一个本体。详见 `docs/01-rea/manchester-syntax.md` 第 3、6、7 节。

## 候选项（首期范围由 P6-47 提出，人确认）

| # | 候选项 | 规划时要回答的问题 |
|---|---|---|
| 1 | 解析与差异生成（内核或应用层） | 实体名称的解析规则、错误位置的报告方式；保存走 `ChangePipeline` 与现有的乐观并发约定（409 `FRAME_CHANGED`），不另开写路径 |
| 2 | 接口：取得、检查、保存 | 首期支持哪些实体类型；补全是否进入首期；在 OpenAPI 串行链上的位置 |
| 3 | Web 端编辑器 | 是否需要新的第三方依赖（例如代码编辑器组件），需要时在卡片中写明名称与理由 |

## 编号规则

- 卡号：从 `P7-01` 起，取开工时 main 上本目录中的最大编号 + 1，最多到 `P7-99`。
- Flyway 版本号、BS 编号、ADR 编号全局唯一：仍取当时 main 上已分配（含已规划未实现）的最大值 + 1，见 `tasks/P6/EPIC.md`「规划卡的编号规则」。
- 本阶段的卡可以依赖 P6 的卡（例如 OpenAPI 或 `Action.java` 串行链上的最后一张），`depends_on` 直接写卡号。
- 首期范围、展开的卡片、依赖关系与共享文件写在本文件，不再写进 `tasks/P6/EPIC.md`。

## 首期范围（P6-47，2026-12-11）

逆向结论见 `docs/01-rea/manchester-syntax.md`；可测行为见 `docs/01-rea/behavior-specs.md` 的 BS-25 ~ BS-29。

### 决定（待人在提交前确认「首期范围」）

1. **实体类型**：类、对象属性、数据属性、注解属性、命名个体，与现有五个结构化 Frame 一致。数据类型首期不做：新系统没有数据类型的 Frame 与层级入口，现有新建实体接口也不支持数据类型，所以“创建为数据类型”首期同样不做（BS-26）。
2. **补全不进入首期**：旧系统的实体补全自 2020-07 起直接抛 `RuntimeException`，实际不可用；关键字补全需要代码编辑器组件的弹出框。首期“未知名称 → 创建为某类型”的入口由检查结果中的 `expectedEntityTypes` 驱动，不依赖补全。
3. **Web 编辑器首期不新增第三方依赖**：用 Element Plus 的多行输入框（等宽字体），配合服务端检查给出的行、列与偏移定位错误。语法高亮与补全放到第二期，候选组件为 CodeMirror 6（`codemirror`、`@codemirror/autocomplete`，MIT 许可，模块化、可按需引入）；届时先开一张 PoC 卡，依赖由人批准。
4. **渲染不打开扩展**：不显示 `SuperClassOf:` 等反向区段，不支持 `[in 本体]`；多本体项目合并显示；新增公理的落点沿用结构化 Frame 编辑的目标本体规则（BS-27），实现为内核公共辅助类 `AxiomPlacement`，并用应用层测试证明与结构化 Frame 编辑一致。理由：OWL API 5 的帧渲染器只能渲染一个本体；Manchester 与结构化 Frame 编辑的是同一个 Frame，落点应当相同。注意：表单保存的落点规则与结构化 Frame 已经不同（少一步），首期不统一，见第二期候选。
5. **并发**：保存在生成锁内校验 from（比较公理集，不比较文本），不符返回 409 `FRAME_CHANGED`（BS-28）；检查以服务器当前 Frame 为基准（BS-27）。旧系统没有 from 校验。改名竞态作为接受的风险写入 BS-28。
6. **新系统修正**：拒绝与主体无关的公理，“有关”定义为会在主体 Frame 中显示（BS-27）；同名实体有歧义时报错并列出候选，不再取第一个（BS-26、BS-29）；同一请求中临时实体名称不能重复（BS-26）。
6a. **防御上限**：文本与说明的长度在请求层校验（BS-27）；括号嵌套深度不超过 100（BS-29）；渲染必须预筛选并有代价测试（BS-25）；取得的文本超过保存上限时只读（BS-25）。
7. **实现放在内核**：渲染、解析、名称反查与变更生成器都在 `wp-kernel`（`wprebuild.kernel.shortform` 与新包 `wprebuild.kernel.mansyntax`），应用层只做命令、权限、错误映射与 REST。理由：它们依赖 `ProjectOntologies` 与 `DisplayNameView`，与 P6-68 的表单生成器同构。
8. **不需要**新 ADR、Flyway 迁移、新的后端依赖（OWL API 5.5.1 已含 Manchester 解析与渲染）或新的权限动作（检查用 `VIEW_PROJECT`，保存用 `EDIT_ONTOLOGY`）。
9. **不移植**旧 `mansyntax/render/` 的 68 个类与只读 HTML 描述浏览 portlet（评估见 `manchester-syntax.md` 第 8 节）。
10. **接口**：新建控制器 `ManchesterFrameController`，路径 `/api/projects/{id}/frames/manchester`（GET 取得、POST `/check` 检查、PUT 保存），不再加大已有 927 行的 `ProjectController`。

### 展开卡片

| 卡片 | 内容 | 模块 |
|---|---|---|
| P7-01 | 内核：`DisplayNameView` 按显示名称反查实体（BS-26 的名称索引） | wp-kernel |
| P7-02 | 内核：Manchester Frame 文本的渲染与名称写法（预筛选、代价测试；BS-25） | wp-kernel |
| P7-03 | 内核：Manchester Frame 文本的解析、名称解析、与主体无关的公理与错误位置（BS-25、BS-26、BS-27、BS-29） | wp-kernel |
| P7-04 | 内核：Manchester Frame 变更生成器、检查与落点辅助类 `AxiomPlacement`（BS-27、BS-28） | wp-kernel |
| P7-05 | 后端：取得与检查 Manchester Frame 接口（请求层校验） | wp-app/ontology |
| P7-06 | 后端：保存 Manchester Frame 接口（409 `FRAME_CHANGED`、400 语法错误与外来公理、落点一致性测试） | wp-app/ontology |
| P7-07 | Web 端：实体详情的 Manchester 标签页（载入、编辑、保存与冲突） | wp-web |
| P7-08 | Web 端：自动检查、错误面板与定位、“创建为…” | wp-web |

依赖（`A → B` 表示 B 依赖 A）：P7-01 → P7-02 → P7-03 → P7-04 → P7-05 → P7-06 → P7-07 → P7-08，全部串行。P7-03 用到 P7-02 的 `framed` 判定与主体无关的公理；检查接口（P7-05）用到 P7-04 的 `ManchesterFrameCheck`；P7-05、P7-06 依次修改 OpenAPI。P7-01 依赖已完成的 P1-25。

拆分说明（评审意见，2026-12-11）：原“渲染与解析”与“Web 标签页”两张卡预计各超过 400 行，分别拆为 P7-02 / P7-03 与 P7-07 / P7-08。

### 共享文件与迁移号（Manchester）

- `docs/api/openapi.json`、`frontend/packages/api-types/src/schema.d.ts`、`OpenApiResponseSchemasTest`（以及 `OpenApiContractTest` 的快照）：P7-05 → P7-06。P7 是四个阶段中第一个规划的（开工顺序见 `tasks/P6/EPIC.md`「规划卡重新启动」）；本卡开工时 main 上没有其它未完成的卡修改这些文件，P7-05 不需要接在别的卡之后。后开工的规划卡（P6-48、P6-63、P6-40）拆出的卡修改它们时，把各自阶段第一张相关卡的 `depends_on` 接到 P7-06 之后，并写进各自阶段的 `EPIC.md`。
- `backend/wp-app/src/main/java/wprebuild/app/web/ProblemDetailsAdvice.java`、`backend/wp-app/src/main/java/wprebuild/app/web/openapi/ResponseSchemasCustomizer.java`：本阶段只有 P7-06（新增 400 `MANCHESTER_SYNTAX_ERROR`、`MANCHESTER_FOREIGN_AXIOM` 的映射与结构）；后开工阶段的卡修改它们时接在 P7-06 之后（直接或经 OpenAPI 串行链间接）。
- `backend/wp-kernel/src/main/java/wprebuild/kernel/shortform/DisplayNameView.java`：只有 P7-01。新文件 `backend/wp-kernel/src/main/java/wprebuild/kernel/change/AxiomPlacement.java`：只有 P7-04。
- `frontend/wp-web/src/shared/api/queryKeys.ts`：本阶段只有 P7-07（新键挂在 `frames(id)` 之下，事件到达时随 `frames(id)` 一起失效）；后开工阶段的 Web 卡接在 P7-08（本阶段最后一张）之后，同时串行 `queryKeys.ts` 与 `features/manchester/`。
- 不修改：`access/Action.java`、`access/ProjectRole.java`、`web/security/SecurityConfig.java`、`backend/wp-app/pom.xml`、根 `pom.xml`、`frontend/wp-web/package.json` 与锁文件、`docs/02-architecture/overview.md`、`ModularityTest` 的 `EXPECTED`。
- Flyway：无。ADR：无。BS：BS-25 ~ BS-29（P6-47 已写入）。

### 已知风险（首期接受）

- 请求体没有全局大小上限：`application.yaml` 只限制了 multipart，JSON 请求体在 200 000 字符的校验之前已被完整读入。现有 JSON 接口都是如此，属于横切问题，不在 P7 处理；需要时另开卡（例如 `tasks/P11/`）。
- 改名竞态（BS-28「接受的风险」）。
- 多本体项目合并显示：删除会从所有含该公理的本体中删除，界面不显示公理所在的本体。

### 第二期候选（不在首期）

- 代码编辑器组件（CodeMirror 6）：语法高亮、关键字与实体补全（重写，不移植旧补全）。
- 渲染扩展：反向区段与 `[in 本体]`，允许按公理选择本体，并显示公理所在的本体。
- 数据类型 Frame 与“创建为数据类型”；按其它语言的标签解析名称。
- 把结构化 Frame 生成器（`AbstractFrameUpdateGenerator`）与表单生成器（`EntityFormChangeListGenerator`）改用 `AxiomPlacement`。表单的落点规则少一步是否为有意设计，需先由人确认。
- 检查接口接受 from 并返回“已过期”，在 Apply 之前提示冲突。
