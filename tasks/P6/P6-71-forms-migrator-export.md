---
id: P6-71
title: 迁移工具：从 Mongo 导出 Forms 与 FormSelectors 到迁移包
phase: P6
module: wp-legacy-migrator
type: impl
size: M
work_type: migrator
ecc_extra: [rea]
status: done
depends_on: [P6-66]
---

# P6-71 表单元数据导出

## 目标
`wp-legacy-migrator` 从旧 Mongo 导出每个项目的表单描述符与选择器；`interchange-format.md` 记载生产者侧格式（不升 `formatVersion`）。

## 参考
- `docs/01-rea/forms.md` §4；`legacy-data.md`；BS-16、BS-17（选择器警告）
- `docs/02-architecture/interchange-format.md`（本卡扩展，P6-72 消费）
- 旧集合：`Forms`、`FormSelectors`
- EPIC 决定第 5 条

## 产出
- 每个 `projects/<projectId>/` **始终**写入（无数据则为空文件）：
  - `forms.jsonl`：每行 `{ "formId", "ordinal", "formDescriptor": {…} }`，按 ordinal 升序；
  - `form-selectors.jsonl`：每行 `{ "formId", "criteria": {…} }`。
- `SHA256SUMS` 纳入上述文件；`migration-report.json` 记录条数，并对 criteria 含非 `EntityTypeIsOneOf`/`SubClassOf` 节点的选择器打 **warning**（说明首期运行时不会命中）。
- 更新 `interchange-format.md`：目录、字段、**不升 formatVersion**、IC 增补（formId UUID、ordinal、selector 的 formId 应出现在 forms、SHA256 覆盖）；旧包无此二文件时由 P6-72 兼容。
- 测试：fixture 导出内容与警告断言。

## 实现要点
- 只读旧库；descriptor JSON 尽量原样保留多态 `type`。
- **不**导出表单值；不实现导入。

## ECC 技能
工作项类型：`migrator` —— 旧数据迁移工具（wp-legacy-migrator，OWL API 4）；附加：`rea`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P6-71` 查看。

- 开工前加载的 skill：`java-coding-standards`、`tdd-workflow`、`code-tour`
- 开工时可用的辅助 agent：`spec-miner`
- 提交前调用的审查 agent：`java-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：spec-miner 只用来辅助阅读 ../webprotege；不要生成 openspec/ 目录。行为以 docs/01-rea/behavior-specs.md 为准。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-legacy-migrator test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='FormsExportTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- wp-app 导入、运行时匹配、Web

## 执行记录
- 日期：2026-11-28
- 分支：feature/p6-71-forms-migrator-export
- 测试：2026-11-28T22:32:46+08:00 通过（3 项）
- 实际改动：从 Mongo Forms/FormSelectors 导出到迁移包：始终写入 forms.jsonl 与 form-selectors.jsonl，SHA256SUMS 覆盖，migration-report 记条数并对未支持 criteria / 孤儿选择器告警；更新 interchange-format.md（不升 formatVersion，IC-9）。审查已处理 IC-1 旧包兼容与孤儿选择器跳过。
- 偏差：改动含 docs/02-architecture/interchange-format.md（卡片产出要求）；行数略超 M 卡 400 预期（含 PackageVerifier IC-9 与 MongoMetadata 组装逻辑）。
- 审查：java-reviewer, silent-failure-hunter
