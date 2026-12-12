# InfiniteChat-Agent 单机部署

本教程记录在腾讯云轻量应用服务器上验证 InfiniteChat-Agent 的过程。服务器为 Ubuntu 24.04 LTS（x86_64），套餐为 2 核 4 GB 内存、60 GB SSD。Java 应用由 systemd 管理，Redis、ParadeDB、Prometheus 和 Grafana 由 Docker Compose 管理。

应用与监控服务绑定服务器回环地址，通过 SSH 隧道从本机访问。数据库和 Redis 也只监听回环地址。下面用 `SERVER_IP` 表示服务器地址，用 `PATH_TO_PRIVATE_KEY` 表示本机的私钥文件路径。

| 服务 | 服务器监听地址 | 用途 |
| --- | --- | --- |
| InfiniteChat-Agent | `127.0.0.1:10010` | 聊天、知识库和 Actuator，路径前缀 `/api` |
| Redis | `127.0.0.1:16379` | 模型上下文，TTL 为 3600 秒 |
| ParadeDB | `127.0.0.1:15432` | 1024 维向量与 BM25 索引 |
| Prometheus | `127.0.0.1:9090` | 每 20 秒采集模型及 JVM 指标 |
| Grafana | `127.0.0.1:3000` | 查询 Prometheus 并显示模型监控仪表盘 |

## 1. 配置 Ubuntu 环境

在云控制台确认 SSH 的 TCP 22 对你的来源地址开放。通过 SSH 使用 `ubuntu` 登录，安装 Ubuntu 仓库中的 Docker、Compose 和 Java 17。

```bash
ssh -i PATH_TO_PRIVATE_KEY ubuntu@SERVER_IP
cat /etc/os-release
uname -m
free -h
df -h /
sudo apt-get update
sudo env DEBIAN_FRONTEND=noninteractive apt-get install -y \
  docker.io docker-compose-v2 openjdk-17-jre-headless
sudo systemctl enable --now docker
sudo docker version --format '{{.Server.Version}}'
sudo docker compose version
java -version
```

