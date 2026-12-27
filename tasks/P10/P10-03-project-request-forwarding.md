---
id: P10-03
title: 按项目转发请求：非持有实例把 /api/projects/{id}/… 流式转发给持有者（含 SSE 与长轮询），过滤器只查询不抢占，最多一跳
phase: P10
module: wp-app/cluster
type: impl
size: M
work_type: app-service
ecc_extra: [concurrency, security]
status: done
depends_on: [P10-02]
---

# P10-03 按项目转发请求

## 目标
请求落到不持有该项目的实例时，由该实例透明地转发给持有者，客户端看不出区别；SSE 与长轮询同样可以经转发使用。路由过滤器只查询、不抢占租约，未认证的请求不会占用租约。持有者不可达时返回 503；请求已送出但结果未知时返回 502，不让客户端误以为写入没有发生。

## 参考
- ADR-017 第 2 条（路由过滤器、最多一跳、认证在持有者上完成、失败语义、SSE 与长轮询）
- P10-01 的 `JdbcProjectLeases`（查持有者的语句）、`ProjectOwnership.heldEpoch`、`ClusterProperties`；P10-02 的排空（`cluster_instances.draining`）
- 现有代码：`web/ProjectEventsController`（SSE `SseEmitter(0L)`、长轮询最长 30 秒、心跳 25 秒）、`web/security/SecurityConfig` 的过滤链（本卡不修改）、`docker/frontend/nginx.conf`（SSE 的代理设置）
- RFC 9110 的逐跳请求头（hop-by-hop）

## 产出
- `cluster/ClusterDirectory`：`Optional<Holder> forwardTarget(ProjectId)`，查询 `project_leases` 联结 `cluster_instances`，只在租约有效（`expires_at > now()`）、持有者不是本实例、心跳在 `lease-ttl` 之内且未排空时返回（实例 ID、地址、租约剩余秒数）；结果按项目缓存至多 1 秒（Caffeine，已有依赖）；查询失败记录 WARN 并返回空（交给本地处理）。
- `cluster/ProjectRoutingFilter`（`OncePerRequestFilter`，`FilterRegistrationBean` 注册，顺序 `ClusterFilterOrder.ROUTING = Integer.MIN_VALUE + 40`：早于 Spring Session 的 `SessionRepositoryFilter`（`Integer.MIN_VALUE + 50`，P10-05 引入）与 Spring Security；`wp.cluster.enabled=false` 时不注册）：
  - 从请求路径取项目 ID：`^/api/projects/([0-9a-fA-F-]{36})(/|$)` 与 `^/api/admin/projections/([0-9a-fA-F-]{36})(/|$)`；不是 UUID 或没有匹配 → 放行；
  - 本地 `heldEpoch` 有值 → 放行；请求带 `X-WP-Cluster-Hop` → 放行；`forwardTarget` 有值 → 转发；否则放行。
  - 过滤器**不调用** `acquire`：放行的请求经过认证与项目存在检查后，由 `registry.get` 抢占或返回 503 `PROJECT_OWNED_ELSEWHERE`。
- `cluster/OwnerForwarder`：JDK `HttpClient`（HTTP/1.1，虚拟线程执行器，连接超时 `forward-connect-timeout`），不新增依赖：
  - 方法、原始路径与查询原样转发；请求体用 `BodyPublishers.ofInputStream` 流式转发（200 MB 上传不整体读入内存）；
  - 复制除逐跳请求头（`Connection`、`Keep-Alive`、`Transfer-Encoding`、`TE`、`Upgrade`、`Proxy-*`、`Host`、`Content-Length`）以外的全部请求头，包括 `Cookie`、`Authorization`、`X-API-Key`、`X-XSRF-TOKEN`、`Last-Event-ID`；`X-Forwarded-For` / `-Proto` / `-Host` 原样保留（由网关写入）、没有时按本次连接填写；加 `X-WP-Cluster-Hop: <本实例 ID>`；
  - 响应状态与响应头（去掉逐跳响应头）原样写回，`Set-Cookie` 保留；响应体用 `BodyHandlers.ofInputStream` 边读边写并逐块 `flush`（SSE 不缓冲）；客户端断开时取消上游请求；
  - 非流式请求等待响应头的上限 `forward-response-timeout`；`text/event-stream` 响应与长轮询不受此限，改用空闲看门狗：连续 `stream-idle-timeout` 没有收到字节则中断；
  - 失败语义（不重试）：连接失败 → 503 `PROJECT_OWNER_UNAVAILABLE`，`Retry-After` = 租约剩余秒数（取不到时为 1）；请求已送出、未收到响应头（连接中断或超时）→ 502 `PROJECT_OWNER_RESULT_UNKNOWN`，不带 `Retry-After`；响应开始之后出错 → 异常中断客户端连接（不正常结束响应），记录 WARN（项目、持有者、已转发字节数）。
  - 错误响应写 RFC 9457 `ProblemDetail` JSON（`type`、`title`、`status`、`code`），与 `ProblemDetailsAdvice` 的格式一致。四个集群错误码的说明由 P10-11 统一写入 `docs/api/README.md` 与运维文档（本卡不改 `docs/api/README.md`，避免与 P10-05 并行修改同一文件）。
