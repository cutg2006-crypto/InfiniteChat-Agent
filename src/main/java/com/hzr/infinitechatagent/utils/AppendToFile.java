package com.hzr.infinitechatagent.utils;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;

@Slf4j
public class AppendToFile {

    /**
     * 注意：Spring 无法给 static 字段注入 @Value（这里原来 docsPath 永远是 null，
     * 调用时会 NPE），所以 docsPath 由调用方传入。
     */
    public static synchronized boolean appendToFile(String docsPath, String content, String sourceName) {
        try {
            // 拼接完整路径
            Path filePath = Paths.get(docsPath, sourceName);
            log.info("文件实际写入位置: {}", filePath.toAbsolutePath());
            // 如果文件不存在，先创建
            if (!Files.exists(filePath)) {
                Files.createDirectories(filePath.getParent());
                Files.createFile(filePath);
            }

            // 准备要写入的文本，前后加换行符确保格式独立
            String textToAppend = "\n\n" + content;

            // 执行追加写入
            Files.writeString(
                    filePath,
                    textToAppend,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.CREATE
            );
            return true;
        } catch (IOException e) {
            log.error("RAG - 写入本地文件失败: {}", e.getMessage(), e);
            return false;
        }
    }
}
