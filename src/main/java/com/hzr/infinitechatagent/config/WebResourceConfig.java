package com.hzr.infinitechatagent.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 额外把一个目录挂成静态资源，不影响默认的 classpath:/static/ 等位置。
 *
 * 页面文件实际位置：src/main/resources/front/chat.html
 * 编译后位置：      target/classes/front/chat.html
 *                   即 classpath:/front/
 *
 * 访问地址：http://localhost:10010/api/front/chat.html
 *          （/api 来自 server.servlet.context-path，不需要写在配置里）
 */
@Configuration
public class WebResourceConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/front/**")
                // 用 classpath: 而不是 file: —— 文件在 resources/front 下，
                // 编译后被复制进 classpath，file:./front/ 指的是"工作目录下的 front 文件夹"，
                // 项目根并没有这个目录，所以之前会 404。
                .addResourceLocations("classpath:/front/");
    }
}