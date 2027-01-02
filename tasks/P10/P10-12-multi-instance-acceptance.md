---
id: P10-12
title: 多实例验收：两实例端到端场景（会话、编辑、SSE、MCP、删除用户、排空与崩溃接管），P10 收尾
phase: P10
module: wp-app
type: impl
size: M
work_type: app-service
ecc_extra: [milestone, concurrency]
status: done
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
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写（含各场景耗时与差距清单）

## 不在本卡范围
- 经 nginx 的验收（由 P10-11 的本地启动验证覆盖）
- 性能基准与容量规划（P10-01 的报告给出参照值）
- 修复验收中发现的缺陷（另开卡）

## 执行记录
- 场景耗时（`python tools/task.py test P10-12` 验收命令）：1-session=361ms，2-forward=1209ms，3-events=21411ms，4-mcp=615ms，5-delete-user=23789ms，6-planned-transfer=26214ms，7-8-crash-and-upload=6959ms，9-single=22776ms。排空 retries=0，unknown502=0。崩溃接管 elapsedMs=6201，loadS=0.0077，budgetMs=8007。
- 生产审计：80/100，launchable with caveats。集群默认关闭；本卡证明两实例直连路径成立。无部署阻断项。Caveat：未含 nginx 网关（本卡范围外）；502 `PROJECT_OWNER_RESULT_UNKNOWN` 本跑未出现（客户端仍按 ADR-017 先确认再重做）。
- brownfield-retrospective 差距清单（写入本记录，不建 `docs/retro/`）：

| ID | Axis | Gap | Evidence | Forward fix | Severity | Effort | Status |
|----|------|-----|----------|-------------|----------|--------|--------|
| G-001 | thinking | 一跳转发未签名，实例须在内网 | `docs/ops/multi-instance.md` 第 4 条 | 网络隔离已文档化 | P1 | S | leave-documented |
| G-002 | practice | 同 JVM 两上下文 ≠ 两进程，且不经 nginx | `MultiInstanceAcceptanceTest`；卡片「不在本卡范围」 | P10-11 compose 本地启动 | P3 | M | wont-fix（本卡） |
| G-003 | missing | 本跑未打到 502 unknown（0 次） | drain retries=0 unknown502=0 | 测试客户端已实现确认后再重做 | P2 | S | open（路径覆盖、未命中） |
| G-004 | practice | SSE/长轮询约 21s，疑似首包/心跳 | 3-events=21411ms，5-delete-user=23789ms，9-single=22776ms | 若 CI 不稳再加 subscribe-ready | P3 | S | leave-documented |
| G-005 | missing | nginx hash / hop 头自动化不在本卡 | 卡片「不在本卡范围」 | 可选后续卡 | P2 | M | wont-fix（本卡） |
| G-006 | practice | 单测类约 1216 行（>800） | `MultiInstanceAcceptanceTest.java` | 卡片要求一个类 | P3 | S | wont-fix（本卡） |
| G-007 | missing | wp-web 未实现 ADR-017 重试策略 | 前端不在本卡 | 若客户端需要再开卡 | P2 | M | open |
- 日期：2027-01-02
- 分支：feature/p10-12-multi-instance-acceptance
- 测试：2027-01-02T01:18:21+08:00 通过（3 项）
- 实际改动：Added MultiInstanceAcceptanceTest (two WpApplication contexts, Testcontainers Postgres, exclusive data-dir, lease-ttl=6s). Covers all 9 card scenarios with no production-code change. Timings: 1-session=361ms, 2-forward=1209ms, 3-events=21411ms, 4-mcp=615ms, 5-delete-user=23789ms, 6-planned-transfer=26214ms, 7-8-crash-and-upload=6959ms, 9-single=22776ms; drain retries=0, unknown502=0; crash elapsedMs=6201 within budgetMs=8007. Brownfield gap list and production audit (80/100) are in the card execution record.
- 偏差：Test class is ~1216 lines because the card requires a single class. Scenario 1 create/edit-on-B is asserted in the 2-forward block (session-on-b); behavior is covered. 502 PROJECT_OWNER_RESULT_UNKNOWN was not observed in this run; the test client still confirms then redoes.
- 审查：java-reviewer, code-reviewer, silent-failure-hunter
