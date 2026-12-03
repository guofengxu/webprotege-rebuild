# 迁移包格式 v1

生产者：`wp-legacy-migrator`（P2）。消费者：`wp-app` 的 `migration` 模块（P3-10）。
两边只通过本格式交换数据，不共享代码（ADR-003）。

## 1. 目录结构

```
<输出目录>/
  users.json                       全部用户（不含密码）
  projects/
    <projectId>/
      manifest.json                项目元数据、本体登记表、统计、设置
      revisions.jsonl              每行一个修订，按修订号升序
      head.ofn-lines.gz            head 修订时的全部公理 / 注解 / 导入，每个物理行一条规范形式变更行（op 固定为 +，按 ADR-011 做行转义），按字符串排序
      forms.jsonl                  表单描述符（P6-71；导出始终写入，无数据则为空文件）
      form-selectors.jsonl         表单选择器（P6-71；导出始终写入，无数据则为空文件）
      discussion-threads.jsonl     实体讨论线程（P6-80；导出始终写入，无数据则为空文件）
      watches.jsonl                实体关注（P6-90；导出始终写入，无数据则为空文件）
      tags.jsonl                   项目标签目录（P6-98；导出始终写入，无数据则为空文件）
      entity-tags.jsonl            实体显式标签（P6-98；导出始终写入，无数据则为空文件）
      SHA256SUMS                   以上文件的 SHA-256（含 forms / form-selectors / discussion-threads / watches / tags / entity-tags）
  migration-report.json            迁移报告：成功 / 失败项目、警告、表单条数、讨论线程条数、标签条数
```

`formatVersion` 仍为 **1**（不升版）。旧包若缺少 `forms.jsonl` / `form-selectors.jsonl`，由消费者（P6-72）按“无表单”兼容；缺少 `discussion-threads.jsonl` 时由消费者（P6-81）按“无讨论”兼容；缺少 `watches.jsonl` 时由消费者（P6-91）按“无关注”兼容；缺少 `tags.jsonl` / `entity-tags.jsonl` 时由消费者（P6-99）按“无标签”兼容。生产者（本工具）始终写出这些文件。

## 2. `users.json`

```json
[
  { "username": "alice", "realName": "Alice", "email": "alice@example.com" }
]
```

## 3. `manifest.json`

```json
{
  "formatVersion": 1,
  "projectId": "2f0b8a6e-6c1e-4c2d-9a51-0b5e0c3c1d11",
  "exportedAt": "2026-11-05T08:00:00Z",
  "source": { "tool": "wp-legacy-migrator", "toolVersion": "0.1.0", "legacyDataDir": "/srv/webprotege" },
  "details": {
    "displayName": "Warehouse",
    "description": "",
    "owner": "alice",
    "inTrash": false,
    "createdAt": 1690000000000,
    "createdBy": "alice",
    "modifiedAt": 1700000000000,
    "modifiedBy": "bob"
  },
  "ontologies": [
    { "key": "o1", "ontologyIri": "http://example.org/wh", "versionIri": null },
    { "key": "o2", "ontologyIri": null, "versionIri": null }
  ],
  "stats": { "revisionCount": 412, "headRevision": 412, "changeCount": 58231 },
  "prefixes": { "wh": "http://example.org/wh#" },
  "entityCrudKitSettings": { "raw": { } },
  "displayNameSettings": { "raw": { } },
  "roleAssignments": [ { "username": "bob", "roles": ["CAN_EDIT"] } ]
}
```

- **本体登记表 `ontologies`**：按本体在修订日志中**首次出现的顺序**分配 key（`o1`、`o2`……）。命名本体用 `(ontologyIri, versionIri)` 识别；匿名本体每个分配一个独立的 key，`ontologyIri` 为 `null`。
- `entityCrudKitSettings`、`displayNameSettings`：原样保留 Mongo 文档（`raw`），由 P3-10 在导入时转换。转换规则在 P3-10 中写明。
- `roleAssignments`：把旧角色映射到 BS-10 的 MVP 角色，映射表由 P2-04 生成，无法映射的角色写入迁移报告的警告。

## 4. `revisions.jsonl`

每行一个 JSON 对象：

```json
{"rev":1,"user":"alice","ts":1690000000000,"desc":"Uploaded project","changes":["+\tAXIOM\to1\tDeclaration(Class(<http://example.org/wh#Pallet>))","+\tANNOTATION\to1\tAnnotation(<http://www.w3.org/2000/01/rdf-schema#comment> \"demo\")","+\tIMPORT\to1\t<http://example.org/other>"]}
```

