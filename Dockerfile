# =============================================================================
# InfiniteChat-Agent 运行镜像
#
# 中间件（本地 Docker 实测）：agent-redis 1008->6379 密码 REDACTED
#                            pgvector   54328->5432 root/REDACTED 库 agent 表 agent_embedding
# 本应用：server.port=10010，context-path=/api
#
# 关键点1：容器内 127.0.0.1 是容器自己，application.yaml 里的 127.0.0.1 必须被覆盖
# 关键点2：application.yaml 的 rags.docs-path 是 Windows 绝对路径，必须覆盖成 /data/docs
# 关键点3：SERVER_SERVLET_CONTEXT_PATH 必须显式给出，否则 /api/actuator/health 会 404
#          （HEALTHCHECK 和前端 chat.html 的同源推导都依赖 /api 前缀）
# 关键点4：本镜像刻意不安装 uv/uvx。McpToolConfig 里 `uvx mcp-server-time` 那段是注释状态，
#          运行期不需要 Python 工具链；而 uv 安装脚本会去 GitHub Releases 拉二进制，
#          在国内服务器上极易卡死（实测 build 永久挂在该步骤）。若将来要启用，
#          见文件末尾的“可选：启用 uv”说明。
# =============================================================================

# 项目 pom.xml 为 java.version=17
FROM eclipse-temurin:17-jre

# 1. 固定 UID/GID 1001；必须加 -m -d，uv 的缓存写在 $HOME 下
RUN groupadd -g 1001 appgroup && \
    useradd -r -m -d /home/appuser -u 1001 -g appgroup -s /usr/sbin/nologin appuser

WORKDIR /app

# 2. 时区 + curl（HEALTHCHECK 用）+ CA 证书（访问大模型 HTTPS 用）
ENV TZ=Asia/Shanghai
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone \
    && rm -rf /var/lib/apt/lists/*

# 3. 运行参数（默认=本地环境；云端用 docker run -e 覆盖，见 README）
#    host.docker.internal：Docker Desktop 自带；Linux 需 docker run 加 --add-host=host.docker.internal:host-gateway
#    注意：服务器上 redis 若映射成 59000，需要 -e SPRING_DATA_REDIS_PORT=59000 覆盖
ENV SPRING_DATA_REDIS_HOST=host.docker.internal \
    SPRING_DATA_REDIS_PORT=1008 \
    SPRING_DATA_REDIS_TTL=3600 \
    PGVECTOR_HOST=host.docker.internal \
    PGVECTOR_PORT=54328 \
    PGVECTOR_DATABASE=agent \
    PGVECTOR_USER=root \
    PGVECTOR_TABLE=agent_embedding \
    RAGS_DOCS_PATH=/data/docs \
    SERVER_PORT=10010 \
    SERVER_SERVLET_CONTEXT_PATH=/api \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8"

# 4. 复制 jar（必须先 mvn clean package，见第四节）
COPY target/InfiniteChat-Agent-0.0.1-SNAPSHOT.jar /app/app.jar

# 5. 初始文档备份（容器重建后自动补回 /data/docs）
COPY src/main/resources/docs/ /init-docs/

# 6. 数据目录 + 权限归属 appuser
RUN mkdir -p /data/docs \
    && chown -R appuser:appgroup /app /init-docs /data /home/appuser

USER appuser

EXPOSE 10010

VOLUME /tmp

# 7. 健康检查（context-path 是 /api，见关键点3）
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD curl -fsS http://127.0.0.1:10010/api/actuator/health || exit 1

# 8. 启动：补文档 → 启动 JVM
ENTRYPOINT ["sh", "-c", "echo \"Current User: $(whoami)\" && echo 'Syncing docs -> /data/docs ...' && cp -rn /init-docs/. /data/docs/ 2>/dev/null || true; ls -l /data/docs/ && exec java $JAVA_OPTS -jar /app/app.jar"]

# =============================================================================
# 可选：启用 uv（仅当你在 McpToolConfig 里放开 `uvx mcp-server-time` 时才需要）
#
# 不要直接用官方 install.sh —— 它会从 github.com/astral-sh/uv/releases 拉二进制，
# 国内服务器上会长时间卡在 "downloading uv x.y.z"，导致 docker build 假死。
#
# 推荐做法：先在宿主机上用国内 PyPI 镜像把 uv 取下来，再 COPY 进镜像：
#
#   # 宿主机（一次性）
#   pip download uv==0.13.10 -d /tmp/uvpkg \
#       -i https://pypi.tuna.tsinghua.edu.cn/simple --no-deps
#   cd /tmp/uvpkg && unzip -o 'uv-*.whl' 'uv/uv' -d /tmp/uvbin
#   cp /tmp/uvbin/uv/uv /tmp/uv         # 得到可执行文件
#
#   # Dockerfile 里（useradd 之后、USER appuser 之前）
#   COPY uv /usr/local/bin/uv
#   RUN chmod 755 /usr/local/bin/uv && uv --version \
#       && INIT_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple uv tool install mcp-server-time
#
# 或者把宿主机上已经 warm 好的 uv 缓存目录（$HOME/.local/share/uv）整体 COPY 进镜像。
# =============================================================================
