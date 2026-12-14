---
id: P7-03
title: 内核：Manchester Frame 文本的解析、名称解析与错误位置（BS-25、BS-26、BS-29）
phase: P7
module: wp-kernel
type: impl
size: M
work_type: kernel
ecc_extra: [rea]
status: done
depends_on: [P7-02]
---

# P7-03 Manchester Frame 解析

## 目标
内核可以把 Manchester 文本解析回公理集：名称按显示名解析，临时实体按请求构造，与主体无关的公理被单独列出；语法错误、歧义名称与过深嵌套都给出带位置的错误。

## 参考
- BS-25（解析、往返不变量）、BS-26、BS-27（与主体无关的公理的定义）、BS-29；`docs/01-rea/manchester-syntax.md` 第 7 节
- P7-01：`DisplayNameView.entitiesNamed`；P7-02：`ManchesterFrameRenderer`（`render`、`framed`、`renderAxiom`）、`ManchesterNames`；BS-05：`wprebuild.kernel.iri.FreshEntityIri`
- 旧出处：`LEG/mansyntax/ManchesterSyntaxFrameParser.java`、`WebProtegeOWLEntityChecker.java`
- 测试锚点：`LEG_TEST/mansyntax/ManchesterSyntaxFrameParser_TestCase.java`（只移植“无 `[in]` 落默认本体”）

## 产出
包 `wprebuild.kernel.mansyntax`：
- `record FreshEntityRequest(String name, EntityType<?> type)`：构造时校验名称非空、类型属于首期五种，违反时抛 `IllegalArgumentException`（请求层另行校验，BS-27）；静态方法 `IRI temporaryIri(String langTag)` 按 BS-26 第 1 条构造临时 IRI（`discriminator` 固定为 `manchester`，没有父 IRI）。
- `ManchesterFrameParser`：`ParsedFrame parse(String text, OWLEntity subject, ProjectOntologies ontologies, DisplayNameView names, List<FreshEntityRequest> fresh, String langTag)`：
  - 解析前按 BS-29 扫描嵌套深度；
  - 实体检查器按 BS-26（含字面量与 `|EOF|` 返回空、重名记下候选）；本体检查器对任何名称返回 `null`；
  - `fresh` 中名称重复（不论类型）时抛 `IllegalArgumentException`；
  - `record ParsedFrame(Set<OWLAxiom> axioms, List<OWLAxiom> foreign)`：`axioms` 已去掉主体自己的 `Declaration`；`foreign` 为 `axioms` ∖ `ManchesterFrameRenderer.framed(axioms, subject, names)`，按 `OWLObject` 自然顺序排序（BS-27；是否拒绝由 P7-04 决定）。
- `ManchesterSyntaxException`（运行时异常）携带 `record ManchesterSyntaxError(int line, int column, int offset, Optional<String> token, List<EntityType<?>> expectedEntityTypes, List<String> expectedKeywords, List<OWLEntity> ambiguousEntities, boolean ontologyLocator, String message)`，字段规则见 BS-29。
- 测试：
  - `BS25_ManchesterRoundTripPropertyTest`（jqwik）：BS-25 往返不变量，显示名与公理形状的覆盖范围按 BS-25。
  - `BS26_ManchesterNameResolutionTest`：临时实体优先于同名实体；`<IRI>` 只认签名中的实体；内置前缀名；重名不解析并记下候选；字面量记号与 `|EOF|` 返回空，即使有实体的显示名恰好等于它们；临时实体名称重复（同名不同类型也算）或类型为数据类型时抛 `IllegalArgumentException`；临时 IRI 带 `langTag`。
  - `BS27_ManchesterForeignAxiomTest`：主体自己的注解断言与公理注解不算无关；`Class: B …` 的公理与 `Declaration(B)`、Frame 头类型与主体不符、主体只出现在嵌套表达式里的公理算无关；`foreign` 的顺序确定。
  - `BS29_ManchesterSyntaxErrorTest`：行、列从 1 起；`offset` 与 `getStartPos()` 一致；末尾出错时记号为空、`message` 中的 `|EOF|` 换成 `end of description`；关键字记号没有期望类型；`[in X]` → `ontologyLocator`；`p some` 结尾解析为 `p some owl:Thing`；嵌套 101 层报错且不调用解析器，引号内的括号不计。

## 实现要点
- 解析器为每个 Frame 头产生 `Declaration`（实测）：主体自己的去掉，别的实体的留在 `axioms` 中，由 `framed` 判为无关。
- 解析结果中的本体归属一律丢弃；默认本体用临时视图本体或空外壳。
- 只读，不修改 `ProjectOntologies`；读锁或生成锁由调用方持有。
- 歧义候选要按期望类型过滤后再报告（BS-29 `ambiguousEntities`）。

## ECC 技能
工作项类型：`kernel` —— 内核领域代码（wp-kernel，纯 Java + OWL API 5）；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-03` 查看。

- 开工前加载的 skill：`java-coding-standards`、`tdd-workflow`、`hexagonal-architecture`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`type-design-analyzer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-kernel test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS25_ManchesterRoundTripPropertyTest,BS26_ManchesterNameResolutionTest,BS27_ManchesterForeignAxiomTest,BS29_ManchesterSyntaxErrorTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 渲染与名称写法（P7-02）；from 校验、差分、落点与检查结果（P7-04）；命令与 REST；补全；`[in 本体]`；按其它语言的标签解析名称。

## 执行记录
- 日期：2026-12-14
- 分支：feature/p7-03-manchester-frame-parser
- 测试：2026-12-14T10:19:01+08:00 通过（3 项）
- 实际改动：内核解析 Manchester Frame 文本：按临时实体、IRI、内置前缀名、唯一显示名解析实体；去掉主体 Declaration；列出与主体无关的公理；语法错误带行列偏移与嵌套深度。
- 偏差：ManchesterSyntaxError 做成顶层 record，供后续检查/DTO 在不抛异常时携带；temporaryIri 做成实例方法，因为需要请求中的名称。
- 审查：java-reviewer, type-design-analyzer, silent-failure-hunter
