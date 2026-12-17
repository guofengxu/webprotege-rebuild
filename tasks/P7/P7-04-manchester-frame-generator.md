---
id: P7-04
title: 内核：Manchester Frame 变更生成器、检查与落点辅助类（BS-27、BS-28）
phase: P7
module: wp-kernel
type: impl
size: M
work_type: kernel
ecc_extra: [rea, concurrency]
status: done
depends_on: [P7-03]
---

# P7-04 Manchester Frame 变更生成器

## 目标
内核可以把一次 Manchester 编辑（from / to 文本）在生成锁内校验并转成公理变更，经 `ChangePipeline` 提交为一次修订；另提供不写修订的检查，以及可供其它生成器复用的新增公理落点规则。

## 参考
- BS-27、BS-28、BS-05；WP-1 ~ WP-8（`docs/01-rea/write-path.md`）；ADR-006
- P7-02 / P7-03：`ManchesterFrameRenderer`、`ManchesterFrameParser`、`ParsedFrame`、`FreshEntityRequest`、`ManchesterSyntaxException`
- 落点规则的参照：`backend/wp-app/src/main/java/wprebuild/app/ontology/frame/AbstractFrameUpdateGenerator.java`（`destination`、`keys`；只读，不移动、不修改）
- 结构参照：P6-68 `wprebuild.kernel.form.EntityFormChangeListGenerator` 与 `FormDataChangedException`；`wprebuild.kernel.runtime.ProjectRuntime.view`
- 旧出处：`LEG/mansyntax/ManchesterSyntaxChangeGenerator.java`、`OntologyAxiomPairChangeGenerator.java`、`LEG/frame/CheckManchesterSyntaxFrameActionHandler.java`、`SetManchesterSyntaxFrameActionHandler.java`

## 产出
- `wprebuild.kernel.change.AxiomPlacement`：`static OntologyKey destination(ProjectOntologies ontologies, Set<OWLAxiom> frameAxioms, Set<OntologyKey> touchedByRemoval, OntologyKey targetOntology)`，按 BS-27 的四步规则（本体键按 `OntologyKey` 的数字部分排序）。只新增，不改动现有生成器。
- 包 `wprebuild.kernel.mansyntax`：
  - `record ManchesterFrameEdit(OWLEntity subject, String from, String to, List<FreshEntityRequest> fresh, Optional<String> message, String langTag)`：构造时校验 from、to 各不超过 200 000 字符、说明不超过 1000 字符、临时实体名称不重复（不论类型），违反时抛 `IllegalArgumentException`（请求层已先行校验，这里是防御）。
  - `ManchesterFrameChangeGenerator implements ChangeListGenerator<OWLEntity>`：构造参数为编辑、`ProjectRuntime` 与项目的新实体目标本体 `OntologyKey`。`generate` 在生成锁内依次：
    1. 取 `runtime.view(DisplayNameView.class)` 与 `context.ontologies()`，渲染得 F_cur；用空的临时实体列表解析 from，失败或公理集 ≠ F_cur → 抛 `ManchesterFrameChangedException`；
    2. 解析 to，`ManchesterSyntaxException` 原样抛出；
    3. `foreign` 非空 → 抛 `ManchesterForeignAxiomException`（携带第一条公理及其 `renderAxiom` 文本）；
    4. 删除 F_cur ∖ A_to（从所有含该公理的本体中删除）；新增 A_to ∖ F_cur，落点取 `AxiomPlacement.destination`。
    `describe` 返回 `Edited description of <主体显示名>.`，说明非空时换行追加。
  - `ManchesterFrameCheck`：`CheckOutcome check(ProjectOntologies ontologies, DisplayNameView names, OWLEntity subject, String to, List<FreshEntityRequest> fresh, String langTag)`；`CheckOutcome` 为 `UNCHANGED` / `CHANGED` / `ERROR`（附 `ManchesterSyntaxError`，或外来公理文本）；不铸造临时 IRI。
  - 内核异常 `ManchesterFrameChangedException`、`ManchesterForeignAxiomException`（应用层分别映射为 409 `FRAME_CHANGED` 与 400 `MANCHESTER_FOREIGN_AXIOM`，见 P7-06）。
