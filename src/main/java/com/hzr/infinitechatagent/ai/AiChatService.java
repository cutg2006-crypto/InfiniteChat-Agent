package com.hzr.infinitechatagent.ai;

import java.util.List;

import com.hzr.infinitechatagent.ai.AiChat;
import com.hzr.infinitechatagent.skill.SkillTool;
import com.hzr.infinitechatagent.tool.EmailTool;
import com.hzr.infinitechatagent.tool.RagTool;
import com.hzr.infinitechatagent.tool.TimeTool;

import dev.langchain4j.community.store.memory.chat.redis.RedisChatMemoryStore;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.loader.FileSystemDocumentLoader;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiChatService {

    @Resource(name = "dsChatModel")
    private ChatModel chatModel;

    /**
     * AiChat.streamChat 的返回值是 Flux<String>，langchain4j 要求它必须绑定一个
     * StreamingChatModel；QwenChatModel 只实现了 (阻塞式) ChatModel，不能顶替。
     */
    @Resource(name = "dsStreamingChatModel")
    private StreamingChatModel streamingChatModel;

    @Resource
    private McpToolProvider mcpToolProvider;

    @Resource
    private RedisChatMemoryStore redisChatMemoryStore;

    // ★ 由混合检索改为「混合检索 + rerank 精排」的两阶段检索出口
    @Resource
    @Qualifier("rerankingContentRetriever")
    private ContentRetriever rerankingContentRetriever;

    @Resource
    private RagTool ragTool;

    @Resource
    private EmailTool emailTool;

    // ★ 新增：Skills 运行时
    @Resource
    private SkillTool skillTool;


    /**
     * 注意：ragTool 必须由容器注入，不能 new。
     * 手动 new 出来的实例上 @Value / @Resource 都不会生效（字段全为 null），
     * 工具被调用时会抛异常。把它声明为方法参数，Spring 会把 RagTool Bean 注入进来。
     */
    @Bean
    public AiChat aiChat() {

        return AiServices.builder(AiChat.class)
                .chatModel(chatModel)
                .streamingChatModel(streamingChatModel)


                // ★ L1：把技能清单追加到 @SystemMessage 读到的提示词后面。
                //   transformer 跑在 @SystemMessage 解析之后，所以 AiChat 接口一行都不用改。
                .systemMessageTransformer(sm -> sm + "\n\n" + skillTool.catalog())

                .chatMemoryProvider(memoryId -> MessageWindowChatMemory
                        .builder()
                        .id(memoryId)
                        .chatMemoryStore(redisChatMemoryStore)
                        .maxMessages(20)
                        .build())
                .contentRetriever(rerankingContentRetriever)
                // ★ 末尾追加 skillTool，让模型能调 loadSkill
                .tools(new TimeTool(), ragTool, emailTool, skillTool)
                .toolProvider(mcpToolProvider)
                .build();
    }
}