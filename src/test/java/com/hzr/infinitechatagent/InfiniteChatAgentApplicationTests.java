package com.hzr.infinitechatagent;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;

import java.util.List;

/**
 * 只验证 Spring 容器能否正常装配，不依赖任何外部服务（PostgreSQL / Redis / 大模型 / MCP）。
 *
 * <p>做法：{@code application-test.yaml} 里通过 {@code pgvector.enabled=false}、
 * {@code mcp.enabled=false} 关掉启动即连外部服务的两个配置类，
 * 再由下面的 {@link TestDoubles} 注入真实可用、但不联网的实现。
 *
 * <p>测试替换 BM25 的独立数据源和 JdbcTemplate，避免应用上下文启动时连接 PostgreSQL。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(InfiniteChatAgentApplicationTests.TestDoubles.class)
class InfiniteChatAgentApplicationTests {

    @MockitoBean(name = "pgDataSource")
    private DataSource pgDataSource;

    @MockitoBean(name = "jdbcTemplate")
    private JdbcTemplate jdbcTemplate;

    /** 向量维度，与生产 pgvector 配置保持一致 */
    private static final int DIMENSION = 1024;

    @Test
    void contextLoads() {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestDoubles {

        /** 替代 PgVectorEmbeddingStore：纯内存实现，不会建立任何数据库连接 */
        @Bean
        @Primary
        EmbeddingStore<TextSegment> inMemoryEmbeddingStore() {
            return new InMemoryEmbeddingStore<>();
        }

        /** 替代 DashScope embedding 模型：返回固定维度的零向量，不发网络请求 */
        @Bean
        @Primary
        EmbeddingModel stubEmbeddingModel() {
            return new EmbeddingModel() {
                @Override
                public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
                    List<Embedding> embeddings = textSegments.stream()
                            .map(segment -> Embedding.from(new float[DIMENSION]))
                            .toList();
                    return Response.from(embeddings);
                }

                @Override
                public int dimension() {
                    return DIMENSION;
                }
            };
        }

        /** 替代真实 MCP 客户端：没有 mcpClient，provideTools 返回空，不会连 bigmodel */
        @Bean
        @Primary
        McpToolProvider noopMcpToolProvider() {
            return McpToolProvider.builder()
                    .mcpClients(List.of())
                    .build();
        }
    }
}
