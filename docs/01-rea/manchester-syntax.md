# Manchester 语法编辑逆向分析

对象：`../webprotege` 中“用 Manchester 语法查看与编辑实体描述”的功能（旧 portlet `portlets.owl.EntityDescriptionEditor`，标题 “OWL Entity Description Editor”）。方法见 `README.md`（五层）。本文件只写结论与出处；可测行为见 `behavior-specs.md` 的 BS-25 ~ BS-29。

路径缩写：`LEG` / `LEG_SHARED` / `LEG_TEST` 同 `behavior-specs.md`；客户端为
`LEG_CLIENT = ../webprotege/webprotege-client/src/main/java/edu/stanford/bmir/protege/web/client`。

规模（约）：server-core `mansyntax/` 6 个类 + `mansyntax/render/` 68 个类（另有 `mansyntax.css`）；`server/frame/` 中 4 个处理器；shared `frame/` 中 12 个动作 / 结果 / 错误类；client `frame/` 中 7 个类。旧工程依赖 OWL API 4.5.13，新工程为 5.5.1（ADR-003）。

---

## 1. 边界与上下文

| 边界 | 内容 |
|---|---|
| 对内 | 把一个实体的 Frame（与该实体相关的公理）渲染为 Manchester 文本；把用户改过的文本解析回（本体, 公理）对，差分后作为一次修订提交 |
| 对外入口 | GWT RPC 四个动作：取得、检查、保存、补全（`LEG_SHARED/frame/*ManchesterSyntaxFrame*Action.java`）；没有 REST |
| 不越界 | 不另存文本；文本只是公理的一种视图。不替代结构化 Frame 编辑器（另一个 portlet）。只读的 HTML 描述浏览（`portlets.owl.EntityDescriptionBrowser`）走 `render/` 子包，与编辑无关 |
| 权限切分 | 检查：`VIEW_PROJECT`；保存：`EDIT_ONTOLOGY`；取得与补全没有声明专门的动作，只受项目访问控制约束（`LEG/dispatch/AbstractProjectActionHandler.java` 默认返回 `null`） |

与新工程：结构化 Frame 读写（P3-15 ~ P3-18、P4-09 ~ P4-22）已提供 `from` / `to` 乐观编辑（409 `FRAME_CHANGED`）与 `ChangePipeline`；Manchester 保存必须复用同一写路径，不另开写路径。

---

## 2. 静态结构

### 2.1 服务端 `LEG/mansyntax/`

| 类 | 职责 |
|---|---|
| `ManchesterSyntaxFrameParser` | 用 OWL API 的 `ManchesterOWLSyntaxFramesParser` 解析整段文本，返回 `Set<OntologyAxiomPair>`；`getParseError` 把 `ParserException` 转成行、列、当前记号、期望的实体类型 |
| `WebProtegeOWLEntityChecker` | 名称 → 实体：先查请求带来的临时实体（按名称），再查 `DictionaryManager.getEntities(短名)`，按类型过滤后取第一个；去掉名称两端的单引号 |
| `ShellOntologyChecker` / `ShellOwlOntology` | 解析 `[in 本体短名]`：按本体 IRI 短名（忽略大小写）找项目中的本体；`ShellOwlOntology` 只实现 `getOntologyID`、`equals`、`hashCode`，用来骗过解析器 |
| `ManchesterSyntaxChangeGenerator` | `ChangeListGenerator`：解析 from 与 to 两段文本，差分成变更；解析失败时把错误放进结果，不抛出；修订描述为 `Edited description of <显示名>.`，用户说明非空时换行追加 |
| `OntologyAxiomPairChangeGenerator` | 差分：from 有 to 无 → `RemoveAxiom`（落在 from 对中的本体）；to 有 from 无 → `AddAxiom`（落在 to 对中的本体） |

另有 `LEG/shortform/EscapingShortFormProvider.java`：渲染时把显示名交给 `ShortFormQuotingUtils.getQuotedShortForm` 加引号。

### 2.2 动作一览

