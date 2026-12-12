package com.hzr.infinitechatagent.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;

import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MCP 工具配置。
 *
 * <p>{@code DefaultMcpClient} 启动时需要连 bigmodel 的 SSE 服务，
 * 用 {@code mcp.enabled} 开关控制：默认开启（matchIfMissing），
 * 单元测试里设为 false，改用无客户端实例注入，避免打包/CI 依赖外网。
 */
@Configuration
@ConditionalOnProperty(name = "mcp.enabled", havingValue = "true", matchIfMissing = true)
public class McpToolConfig {

    @Value("${bigmodel.api-key}")
    private String apiKey;

    @Bean
    public McpToolProvider mcpToolProvider() {

        // 智谱的 MCP SSE 接口握手后只推一个 event:endpoint 就不再发任何数据(无心跳),
        // 而 HttpMcpTransport 默认 timeout=60s 且会同时作用到 callTimeout/readTimeout,
        // 于是每 60 秒必掉一次线并重连(SseEventListener 报 SocketTimeoutException)。
        // 这里放大到 30 分钟,把无意义的重连频率降到最低。
        // 注意 okhttp 的 callTimeout 会封顶整条流的寿命,所以做不到"永不重连"。
        McpTransport searchTransport = new StreamableHttpMcpTransport.Builder()
                .url("https://open.bigmodel.cn/api/mcp/web_search/mcp")  // 用能响应的那个端点，去掉 ?Authorization
                .customHeaders(ctx -> Map.of("Authorization", apiKey.trim()))
                .logRequests(true)
                .logResponses(true)
                .build();

        McpClient searchClient = new DefaultMcpClient.Builder()
                .key("BigModelSearchMcpClient")
                .transport(searchTransport)
                .build();

//        McpTransport timeTransport = new StdioMcpTransport.Builder()
//                .command(Arrays.asList("uvx", "mcp-server-time", "--local-timezone=Asia/Shanghai"))
//                .build();
//
//
//        McpClient timeClient = new DefaultMcpClient.Builder()
//                .key("timeClient")
//                .transport(timeTransport)
//                .build();

        return McpToolProvider.builder()
                .mcpClients(Arrays.asList(searchClient))
                .build();
    }
}