- 指标：`wp.cluster.forward`（timer，tag `outcome` = `ok` / `unavailable` / `unknown` / `aborted` / `idle_timeout`；SSE 计到收到响应头为止）、`wp.cluster.forward.active`（gauge，进行中的转发流）。
- 测试：
  - `ProjectRoutingFilterTest`（注入假的 `ClusterDirectory`、`ProjectOwnership` 与转发器）：本地持有 → 放行；`forwardTarget` 有值 → 调用转发器；带跳数请求头 → 放行且不查询目录；没有可转发的持有者 → 放行；任何情况下都不调用 `acquire`；路径中没有项目 ID 或不是 UUID → 放行；`enabled=false` 时过滤器不存在。
  - `ClusterDirectoryTest`（Testcontainers）：租约过期、持有者心跳过期、持有者排空、持有者是本实例 → 均为空；1 秒内重复查询只执行一条 SQL。
  - `OwnerForwarderTest`（用 JDK `com.sun.net.httpserver.HttpServer` 充当持有者）：GET / PUT / POST / DELETE 的状态、响应头与响应体一致；50 MB 多部分上传按流转发（断言转发器没有整体读入请求体，写法开工时确定并在执行记录中说明）；逐跳头被去掉、`X-WP-Cluster-Hop` 被加上、`Set-Cookie` 被保留；连接被拒绝 → 503 带 `Retry-After`；持有者读完请求体后不响应并关闭 → 502 `PROJECT_OWNER_RESULT_UNKNOWN`；持有者超过响应超时 → 502；持有者写出一半响应后断开 → 客户端连接异常结束；SSE 上游静默超过空闲上限 → 中断。
  - `ForwardedEventsTest`（两个上下文，Testcontainers，访问令牌认证）：客户端连到不持有项目的 B 订阅 SSE，A 上提交修订后 B 侧客户端在 2 秒内收到事件；长轮询同理；A 上发布 `ProjectOwnershipLost` 后 B 侧 SSE 结束，重连得到 `resync`；未认证请求经 B 到达 A 得到 401，`project_leases` 无变化。

## 实现要点
- 转发的请求在持有者上认证；非持有者不建立会话、不检查 CSRF。Web 会话跨实例由 P10-05 完成，本卡的测试用访问令牌。P10-05 引入 `SessionRepositoryFilter` 后由它的测试断言过滤器顺序。
- 转发不添加、不修改身份相关的请求头；`X-WP-Cluster-Hop` 只用于阻止第二跳，网关负责清除客户端带来的同名请求头并覆盖 `X-Forwarded-For`（P10-11）。
- 不对任何请求重试；不在转发前读取请求体（`/mcp` 的缓冲由 P10-04 处理）。
- SSE 与长轮询的转发在过滤器内阻塞复制（请求线程是虚拟线程），不使用 `startAsync`；如 Tomcat 对长时间占用的请求有限制，在执行记录中说明处理方式。
- 本卡不修改 `application.yaml`（`wp.cluster.*` 的默认值来自 `ClusterProperties`）。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`concurrency`、`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-03` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`security-review`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`、`silent-failure-hunter`、`security-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 注意：审查重点：锁顺序（ADR-006）、WP-1 ~ WP-8（docs/01-rea/write-path.md）。
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ProjectRoutingFilterTest,ClusterDirectoryTest,OwnerForwarderTest,ForwardedEventsTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- `/mcp` 的按请求体转发（P10-04）
- Web 会话跨实例（P10-05）；nginx 的哈希配置（P10-11）
- 重定向方案、主动再平衡、实例间请求签名（ADR-017 已否决 / 不做）

## 执行记录
- 日期：2026-12-27
- 分支：feature/p10-03-project-request-forwarding
- 测试：2026-12-27T13:28:23+08:00 通过（3 项）
- 实际改动：Added ClusterDirectory, ProjectRoutingFilter (ROUTING order, never acquire), and OwnerForwarder (HTTP/1.1 streaming, hop-by-hop strip, 503/502 split, SSE/long-poll idle watchdog). 50 MB upload asserted by comparing servlet bytes consumed when the owner saw the first byte (< 1 MiB). Copy is blocking on virtual threads; no startAsync.
- 偏差：Production Java exceeds size-M 400 (OwnerForwarder ~500 lines). Full verify hit known KafkaPublisherTest flake twice; passed on retry (out of card scope).
- 审查：java-reviewer, code-reviewer, silent-failure-hunter, security-reviewer