- `changes` 中每个元素是 ADR-011 定义的**规范形式**变更行 `<op>\t<kind>\t<ontologyKey>\t<ofn>`，作为 JSON 字符串保存；字面量中的换行由 JSON 转义，不使用 ADR-011 的行转义。
- `ofn` 只要求能被 OWL API 4 和 5 解析为结构相同的对象，不要求两边渲染出的字符串逐字相同。
- `kind = AXIOM`：`ofn` 为单条公理，使用完整 IRI。
- `kind = ANNOTATION`：`ofn` 为单个本体注解 `Annotation(...)`。
- `kind = IMPORT`：`ofn` 为被导入本体的 IRI，用尖括号括起来。
- 修订号必须从 1 开始连续递增；出现空洞或乱序时，迁移工具报错退出。

## 5. `forms.jsonl` / `form-selectors.jsonl`（P6-71）

`forms.jsonl` 每行一个对象，按 `ordinal` 升序：

```json
{"formId":"11111111-1111-1111-1111-111111111111","ordinal":0,"formDescriptor":{"formId":"11111111-1111-1111-1111-111111111111","label":{"en":"Amino acid"},"fields":[]}}
```

- `formId`：UUID 字符串；与 `formDescriptor.formId` 一致。
- `ordinal`：非负整数；导出时按升序写出。
- `formDescriptor`：旧 Mongo `Forms.formDescriptor` 的 JSON 原样保留（含多态 `type` 字段）。

`form-selectors.jsonl` 每行一个对象：

```json
{"formId":"11111111-1111-1111-1111-111111111111","criteria":{"type":"CompositeCriteria","matchType":"ALL","criteria":[{"type":"EntityTypeIsOneOf","types":["Class"]}]}}
```

- `criteria`：旧 Mongo `FormSelectors.criteria` 原样保留。
- 首期运行时匹配器只认 `EntityTypeIsOneOf` / `SubClassOf`（及嵌套 `CompositeCriteria`）。导出时若 criteria 树含其它节点，写入 `migration-report.json` 的 **warning**（该选择器导入后不会命中任何实体）。
- `migration-report.json` 每个成功项目含 `formCount`、`formSelectorCount`。

**消费者（wp-app / P6-72）行为：**

- 两文件皆缺 → 跳过表单步骤（兼容旧包）；仅缺其一 → IC-9 失败。
- 若存在则校验行形状（UUID、`ordinal`、`formDescriptor` / `criteria` 对象），损坏 JSON → IC-9 失败；写入时先清后写，使库与包一致。
- 选择器 `formId` 不在 `forms.jsonl` 中 → **警告并跳过**该选择器（生产者 IC-9 对此失败；消费者更宽松）。
- 再扫描 criteria：含未支持节点 → 警告（语义与生产者 / P6-71 相同），仍写入选择器。
- 系统迁移路径，不经用户 `EDIT_FORMS`；不跑 MatchingEngine；不改修订日志。

不导出表单**值**（值在公理修订中）。

## 6. `discussion-threads.jsonl`（P6-80）

每行一个线程对象，按 `threadId` 升序。字段对齐旧 Morphia 集合 `EntityDiscussionThreads`，但 id 使用迁移包惯用名：

```json
{"threadId":"aaaaaaaa-1111-1111-1111-111111111111","entity":{"type":"Class","iri":"http://example.org/AminoAcid"},"status":"OPEN","comments":[{"id":"cccccccc-3333-3333-3333-333333333333","createdBy":"alice","createdAt":1690000000000,"updatedAt":null,"body":"First **comment**","renderedBody":"<p>First <strong>comment</strong></p>"}]}
```

| 字段 | Morphia / Mongo | 说明 |
|---|---|---|
| `threadId` | 文档 `_id`（`ThreadId` 字符串） | UUID |
| （不写 `projectId`） | `projectId` | 已由目录 `projects/<projectId>/` 表示 |
| `entity` | `entity`：`{type, iri}` | `type` 为 OWL API `EntityType.getName()`（`Class`、`ObjectProperty`、…）；与 Morphia `OWLEntityConverter` 一致 |
| `status` | `status` | `OPEN` / `CLOSED` |
| `comments[].id` | 嵌入评论的 `_id`（Java 字段 `id`） | UUID；mongoexport 可能写作 `_id`，生产者读 `_id` 或 `id` |
| `comments[].createdBy` | `createdBy` | 用户名字符串 |
| `comments[].createdAt` / `updatedAt` | 同名字段 | epoch millis；`updatedAt` 可 `null` |
| `comments[].body` | `body` | Markdown 原文 |
| `comments[].renderedBody` | `renderedBody` | 旧库已渲染 HTML，可 `null`；**生产者原样保留**。消费者（P6-81）须按 `body` 重渲并消毒，不得信任此 HTML |