| 动作 | 字段 | 处理器 | 结果 |
|---|---|---|---|
| 取得 `GetManchesterSyntaxFrameAction` | projectId、subject | `LEG/frame/GetManchesterSyntaxFrameActionHandler.java` | 主体的显示数据 + 文本 |
| 检查 `CheckManchesterSyntaxFrameAction` | subject、from、to、freshEntities | `CheckManchesterSyntaxFrameActionHandler.java` | `UNCHANGED` / `CHANGED` / `ERROR` + 可选错误 |
| 保存 `SetManchesterSyntaxFrameAction` | subject、fromRendering、toRendering、freshEntities、可选 commitMessage | `SetManchesterSyntaxFrameActionHandler.java` | 事件列表 + 重新渲染的文本；解析失败抛 `SetManchesterSyntaxFrameException` |
| 补全 `GetManchesterSyntaxFrameCompletionsAction` | subject、syntax、from（光标偏移）、fromPos（行列）、freshEntities、entityTypeSuggestLimit | `GetManchesterSyntaxFrameCompletionsActionHandler.java` | 候选列表（文本、显示文本、样式、替换范围） |

错误对象 `ManchesterSyntaxFrameParseError`：`message`、`line`、`col`、`token`、`expectedEntityTypes`。

### 2.3 客户端 `LEG_CLIENT/frame/`

- `ManchesterSyntaxFrameEditorImpl`：基于 GWTCodeMirror（CodeMirror 的 GWT 封装）的编辑器，带语法高亮与补全弹出框。
- `ManchesterSyntaxFrameEditorPresenter`：停止输入 500 ms 后发检查；结果为 `CHANGED` 时显示“应用”栏；应用时可选输入提交说明；无 `EDIT_ONTOLOGY` 时编辑器只读；保存成功后（可选）用服务端重新渲染的文本替换编辑器内容。
- `ManchesterSyntaxFrameEditorErrorMessageViewImpl`：显示错误；当前记号可能是未知名称时，按期望的实体类型显示“创建为类 / 对象属性 / 数据属性 / 注解属性 / 个体 / 数据类型”按钮。点击后客户端生成临时实体（`DataFactory.getFreshOWLEntity`），加入 freshEntities 并重新检查。

### 2.4 `render/` 子包（68 个类，与编辑无关）

服务于只读的 HTML 描述浏览 portlet（`LEG_CLIENT/renderer/OWLEntityDescriptionBrowserPortletPresenter.java`，动作 `GetEntityHtmlRenderingAction`）和实体浏览文本（`GetEntityRenderingAction`）。编辑器的取得处理器只用到其中的 `OwlOntologyFacade`（用项目索引冒充 `OWLOntology`）。替代评估见第 8 节。

---

## 3. 动态行为

### 3.1 取得（读）

1. 为项目中每个本体构造一个 `OwlOntologyFacade`（索引外壳），作为导入闭包。
2. 用 OWL API 自带的 `ManchesterOWLSyntaxFrameRenderer(本体集合, writer, EscapingShortFormProvider)` 渲染主体，`setRenderExtensions(true)`，本体名用 `OntologyIRIShortFormProvider`。
3. 返回文本与主体显示数据。

打开扩展后，渲染器会输出 `SuperClassOf:` 等反向区段，并在每个区段后标注 `[in 本体短名]`。

### 3.2 检查

用 from（客户端载入时的文本）与 to（当前编辑框文本）构造 `ManchesterSyntaxChangeGenerator` 并生成变更：解析失败 → `ERROR` + 错误；变更为空 → `UNCHANGED`；否则 `CHANGED`。不写修订。

### 3.3 保存（写）

1. `AbstractProjectChangeHandler` 在项目写锁下调用生成器：解析 from 与 to，按（本体, 公理）对差分。
2. 解析失败：结果里带错误，处理器抛 `SetManchesterSyntaxFrameException`，客户端显示 “Could not apply changes due to invalid syntax”。
3. 成功：变更经临时实体重命名（BS-05）后提交为一次修订；处理器重新执行“取得”，返回新文本。

### 3.4 补全

