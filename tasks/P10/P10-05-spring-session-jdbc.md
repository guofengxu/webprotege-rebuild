---
id: P10-05
title: Web 会话存入数据库：引入 Spring Session JDBC，删除用户时的会话失效跨实例生效
phase: P10
module: wp-app/web
type: impl
size: M
work_type: app-security
ecc_extra: [security]
status: done
depends_on: [P10-01]
---

# P10-05 Spring Session JDBC

## 目标
Web 端登录后的会话保存在 PostgreSQL 中，任何实例都能认证同一个会话 Cookie；删除用户时，该用户在所有实例上的会话立即失效。单实例部署同样使用数据库会话（会话在重启后保留）。

## 参考
- ADR-017 第 3 条；ADR-010（会话登录 + CSRF Cookie）
- P6-52 的现有实现：`web/security/SecurityConfig`（`SessionRegistryImpl`、`HttpSessionEventPublisher`、`sessionConcurrency(maximumSessions(-1))`）、`web/security/DeletedUserSessionListener`（`getAllSessions(...).expireNow()` 与 `markDeleted`）、`web/security/DeletedAccountFilter`、`web/security/SessionLogin`（`HttpSessionSecurityContextRepository`）
- Spring Session 4.1 参考文档：JDBC 会话仓库、`FindByIndexNameSessionRepository`；Spring Session 自带的 `schema-postgresql.sql`
- P10-03 的 `ClusterFilterOrder.ROUTING`（`Integer.MIN_VALUE + 40`，早于 `SessionRepositoryFilter`；两者的顺序由 P10-12 的验收测试断言）

## 产出
- `backend/wp-app/pom.xml`：新增依赖 `org.springframework.boot:spring-boot-starter-session-jdbc`（不写版本，由 Boot BOM 管理）；`maven-enforcer-plugin` 的依赖收敛检查通过。
- 编辑器 Flyway `V19__spring_session.sql`：照抄所用 Spring Session 版本自带的 PostgreSQL 脚本（`spring_session`、`spring_session_attributes` 两张表及索引），文件头注释写明来源版本。
- `backend/wp-app/src/main/resources/application.yaml`：`spring.session.jdbc.initialize-schema: never`；`spring.session.timeout` 与现有 servlet 会话超时一致（开工时查明现值，没有显式配置时写 `30m`）；会话 Cookie 的名称显式配置为现在使用的名称（开工时查明，默认 `JSESSIONID`），`HttpOnly`、`SameSite` 与现在相同，前端无感知。
- `web/security/SecurityConfig`：删除 `SessionRegistryImpl`、`HttpSessionEventPublisher` 两个 Bean 与 `sessionConcurrency` 配置（它们只服务于删除用户时的会话失效，改由下一条完成）。
- `web/security/DeletedUserSessionListener`：收到 `UserDeleted` 时用 `FindByIndexNameSessionRepository.findByPrincipalName` 查出该用户的全部会话并逐个 `deleteById`；单个删除失败记录 ERROR 后继续其余会话；`markDeleted` 保持。主体名称取认证对象的 `getName()`（开工时确认与登录时写入的一致）。
- 会话属性反序列化失败（例如升级后类版本变化）时按“没有会话”处理：删除该会话并返回 401，记录 WARN，不返回 500（实现方式开工时按 Spring Session 4.1 的扩展点确定，并在执行记录中说明）。
- 升级说明：`docs/api/README.md` 新增「Sessions」一节（会话存入数据库、重启后保留、升级后所有已登录用户需要重新登录一次）。
- 测试：
  - `JdbcSessionLoginTest`：登录后 `spring_session` 中有一行，主体名称索引正确；登出后该行被删除；CSRF Cookie 照常下发；Cookie 名称与升级前相同。
  - `SharedSessionTest`（两个上下文，Testcontainers）：在 A 上登录得到的会话 Cookie 与 CSRF 令牌，在 B 上调用 `GET /api/auth/me` 与一个需要 CSRF 的写接口都成功。
  - `DeletedUserSessionsTest`：用户在 A、B 上各有一个会话；在 A 上删除该用户后，两个会话在 B 上的下一次请求都是 401，`spring_session` 中没有该用户的行。
  - `CorruptSessionTest`：把会话属性改成无法反序列化的字节后，请求得到 401，该会话行被删除。
  - 已有的 P6-52 测试、登录与 OIDC 登录测试保持通过。

## 实现要点
- 新依赖由 ADR-017 提出，人确认 ADR 方向即为批准；不要引入 Redis 等其它会话后端。
- 会话表由 Flyway 管理，不让 Spring Session 在启动时建表。
- SSE 长连接期间会话的最后访问时间会被写库；如测试发现写库过于频繁，在执行记录中给出实测，并说明是否需要调整 `spring.session.jdbc.flush-mode`（默认 `on-save`）。
- 不改 Bearer 令牌与 API Key 的认证（本来就查库、无状态）。

## ECC 技能
工作项类型：`app-security` —— 认证、授权、令牌与其它安全相关接口；附加：`security`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-05` 查看。

- 开工前加载的 skill：`springboot-security`、`security-review`、`springboot-tdd`、`java-coding-standards`
- 提交前调用的审查 agent：`security-reviewer`、`java-reviewer`
- 构建或测试失败时：agent `java-build-resolver`；命令 `/build-fix`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
./mvnw -q -pl :wp-app -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='JdbcSessionLoginTest,SharedSessionTest,DeletedUserSessionsTest,CorruptSessionTest'
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写

## 不在本卡范围
- 跨实例通知与 `DeletedAccountFilter` 缓存的跨实例标记（P10-06、P10-07）
- actuator 端点的安全规则（P10-10）
- 改变会话超时、“记住我”、单点登出等认证策略

## 执行记录
- 日期：2026-12-28
- 分支：feature/p10-05-spring-session-jdbc
- 测试：2026-12-28T10:33:30+08:00 通过（3 项）
- 实际改动：Introduced spring-boot-starter-session-jdbc, Flyway V19 from Spring Session 4.1.1 schema-postgresql.sql, and initialize-schema=never. CookieSerializer pins JSESSIONID/HttpOnly/Lax (Spring Session default is SESSION; MockMvc has no embedded-server mapper). DeletedUserSessionListener uses findByPrincipalName(userId)+deleteById. CorruptSessionFilter preloads JDBC attributes after SessionRepositoryFilter: API gets 401, SPA/OIDC continue anonymously. MockMvcSpringSessionBridgeConfiguration maps MockHttpSession for existing tests. Default jdbc flush-mode on-save; tests did not show excessive writes, so flush-mode was left unchanged.
- 偏差：Added an explicit DefaultCookieSerializer bean so MockMvc and Tomcat share JSESSIONID. java-reviewer HIGH: non-API corrupt sessions now continue the filter chain (SPA still loads). security-reviewer MEDIUM CWE-502: left Java serialization as Spring Session default (swapping serializer is out of scope; writing attribute_bytes already implies DB compromise). Full verify hit known KafkaPublisherTest flake once; passed on retry (out of card scope).
- 审查：security-reviewer, java-reviewer
