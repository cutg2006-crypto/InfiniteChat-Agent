package com.hzr.infinitechatagent.model.dto;

import java.io.Serializable;

import lombok.Data;

@Data
public class KnowledgeRequest implements Serializable {

    /**
     * 用户 id（前端自动生成，便于后续按用户维度隔离知识）
     */
    private Long userId;

    /**
     * 会话 id（前端自动生成，与 /chat 接口使用同一套标识）
     */
    private Long sessionId;

    /**
     * 问题，例如：这个软件叫什么名字？
     */
    private String question;

    /**
     * 答案，例如：本软件名为「千言」...
     */
    private String answer;

    /**
     * (可选) 来源名称，用于模拟 file_name
     */
    private String sourceName;

}