package com.hzr.infinitechatagent.config;

import com.hzr.infinitechatagent.monitor.AiModelMonitorListener;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.List;

@Configuration
public class DeepSeekModelConfig {
    @Value("${deepseek.chat-model.api-key}")  private String apiKey;
    @Value("${deepseek.chat-model.model-name}") private String modelName;
    @Value("${deepseek.chat-model.base-url:https://api.deepseek.com/v1}") private String baseUrl;
    @Resource
    private AiModelMonitorListener monitor;

    @Bean
    public ChatModel dsChatModel() {
        return OpenAiChatModel.builder()
                .baseUrl(baseUrl).apiKey(apiKey).modelName(modelName)
                .listeners(List.of(monitor)).build();
    }
    @Bean
    public StreamingChatModel dsStreamingChatModel() {
        return OpenAiStreamingChatModel.builder()
                .baseUrl(baseUrl).apiKey(apiKey).modelName(modelName)
                .listeners(List.of(monitor)).build();
    }
}