在光标处截断文本、追加 `\u0000` 后故意解析，从 `ParserException` 读出期望的关键字、实体类型、本体名，再按光标前的词前缀过滤。**实体候选自 2020-07-15 的提交 “Compilable, but some functionality is broken” 起直接 `throw new RuntimeException()`**（原实现被注释掉），只要期望实体名，补全请求就失败；关键字与本体名候选仍可用。`getWordEnd` 也有循环变量误用（始终检查 `from` 处字符）。

### 3.5 并发

旧系统保存**不**校验 from 是否仍等于服务器当前的 Frame：只是把 from 与 to 的差分应用到当前状态。别人在此期间改过同一实体时，删除可能落空（公理已不在），新增照常写入，用户不会得到提示。
**新系统**：保存时在生成锁内校验 from，不符返回 409 `FRAME_CHANGED`，与结构化 Frame 编辑一致（BS-28）。

---

## 4. 数据与状态

| 状态 | 内容 | 迁移 |
|---|---|---|
| 本体公理 | 文本的唯一真源 | 已由修订迁移覆盖 |
| 修订描述 | `Edited description of X.` + 可选说明 | 随修订迁移 |
| 持久化的文本 / 草稿 | 无 | 无 |

没有新表，不需要 Flyway。

---

## 5. 演进证据

- `mansyntax/` 的提交：2018 年 5 次、2019 年 14 次、2020 年 4 次。2019-08 的 “Removed direct ontology access …” 系列提交把解析器与本体检查器改为索引外壳（`ShellOntologyChecker`、`ShellOwlOntology`、`OwlOntologyFacade`），与 `README.md` 第 5 节“用细粒度索引替换 `OWLOntology`”的大重构一致。
- 2020-07-15 “Compilable, but some functionality is broken” 之后补全的实体候选失效，此后再无修复提交：补全在旧系统末期实际不可用。
- `render/` 是早期为 HTML 浏览做的整套自绘渲染；编辑器本身一直用 OWL API 自带的帧渲染器。

---

## 6. 本质约束与偶然实现

| 类别 | 内容 | 新工程 |
|---|---|---|
| 本质 | 文本是公理的视图；保存 = 解析两段文本 → 公理差分 → 一次修订 | **继承**（BS-25、BS-27） |
| 本质 | 名称按显示名解析；未知名称可以当场“创建为某类型”，走临时实体 | **继承**（BS-26，复用 BS-05 临时 IRI 与 `ChangePipeline` 铸造） |
| 本质 | 解析错误带行、列、记号与期望的实体类型，客户端据此定位 | **继承**，补上偏移量与关键字（BS-29） |
| 本质 | 修订描述 `Edited description of X.` + 可选说明 | **继承** |
| 偶然 | GWT RPC、GWTCodeMirror、索引外壳 `OwlOntologyFacade` / `ShellOwlOntology` | REST；首期用普通多行输入框；渲染用临时视图本体 |
| 偶然 | 打开渲染扩展（反向区段 + `[in 本体]`），并依赖 OWL API 4 一次渲染多个本体 | 首期不打开扩展；OWL API 5 只能渲染一个本体，改为合并视图（第 7 节） |
| 偶然 | 检查以客户端 pristine 为基准 | 新系统以服务器当前 Frame 为基准（BS-27） |
| 缺陷 | 保存不校验 from，别人的修改被静默合并或删除落空 | **必须修复**（BS-28） |
| 缺陷 | 同名实体取 `findFirst`，解析结果取决于字典顺序 | 有歧义时报错并列出候选（BS-26） |
| 缺陷 | 文本可以写别的实体的 Frame（`Class: B …`），修订描述却写“编辑了 A” | 拒绝与主体无关的公理（BS-27） |
| 缺陷 | 补全的实体候选抛 `RuntimeException`；`getWordEnd` 循环变量误用 | 补全不进入首期；第二期重写，不移植旧代码 |

---

## 7. OWL API 5.5.1 实测结论（2026-12-10 初测，2026-12-11 复核）