- 测试（用内存修订日志与真实 `ChangePipeline`）：
  - `BS27_AxiomPlacementTest`：四种情况（只删过一个本体 / 按序号第一个已含 Frame 公理的本体，其中 `o10` 排在 `o2` 之后 / 项目目标本体 / 目标本体不在项目中时序号最小的本体）；项目没有本体时抛 `IllegalStateException`。
  - `BS27_ManchesterFrameChangeGeneratorTest`：增删各一条；多本体中同一公理都被删除；不改即保存不写修订（含带 `Annotations:` 的 Frame）；修订描述含说明；外来公理被拒绝且不写修订；临时实体经管线铸造为正式 IRI 并带声明与标签；没有创建权限时管线抛出既有的 `CreatePermissionDeniedException` 且不写修订。
  - `BS28_ManchesterFrameConcurrencyTest`：from 公理集与当前不同 → 冲突且 head 不变；只改被引用实体的显示名 → 不冲突；被引用实体改名后 from 无法解析 → 冲突；先校验 from 再解析 to（from 过期且 to 有语法错误时报冲突）；请求中的临时实体与 from 中的已有名称同名时不误报冲突。
  - `BS27_ManchesterFrameCheckTest`：三种结果（`ERROR` 分语法错误与外来公理两种）；以当前 Frame 为基准；检查不写修订、不铸造。

## 实现要点
- 所有状态只在 `generate` 中读取（生成锁内）；显示名称视图从构造时传入的 `ProjectRuntime` 现取，不在构造时取（同 `AbstractFrameUpdateGenerator`），不得在锁外先比较再生成。
- wp-app 中的 `AbstractFrameUpdateGenerator` 不能被内核引用：落点规则在 `AxiomPlacement` 中按 BS-27 重写；与结构化 Frame 编辑一致由 P7-06 的应用层测试证明。`EntityFormChangeListGenerator` 的落点不同（BS-27），本卡不改。
- 删除用 F_cur 中存储的原公理（含公理注解）逐本体判断 `containsAxiom`；新增只落在一个本体。
- 修订中的临时 IRI 由 `ChangePipeline` 铸造（`DefaultFreshIriMinter`），生成器不自己生成正式 IRI。
- 审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8；冲突与错误时不得留下部分写入。

## ECC 技能
工作项类型：`kernel` —— 内核领域代码（wp-kernel，纯 Java + OWL API 5）；附加：`rea`、`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-04` 查看。

- 开工前加载的 skill：`java-coding-standards`、`tdd-workflow`、`hexagonal-architecture`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`type-design-analyzer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-kernel test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS27_AxiomPlacementTest,BS27_ManchesterFrameChangeGeneratorTest,BS27_ManchesterFrameCheckTest,BS28_ManchesterFrameConcurrencyTest,ChangePipelineTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 命令、权限、请求校验、错误码映射与 REST（P7-05、P7-06）；把结构化 Frame 或表单生成器改用 `AxiomPlacement`（第二期候选）；渲染扩展与 `[in 本体]`。

## 执行记录
- 日期：2026-12-14
- 分支：feature/p7-04-manchester-frame-generator
- 测试：2026-12-14T13:45:43+08:00 通过（3 项）
- 实际改动：实现 AxiomPlacement、ManchesterFrameEdit、ManchesterFrameChangeGenerator 与 ManchesterFrameCheck：保存时在生成锁内校验 from 并差分公理，经 ChangePipeline 提交；检查不写修订、不铸造临时 IRI。审查未改代码：落点与删除按卡片用 containsAxiom（F_cur 为 writeFrame 原公理）；CheckOutcome 保持 UNCHANGED/CHANGED/ERROR。
- 偏差：无
- 审查：java-reviewer, type-design-analyzer, silent-failure-hunter
