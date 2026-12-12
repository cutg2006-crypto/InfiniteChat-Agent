package com.hzr.infinitechatagent.controller;


import com.hzr.infinitechatagent.ai.AiChat;
import com.hzr.infinitechatagent.model.dto.ChatRequest;
import com.hzr.infinitechatagent.model.dto.KnowledgeRequest;
import com.hzr.infinitechatagent.monitor.MonitorContext;
import com.hzr.infinitechatagent.monitor.MonitorContextHolder;
import com.hzr.infinitechatagent.utils.AppendToFile;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;


@Slf4j
@RestController
public class AiChatController {

    private static final String DEFAULT_SESSION_ID = "default";

    @Resource
    private AiChat aiChat;

    @Resource
    private EmbeddingStoreIngestor embeddingStoreIngestor;

    @Value("${rags.docs-path}")
    private String docsPath;



    private final  String  TARGET_FILENAME = "InfiniteChat.md";

    @PostMapping("/chat")
    public String chat(@RequestBody ChatRequest chatRequest) {
        log.info("记录到新对话，用户ID： " + chatRequest.getUserId() + " 会话ID： " + chatRequest.getSessionId() + " 用户发送： " + chatRequest.getPrompt() );
        MonitorContextHolder.setContext(MonitorContext.builder().userId(chatRequest.getUserId()).sessionId(chatRequest.getSessionId()).build());
        String chat = aiChat.chat(chatRequest.getSessionId(), chatRequest.getPrompt());
        MonitorContextHolder.clearContext();
        return chat;
    }

    @PostMapping("/streamChat")
    public Flux<String> streamChat(@RequestBody ChatRequest chatRequest) {
        log.info("记录到新对话，用户ID： " + chatRequest.getUserId() + " 会话ID： " + chatRequest.getSessionId() + " 用户发送： " + chatRequest.getPrompt() );
        MonitorContext context = MonitorContext.builder()
                .userId(chatRequest.getUserId())
                .sessionId(chatRequest.getSessionId())
                .build();

        return Flux.defer(() -> {
            MonitorContextHolder.setContext(context);
            return aiChat.streamChat(chatRequest.getSessionId(), chatRequest.getPrompt())
                    .doFinally(signal -> MonitorContextHolder.clearContext());
        });
    }

    @PostMapping("/insert")
    public String insertKnowledge(@RequestBody KnowledgeRequest knowledgeRequest) {
        // 1. 格式化内容
        String formattedContent = String.format("### Q：%s\n\nA：%s", knowledgeRequest.getQuestion(), knowledgeRequest.getAnswer());

        // 2. 写入物理文件 (InfiniteChat.md)
        boolean writeSuccess = AppendToFile.appendToFile(docsPath, formattedContent, knowledgeRequest.getSourceName());
        if (!writeSuccess) {
            return "插入失败：无法写入本地文件";
        }

        // 3. 存入向量数据库 (RAG)
        try {
            // 设置来源元数据
            String sourceName = (knowledgeRequest.getSourceName() != null) ? knowledgeRequest.getSourceName() : TARGET_FILENAME;
            Metadata metadata = Metadata.from("file_name", sourceName);

            // 创建文档并 Embedding
            Document document = Document.from(formattedContent, metadata);
            embeddingStoreIngestor.ingest(document);

            log.info("RAG - 新增知识点成功: {}", knowledgeRequest.getQuestion());
            return "插入成功：已同步至 " + knowledgeRequest.getSourceName() + " 及向量数据库";
        } catch (Exception e) {
            log.error("RAG - 向量化失败", e);
            return "插入部分成功：文件已写入，但向量库更新失败";
        }
    }



}