用新工程 `wp-kernel` 的依赖（`owlapi-distribution` 5.5.1，类路径取自 `./mvnw -pl :wp-kernel dependency:build-classpath`）编写临时程序验证，程序不入库；结论直接写进 BS-25 ~ BS-29。2026-12-11 复核了第 2 ~ 10 条，并补充了第 8 条的文本末尾记号：

1. `ManchesterOWLSyntaxFramesParser`、`ManchesterOWLSyntaxFrameRenderer` 都在已有依赖中，**不需要新的后端依赖**。
2. `ManchesterOWLSyntaxFrameRenderer` 传入多个本体时抛 `OWLRuntimeException: Can only render one ontology`。旧系统一次渲染全部本体的做法在 OWL API 5 下不可行；改为把主体在各本体中的候选公理复制进一个临时视图本体后渲染。
3. `writeFrame(entity)` 返回本次写出的公理集合，可以直接作为“当前 Frame 公理集”（BS-25、BS-28）。
4. `setRenderExtensions(false)` 时不输出反向区段（`SuperClassOf:` 等），也不输出 `[in 本体]`；打开时两者都输出。
5. 解析器为每个 Frame 头（`Class: A`）产生一条 `Declaration` 公理；同一段文本可以有多个 Frame，包括别的主体的 Frame（`Class: B …`），结果合并。
6. `[in X]` 对其后同一区段列表中的所有项生效。本体检查器返回 `null` 时报错，`isOntologyNameExpected()` 为真。
7. 名称交给实体检查器时**带着**单引号（`'Alpha beta'`）；`<完整 IRI>` 不被解析器直接处理，也交给实体检查器；`owl:Thing` 同样交给检查器；`xsd:string` 等内置数据类型与 `rdfs:label` 等内置注解属性由解析器自己识别。解析器会把字面量记号（`"x"`）也拿去试探实体名，检查器必须对其返回 `null`。
8. `ParserException`：`getLineNumber()` 从 1 起；`getColumnNumber()` 从 0 起（行内偏移）；`getStartPos()` 是全文从 0 起的字符偏移；另有 `getCurrentToken()`、`getExpectedKeywords()`、`is*NameExpected()`。例：第 3 行为 `      Zzz`（6 个空格）时，`Zzz` 处报错为行 3、列 6，`getStartPos()` 等于前两行长度加 6。到达文本末尾时 `getCurrentToken()` 为 `ManchesterOWLSyntaxTokenizer.EOF`，5.5.1 中是 `|EOF|`（不是 `<EOF>`）；解析器也会拿 `|EOF|` 询问实体检查器。
9. 文本以 `p some` 结尾（缺少填充项）时**不报错**，解析为 `p some owl:Thing`。新系统不做特殊处理，由测试钉住，保存后重新渲染的文本会显示补出的 `owl:Thing`。
10. 未打开扩展时，单本体的 render → parse 往返得到与 `writeFrame` 返回值相同的公理集（另加主体的 `Declaration`）。复核用例包含带空格、以单引号包围的显示名（`'Alpha one'`）、注解断言、带公理注解的 `SubClassOf` 与基数限制。

---

## 8. 旧渲染器替代评估

