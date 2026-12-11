# ADR-015 MCP 写操作：提议 → 人工批准 → 经命令总线执行

- 状态：提议
- 日期：2026-12-11
- 来源：规划卡 P6-48（`tasks/P6/P6-48-mcp-write-tools-planning.md`）；拆出的任务卡见 `tasks/P8/EPIC.md`
- 人已决定（2026-12-11）：创建 API Key 时不传范围仍为 `FULL`（第 3 条）；“凭据能做什么”的检查放在认证层与 Web 层，作为对 ADR-007、ADR-010 的细化写明（见「与已接受 ADR 的关系」）。

## 背景

- P6-14 ~ P6-16 在 `/mcp` 提供了只读 MCP 工具（`web/mcp/`，说明见 `docs/api/mcp.md`）。传输层是 MCP Java SDK 的**无状态** Streamable HTTP（`HttpServletStatelessServerTransport` + `McpStatelessSyncServer`）：工具处理器只拿到 `McpTransportContext`，服务端不能在一次工具调用中途向客户端发起请求。`/mcp` 只接受 API Key，忽略会话与 Bearer 令牌。
- 认证用 `X-API-Key`（ADR-010）。API Key 没有范围（P3-05）：同一把 Key 携带属主的全部权限，可以调用 `/api/**` 的全部接口，包括写接口。撤销 Key 是硬删除（`delete from api_keys`）；删除用户时批量撤销其全部 Key。
- 权限只在命令总线上校验（ADR-007、P3-07）：已登录 → 项目存在 → 权限。数据归属（例如“只能编辑自己的评论”）以及依赖数据的动作（例如删除实体按找到的实体类型要求 `DELETE_*`）由处理器在总线之后再检查，这是已有的写法。ADR-007 还约定：命令的 `record` 同时作为 MCP 工具的参数结构。
- 修订（`revisions` 表，内核 `Revision`）只记录 `user_id` 与 `description`。描述由生成器的 `describe` 给出，内核 `ChangePipeline` 写入；`wp-app` 中各处理器经 `ProjectHandle.pipeline().apply(...)` 调用它。`JdbcRevisionLog.append` 使用 REQUIRED 传播的事务；`ChangePipeline` 在追加成功后立即更新内存（WP-3）。
- 候选的写命令：`CreateEntities` / `DeleteEntities`（P3-14）、`Update*Frame`（P3-16 ~ P3-18，带 `from` / `to` 乐观并发，冲突时 409 `FRAME_CHANGED`）、`MergeEntities`（P6-24）、`RevertRevision`（P3-20）。

需要回答：代理通过 MCP 提出的写操作，怎样经人确认后执行，同时不绕过命令总线、不扩大 API Key 的实际权限。

## 决策

### 1. 确认形态：两阶段“提议 → Web 端由人批准 → 执行”

