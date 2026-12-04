# 实例库网络写入基准（2026-12-04）

测量 `POST /api/v1/projects/{projectId}/batch` 的端到端单批延迟（含 JSON 序列化、API Key 认证、规则校验、落库）。本卡只测量，不改 `src/main`。

## 机器配置

| 项 | 值 |
| --- | --- |
| CPU | Intel(R) Xeon(R) CPU E5-2673 v3 @ 2.40GHz |
| 逻辑处理器 | 8 |
| 内存 | 32814428 kB |
| JDK | 25.0.5.1 (OpenJDK 64-Bit Server VM) |
| -Xmx | 未在 JVM 参数中出现 |
| PostgreSQL | 18.6 (Debian 18.6-1.pgdg13+2) (Testcontainers postgres:18) |
| work_mem | 4MB |
| random_page_cost | 4 |
| effective_cache_size | 4GB |
| jit | on |
| shared_buffers | 128MB |
| autovacuum_naptime | 1min |

## 工作负载

| 项 | 值 |
| --- | --- |
| 模式 | 全量 |
| 传输 | 真实 HTTP（`WebEnvironment.RANDOM_PORT` + `RestClient`） |
| 认证 | `X-API-Key` 引导密钥；不带 `Idempotency-Key` |
| 并发 | 单线程顺序发送 |
| 每批 ops | 1（upsert Pallet） |
| 预热 | 20 批 |
| 采样持续 | 30000 ms |
| 墙钟 | 30.004 秒 |

## 结果

| 项 | 值 | 门禁 | 判定 |
| --- | --- | --- | --- |
| 成功批次数 | 2,789 | — | — |
| 吞吐 | 93.0 批/秒 | 只记录 | — |
| 单批 p50 | 10.29 毫秒 | — | — |
| 单批 p95 | 15.46 毫秒 | ≤ 100 毫秒 | 达标 |
| 单批 p99 | 19.64 毫秒 | — | — |
| 单批 max | 26.81 毫秒 | — | — |
| 失败次数 | 0 | — | — |
| 失败率 | 0.00%（失败 ÷ (成功 + 失败)） | = 0 | 达标 |

## 门禁结论

| 项 | 测量值 | 判定 |
| --- | --- | --- |
| 单批 p95 | 15.46 毫秒 | 达标 |
| 失败率 | 0.00% | 达标 |
| 吞吐 | 93.0 批/秒 | 只记录 |

结论：门禁达标。

## 测法

- 服务：`wp-instances-app` 以 `RANDOM_PORT` 启动，经 `RestClient` 访问 `http://127.0.0.1:{port}/api/v1/projects/{projectId}/batch`；不使用 MockMvc。
- 认证：引导 API Key；请求体每次新建 JSON 字符串（客户端序列化），服务端再反序列化。
- 每批 1 条 `upsert`（新 Pallet IRI，业务时钟从 2026-01-01T00:00:00Z 起每次 +1 ms），避免同 IRI 回拨。
- 预热 20 批后，单线程连续发送 30 秒；p50/p95/p99/max 用最近秩，只计 HTTP 200。
- 全量门禁：单批 p95 ≤ 100 ms 且失败率 = 0；吞吐只记录。冒烟写 `target/` 且不判定。