| `render/` 中的类（68） | 用途 | 新工程 |
|---|---|---|
| Frame 级：`ManchesterSyntaxEntityFrameRenderer`、`FrameRenderer`、`FrameSectionRenderer`、`AbstractSectionRenderer`、`AbstractOWLAxiomItemSectionRenderer`、五个 `*FrameRenderer`（10） | 按实体类型组织 HTML 区段 | 由 OWL API 5 `ManchesterOWLSyntaxFrameRenderer` 替代（纯文本） |
| 区段：`Class*`（3）、`ObjectProperty*`（8）、`DataProperty*`（6）、`AnnotationProperty*`（3）、`NamedIndividual*`（4）、`AnnotationsSectionRenderer`、`OntologyAnnotationsSectionRenderer`（26） | 每个 Manchester 区段一个渲染器 | 同上，OWL API 帧渲染器自带全部区段 |
| 对象与字面量：`ManchesterSyntaxObjectRenderer`、`LiteralRenderer`、`MarkdownLiteralRenderer`、`Bracketing`、`PrettyPrint`（5） | 表达式与字面量的 HTML 输出 | 文本输出由 OWL API 替代；Markdown 字面量渲染不做 |
| 样式：`ItemStyleProvider`、`DefaultItemStyleProvider`、`LiteralStyle`、`NestedAnnotationStyle`、`HighlightedEntityChecker` 及 Null 实现、`DeprecatedEntityChecker` 及实现与 Null 实现、`EntityIRIChecker` 及实现、`RenderableFormat`、`HasDefaultLanguage`、`HasGetRendering`、`AnnotationPropertyComparatorImpl`、`IRIOrdinalProvider`（16）与 `mansyntax.css` | 高亮、弃用标记、排序与 CSS | 不移植；第二期如引入代码编辑器组件，高亮在客户端做 |
| 链接：`HttpLinkRenderer`、`DefaultHttpLinkRenderer`、`NullHttpLinkRenderer`、`PlainLinkRenderer`、`ImageLinkRenderer`、`WikipediaXRefLinkRenderer`、`LinkRendererPlugin`、`LinkInfo`（8） | HTML 中把 IRI / 交叉引用渲染成链接或图片 | 不移植（只读 HTML 浏览不在 P7 范围） |
| 处理器：`GetEntityHtmlRenderingActionHandler`、`GetEntityRenderingActionHandler`（2） | 只读 HTML 描述、实体浏览文本 | 前者不移植；后者已由新工程的 `EntityNode`（显示名）覆盖 |
| `OwlOntologyFacade`（1） | 用索引冒充 `OWLOntology` 供渲染器使用 | 由“临时视图本体”替代（BS-25） |

结论：首期**不移植** `render/` 中任何一个类；编辑所需的渲染全部由 OWL API 5 自带的帧渲染器完成。

---

## 9. 与现有新工程能力的衔接

| 能力 | 衔接点 |
|---|---|
| 显示名称 | `wprebuild.kernel.shortform.DisplayNameView`（BS-09）只有实体 → 名称；解析需要名称 → 实体的反查（P7-01） |
| 临时实体 | `FreshEntityIri`（BS-05）；`ChangePipeline` 在生成后自动铸造正式 IRI、补声明与标签、检查创建权限（`DefaultFreshIriMinter`） |
| 写路径 | `ChangePipeline.apply(user, generator)`；生成器在生成锁内读取当前状态 |
| 乐观并发 | `AbstractFrameUpdateGenerator` 的 from 校验与 `FRAME_CHANGED`；内核异常在应用层映射为 `ConflictException`（同 `FormDataChangedException` 的做法） |
| 新增公理落点 | `AbstractFrameUpdateGenerator` 的目标本体规则：只动过一个本体时落在该本体；否则落在已含该 Frame 公理的第一个本体；都没有时落在项目设置的目标本体 |
| 渲染 | 已有 `FrameRendering.manchester`、`RevisionDiffRenderer` 用 `ManchesterOWLSyntaxOWLObjectRendererImpl` + 显示名渲染单条公理，但不加引号，不能用于可解析的文本 |
| Web | `useFrameEditor<F>`（Edit / Apply / 409 冲突）可直接以 `F = string` 复用；详情标签页通过 `features/**/register.ts` 自动注册 |

---

## 10. 测试锚点（移植断言时优先）

- 解析与本体定位：`LEG_TEST/mansyntax/ManchesterSyntaxFrameParser_TestCase.java`（无 `[in]` 落默认本体、有 `[in]` 落指定本体；新系统首期不支持 `[in]`，只移植前者）。
- 六种实体类型渲染不报错：`LEG_TEST/frame/OwlOntologyFacade_ManchesterSyntaxAxioms_TestCase.java`（新系统首期覆盖其中五种，数据类型除外）。
- 动作字段非空校验：`../webprotege/webprotege-shared/src/test/java/edu/stanford/bmir/protege/web/shared/frame/SetManchesterSyntaxFrameAction_TestCase.java`。