- MCP **从不直接写**。每个 MCP 写工具只做两件事：用对应命令的 `record` 构造函数校验参数，然后通过命令总线创建一条**变更提议**（`change_proposal` 表），返回提议号、状态与过期时间。MCP 不提供批准、拒绝、撤回或核对提议的工具。
- **参数**：保存工具校验后重新序列化的规范 JSON，形状为原命令 `record` 去掉 `projectId`（与对应 REST 请求体一致），未知字段丢弃。参数创建后不可修改。批准时执行器用同一份 JSON 重新调用 `record` 构造函数，项目一律取 `change_proposal.project_id`，不取参数中的值。
- 提议记录：项目、提议人（Key 的属主）、所用 Key 的编号、工具名、参数、摘要、代理给出的说明、提议时的项目 head、状态、创建与过期时间、认领时间、决定人与决定时间、结果修订号或失败码。
- **摘要由服务端根据参数生成**，不使用代理提供的文字：名称加引号（「」）、每个名称截断到 60 字符、给出数量，涉及已有实体时同时列出 IRI。代理的说明单独保存（≤ 500 字符），界面上标明“代理提供的说明（未经核实）”、默认折叠。参数中的所有字符串与说明拒绝控制字符（`\n`、`\t` 除外）、格式字符（Unicode Cf 类，含双向控制与零宽字符）与 U+2028 / U+2029。界面只按纯文本显示，并始终提供参数的结构化预览。
- 状态机：`PENDING` →（批准）`EXECUTING` → `APPLIED`（记录修订号）或 `FAILED`（记录错误码）；`PENDING` →（拒绝、撤回，或所用 Key 已撤销）`REJECTED`。另有两个**读出状态**，在读取时计算、不写回数据库、不需要后台任务：`PENDING` 且已过 `expires_at` 读出为 `EXPIRED`；`EXECUTING` 且认领超过 `executing-timeout` 仍未写回结果读出为 `UNKNOWN`。`UNKNOWN` 的出口：有 `EDIT_ONTOLOGY` 的成员按修订历史核对后，标为 `APPLIED`（填写修订号）或 `FAILED(ABANDONED)`。写回与核对都只在状态仍为 `EXECUTING` 时生效。
- 批准、拒绝、撤回、核对只能在 Web 端（会话 Cookie，受现有 CSRF 保护）或移动端访问令牌下进行：认证层对 `/api/projects/*/proposals/**` 的非安全方法，凡是 API Key 认证的请求一律返回 403 `API_KEY_NOT_ALLOWED`（在 Key 范围检查之前，无论范围是什么）；控制器再检查一次。代理拿着任何 Key 都批准不了提议。
- **批准请求带 `expectedHead`**（界面显示的当前修订号）：与当前 head 不同则返回 409 `PROPOSAL_VIEW_STALE`，界面刷新后由人重新确认。界面同时显示“提议基于修订 N，当前修订 M”。
- 允许提议人本人批准自己的 Key 提出的提议：确认的目的是“人在回路中”，不是“四眼原则”。
- **不采用 MCP elicitation**：无状态传输无法在工具调用中途回调客户端；elicitation 的确认发生在代理客户端的界面里，服务端无法验证确实是人点的“同意”（客户端可以自动同意）；各客户端的支持程度也不一致。以后可以把 elicitation 作为“提醒用户去 Web 端批准”的辅助手段，但它不能代替批准。

### 2. 执行：以批准人身份经命令总线执行

- **批准命令的权限由总线预先校验**：处理器的 `requiredActions` 读取提议，返回 `VIEW_PROJECT` 加上该工具执行器能从参数确定的动作（创建：按实体类型的 `CREATE_*`；修改 Frame：`EDIT_ONTOLOGY`）。没有权限时在认领之前就返回 403，不影响其他人批准。依赖数据的动作（删除实体按找到的类型要求 `DELETE_*`）仍由原处理器在执行时校验，此时返回 403 `PERMISSION_DENIED`，提议**退回 `PENDING`**。
- 处理器依次：检查所用 Key 仍然存在（见第 3 条）；用条件更新认领提议（`PENDING` 且未过期 → `EXECUTING`，并发批准只有一个成功，其余 409 `PROPOSAL_NOT_PENDING`；已过期 409 `PROPOSAL_EXPIRED`，按 `expires_at` 判断）；由工具对应的执行器把参数还原为原命令；以批准人身份、来源为该提议，调用 `CommandBus.execute`；最后按命令结果中的修订号写回 `APPLIED`。其它失败（`FRAME_CHANGED`、校验失败、实体不存在等）写回 `FAILED(错误码)`；没有对应执行器的工具写回 `FAILED(UNKNOWN_TOOL)`。
- **事务**：批准处理器本身不开事务。认领、退回、写回、置为 `REJECTED` 各自在独立的短事务中提交（`TransactionTemplate`），提交后才重新抛出异常。嵌套执行原命令时不能有活动事务（`ChangePipeline` 先追加修订再改内存，外层事务回滚会让内存领先于数据库），执行路径中断言这一点。
- **依赖方向**：执行器只负责“参数 → 原命令”的映射与声明可预先确定的动作，不注入 `CommandBus`；由批准处理器执行命令，它通过 `ObjectProvider<CommandBus>` 延迟取得总线，避免 `CommandBus → 处理器 → 总线` 的循环依赖。
- 不新增“批准提议”这类动作，也不修改 `access/Action.java`：能否批准完全由原命令的权限决定。
- 其它命令的权限，同样全部由总线校验动作：查看与创建提议要求 `VIEW_PROJECT`；**拒绝**与**核对 `UNKNOWN`** 要求 `VIEW_PROJECT` + `EDIT_ONTOLOGY`；**撤回**要求 `VIEW_PROJECT`，处理器再检查调用者是提议人（与“只能编辑自己的评论”相同的写法）。只有创建权限、没有 `EDIT_ONTOLOGY` 的成员能批准创建类提议但不能拒绝，这是有意的；现有角色中 `CAN_EDIT` 同时拥有两者。
- 写入仍只通过 `ChangePipeline`（ADR-006 的单写者与锁顺序不变）。中途崩溃时提议停在 `EXECUTING`，按第 1 条读出为 `UNKNOWN`。等待生成锁的执行（例如排在长时间导入之后）也可能暂时读出为 `UNKNOWN`；写回只在状态仍为 `EXECUTING` 时生效。
- 时间一律取数据库的 `now()`（认领、过期判断、读出状态），不取各实例的应用时钟。

