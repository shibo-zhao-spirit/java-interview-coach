package com.shibo.coach.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.config.AppProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AiConfiguration {
    @Bean
    AiClient aiClient(AppProperties properties, PromptBuilder prompts, ObjectMapper json) {
        // 密钥只从进程环境读取，不绑定到可打印的配置对象，也不接受命令行参数覆盖。
        return create(System.getenv("AI_API_KEY"), properties, prompts, json);
    }

    static AiClient create(String key, AppProperties properties, PromptBuilder prompts, ObjectMapper json) {
        return key == null || key.isBlank() ? new MockAiClient()
                : new DeepSeekAiClient(properties, prompts, json, key.strip());
    }
}
