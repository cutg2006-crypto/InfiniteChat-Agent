# InfiniteChat-Agent

InfiniteChat-Agent 是一个基于 Spring Boot 和 LangChain4j 的知识库问答服务。它提供流式聊天、多轮对话、历史会话侧栏和在线语料录入，并将向量检索与 BM25 关键词检索结合起来，为模型提供参考资料。

## 技术栈

| 层级 | 组件 | 在项目中的用途 |
| --- | --- | --- |
| 前端 | HTML、CSS、原生 JavaScript | Spring MVC 提供静态聊天页。浏览器读取流式响应，并按 `userId` 用 `localStorage` 保存对话记录。 |
| 后端 | JDK 17、Spring Boot 3.5.9、Spring MVC、Maven | 提供聊天、语料录入、RAG 评测与监控端点。流式接口返回 Reactor `Flux<String>`。 |
| Agent | LangChain4j 1.17.2、社区组件 1.17.2-beta27 | 组装模型、检索、输入校验、会话记忆和工具调用。 |
| 对话模型 | DeepSeek、通义千问 | `/chat` 和 `/streamChat` 绑定 DeepSeek 的 OpenAI 兼容客户端。`dev`、`test` 下的 `/eval/rag` 使用 DashScope 的 Qwen 对话模型。 |
| 向量化与精排 | DashScope `text-embedding-v4`、`qwen3-rerank` | 生成 1024 维向量，对混合检索候选做相关性精排。 |
| 对话记忆 | Redis、Jedis | 按 `sessionId` 保存最近最多 20 条模型上下文消息，过期时间由 `spring.data.redis.ttl` 控制。 |
| 知识检索 | ParadeDB（PostgreSQL + `pgvector` + `pg_search`） | `pgvector` 做语义召回，`pg_search` 提供带中文分词的 BM25 索引。两路检索共用同一个数据库和知识表。 |
| 工具 | 智谱 MCP 网页搜索、Skills、Spring Mail/SMTP | 按需调用网页搜索、读取技能说明、查询时间或发送邮件。 |
| 可观测性 | Spring Boot Actuator、Micrometer、Prometheus、Grafana | 应用通过 Actuator 导出指标；Prometheus 定期抓取并保存；Grafana 以 Prometheus 为数据源展示仪表盘。 |
| 容器 | Docker、Eclipse Temurin 17 JRE | `Dockerfile` 将 Maven 打包的 JAR 封装为应用镜像。 |

## 知识库与对话流程

1. 启动时，`RagDataLoader` 从 `rags.docs-path` 加载语料，按 Markdown 标题切分，再把文本及向量写入知识表。`PgBm25IndexInitializer` 随后在同一张表上建立 BM25 索引。
2. 收到问题后，向量检索和 BM25 分别召回候选。RRF（倒数排名融合）按两路结果的排名合并并去重，再交给 `qwen3-rerank` 精排。`rag.recall-top-n` 默认 20，`rag.rerank-top-k` 默认 5。
3. 聊天接口把检索结果和 Redis 中的会话上下文交给 DeepSeek。页面也可以通过「插入语料」追加 Markdown 问答，并同步写入向量库。

知识表会在应用启动时重建。请给 `pgvector.table` 配置应用专用表，并持久化 Markdown 语料目录。使用只有 `pgvector` 扩展的实例时，BM25 建索引和关键词召回无法正常工作。

## 本地运行

准备 JDK 17、Maven、Redis 和一套能启用 `vector` 与 `pg_search` 的 ParadeDB 实例。创建应用数据库，并确认数据库账号能启用扩展、创建表和索引。Prometheus 和 Grafana 可按需单独运行，接入方式见下文。

在项目根目录创建 `application-local.yaml`，并填写自己的服务地址和凭据。`rags.docs-path` 要指向应用可读写的语料目录。示例使用占位值，本地配置文件应留在本机。

```yaml
server:
  port: 8080
spring:
  data:
    redis:
      host: 127.0.0.1
      port: 6379
      password: YOUR_REDIS_PASSWORD
      ttl: 3600
  mail:
    host: smtp.example.com
    port: 587
    username: YOUR_SMTP_USERNAME
    password: YOUR_SMTP_PASSWORD
pgvector:
  host: 127.0.0.1
  port: 5432
  database: agent
  user: YOUR_DB_USER
  password: YOUR_DB_PASSWORD
  table: agent_embedding
deepseek:
  chat-model:
    base-url: https://api.deepseek.com/v1
    api-key: YOUR_DEEPSEEK_API_KEY
    model-name: YOUR_DEEPSEEK_MODEL
langchain4j:
  community:
    dashscope:
      chat-model:
        api-key: YOUR_DASHSCOPE_API_KEY
      streaming-chat-model:
        api-key: YOUR_DASHSCOPE_API_KEY
      embedding-model:
        api-key: YOUR_DASHSCOPE_API_KEY
bigmodel:
  api-key: YOUR_BIGMODEL_API_KEY
rags:
  docs-path: ./src/main/resources/docs
```

Spring Boot 也会从启动目录下的 config/ 加载本机配置。可以把私有设置放在忽略的 config/application.yaml 或对应的 profile 文件里。

应用默认使用 `dev` profile。以下命令打包并加载上面的本地配置。

```shell
mvn clean package -DskipTests
java -jar target/InfiniteChat-Agent-0.0.1-SNAPSHOT.jar --spring.config.additional-location=file:./application-local.yaml
```

