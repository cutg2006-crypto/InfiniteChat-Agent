# 本地可观测性栈（Prometheus + Grafana）

## 前置：确认应用自己的端点能出数

应用启动后先在本机验证：

```bash
curl http://localhost:8080/actuator/prometheus
```

能看到 `ai_model_requests_total` 之类的文本才继续。

> 如果你的应用端口不是 8080（比如 IDE 里配了 `--server.port=10010`），
> 改 `prometheus.yml` 里的 `targets`。

## 启动

```bash
cd deploy
docker compose up -d
docker compose ps
```

| 服务 | 地址 | 账号 |
|---|---|---|
| Prometheus | http://localhost:9090 | 无 |
| Grafana | http://localhost:3000 | admin / admin |

## 验证抓取成功

1. 打开 http://localhost:9090/targets
2. `infinitechat-agent-local` 那一行应该是 **UP**
3. 打开 http://localhost:9090/graph ，输入 `ai_model_requests_total` 查询

如果 target 是 DOWN，看 `docker compose logs -f prometheus`，通常是：

- 应用没启动 / 端口不对
- 应用跑在容器里但 `host.docker.internal` 不通（Linux 需要 extra_hosts，compose 里已配）
- `/actuator/prometheus` 没暴露（看 `application.yaml` 的 `management.endpoints`）

## Grafana

启动后数据源和看板会自动装配（provisioning）：

- 数据源：Prometheus，uid `PBFA97CFB590B2093`（和 `dashboard.json` 里引用的 uid 对齐）
- 看板：Dashboards → InfiniteChat → **AI 监控看板**

## 说明

`AiModelMetricsCollector` 里的 `Timer` 已开启 `publishPercentileHistogram()`，
看板中的 P50/P90/P99 分位数面板可直接出数（序列数会随桶数增加）。

## 停止 / 清理

```bash
docker compose down          # 停掉，保留数据
docker compose down -v       # 停掉并删除 Prometheus / Grafana 数据卷
```