`migration-report.json` 每个成功项目含 `discussionThreadCount`。

**消费者（wp-app / P6-81）行为：**

- 文件缺失 → 跳过讨论步骤（兼容旧包）；空文件视为零线程，仍先清后写。
- 若存在则按 IC-10 校验行形状（UUID、`entity.type`/`iri`、`status`、`comments` 字段）；损坏 JSON → IC-10 失败。
- 写入时先清后写，使库与包一致；保留 `threadId` / 评论 `id` / 时间 / 作者 / `body`。
- **`rendered_body` 一律**用 P6-82 `CommentRenderer` 对 `body` 重渲并消毒后写入；忽略源文件中的旧 `renderedBody`（旧库未消毒，禁止原样信任）。
- 系统迁移路径，不经用户讨论权限；不发讨论域事件；不改修订日志。

## 7. `watches.jsonl`（P6-90）

每行一个关注对象，按 `userId`、`entityIri`、`entityType` 升序。字段对齐旧 Morphia 集合 `Watches`，但实体展平为与 P6-84 `entity_watch` 相同的列名：

```json
{"userId":"alice","entityIri":"http://example.org/AminoAcid","entityType":"Class","watchType":"ENTITY"}
```

| 字段 | Morphia / Mongo | 说明 |
|---|---|---|
| （不写 `projectId`） | `projectId` | 已由目录 `projects/<projectId>/` 表示 |
| `userId` | `userId`（Morphia `UserId` 存用户名字符串） | 非空 |
| `entityIri` | `entity.iri` | 非空 IRI 字符串 |
| `entityType` | `entity.type` | OWL API `EntityType.getName()`：`Class`、`ObjectProperty`、`DataProperty`、`AnnotationProperty`、`NamedIndividual`、`Datatype` |
| `watchType` | `type` | `ENTITY` / `BRANCH` |

同一用户对同一实体至多一条（后出现的重复键写入 `migration-report.json` 警告并跳过，保留先出现的记录）。不导出 Morphia 自动 `_id`。

**消费者（wp-app / P6-91）行为：**

- 文件缺失 → 跳过关注步骤（兼容旧包）；空文件视为零关注，导入成功。
- 若存在：损坏 JSON / 非法 `watchType` / 缺字段 / 匿名个体（`entityIri` 以 `_:` 开头）/ `entityType` 不在上表 / IRI 非法（非绝对 IRI）/ 用户不在 `users` 表（在用户与项目导入**之后**检查，不为此创建账户）→ **警告、跳过该行并计数，整文件不失败**（比生产者 IC-11 宽松）。文件存在时仍须列入 `SHA256SUMS`（IC-1）。
- 写入时按唯一键 `(project_id, user_id, entity_iri, entity_type)` upsert（重复导入幂等，后写覆盖 `watchType`）；系统迁移路径，不经 `WATCH_CHANGES`；不发项目事件；不改修订日志。

## 8. `tags.jsonl` / `entity-tags.jsonl`（P6-98）

`tags.jsonl` 每行一个标签定义，按 `tagId` 升序。字段对齐旧 Jackson 集合 `Tags`，但 id 使用迁移包惯用名；`criteria` **原样拷贝** Mongo JSON 数组（保留 `match` 类型判别字段，不经 RootCriteria 注册表再序列化）：

```json
{"tagId":"11111111-1111-1111-1111-111111111111","label":"Deprecated","description":"Deprecated entities","color":"#ffffff","backgroundColor":"#f0f0f0","criteria":[{"match":"CompositeCriteria","matchType":"ANY","criteria":[{"match":"EntityIsDeprecated"}]}]}
```

| 字段 | Mongo `Tags` | 说明 |
|---|---|---|
| `tagId` | `_id`（`TagId` UUID 字符串） | UUID |
| （不写 `projectId`） | `projectId` | 已由目录 `projects/<projectId>/` 表示 |
| `label` | `label` | 非空；项目内唯一 |
| `description` | `description` | 字符串，可空 |
| `color` / `backgroundColor` | 同名字段 | 非空字符串（旧系统为 `#rrggbb`） |
| `criteria` | `criteria` | JSON 数组；缺省视为 `[]`；元素原样保留 |

`entity-tags.jsonl` 每行一个实体的显式标签列表，按 `entityIri`、`entityType` 升序。Morphia 集合 `EntityTags` 的 `entity` 展平为与 P6-92 `entity_tag` 相同的列名：

```json
{"entityIri":"http://example.org/AminoAcid","entityType":"Class","tagIds":["11111111-1111-1111-1111-111111111111"]}
```

