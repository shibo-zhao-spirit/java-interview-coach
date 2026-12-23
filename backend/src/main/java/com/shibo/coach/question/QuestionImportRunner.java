package com.shibo.coach.question;

import com.shibo.coach.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.InputStream;

/** 启动时导入题库；文件不存在跳过，文件存在但不合法则启动失败（避免带坏题库上线）。 */
@Component
public class QuestionImportRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(QuestionImportRunner.class);

    private final QuestionImportService service;
    private final ResourceLoader resourceLoader;
    private final AppProperties properties;
    private final String privatePath;

    public QuestionImportRunner(QuestionImportService service, ResourceLoader resourceLoader,
                                AppProperties properties,
                                @Value("${app.private-questions-path:}") String privatePath) {
        this.privatePath = privatePath;
        this.service = service;
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        String path = properties.questionsPath();
        Resource resource = resourceLoader.getResource(path);
        if (!resource.exists()) {
            log.warn("题库文件不存在，跳过导入: {}", path);
            return;
        }
        Resource extra = privatePath.isBlank() ? null : resourceLoader.getResource(privatePath);
        try (InputStream in = resource.getInputStream();
             InputStream personal = extra != null && extra.exists() ? extra.getInputStream() : null) {
            service.importBank(in, personal);
        }
    }
}