此次使用 Docker Engine `29.1.3`、Compose `2.40.3` 和 OpenJDK `17.0.21.1`。服务器能访问 DeepSeek、DashScope 与智谱的 HTTPS 地址，但直连 Docker Hub Registry 超时，因此下文显式使用腾讯云内网镜像源。镜像按实际拉取到的摘要固定。非腾讯云机器可用同一镜像原仓库与摘要，再按实际登记的 RepoDigest 校对。 [腾讯云轻量应用服务器 Docker 镜像加速说明](https://cloud.tencent.cn/document/product/1207/45596)

## 2. 打包应用与准备语料

在本机使用 JDK 17 和 Maven，从当前项目源码打包。打包前在部署副本中将 `src/main/resources/application*.yaml` 的实际密码、SMTP 用户和 API Key 改为空值或环境变量引用，检查知识库 Markdown 也没有实际凭据。运行配置在服务器单独保存。本次在已有 Maven 缓存的机器执行了下面的打包命令。

```bash
mvn -o clean package -DskipTests
mkdir -p deploy-bundle/docs
cp target/InfiniteChat-Agent-0.0.1-SNAPSHOT.jar deploy-bundle/app.jar
cp src/main/resources/docs/*.md deploy-bundle/docs/
tar -cf app-and-docs.tar -C deploy-bundle app.jar docs
sha256sum app-and-docs.tar
```

首次构建缺少依赖时去掉 `-o`。Windows PowerShell 可以用 `Get-FileHash .\app-and-docs.tar -Algorithm SHA256` 计算校验和。此次为了保留工作区配置，使用独立源码副本构建；原项目的 PEM 文件没有打包。

在本机通过 SCP 上传应用与语料。在服务器上校对校验和，然后安装到固定目录。下面以手动在服务器填写运行凭据的方式复现，不需要把凭据写进应用归档。

```bash
ssh -i PATH_TO_PRIVATE_KEY ubuntu@SERVER_IP 'install -d -m 0700 "$HOME/ic-agent-upload"'
scp -i PATH_TO_PRIVATE_KEY app-and-docs.tar ubuntu@SERVER_IP:ic-agent-upload/
ssh -i PATH_TO_PRIVATE_KEY ubuntu@SERVER_IP
cd "$HOME/ic-agent-upload"
chmod 600 app-and-docs.tar
sha256sum app-and-docs.tar
tar -xf app-and-docs.tar

getent passwd infinitechat >/dev/null ||
  sudo useradd --system --user-group --home-dir /opt/infinitechat-agent \
    --shell /usr/sbin/nologin infinitechat
sudo install -d -m 0750 -o root -g infinitechat /opt/infinitechat-agent
sudo install -m 0640 -o root -g infinitechat app.jar /opt/infinitechat-agent/app.jar
sudo install -d -m 0750 -o infinitechat -g infinitechat /opt/infinitechat-agent/docs
for file in docs/*.md; do
  sudo install -m 0640 -o infinitechat -g infinitechat "$file" /opt/infinitechat-agent/docs/
done
```


## 3. 创建运行目录与凭据

下文写入系统文件的命令在服务器的 root shell 执行。先生成数据库、Redis 和 Grafana 的独立密码。`.env` 保存服务端本地密码，保留该文件能让容器重建后继续使用已有的持久卷。

```bash
sudo -i
cd /opt/infinitechat-agent
umask 077
if [ ! -f .env ]; then
  printf 'DB_PASSWORD=%s\nREDIS_PASSWORD=%s\nGRAFANA_ADMIN_PASSWORD=%s\n' \
    "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" > .env
fi
chmod 0600 .env
. ./.env

install -d -m 0700 redis-private
cat > redis-private/redis.conf <<EOF
appendonly yes
maxmemory 64mb
maxmemory-policy allkeys-lru
requirepass $REDIS_PASSWORD
EOF
chmod 0444 redis-private/redis.conf

install -d -m 0755 grafana grafana/provisioning \
  grafana/provisioning/datasources grafana/provisioning/dashboards grafana/dashboards
```

Redis 容器内的 Redis 用户需要能读取配置，因此将配置文件设为 `0444`，由宿主机上仅 root 可进入的 `0700` 目录保护。挂载以只读模式进行。

在同一个 root shell 创建应用运行配置。这个文件由 root 写入，由 `infinitechat` 服务组读取。

```bash
install -m 0640 -o root -g infinitechat /dev/null application-runtime.yaml
cat > application-runtime.yaml <<EOF
spring.profiles.active: prod
server.address: 127.0.0.1
server.port: 10010
server.servlet.context-path: /api
spring.data.redis.host: 127.0.0.1
spring.data.redis.port: 16379
spring.data.redis.ttl: 3600
spring.data.redis.password: "$REDIS_PASSWORD"
pgvector.host: 127.0.0.1
pgvector.port: 15432
pgvector.database: agent
pgvector.user: agent
pgvector.password: "$DB_PASSWORD"
pgvector.table: agent_embedding
rags.docs-path: /opt/infinitechat-agent/docs
EOF
```

使用编辑器追加下列键并替换占位值。选择账号有权限调用的 DeepSeek 模型。DashScope 使用项目配置的 `text-embedding-v4` 与 `qwen3-rerank`。

```yaml
deepseek.chat-model.base-url: "https://api.deepseek.com/v1"
deepseek.chat-model.model-name: "YOUR_DEEPSEEK_MODEL"
deepseek.chat-model.api-key: "YOUR_DEEPSEEK_API_KEY"
langchain4j.community.dashscope.chat-model.api-key: "YOUR_DASHSCOPE_API_KEY"
langchain4j.community.dashscope.streaming-chat-model.api-key: "YOUR_DASHSCOPE_API_KEY"
langchain4j.community.dashscope.embedding-model.api-key: "YOUR_DASHSCOPE_API_KEY"
bigmodel.api-key: "YOUR_BIGMODEL_API_KEY"
spring.mail.host: "smtp.example.com"
spring.mail.port: 587
spring.mail.username: "YOUR_SMTP_USERNAME"
spring.mail.password: "YOUR_SMTP_PASSWORD"
```

## 4. 配置并启动依赖服务

下面的文件放在 `/opt/infinitechat-agent` 对应的相对路径下。`compose.yaml` 按摘要固定镜像，其中 Redis 是 `8.4.0`，Prometheus 是 `3.7.3`，Grafana 是 `12.3.0`。此次 ParadeDB 镜像内运行 PostgreSQL `19.0`、`pg_search 0.28.0` 和 `vector 0.8.7`。PostgreSQL 数据卷挂载到该镜像声明的 `/var/lib/postgresql`。

### `compose.yaml`

```yaml
name: infinitechat-agent
x-common: &common
  restart: unless-stopped
  logging:
    options: {max-size: 10m, max-file: "3"}
services:
  redis:
    <<: *common
    image: mirror.ccs.tencentyun.com/library/redis@sha256:c22af04bb576503bf16b3e34a1fd2fd82de0f765afd866d2e380145e0af30d78
    mem_limit: 160m
    ports: ["127.0.0.1:16379:6379"]
    environment:
      REDISCLI_AUTH: "${REDIS_PASSWORD:?}"
    command: [redis-server, /etc/redis/redis.conf]
    volumes:
      - redis-data:/data
      - ./redis-private/redis.conf:/etc/redis/redis.conf:ro
    healthcheck:
      test: [CMD, redis-cli, ping]
      interval: 5s
      timeout: 3s
      retries: 20
  paradedb:
    <<: *common
    image: mirror.ccs.tencentyun.com/paradedb/paradedb@sha256:f2be2be490b2d1992c455d2c493c00b760e145f53873cb12f8405a67764266eb
    mem_limit: 1100m
    shm_size: 192m
    environment:
      POSTGRES_DB: agent
      POSTGRES_USER: agent
      POSTGRES_PASSWORD: "${DB_PASSWORD:?}"
    command: ["postgres", "-c", "shared_buffers=128MB", "-c", "maintenance_work_mem=96MB", "-c", "max_connections=40"]
    ports: ["127.0.0.1:15432:5432"]
    volumes:
      - paradedb-data:/var/lib/postgresql
      - ./init-extensions.sql:/docker-entrypoint-initdb.d/999-agent-extensions.sql:ro
    healthcheck:
      test: [CMD-SHELL, "pg_isready -h 127.0.0.1 -U agent -d agent"]
      interval: 5s
      timeout: 3s
      retries: 30
  prometheus:
    <<: *common
    image: mirror.ccs.tencentyun.com/prom/prometheus@sha256:49214755b6153f90a597adcbff0252cc61069f8ab69ce8411285cd4a560e8038
    mem_limit: 384m
    network_mode: host
    command:
      - --config.file=/etc/prometheus/prometheus.yml
      - --storage.tsdb.path=/prometheus
      - --storage.tsdb.retention.time=3d
      - --storage.tsdb.retention.size=512MB
      - --web.listen-address=127.0.0.1:9090
    volumes:
      - ./prometheus.yml:/etc/prometheus/prometheus.yml:ro
      - prometheus-data:/prometheus
  grafana:
    <<: *common
    image: mirror.ccs.tencentyun.com/grafana/grafana@sha256:70d9599b186ce287be0d2c5ba9a78acb2e86c1a68c9c41449454d0fc3eeb84e8
    mem_limit: 384m
    network_mode: host
    environment:
      GF_SERVER_HTTP_ADDR: 127.0.0.1
      GF_SECURITY_ADMIN_PASSWORD: "${GRAFANA_ADMIN_PASSWORD:?}"
      GF_USERS_ALLOW_SIGN_UP: "false"
      GF_ANALYTICS_REPORTING_ENABLED: "false"
    volumes:
      - grafana-data:/var/lib/grafana
      - ./grafana/provisioning:/etc/grafana/provisioning:ro
      - ./grafana/dashboards:/var/lib/grafana-dashboards:ro
volumes:
  redis-data:
  paradedb-data:
  prometheus-data:
  grafana-data:
```

### `init-extensions.sql`

```sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_search;
```

### `prometheus.yml`

```yaml
global:
  scrape_interval: 20s
scrape_configs:
  - job_name: infinitechat-agent
    metrics_path: /api/actuator/prometheus
    static_configs:
      - targets: ['127.0.0.1:10010']
```

### `grafana/provisioning/datasources/prometheus.yaml`

```yaml
apiVersion: 1
datasources:
  - name: Prometheus
    type: prometheus
    uid: infinitechat-prometheus
    access: proxy
    url: http://127.0.0.1:9090
    isDefault: true
    editable: false
```

### `grafana/provisioning/dashboards/infinitechat.yaml`

```yaml
apiVersion: 1
providers:
  - name: infinitechat
    type: file
    editable: false
    options:
      path: /var/lib/grafana-dashboards
```

### `grafana/dashboards/overview.json`

```json
{"uid":"infinitechat-overview","title":"InfiniteChat-Agent Overview","schemaVersion":39,"version":1,"refresh":"30s","time":{"from":"now-30m","to":"now"},"panels":[{"id":1,"type":"timeseries","title":"Model requests per second","gridPos":{"x":0,"y":0,"w":12,"h":8},"datasource":{"type":"prometheus","uid":"infinitechat-prometheus"},"targets":[{"refId":"A","expr":"sum by (model_name) (rate(ai_model_requests_total{status=\"started\"}[5m]))"}],"fieldConfig":{"defaults":{"unit":"ops"},"overrides":[]}},{"id":2,"type":"timeseries","title":"Model errors per second","gridPos":{"x":12,"y":0,"w":12,"h":8},"datasource":{"type":"prometheus","uid":"infinitechat-prometheus"},"targets":[{"refId":"A","expr":"sum by (model_name) (rate(ai_model_errors_total[5m]))"}],"fieldConfig":{"defaults":{"unit":"ops"},"overrides":[]}},{"id":3,"type":"timeseries","title":"Average model response time","gridPos":{"x":0,"y":8,"w":12,"h":8},"datasource":{"type":"prometheus","uid":"infinitechat-prometheus"},"targets":[{"refId":"A","expr":"sum by (model_name) (rate(ai_model_response_duration_seconds_sum[5m])) / sum by (model_name) (rate(ai_model_response_duration_seconds_count[5m]))"}],"fieldConfig":{"defaults":{"unit":"s"},"overrides":[]}},{"id":4,"type":"timeseries","title":"Token usage per second","gridPos":{"x":12,"y":8,"w":12,"h":8},"datasource":{"type":"prometheus","uid":"infinitechat-prometheus"},"targets":[{"refId":"A","expr":"sum by (model_name, token_type) (rate(ai_model_tokens_total{token_type=~\"input|output\"}[5m]))"}],"fieldConfig":{"defaults":{"unit":"short"},"overrides":[]}}]}
```

首次启动前，确认让容器读取挂载的配置文件。保留 `.env` 和 Redis 私有目录原有权限。

```bash
chmod 0644 compose.yaml init-extensions.sql prometheus.yml \
  grafana/provisioning/datasources/prometheus.yaml \
  grafana/provisioning/dashboards/infinitechat.yaml \
  grafana/dashboards/overview.json
docker compose config --quiet
docker compose up -d --wait --wait-timeout 150
docker compose ps
docker compose exec -T redis env -u REDISCLI_AUTH redis-cli ping </dev/null
docker compose exec -T redis redis-cli ping </dev/null
docker compose exec -T paradedb psql -U agent -d agent -c \
  "SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'pg_search');" </dev/null
```

Redis 的两条命令分别应返回 `NOAUTH` 和 `PONG`。如果通过 `ssh ... bash -s` 执行脚本，保留 `</dev/null`，避免 `docker compose exec` 读取后续脚本内容。

## 5. 启动 Java 应用

将下面的内容保存到 `/etc/systemd/system/infinitechat-agent.service`，然后启动。应用用户能写入知识语料目录；配置和 JAR 由 root 管理。应用的堆上限为 768 MiB，本文的 Compose 配置也对各容器分配了内存限制。

```ini
[Unit]
Description=InfiniteChat-Agent
After=network-online.target docker.service
Wants=network-online.target
Requires=docker.service

[Service]
Type=simple
User=infinitechat
Group=infinitechat
WorkingDirectory=/opt/infinitechat-agent
ExecStart=/usr/bin/java -Xms128m -Xmx768m -XX:+ExitOnOutOfMemoryError -jar /opt/infinitechat-agent/app.jar --spring.config.additional-location=file:/opt/infinitechat-agent/application-runtime.yaml
Restart=on-failure
RestartSec=10
MemoryMax=1350M
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ReadWritePaths=/opt/infinitechat-agent/docs

[Install]
WantedBy=multi-user.target
```

```bash
chmod 0644 /etc/systemd/system/infinitechat-agent.service
systemctl daemon-reload
systemctl enable --now infinitechat-agent.service
systemctl status infinitechat-agent.service --no-pager
journalctl -u infinitechat-agent.service -n 100 --no-pager
```

初次启动需要调用 DashScope 嵌入模型，等待日志中的文档入库和 BM25 建索引结果。应用启动时会重建 `agent_embedding` 专用表，Markdown 语料目录是恢复知识库的持久来源。

## 6. 验证服务与访问页面

```bash
curl -fsS http://127.0.0.1:10010/api/actuator/health
curl -fsS -o /dev/null -w 'chat page: %{http_code}\n' \
  http://127.0.0.1:10010/api/front/chat.html
curl --fail-with-body --max-time 90 -N \
  -H 'Content-Type: application/json' \
  -d '{"userId":1001,"sessionId":2001,"prompt":"请用一句话介绍这个知识库。"}' \
  http://127.0.0.1:10010/api/streamChat
curl -fsS http://127.0.0.1:9090/-/ready
curl -fsS http://127.0.0.1:3000/api/health
curl -fsS -G --data-urlencode 'query=up{job="infinitechat-agent"}' \
  http://127.0.0.1:9090/api/v1/query
docker compose exec -T paradedb psql -U agent -d agent -c \
  "SELECT count(*) AS knowledge_chunks FROM agent_embedding;" </dev/null
docker compose exec -T paradedb psql -U agent -d agent -c \
  "SELECT indexname FROM pg_indexes WHERE tablename = 'agent_embedding';" </dev/null
```

聊天接口可能把业务异常放在响应体中，验证时要确认实际收到了模型回答。Prometheus 最迟在下一轮 20 秒抓取后可查询 `up`；模型面板需要真实聊天流量和至少两轮指标样本。

在本机另开一个终端保持 SSH 隧道运行。

```bash
ssh -N -o ExitOnForwardFailure=yes -i PATH_TO_PRIVATE_KEY -L 10010:127.0.0.1:10010 -L 3000:127.0.0.1:3000 -L 9090:127.0.0.1:9090 ubuntu@SERVER_IP
```

- [聊天页面](http://127.0.0.1:10010/api/front/chat.html)。发送消息后，可以在左侧栏打开历史会话。记录保存在当前浏览器、当前访问地址下。
- [Grafana 仪表盘](http://127.0.0.1:3000/d/infinitechat-overview/)。初次登录使用 `admin`。在自己的 SSH 终端运行 `sudo grep '^GRAFANA_ADMIN_PASSWORD=' /opt/infinitechat-agent/.env`，使用等号后的值登录。
- [Prometheus](http://127.0.0.1:9090/)。检查 `/targets` 中的 `infinitechat-agent` 是否为 `UP`。

## 7. 更新、排错与停止

- 更新程序时重新构建并上传 JAR，使用 `install -m 0640 -o root -g infinitechat 新JAR /opt/infinitechat-agent/app.jar` 替换，再执行 `sudo systemctl restart infinitechat-agent`。避免覆盖运行配置和服务器新增的语料。
- 应用失败先看 `sudo journalctl -u infinitechat-agent -n 120 --no-pager`。向量入库失败时检查 DashScope API 权限和 `pg_search` / `vector` 扩展。Docker 镜像拉取超时可检查腾讯云镜像源连通性。
- 若浏览器连不上，先在服务器检查 `curl http://127.0.0.1:10010/api/actuator/health`，再检查本机 SSH 隧道与端口占用。
- 结束验证时可运行 `sudo systemctl stop infinitechat-agent`，再执行 `sudo docker compose -f /opt/infinitechat-agent/compose.yaml --env-file /opt/infinitechat-agent/.env stop`。服务停止后，命名卷和 Markdown 语料保留。
- 备份至少包含 `/opt/infinitechat-agent/docs` 和受限运行配置。若备份 Redis、ParadeDB、Prometheus 或 Grafana 的命名卷，应按各服务的数据一致性要求执行。

## 本次验证结果

- 应用健康端点返回 `UP`，聊天页通过 SSH 隧道访问成功，页面包含历史会话侧栏。
- 用真实的 `/streamChat` 请求取得 DeepSeek 回复，并确认 Redis 存有本次会话的模型记忆。Redis 无凭据请求返回 `NOAUTH`，认证后返回 `PONG`。
- 成功处理 3 份 Markdown 文件，写入 754 条知识片段，建立 `agent_embedding_bm25_idx`。用 `InfiniteChat` 实际执行了一次 BM25 查询，得到匹配结果。
- Prometheus 目标状态为 `UP`，已抓取真实模型调用指标。Grafana 的 Prometheus 数据源状态为 `OK`，已加载含 4 个面板的 `InfiniteChat-Agent Overview` 仪表盘。
- 应用、Grafana 与 Prometheus 均通过本机 SSH 隧道验收。服务端核对了应用、监控、Redis 和 ParadeDB 的回环监听地址。
- 部署过程中，首次用 Compose 命令行插值传递 Redis 密码时，认证检查发现未生效。改用受保护的 `redis.conf` 文件后，重新创建 Redis 容器并通过认证验收。上文采用修正后的配置。

## 可选步骤。通过服务器公网地址测试

只需要本人从当前网络测试时，可以在服务器上用 Nginx 提供一个来源 IP 受限的 HTTP 入口。Java 服务继续监听 `127.0.0.1:10010`。这个入口转发聊天页面与两个对话接口。

安装 Nginx。

```bash
sudo apt-get install -y nginx
```

将下列内容写入服务器的 `/etc/nginx/sites-available/infinitechat-agent`，把 `CLIENT_ADDRESS` 换成测试者的公网 IPv4 地址。当前 SSH 会话中可用 `printf '%s\n' "$SSH_CONNECTION" | cut -d' ' -f1` 查看 SSH 客户端的来源地址。

```nginx
server {
    listen 80 default_server;
    server_name _;

    allow 127.0.0.1;
    allow CLIENT_ADDRESS;
    deny all;

    client_max_body_size 64k;
    proxy_pass_request_headers on;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_read_timeout 120s;
    proxy_buffering off;

    location = / {
        return 302 /api/front/chat.html;
    }
    location = /api/front/chat.html {
        proxy_pass http://127.0.0.1:10010;
    }
    location = /api/streamChat {
        proxy_pass http://127.0.0.1:10010;
    }
    location = /api/chat {
        proxy_pass http://127.0.0.1:10010;
    }
    location / {
        return 404;
    }
}
```

对于新安装且仍启用默认站点的 Nginx，取消默认站点链接，再启用项目配置。保留已经存在的自定义站点，并在 `nginx -t` 通过后才重新加载。

```bash
if [ "$(readlink /etc/nginx/sites-enabled/default || true)" = /etc/nginx/sites-available/default ]; then
  sudo unlink /etc/nginx/sites-enabled/default
fi
sudo ln -s /etc/nginx/sites-available/infinitechat-agent /etc/nginx/sites-enabled/infinitechat-agent
sudo nginx -t
sudo systemctl enable --now nginx
sudo systemctl reload nginx
```

从允许访问的网络打开 `http://SERVER_IP/api/front/chat.html`，发送一条消息检查流式回复。换网络后若返回 403，核对来源 IP 并更新 `allow`。若连接超时，在腾讯云轻量应用服务器的实例防火墙检查 TCP 80 是否允许测试来源地址。 [腾讯云实例防火墙说明](https://cloud.tencent.com/document/product/1207/44577/)