### 3. 密钥范围：API Key 增加 `READ` / `PROPOSE` / `FULL`

| 范围 | REST `/api/**` | MCP 只读工具 | MCP 写工具（创建提议） |
|---|---|---|---|
| `READ` | 只允许安全方法（GET、HEAD） | 可以 | 不可以（`API_KEY_SCOPE`） |
| `PROPOSE` | 只允许安全方法 | 可以 | 可以 |
| `FULL` | 全部（即现有语义） | 可以 | 可以 |

- 存储：`api_keys` 增加 `scope` 列（Flyway，非空，默认 `FULL`，检查约束限定三个取值）。已有的 Key 迁移为 `FULL`，行为不变。范围创建后不可修改，需要不同范围时新建 Key。
- `POST /api/me/api-keys` 增加可选的 `scope`；**不传时为 `FULL`**（人已决定，保持接口兼容）。Web 端创建 Key 的界面默认选中 `READ`，说明三种范围的区别；列表中的 `FULL` Key 带警告标记；`docs/api/mcp.md` 建议把给代理用的旧 Key 换成 `PROPOSE`。
- REST 的范围限制在认证层执行（API Key 认证结果携带 `keyId` 与 `scope`，非 `FULL` 的 Key 发出非安全方法的请求时返回 403 `API_KEY_SCOPE`）。范围按 HTTP 方法判断；有副作用的 GET 接口在实现时核对并记录。
- 给代理用的 Key 推荐 `PROPOSE`：代理能读、能提议，但不能绕过确认直接调用 REST 写接口。MCP 中查询提议的只读工具只返回调用它的那把 Key 提出的提议。
- **Key 撤销后，它提出的待处理提议不能再批准**：提议记录所用 Key 的编号（`change_proposal.api_key_id` 不加外键，Key 删除后编号仍在）；批准时 Key 已不存在（被撤销，或用户被删除时批量撤销）或提议没有记录 Key，返回 409 `PROPOSAL_KEY_REVOKED`，提议置为 `REJECTED`（失败码 `KEY_REVOKED`）。泄露的 Key 被撤销后，它留下的提议随之作废。检查与执行之间撤销的极短窗口不处理。
- Key 名称只显示给提议人本人；其他成员只看到“代理提议”与 Key 是否已撤销。

### 4. 审计：提议记录为准，修订描述带来源标记

- 权威记录是 `change_proposal` 行：提议人、所用 Key、批准人、批准时间、结果修订号。创建、批准、失败、拒绝、撤回、Key 已撤销、核对各写一条 info 日志（事件、提议号、项目、提议人、Key 编号、决定人、修订号），不写参数与 Key 信息。
- 修订的 `user_id` 是批准人（权限按批准人校验，责任人也是批准人）。
- 来源经命令总线**显式**传递：`bus` 增加 `CommandOrigin`（`Direct` 或 `McpProposal(提议号, 提议人)`），`CommandBus.execute(user, origin, command)` 把它放进 `CommandContext`；原有的 `execute(user, command)` 等价于来源为 `Direct`。
- 唯一的拼接点在 `ontology`：`ProjectHandle` 增加 `apply(CommandContext, 生成器)` 等重载，来源不是 `Direct` 时用一个委托生成器包装原生成器，只把 `describe` 的结果追加 ` [MCP proposal <完整提议号>]`；`wp-app` 中所有调用 `ChangePipeline.apply` 的地方改为经它调用，并由架构测试禁止在 `ProjectHandle` 之外调用。处理器不自行拼接描述；内核 `ChangePipeline`、`Revision` 不改。
- 不给 `revisions` 表加元数据列：那需要修改内核 `Revision`、修订编解码与迁移格式，代价与收益不成比例。需要完整来源时，按提议号查询提议记录。

