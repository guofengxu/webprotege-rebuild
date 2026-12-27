# 集群租约 PoC（2026-12-26）

两实例共用一个数据库：租约互斥、写入栅栏、崩溃接管。生成器与 P1-20 相同：`SyntheticOntologyGenerator` 分支系数 4，每类 1 条 `rdfs:label`，种子 20，类数 16667（公理数 `3 × 类数 − 1` ≈ 5 万）。

## 机器配置

| 项 | 值 |
| --- | --- |
| CPU | Intel(R) Xeon(R) CPU E5-2673 v3 @ 2.40GHz |
| 逻辑处理器 | 8 |
| 内存 | 32814460 kB |
| JDK | 25.0.5.1 (OpenJDK 64-Bit Server VM) |
| -Xmx | 未在 JVM 参数中出现 |
| PostgreSQL | postgres:18 |
| 模式 | 全量 |
| lease-ttl / renew / fence-margin | 6s / 2s / 1s |

## 1. 无双写

| 项 | 测量值 | 门禁 | 判定 |
| --- | --- | --- | --- |
| 修订连续 | true | 从 1 起无空洞 | 达标 |
| 2xx 实体恰好一条修订 | missing=0 | = 0 | 达标 |
| 内存公理 = 日志重载 | true | 相同 | 达标 |
| 意外错误 | [] | 仅 503 OWNED/MOVING 与 409 | 达标 |
| 修订条数 | 1250 | — | — |

## 2. 故障接管

| 项目 | 耗时 | 加载 mean | 预算 ttl+load+2s | 成功 | 判定 |
| --- | --- | --- | --- | --- | --- |
| warehouse | 0.076 s | 0.018 s | 8.018 s | true | 达标 |
| synthetic-50k | 4.777 s | 2.381 s | 10.380 s | true | 达标 |

## 3. 强制转移期间的失败率

| 项 | 测量值 | 门禁 | 判定 |
| --- | --- | --- | --- |
| 重试后最终失败 | 0 | = 0 | 达标 |
| 不重试 503+409 占比 | 57.88% | 只记录 | — |
| 首次 2xx / 503 / 409 / 其他 | 524 / 720 / 0 / 0 | — | — |

## 4. 自我隔离与栅栏

| 项 | 测量值 | 门禁 | 判定 |
| --- | --- | --- | --- |
| A 在 DB 到期前改为 503 | true code=PROJECT_OWNED_ELSEWHERE | 早于 DB 抢占 | 达标 |
| 追加前暂停后被栅栏拒绝 | true | 503 PROJECT_MOVING | 达标 |

## 5. 开销

| 项 | 测量值 | 门禁 | 判定 |
| --- | --- | --- | --- |
| 持有期间 get 无 SQL | true | 0 条 | 达标 |
| 每次追加栅栏语句 | 1 | = 1 | 达标 |
| 续约周期语句（1 个项目） | 2 | = 2 | 达标 |
| 续约周期语句（20 个项目） | 2 | = 2 | 达标 |

## 6. 吞吐参照（只记录）

| 项 | 测量值 |
| --- | --- |
| 单实例 修订/秒 | 20 |
| 两实例各写不同项目 修订/秒（合计） | 36 |

## 门禁结论

结论：第 1～5 条达标。

## 测法

- 同一 Testcontainers PostgreSQL 上 `SpringApplicationBuilder` 启动两个 `WpApplication`；`wp.cluster.enabled=true`，租期 6s / 续约 2s / 栅栏裕量 1s。
- 管理员 `wp.bootstrap.admin.*`，`POST /api/auth/tokens` 取访问令牌。
- 客户端遇 503 `PROJECT_OWNED_ELSEWHERE` / `PROJECT_MOVING` 时改发另一实例，最多 3 次，等待 `Retry-After`。
- 故障接管：停续约线程并停 Web 服务器，不关 Spring 上下文（不释放租约）。