| 字段 | Morphia / Mongo | 说明 |
|---|---|---|
| （不写 `projectId`） | `projectId` | 已由目录 `projects/<projectId>/` 表示 |
| `entityIri` | `entity.iri` | 非空 IRI 字符串 |
| `entityType` | `entity.type` | OWL API `EntityType.getName()`：`Class`、`ObjectProperty`、`DataProperty`、`AnnotationProperty`、`NamedIndividual`、`Datatype` |
| `tagIds` | `tags[]`（`TagId` 字符串） | UUID 列表；只保留本项目 `tags.jsonl` 中仍存在的 id（孤儿 id 写入 `migration-report.json` 警告并跳过） |

同一项目 `tagId` / `label` 重复、同一实体重复行：后出现的写入警告并跳过，保留先出现的记录。不导出 Morphia 自动 `_id`。`migration-report.json` 每个成功项目含 `tagCount`、`entityTagCount`。

**消费者（wp-app / P6-99）行为：**

- 两文件皆缺 → 跳过标签步骤（兼容旧包）；仅缺其一 → IC-12 失败。
- 空文件视为零标签，仍先清后写。
- 若存在则按 IC-12 校验行形状；损坏 JSON → IC-12 失败。写入 `project_tag` / `entity_tag`；`criteria` jsonb 原样入库且**不**求值。
- 系统迁移路径，不经 `EDIT_PROJECT_TAGS` / `EDIT_ENTITY_TAGS`；不发标签域事件；不改修订日志。

## 9. 校验规则（P2、P3-10 都要实现）


| 编号 | 规则 |
|---|---|
| IC-1 | `SHA256SUMS` 与文件内容一致（新包覆盖 `forms.jsonl` / `form-selectors.jsonl` / `discussion-threads.jsonl` / `watches.jsonl` / `tags.jsonl` / `entity-tags.jsonl`） |
| IC-2 | `formatVersion == 1` |
| IC-3 | 修订号连续，且 `stats.headRevision` 等于最后一行的 `rev` |
| IC-4 | 所有变更的条数之和等于 `stats.changeCount` |
| IC-5 | 每个 `ontologyKey` 都在 `ontologies` 中登记过 |
| IC-6 | 每个 `ofn` 都能被解析，失败时报告修订号和变更序号 |
| IC-7 | 新系统重放全部修订后的内容，与 `head.ofn-lines.gz` 用 OWL API 5 解析出的内容**按 OWL 对象结构相等**（不比较渲染后的字符串，因为 OWL API 4 和 5 的渲染细节可能不同） |
| IC-8 | 每个本体中各类公理（按 `AxiomType`）的数量，与 `head.ofn-lines.gz` 中的统计一致；不一致时报告差异最大的前 20 个公理类型 |
| IC-9 | 若存在表单二文件：二者须同时存在；每行 `formId` 为 UUID；`forms.jsonl` 有整数 `ordinal` 与对象 `formDescriptor`；`form-selectors.jsonl` 有对象 `criteria`。二者皆缺视为旧包（跳过本条）。生产者还要求选择器 `formId` 出现在 `forms.jsonl`；消费者对孤儿选择器警告并跳过（见上） |
| IC-10 | 若存在 `discussion-threads.jsonl`：每行有 UUID `threadId`、对象 `entity`（`type` 为 OWL `EntityType.getName()`、非空 `iri`）、`status` 为 `OPEN`/`CLOSED`、数组 `comments`；每条评论有 UUID `id`、非空 `createdBy`/`body`、整数 `createdAt`，可选整数或 `null` 的 `updatedAt`，以及字符串或 `null` 的 `renderedBody`。文件缺失视为旧包（跳过本条） |
| IC-11 | 若存在 `watches.jsonl`：每行有非空 `userId`、非空 `entityIri`、`entityType` 为 OWL `EntityType.getName()`、`watchType` 为 `ENTITY`/`BRANCH`；(userId, entityIri, entityType) 不重复。文件缺失视为旧包（跳过本条）。生产者按此失败；消费者对非法行警告并跳过（见上） |
| IC-12 | 若存在标签二文件：二者须同时存在；`tags.jsonl` 每行 `tagId` 为 UUID 且不重复、`label` 非空且文件内唯一、`description` 为字符串、`color` / `backgroundColor` 非空字符串、`criteria` 为数组。`entity-tags.jsonl` 每行有非空 `entityIri`、`entityType` 为 OWL `EntityType.getName()`、`tagIds` 为 UUID 数组且每项出现在 `tags.jsonl`；(entityIri, entityType) 不重复。二者皆缺视为旧包（跳过本条） |

`head.ofn-lines.gz` 由迁移工具在 OWL API 4 下重放全部修订后输出（P2-05），它是 IC-7、IC-8 的比对基准。
