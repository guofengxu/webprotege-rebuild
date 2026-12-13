---
id: P10-12
title: 多实例验收：两实例端到端场景（会话、编辑、SSE、MCP、删除用户、排空与崩溃接管），P10 收尾
phase: P10
module: wp-app
type: impl
size: M
work_type: app-service
ecc_extra: [milestone, concurrency]
status: todo
depends_on: [P10-11]
---

# P10-12 多实例验收

## 目标
用一个自动化测试证明 P10 的各部分合在一起成立：客户端不论连到哪个实例，登录、编辑、事件推送、MCP 与管理操作的结果都与单实例相同；计划内转移与崩溃接管时，已确认的编辑不丢失、修订日志不分叉，客户端只看到 ADR-017 列出的可预期现象。

## 参考
- ADR-017 全文；P10-01 的通过标准与报告
- P10-01 ~ P10-10 的测试写法（两个 `WpApplication` 上下文 + Testcontainers）
- `docs/ops/multi-instance.md`（P10-11）中列出的预期现象
- 已有的端到端验收写法：`BackendAcceptanceTest`（P3-24）

## 产出
- `MultiInstanceAcceptanceTest`（`wp-app` 测试，Testcontainers；两个上下文 A、B，`wp.cluster.enabled=true`，各自独立的 `wp.data-dir`，`lease-ttl=6s`、`renew-interval=2s`、`fence-margin=1s`）。客户端按场景直连 A 或 B，不经 nginx：
  1. **会话**：在 A 上用 JSON 登录，拿同一会话 Cookie 与 CSRF 令牌在 B 上新建项目、编辑类 Frame，成功；过滤器顺序为 `ProjectRoutingFilter`、`McpRoutingFilter` 早于 `SessionRepositoryFilter` 与 Spring Security（断言注册顺序）；未认证请求经 B 转发到 A 得到 401，`project_leases` 无变化。
  2. **按项目转发**：项目 P 由 A 持有；经 B 读取层级、搜索、读写 Frame、下载，结果与直连 A 相同；B 上 `wp.runtime.loaded` 为 0。
  3. **事件**：经 B 订阅 P 的 SSE，在 A 上编辑，B 侧客户端收到对应事件；长轮询同理。
  4. **MCP**：用 API Key 连 B 调用一个读工具与一个提议工具（P8 的 `propose_create_entities`），提议在 A 上创建；经 B 在 Web 端接口批准后，修订出现在 P 的历史中。
  5. **删除用户**：用户 U 经 A 订阅 P 的 SSE 并在 B 上有会话；管理员在 B 上删除 U → A 上 U 的 SSE 被关闭，U 的会话在 A、B 上都失效。
  6. **计划内转移**：优雅停止 A 期间持续经 B 编辑 P；客户端遇到 503（`PROJECT_OWNED_ELSEWHERE`、`PROJECT_MOVING`、`PROJECT_OWNER_UNAVAILABLE`）时按 `Retry-After` 重试（最多 3 次），没有最终失败的编辑；出现 502 `PROJECT_OWNER_RESULT_UNKNOWN` 时客户端先读取实体确认结果再决定是否重做，执行记录写明出现次数；停止后 B 持有 P，SSE 客户端重连得到 `resync`；修订号连续，每个确认过的编辑恰好出现一次。
  7. **崩溃接管**：启动新的上下文 A' 并让它持有项目 Q，然后停止 A' 的续约线程与 Web 服务器（不释放租约）；经 B 编辑 Q 在 `lease-ttl` + 加载时间 + 2 秒内成功；修订号连续。
  8. **上传合并跨转移**：在 Q 的持有者上暂存一个上传，转移归属后应用该上传 → 404 `UPLOAD_NOT_FOUND`（ADR-017 第 6 条接受的行为）。
  9. **单实例回归**：`enabled=false` 的单个上下文跑场景 1 ~ 3，结果与现在相同。
- 执行记录写入每个场景的耗时与重试次数；`brownfield-retrospective` 的差距清单写入卡片执行记录（`milestone` 的要求）。

## 实现要点
- 场景之间用不同的项目，避免相互影响；两个上下文共用一个数据库容器，测试结束时关闭全部上下文。
- “崩溃”与 P10-01 的做法一致：停止续约与 Web 服务器，不关闭上下文（否则会触发 P10-02 的排空与释放）。
- 本卡不修改生产代码。发现缺陷时按 AGENTS.md 第 6 节停下，在「阻塞」中写明场景与现象，由人决定开修复卡。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`milestone`、`concurrency`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-12` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`production-audit`、`brownfield-retrospective`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`
- 可用命令：`/review-pr`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：里程碑 PR 合并前跑一次 /review-pr 多代理审查；brownfield-retrospective 的差距清单写入卡片执行记录，不新建文档目录。
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest=MultiInstanceAcceptanceTest
```

## 完成判据
- [ ] 产出清单中的每一项都已存在
- [ ] 验收命令全部通过
- [ ] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [ ] 执行记录已填写（含各场景耗时与差距清单）

## 不在本卡范围
- 经 nginx 的验收（由 P10-11 的本地启动验证覆盖）
- 性能基准与容量规划（P10-01 的报告给出参照值）
- 修复验收中发现的缺陷（另开卡）
