package com.shibo.coach.config;

import com.shibo.coach.auth.OriginInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final OriginInterceptor originInterceptor;

    private final AppProperties properties;

    public WebConfig(OriginInterceptor originInterceptor, AppProperties properties) {
        this.properties = properties;
        this.originInterceptor = originInterceptor;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        // 等待提供商超时和后端写出 SSE 降级终态，避免容器提前切断连接。
        configurer.setDefaultTimeout((properties.ai().timeoutSeconds() + 20L) * 1000);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(originInterceptor).addPathPatterns("/api/v1/**");
    }
}
