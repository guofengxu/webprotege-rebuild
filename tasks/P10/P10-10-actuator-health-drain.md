---
id: P10-10
title: wp-app 健康检查与指标：引入 actuator，readiness 反映数据库、租约、通知监听与排空状态，优雅停止
phase: P10
module: wp-app/web
type: impl
size: M
work_type: app-service
ecc_extra: [docker]
status: done
depends_on: [P10-02, P10-05, P10-06]
---

# P10-10 健康检查与优雅停止

## 目标
网关与编排工具能区分“进程活着”“可以接收请求”“正在排空”三种状态；实例停止时先变为未就绪、再排空释放租约；P10 的指标可以经 actuator 查询。

## 参考
- ADR-017 第 8 条（健康检查、排空与滚动发布、指标）
- `backend/wp-instances-app/src/main/resources/application.yaml` 中 actuator 与健康探针的写法（P6-57）
- P10-01 的 `LeaseKeeper`（本地有效期）、P10-02 的 `DrainState` 与 `SmartLifecycle` 停止顺序、P10-06 的 `ClusterListener.connected()`
- 现有：`web/security/SecurityConfig`（P10-05 之后）、`compose.yaml` 中 `backend` 的健康检查（目前请求 `/api/auth/me`）

## 产出
- `backend/wp-app/pom.xml`：新增 `org.springframework.boot:spring-boot-starter-actuator`（不写版本）。
- `backend/wp-app/src/main/resources/application.yaml`：
  - `management.endpoints.web.exposure.include: health,metrics`；`management.endpoint.health.probes.enabled: true`；
  - 健康组：`liveness` 只含 `livenessState`；`readiness` 含 `readinessState`、`db`、`cluster`；`management.endpoint.health.show-details: never`（匿名请求不泄露细节）；
  - `server.shutdown: graceful`；`spring.lifecycle.timeout-per-shutdown-phase: 30s`。
- `cluster/ClusterHealthIndicator`（bean 名 `cluster`）：`enabled=false` 时总是 UP；`enabled=true` 时 `DrainState.draining()` 为真、`LeaseKeeper` 的本地有效期已过（心跳语句同样刷新它，不论是否持有项目）或 `ClusterListener.connected()` 为假 → OUT_OF_SERVICE，否则 UP；状态变化时记录 WARN（原因）。排空开始时同时发布 `AvailabilityChangeEvent`（`ReadinessState.REFUSING_TRAFFIC`）。
- `web/security/SecurityConfig`：`/actuator/health`、`/actuator/health/**` 匿名可访问；`/actuator/metrics/**` 只允许系统管理员；其余 `/actuator/**` 拒绝。
- `compose.yaml`：`backend` 的健康检查改为请求 `/actuator/health/readiness` 并要求 200。
- 测试：
  - `ActuatorHealthTest`：匿名访问 liveness、readiness 为 200 且不含细节；匿名访问 `/actuator/metrics` 为 401 或 403；系统管理员可以看到 `wp.runtime.load`、`wp.command` 与（`enabled=true` 时）`wp.cluster.*` 指标名；`/actuator/env` 不可访问。
  - `ClusterHealthIndicatorTest`：排空中 → OUT_OF_SERVICE；本地有效期过期 → OUT_OF_SERVICE；通知监听连接断开 → OUT_OF_SERVICE；正常 → UP；单实例 → UP；状态变化各记录一次 WARN。
  - `GracefulShutdownTest`（`enabled=true`，Testcontainers）：关闭上下文时 readiness 先变为 503，随后租约被释放（沿用 P10-02 的断言方式：租约行已过期、`epoch` 不变）；关闭前已开始的慢请求（测试中用一个故意延迟的命令）正常完成。

## 实现要点
- 新依赖由 ADR-017 提出（仓库中 `wp-instances-app` 已在使用），人确认 ADR 方向即为批准；不引入 Prometheus 注册表。
- 修改 `compose.yaml` 后执行 `docker compose config` 确认语法，并在执行记录中写明是否实际启动验证过。
- 本卡只负责暴露指标，不新增业务指标；指标名称以各卡登记的为准。

## ECC 技能
工作项类型：`app-service` —— Spring Boot 应用服务、命令处理器与 REST 接口；附加：`docker`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-10` 查看。

- 开工前加载的 skill：`springboot-patterns`、`springboot-tdd`、`api-design`、`java-coding-standards`、`docker-patterns`
- 提交前调用的审查 agent：`java-reviewer`、`code-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ActuatorHealthTest,ClusterHealthIndicatorTest,GracefulShutdownTest'
docker compose -f compose.yaml config -q
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 多实例 Compose 叠加文件、nginx 哈希配置与运维文档（P10-11）
- Prometheus 注册表、告警规则、Kubernetes 探针清单

## 执行记录
- 日期：2026-12-30
- 分支：feature/p10-10-actuator-health-drain
- 测试：2026-12-30T08:37:26+08:00 通过（4 项）
- 实际改动：引入 actuator 健康探针与优雅停止：readiness 含 db/cluster，排空先拒绝流量再释放租约；compose 健康检查改为 /actuator/health/readiness。docker compose config 语法通过，未实际上启容器。
- 偏差：无
- 审查：java-reviewer, code-reviewer
