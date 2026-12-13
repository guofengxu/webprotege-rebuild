---
id: P7-01
title: 内核：DisplayNameView 按显示名称反查实体（BS-26 的名称索引）
phase: P7
module: wp-kernel
type: impl
size: S
work_type: kernel
ecc_extra: [rea]
status: done
depends_on: [P1-25]
---

# P7-01 显示名称反查

## 目标
内核可以按显示名称精确查到实体（重名时返回全部候选），供 Manchester 解析（BS-26）使用；名称索引随 `rebuild` 与增量更新维护，查询时不扫描签名。

## 参考
- BS-09（显示名称）、BS-26（名称解析第 3、4 条）；P1-19、P1-25（增量更新与代价约束）
- `backend/wp-kernel/src/main/java/wprebuild/kernel/shortform/DisplayNameView.java`
- `docs/01-rea/manchester-syntax.md` 第 9 节
- 旧出处：`LEG/mansyntax/WebProtegeOWLEntityChecker.java`（`DictionaryManager.getEntities`）

## 产出
- `DisplayNameView` 新增公开方法 `Set<OWLEntity> entitiesNamed(String displayName)`：返回当前显示名与参数精确相等（区分大小写）的全部签名实体，加上前缀名与参数相等的内置实体（BS-09 的内置集合，不论是否在签名中）；没有则返回空集；返回不可变集合。
- 名称索引（`Map<String, Set<OWLEntity>>`）：在 `rebuild` 中整体建立；在 `onApplied` 中只更新显示名变化或进出签名的实体，与现有 `names` 的增量更新处理同一批 IRI。尚未 `rebuild` 时与其它查询一样抛出。
- 测试 `BS26_DisplayNameLookupTest`：按标签查到实体；改标签后旧名查不到、新名查到；实体移出签名后查不到；两个实体同名时都返回；类与属性同名时都返回（由调用方按类型过滤）；`owl:Thing`、`rdfs:label`、`xsd:string` 可查；无标签实体按 IRI 片段查到。
- 在 `BS09_DisplayNameIncrementalPropertyTest` 中追加性质：任意变更序列之后，增量维护的反查结果与重新 `rebuild` 的结果相同。

## 实现要点
- 不改变 `displayName`、`allNames`、`lastChanged` 的现有语义；BS-09 的现有测试不改断言。
- 增量更新保持 P1-25 的约束：只处理受影响的 IRI，`BS09_DisplayNameIncrementalCostTest` 继续通过；`onApplied` 中不得遍历全部签名或全部名称。
- 名称比较不做大小写折叠、不去空白；名称两端的引号由调用方（P7-03）去掉。
- 内置实体的反查用常量表，不放进随变更维护的索引。
- 视图在项目写锁下修改、在读锁下查询（与现有字段相同），不另加锁。

## ECC 技能
工作项类型：`kernel` —— 内核领域代码（wp-kernel，纯 Java + OWL API 5）；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P7-01` 查看。

- 开工前加载的 skill：`java-coding-standards`、`tdd-workflow`、`hexagonal-architecture`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`type-design-analyzer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-kernel test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BS26_DisplayNameLookupTest,BS09_DisplayNameViewTest,BS09_DisplayNameIncrementalPropertyTest,BS09_DisplayNameIncrementalCostTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- Manchester 渲染与解析（P7-02、P7-03）；按其它语言的标签解析名称（第二期）；搜索模块（Lucene）的任何改动。

## 执行记录
- 日期：2026-12-13
- 分支：feature/p7-01-display-name-lookup
- 测试：2026-12-13T17:57:58+08:00 通过（3 项）
- 实际改动：DisplayNameView 增加 entitiesNamed 与随 rebuild/onApplied 维护的名称反查索引；内置前缀名走常量表。BS26 守护测试覆盖标签、改名、移出签名、重名、类/属性同名、内置名与 IRI 片段；增量性质测试断言反查与 rebuild 一致。
- 偏差：无
- 审查：java-reviewer, type-design-analyzer, silent-failure-hunter
