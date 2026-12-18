package com.shibo.coach.config;

import com.shibo.coach.auth.OriginInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final OriginInterceptor originInterceptor;

    public WebConfig(OriginInterceptor originInterceptor) {
        this.originInterceptor = originInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(originInterceptor).addPathPatterns("/api/v1/**");
    }
}