启动后打开 [聊天页面](http://localhost:8080/front/chat.html)，通过 [健康检查](http://localhost:8080/actuator/health) 确认应用状态。

### 容器运行

`Dockerfile` 从 `target/` 复制已打包的 JAR，应用默认监听 `10010`，路径前缀为 `/api`。运行时按实际环境覆盖 Redis 和 `PGVECTOR_*` 配置，尤其要把 `PGVECTOR_HOST`、`PGVECTOR_PORT` 指向容器内可访问的 ParadeDB 地址。当前 `dev` 配置示例使用 ParadeDB 映射端口 `54329`，`prod` 配置和 Dockerfile 中的 `54328` 需根据实际实例调整。若启用 `prod`，可设置 `SPRING_PROFILES_ACTIVE=prod`。

将 `/data/docs` 挂载到持久化存储，并确保容器用户 UID `1001` 可写。容器内的应用与 Redis、ParadeDB、Prometheus、Grafana 各自独立运行。可访问 [容器聊天页面](http://localhost:10010/api/front/chat.html) 和 [容器健康检查](http://localhost:10010/api/actuator/health)。

## Prometheus 与 Grafana

`AiModelMonitorListener` 在模型调用的请求、响应和错误回调中向 Micrometer 写入指标。Actuator 提供 [本地指标端点](http://localhost:8080/actuator/prometheus)，Docker 默认路径是 `/api/actuator/prometheus`。

| 指标 | 含义 |
| --- | --- |
| `ai_model_requests_total` | 模型调用计数，`status` 包括 `started`、`success`、`error`。统计调用量时用 `status="started"`，避免把同一次调用的开始和结果重复计入。 |
| `ai_model_errors_total` | 模型错误次数，可按 `model_name` 等标签查看。 |
| `ai_model_tokens_total` | Token 累计用量，`token_type` 包括 `input`、`output`、`total`。 |
| `ai_model_response_duration_seconds` | 模型调用耗时，由 Micrometer Timer 导出计数与累计耗时等序列。 |

启动独立的 Prometheus 和 Grafana 实例后，将抓取任务加入 Prometheus 配置。下面以同一容器网络中的应用服务名 `infinitechat-agent` 和应用镜像默认端口为例。

```yaml
scrape_configs:
  - job_name: infinitechat-agent
    metrics_path: /api/actuator/prometheus
    static_configs:
      - targets: ['infinitechat-agent:10010']
```

应用直接在宿主机以 `8080` 启动时，把 `metrics_path` 改为 `/actuator/prometheus`，并把 `targets` 改为 Prometheus 所在环境能访问的宿主机地址。然后在 Prometheus 中查询 `up{job="infinitechat-agent"}`，确认返回 `1`。

在 Grafana 中添加 Prometheus 数据源，填入 Grafana 能访问的 Prometheus 地址。在同一会话中发送几条消息，等待 Prometheus 完成至少两次抓取后，可以用下面的 PromQL 创建按模型展示调用速率的面板。

```promql
sum by (model_name) (rate(ai_model_requests_total{job="infinitechat-agent",status="started"}[5m]))
```

## 使用历史会话

1. 点击左上角的侧边栏图标展开或收起「历史会话」。列表按最近消息排序，显示首条用户消息和最近一条消息的时间。将鼠标移到侧边栏上可用滚轮独立浏览。
2. 点击「新会话」开始一段新对话。点击历史记录可以查看消息，并沿用原来的 `sessionId` 继续发送。桌面端切换会话后侧栏保持展开，窄屏端会自动收起。
3. 刷新页面会恢复当前会话。旧版页面保存在同一浏览器、同一站点下的消息也能从侧栏打开。

聊天记录保存在当前浏览器的 `localStorage`，作用域为同一站点和当前 `userId`。Redis 上下文过期后，仍可查看本地消息。模型继续回复时只能使用 Redis 中仍保留的上下文。

## HTTP 接口

以下路径以应用根路径为基准。Docker 默认在每条路径前加 `/api`。

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| GET | `/front/chat.html` | 聊天页面 |
| POST | `/chat` | 返回完整回复 |
| POST | `/streamChat` | 流式返回回复 |
| POST | `/insert` | 插入问答语料，请求包含 `question`、`answer`，可选 `sourceName` |
| POST | `/eval/rag` | 返回答案和命中资料，请求包含 `question`，仅在 `dev`、`test` profile 启用 |
| GET | `/actuator/health` | 健康检查 |
| GET | `/actuator/info` | 应用信息 |
| GET | `/actuator/prometheus` | Prometheus 指标 |

`/chat` 与 `/streamChat` 使用相同的 JSON 请求体。

```json
{"userId": 1001, "sessionId": 2001, "prompt": "这个项目支持哪些功能？"}
```

## 代码入口

| 路径 | 内容 |
| --- | --- |
| [`ai/`](src/main/java/com/hzr/infinitechatagent/ai/) | Agent 组装、模型选择和会话记忆窗口 |
| [`config/`](src/main/java/com/hzr/infinitechatagent/config/) | 数据库、模型、检索和 MCP 配置 |
| [`rag/`](src/main/java/com/hzr/infinitechatagent/rag/) | Markdown 切分、混合检索与重排 |
| [`job/`](src/main/java/com/hzr/infinitechatagent/job/) | 启动时加载语料和创建 BM25 索引 |
| [`controller/`](src/main/java/com/hzr/infinitechatagent/controller/) | 对话和语料接口 |
| [`monitor/`](src/main/java/com/hzr/infinitechatagent/monitor/) | 模型监听器和指标收集器 |
| [`ragas/`](src/main/java/com/hzr/infinitechatagent/ragas/) | RAG 评测接口 |
| [`front/chat.html`](src/main/resources/front/chat.html) | 浏览器聊天页 |
| [`docs/`](src/main/resources/docs/) 与 [`skills/`](src/main/resources/skills/) | 初始知识库文档与技能定义 |
| [`src/test/`](src/test/) | Spring 上下文测试及 `test` profile |

