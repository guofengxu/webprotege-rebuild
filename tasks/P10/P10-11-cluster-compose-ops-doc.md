---
id: P10-11
title: 多实例部署示例与运维文档：Compose 叠加文件（两个后端）、nginx 按项目哈希、滚动发布与故障处理说明
phase: P10
module: root
type: impl
size: S
work_type: ci-devops
ecc_extra: [docker]
status: done
depends_on: [P10-10, P10-04, P10-07, P10-08, P10-09]
---

# P10-11 部署示例与运维文档

## 目标
运维人员按一份文档就能在本机起两个后端实例、经 nginx 按项目路由访问，并知道如何滚动发布、如何判断故障接管是否正常、各项配置与指标的含义。

## 参考
- ADR-017 全文（尤其第 2 条网关、第 4 条数据目录独占、第 8 条运维、第 9 条配置）
- 现有：`compose.yaml`、`docker/frontend/nginx.conf`（SSE 代理设置）、`docker/frontend/Dockerfile`、`docker/backend/Dockerfile`、`docs/ops/instances.md`（运维文档的写法）
- nginx 文档：`hash … consistent`、`map`

## 产出
- `compose.cluster.yaml`（叠加在 `compose.yaml` 之上：`docker compose -f compose.yaml -f compose.cluster.yaml up`）：
  - 后端 `backend`（沿用）与新增 `backend-2`，镜像相同；两者 `WP_CLUSTER_ENABLED=true`、`WP_CLUSTER_ADVERTISED_URL=http://<服务名>:8080`；各自独立的卷挂到 `/app/data`（`backend-2` 使用新卷 `wp-app-data-2`）；健康检查与 P10-10 相同。
  - `frontend` 挂载 `docker/frontend/nginx.cluster.conf` 覆盖默认配置，并依赖两个后端就绪。
- `docker/frontend/nginx.cluster.conf`：
  - `map $uri $wp_project`：从 `^/api/projects/([0-9a-fA-F-]{36})` 与 `^/api/admin/projections/([0-9a-fA-F-]{36})` 取项目 ID，否则为空；
  - `upstream wp_backends { hash $wp_project consistent; server backend:8080; server backend-2:8080; }`；
  - 其余与 `nginx.conf` 的 `/api/` 段相同（SSE 设置、`Origin` 处理），另加 `proxy_set_header X-WP-Cluster-Hop "";` 与 `proxy_set_header X-Forwarded-For $remote_addr;`（覆盖客户端带来的值，不追加），并把 `/mcp` 同样代理到 `wp_backends`；
  - 键为空时 nginx 的分配方式在本卡实测并写入文档；如果空键全部落到同一个后端，改用两个 `upstream`：带项目 ID 的请求走哈希，其余走轮询。
- `docs/ops/multi-instance.md`：
  - 拓扑与工作方式（租约、哈希、转发、最多一跳），引用 ADR-017；
  - 配置表（`wp.cluster.*`、`wp.runtime.detached-*`，默认值与约束）；
  - 部署要求：每个实例独占 `wp.data-dir`（共用会启动失败）、实例之间可以经 `advertised-url` 互相访问、网关必须清除 `X-WP-Cluster-Hop` 并覆盖 `X-Forwarded-For`、实例之间的网络必须是内部网络（转发不签名）、只在一个实例上配置 `wp.migrate.package`、数据库连接数按“实例数 × 连接池大小 + 每实例 1 条监听连接”规划；
  - 滚动发布步骤（逐个：新实例就绪 → 旧实例停止并排空）与预期现象（SSE 客户端 `resync`、上传合并需要重新上传、第一次搜索可能重建索引、写入可能得到 503 `PROJECT_MOVING` 或 409）；错误码 `PROJECT_OWNED_ELSEWHERE`、`PROJECT_MOVING`、`PROJECT_OWNER_UNAVAILABLE`、`PROJECT_OWNER_RESULT_UNKNOWN`（502：结果未知，写操作可能已生效，客户端应先刷新再决定是否重做）的含义与客户端处理；
  - 故障处理：实例崩溃后的接管时间（≈ `lease-ttl` + 加载时间，引用 P10-01 报告的实测值）、`project_leases` 与 `cluster_instances` 的排查查询、指标清单与含义；
  - 升级说明：会话改存数据库后所有用户需要重新登录一次（P10-05）；单实例部署不需要任何配置变化。
- `docs/api/README.md`：错误码表增加 `PROJECT_OWNED_ELSEWHERE`、`PROJECT_MOVING`（503）、`PROJECT_OWNER_UNAVAILABLE`（503）、`PROJECT_OWNER_RESULT_UNKNOWN`（502）及客户端处理方式；增加一行指向 `docs/ops/multi-instance.md`。
- 本地验证：在执行记录中写明用叠加文件实际启动的结果（两个后端都就绪；同一项目的请求经 nginx 落在同一个后端；停止持有者后另一个后端接管）；未能实际启动时写明原因。

## 实现要点
- 不修改 `compose.yaml` 与 `docker/frontend/nginx.conf`：单实例部署保持不变（`compose.yaml` 的健康检查由 P10-10 修改）。
- 文档中的命令都要能在仓库根目录直接执行；不写入任何真实密码。

## ECC 技能
工作项类型：`ci-devops` —— CI、Docker Compose 与部署配置；附加：`docker`。规则见 `.cursor/skills/wp-ecc-routing/SKILL.md`，也可以运行 `python tools/task.py ecc P10-11` 查看。

- 开工前加载的 skill：`deployment-patterns`、`docker-patterns`、`github-ops`
- 提交前调用的审查 agent：`code-reviewer`
- 提交信息：skill `conventional-commit-review`（或 agent `commit-reviewer`）起草，由 `tools/task.py finish` 校验；不写尾注，提交由人运行 `tools/task.py commit` 确认

## 验收
```bash
docker compose -f compose.yaml -f compose.cluster.yaml config -q
```

## 完成判据
- [x] 产出清单中的每一项都已存在
- [x] 验收命令全部通过
- [x] 全量检查通过（由 `python tools/task.py test` 自动执行）
- [x] 执行记录已填写（含本地启动验证的结果）

## 不在本卡范围
- Kubernetes、Helm 与云负载均衡的配置
- 自动化的多实例验收测试（P10-12）

## 执行记录
- 日期：2027-01-01
- 分支：chore/p10-11-cluster-compose-ops-doc
- 测试：2027-01-01T23:43:17+08:00 通过（3 项）
- 实际改动：Added compose.cluster.yaml (backend + backend-2, exclusive data volumes, WP_CLUSTER_*, 40s stop_grace_period), docker/frontend/nginx.cluster.conf (quoted UUID map, hash consistent, clear X-WP-Cluster-Hop, overwrite X-Forwarded-For, /mcp), docs/ops/multi-instance.md, and cluster error codes in docs/api/README.md. Empty hash keys round-robin on nginx:alpine, so a single upstream is enough. Local start: both backends 200 ready; 15/15 GETs for project 960ceafc-9f23-422a-8d01-0d5627d29fae hashed to backend-2; after kill backend, GET /ontologies acquired the lease on backend-2 (epoch 2). instances was not started (jar not built; not required for this check). Stack stopped afterwards.
- 偏差：无
- 审查：code-reviewer
