---
id: P10-09
title: 本地文件与启动导入：迁移导入加咨询锁，上传暂存默认移到独占的数据目录下并在启动时清理残留
phase: P10
module: wp-app
type: impl
size: S
work_type: app-service
ecc_extra: [concurrency]
status: done
depends_on: [P10-02]
---

# P10-09 迁移锁与上传暂存

## 目标
两个实例带同一个迁移包启动时只有一个导入、另一个明确失败；上传暂存文件放在受独占锁保护的数据目录下，实例重启后残留的暂存文件被清理，不会被另一个实例误删或误用。

## 参考
- ADR-017 第 6 条（上传暂存、`MigrationRunner`）、第 4 条（数据目录独占）
- 现有代码：`migration/MigrationRunner`（`wp.migrate.package`、`wp.migrate.replace`、`importPackage(directory, replace)`、`MigrationStartupFailure`）、`ontology/upload/UploadStaging`（`properties.stagingDir()`，文件按 `uploadId` 命名）及其属性类、`search/DataDirectoryProperties`
- P10-02 的 `cluster/DataDirectoryLock`

## 产出
- `migration/MigrationRunner`：配置了 `wp.migrate.package` 时，在导入前从 `DataSource` 取一条专用连接执行 `select pg_try_advisory_lock(?)`（固定的 64 位常量键，与已有的锁常量都不同，常量旁注明用途），导入结束后（含失败）在同一连接上 `pg_advisory_unlock` 并归还连接；取不到锁 → 抛 `MigrationStartupFailure`，消息为“另一个实例正在导入迁移包”。
- 开工时确认 `importPackage(directory, false)` 在包内项目已存在时的行为（跳过、报错还是重复导入），写入执行记录；如会重复导入，按 AGENTS.md 第 6 节 `block`，由人决定是否另开卡处理（本卡不改导入逻辑）。
- `ontology/upload/UploadStaging` 的属性类：`staging-dir` 的默认值改为 `${wp.data-dir}/upload-staging`（显式配置的值照常生效）；`UploadStaging` 在 `DataDirectoryLock` 之后初始化（构造器注入或 `@DependsOn`），构造时删除暂存目录中名称是 UUID 的文件（目录本身与其它文件保留），记录删除数量（INFO）；单个文件删除失败记录 WARN 后继续。
- 测试：
  - `MigrationRunnerLockTest`（Testcontainers）：测试先在另一条连接上持有同一个咨询锁，再运行 `MigrationRunner` → `MigrationStartupFailure` 且没有导入任何项目；锁释放后导入成功；导入抛异常时锁也被释放（再次取锁成功）。
  - `UploadStagingCleanupTest`：目录中预先放入两个 UUID 命名的文件与一个其它名称的文件，构造后只剩其它名称的文件；未配置 `staging-dir` 时目录位于 `wp.data-dir` 之下。
  - 已有的迁移与上传测试保持通过。

## 实现要点
- 会话级咨询锁必须在同一条连接上加锁与解锁；这条连接在导入期间一直借出，导入本身使用其它连接。
- 本卡不修改 `application.yaml`（默认值写在属性类中）；如开工时发现 `staging-dir` 在 `application.yaml` 中有显式值，停下说明，避免与 P10-05、P10-10 修改同一文件冲突。
- 部署文档“只在一个实例上配置 `wp.migrate.package`”由 P10-11 写入。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-09` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='MigrationRunnerLockTest,UploadStagingCleanupTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 把上传暂存移到数据库或共享存储（ADR-017「不做」）
- 修改迁移导入本身的逻辑

## 执行记录
- 日期：2026-12-30
- 分支：feature/p10-09-migration-lock-upload-staging
- 测试：2026-12-30T02:30:25+08:00 通过（3 项）
- 实际改动：MigrationRunner 导入前在同一条连接上取会话级 pg_try_advisory_lock（键 WP_MIGPKG）；争用抛 MigrationStartupFailure「另一个实例正在导入迁移包」；解锁失败则 abort 连接以免把会话锁带回连接池。UploadStaging 默认目录为 ${wp.data-dir}/upload-staging，在 DataDirectoryLock 之后初始化，构造时删除 UUID 命名残留文件。importPackage(directory, false) 在项目已存在时报 project already exists，不跳过也不重复导入。
- 偏差：Spring @DefaultValue 不插值 ${wp.data-dir}，默认路径由 UploadProperties.withDefaultStagingDir 补上，未改 application.yaml。UploadStaging 用 @DependsOn 而非构造器注入 DataDirectoryLock，避免 RANDOM_PORT 测试 OverlappingFileLock。
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