### 5. 防滥用

| 项 | 默认值（配置前缀 `wp.mcp.proposals`，请求体上限为 `wp.mcp`） | 超出时 |
|---|---|---|
| 提议有效期 | 24 小时（`ttl`） | 读出为 `EXPIRED`，不能批准 |
| 执行中断的判定时间 | 15 分钟（`executing-timeout`） | 读出为 `UNKNOWN` |
| 每个提议人每分钟创建提议数（不论用哪把 Key） | 30（`rate-per-minute`） | 429 `PROPOSAL_RATE_LIMITED` |
| 每个提议人在每个项目中的待处理提议数 | 50（`max-pending`） | 409 `PROPOSAL_PENDING_LIMIT` |
| 单条提议参数大小（序列化后） | 64 KiB（`max-argument-bytes`） | `VALIDATION_FAILED` |
| `/mcp` 请求体大小 | 256 KiB（`wp.mcp.max-request-bytes`） | 413，在解析之前拒绝 |
| 说明文字 | 500 字符 | `VALIDATION_FAILED` |
| 创建实体：每条提议的名称数 | 50 | `VALIDATION_FAILED` |
| 删除实体：每条提议的 IRI 数 | 100 | `VALIDATION_FAILED` |

- 计数直接查询 `change_proposal` 表（按提议人与创建时间、按提议人与项目与状态），不使用进程内计数器，多实例下同样成立。“先计数后插入”在并发时可能略超上限，这是软上限，可以接受。`UNKNOWN` 不计入待处理数。
- 乐观并发：修改 Frame 的提议保存 `from` / `to`，批准时由原处理器比较，冲突时提议置为 `FAILED(FRAME_CHANGED)`。其它工具由批准人根据“提议基于修订 N，当前修订 M”判断，批准请求的 `expectedHead` 保证人看到的是执行前的最新状态。
- 日志中不写 Key 明文与摘要值；提议参数不写日志。

### 6. 首批写工具与确认要求

| 工具 | 原命令 | 校验的动作（总线预先校验，或原处理器执行时校验） | 首期 |
|---|---|---|---|
| `propose_create_entities` | `CreateEntities` | `CREATE_CLASS` / `CREATE_PROPERTY` / `CREATE_INDIVIDUAL`（总线预先校验） | 是（PoC） |
| `propose_update_entity_frame` | `Update*Frame`（五种实体） | `EDIT_ONTOLOGY`（总线预先校验） | 是 |
| `propose_delete_entities` | `DeleteEntities` | `DELETE_CLASS` / `DELETE_PROPERTY` / `DELETE_INDIVIDUAL`（原处理器按找到的类型校验） | 是 |
| `propose_merge_entities` | `MergeEntities` | `MERGE_ENTITIES` | 否 |
| `propose_revert_revision` | `RevertRevision` | `REVERT_CHANGES` | 否 |

- 合并实体暂不开放：一次最多合并 100 个源实体，并可能弃用或删除源实体，影响面大，批准人难以从摘要判断后果。
- 回滚暂不开放：代理根据历史挑选要回滚的修订，出错的代价高，而且需求不明确。
- 两者在首批工具运行一段时间后再评估，评估时只需新增执行器与工具，不需要改变本 ADR 的机制。
- 所有写工具的确认要求相同：都需要人在 Web 端批准，不设“免确认”的工具。

## 与已接受 ADR 的关系

