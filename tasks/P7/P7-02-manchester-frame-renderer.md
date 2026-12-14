---
id: P7-02
title: 内核：Manchester Frame 文本的渲染与名称写法（BS-25）
phase: P7
module: wp-kernel
type: impl
size: M
work_type: kernel
ecc_extra: [rea]
status: done
depends_on: [P7-01]
---

# P7-02 Manchester Frame 渲染

## 目标
内核可以把项目中一个实体的 Frame 渲染为可再解析的 Manchester 文本，同时给出这段文本对应的公理集 F(s)；只复制主体处于 Frame 位置的公理，被大量引用的实体也不会整批复制。

## 参考
- BS-25（渲染、预筛选、超长文本、规范化、名称写法）；`docs/01-rea/manchester-syntax.md` 第 7 节（OWL API 5.5.1 实测结论）、第 8 节；ADR-003
- P7-01：`DisplayNameView.entitiesNamed`
- 旧出处：`LEG/frame/GetManchesterSyntaxFrameActionHandler.java`、`LEG/shortform/EscapingShortFormProvider.java`
- 测试锚点：`LEG_TEST/frame/OwlOntologyFacade_ManchesterSyntaxAxioms_TestCase.java`

## 产出
新包 `wprebuild.kernel.mansyntax`：
- `ManchesterNames`：BS-25 名称写法的 `ShortFormProvider` 实现，构造参数为 `DisplayNameView`；关键字集合取自 OWL API `ManchesterOWLSyntax` 枚举（去掉结尾冒号，忽略大小写）。
- `ManchesterFrameRenderer`：
  - `RenderedFrame render(ProjectOntologies ontologies, DisplayNameView names, OWLEntity subject)`；`record RenderedFrame(String text, Set<OWLAxiom> axioms, boolean tooLarge)`：`axioms` 即 F(s)（`writeFrame` 的返回值），`text` 已规范化，`tooLarge` 为 `text.length() > 200_000`。主体类型不在首期五种之内时抛 `IllegalArgumentException`。
  - `Set<OWLAxiom> framed(Collection<OWLAxiom> axioms, OWLEntity subject, DisplayNameView names)`：把给定公理与主体的 `Declaration` 放进临时视图本体渲染，返回 `writeFrame` 的返回值（P7-03 用它判定与主体无关的公理，BS-27）。
  - `String renderAxiom(OWLAxiom axiom, DisplayNameView names)`：单条公理的 Manchester 文本，名称写法同上（BS-27 的 `foreignAxiom`）。
- 测试：
  - `BS25_ManchesterFrameRenderTest`：五种主体渲染不报错；多本体中的公理合并到一段文本；规范化；名称写法四种情况（含与内置前缀名相同、关键字带冒号、含 `:` `#` 的显示名）；不输出 `SuperClassOf:` 与 `[in …]`；`tooLarge`；`renderAxiom`。
  - `BS25_ManchesterPrefilterPropertyTest`（jqwik）：随机项目状态（主体出现在 `SubClassOf` 两侧、嵌套表达式、`EquivalentClasses` / `DisjointClasses` / `DisjointUnion` 任一操作数位置、注解断言、公理注解），预筛选后 F(s) 与复制全部候选公理时 `writeFrame` 的返回值相同。
  - `BS25_ManchesterRenderCostTest`：被 20 000 条 `SubClassOf(X, s)` 与 20 000 条 `SubClassOf(Y, p some s)` 引用的类，复制进视图本体的公理数不超过 |F(s)| + 16（通过包内可见的计数钩子断言，不靠计时）。

## 实现要点
- OWL API 5 的 `ManchesterOWLSyntaxFrameRenderer` 只接受一个本体（实测抛 `Can only render one ontology`）：每次渲染用临时视图本体，候选公理为 `referencingAxioms(subject)` ∪ `annotationAssertions(subject.getIRI())`，再按公理类型做预筛选（BS-25，必须实现）。不要暴露 `ProjectOntologies` 内部的 `OWLOntology`，也不要移植旧 `OwlOntologyFacade`。
- 视图本体不要每次调用 `OWLManager.createOWLOntologyManager()`（它会实例化全部解析器与存储器工厂）：用只带内存本体工厂的轻量管理器，数据工厂用 `ontologies.dataFactory()`。
- 只读复制，不修改 `ProjectOntologies`；读锁或生成锁由调用方持有。
- 已有的 `FrameRendering.manchester`、`RevisionDiffRenderer` 不加引号，不能用来产生可解析文本；本卡不改动它们（它们在 wp-app 中）。
- 规范化只动空白，不改记号。

## ECC 技能
工作项类型：`kernel` —— 内核领域代码（wp-kernel，纯 Java + OWL API 5）；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-02` 查看。

- 开工前加载的 skill：`java-coding-standards`、`tdd-workflow`、`hexagonal-architecture`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`type-design-analyzer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-kernel test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS25_ManchesterFrameRenderTest,BS25_ManchesterPrefilterPropertyTest,BS25_ManchesterRenderCostTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 解析、名称解析、错误与往返测试（P7-03）；差分与落点（P7-04）；命令与 REST；补全；渲染扩展与 `[in 本体]`；数据类型主体。

## 执行记录
- 日期：2026-12-14
- 分支：feature/p7-02-manchester-frame-renderer
- 测试：2026-12-13T23:58:35+08:00 通过（3 项）
- 实际改动：Added ManchesterNames and ManchesterFrameRenderer. Frames use OWL API 5 on a prefiltered in-memory view; names follow BS-25 quoting. Annotation-property Domain/Range stay in the prefilter.
- 偏差：无
- 审查：java-reviewer, type-design-analyzer, silent-failure-hunter
