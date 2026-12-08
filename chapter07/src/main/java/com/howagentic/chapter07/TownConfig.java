package com.howagentic.chapter07;

import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本章自有配置：模型服务连接 + 工作目录/旅程目录/源码目录/请求预算。
 * 对应 application.yml 中 howagentic.chapter07.* 与 spring.ai.openai.*。
 */
@Component
public class TownConfig {

    private final String baseUrl;
    private final String model;
    private final String workspaceDir;
    private final String runsDir;
    private final String sourceDir;
    private final int callCap;

    public TownConfig(@Value("${spring.ai.openai.base-url:}") String baseUrl,
                      @Value("${spring.ai.openai.chat.options.model:}") String model,
                      @Value("${howagentic.chapter07.workspace-dir:./results}") String workspaceDir,
                      @Value("${howagentic.chapter07.runs-dir:./runs}") String runsDir,
                      @Value("${howagentic.chapter07.source-dir:./src/main/java}") String sourceDir,
                      @Value("${howagentic.chapter07.call-cap:60}") int callCap) {
        this.baseUrl = baseUrl;
        this.model = model;
        this.workspaceDir = workspaceDir;
        this.runsDir = runsDir;
        this.sourceDir = sourceDir;
        this.callCap = callCap;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getModel() {
        return model;
    }

    public String getWorkspaceDir() {
        return workspaceDir;
    }

    public Path getWorkspaceDirPath() {
        return Path.of(workspaceDir);
    }

    public String getRunsDir() {
        return runsDir;
    }

    public Path getRunsDirPath() {
        return Path.of(runsDir);
    }

    public String getSourceDir() {
        return sourceDir;
    }

    public Path getSourceDirPath() {
        return Path.of(sourceDir);
    }

    public int getCallCap() {
        return callCap;
    }
}