- **对 ADR-007 与 ADR-010 的细化（人已于 2026-12-11 确认）**：项目内的操作权限（`Action`）仍只在命令总线上校验；“这类凭据能做什么”在认证层与 Web 层检查，包括 Key 的范围（`API_KEY_SCOPE`）、批准等接口拒绝 Key（`API_KEY_NOT_ALLOWED`）、MCP 写工具要求 `PROPOSE` 或 `FULL`。ADR-007 的“权限只在命令总线上校验”指项目操作权限；ADR-010 中 API Key 不再总是携带属主的全部权限，而是被范围收窄。凭据检查只能收窄、不能扩大总线授予的权限。`CreateChangeProposal` 看不到 Key 的范围，所以创建提议只开放给 MCP 工具；以后若增加创建提议的 REST 接口，必须同样检查范围。
- **ADR-007** 的其余部分不变：提议参数沿用命令 `record` 的结构（“命令即 MCP 工具参数”）；执行时以批准人身份再走一次总线。总线增加的 `CommandOrigin` 只携带来源，不参与权限判断。
- **ADR-010** 的其余部分不变：API Key 仍是 `X-API-Key`、只存摘要、免 CSRF。
- **ADR-006**：写入仍经 `ChangePipeline`，单写者与锁顺序不变；嵌套执行时没有外层事务。
- 多实例（P10 规划）：提议、限额与时间判断都基于 PostgreSQL，不依赖进程内状态或实例时钟。

## 理由

- 两阶段批准是唯一能让服务端确认“人已同意”的形态，且与无状态传输兼容。
- 以批准人身份执行，代理账号只需 `VIEW_PROJECT`（读取提议时的 head 还要 `VIEW_CHANGES`，`CAN_VIEW` 角色两者都有），符合最小权限；批准动作本身就是授权。
- 范围放在 API Key 上而不是用户上：同一个人可以同时持有自动化脚本用的 `FULL` Key 和代理用的 `PROPOSE` Key。
- 来源显式放进 `CommandContext`、只在 `ProjectHandle` 一处拼接：不改内核，不依赖线程绑定的隐式状态，嵌套调用总线时各层的来源互不影响。

## 被否决的选项

- **只用 elicitation**：见决策第 1 条。
- **以提议人身份执行**：代理账号必须拥有编辑权限，批准沦为形式；代理还可以直接调用 REST 写接口绕过确认。
- **提议人与批准人双重校验权限**：同样要求代理账号拥有编辑权限，与最小权限冲突。如果人希望更严格，可以在确认本 ADR 时改为此方案，卡片 P8-01 的执行器需要相应增加一次校验。
- **新增动作“批准提议”**：与原命令的动作重复，还要改 `Action.java` 与角色表。
- **拒绝与撤回合为一个命令、在处理器里判断“提议人或有编辑权限”**：动作之外的权限判断落到处理器里，与“权限只在总线校验”不符；拆成两个命令后，各自的动作都由总线校验。
- **在 `revisions` 表增加元数据列**：见决策第 4 条。
- **在内核 `ChangePipeline` 增加描述钩子，或用线程绑定的上下文传递来源**：前者为应用层需求修改内核；后者是隐式状态，嵌套与异步调用时容易出错。
- **`api_key_id` 用外键并在删除 Key 时置空**：置空后分不清“没有 Key”与“Key 已撤销”，泄露 Key 留下的提议仍可被批准。
- **批准时要求 head 等于提议时的 head**：活跃项目中提议很快全部作废；改为 `expectedHead` 只保证人看到的是最新状态。
- **不传范围时默认 `READ`**：更符合最小权限，但会改变现有接口的行为；人决定保持 `FULL`，由界面默认值与警告引导。
- **不加范围、只靠专用账号**：账号只有查看权限时提议仍然可用，但一旦误给了编辑权限，同一把 Key 就能直接写；范围让“能否绕过确认”不依赖于账号授权是否配置正确。

## 后果

- 新增 Modulith 模块 `proposal`（依赖 `bus`、`access`、`shared`）：提议存储、生命周期命令与执行器接口；`web` 实现各工具的执行器与 MCP 工具。`proposal` 不依赖 `ontology`：提议时的 head 由 `web` 中的工具读取后随命令传入。`proposal` 的批准处理器需要 `web` 中的执行器，不能单独用 `@ApplicationModuleTest` 测试，集成测试启动完整上下文。
- 新增两个编辑器 Flyway 迁移：提议表、`api_keys.scope`。
- `bus` 的 `CommandContext` 增加来源；`ontology` 中写修订的调用点统一经 `ProjectHandle`。
- Web 端新增“待批准的提议”面板与 API Key 范围选择；`docs/api/mcp.md` 增加写工具说明与安全说明。
- 首期没有提议的实时推送：Web 面板在打开工作区、获得焦点时刷新，并每 30 秒刷新一次待处理数。需要时再增加 SSE 事件。
