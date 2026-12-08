package com.howagentic.chapter02.core;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 第 2 章运行配置：对应 Python 版 travel_assistant/config.toml 的预算与任务，
 * 以及 run.py / route_experiment.py 的命令行开关。
 *
 * <p>插件开关（mcp / skill / discovery / maps）由各运行模式固定：
 * 基础版（mode=base）允许通过命令行参数临时开启；route / skill / discovery
 * 实验按对照组分别构造（见 {@link #withPlugins}）。
 */
@Component
public class AgentConfig {

    /** 插件开关集合（对应 config.toml 的 [plugins]）。 */
    public record Plugins(boolean mcp, boolean skill, boolean discovery, boolean maps) {
        public static final Plugins NONE = new Plugins(false, false, false, false);
    }

    private final int maxCalls;
    private final int maxTools;
    private final int maxSearches;
    private final String task;
    private final String outputDir;
    private final String documentsDir;
    private final Plugins plugins;

    @Autowired
    public AgentConfig(@Value("${howagentic.chapter02.max-calls:10}") int maxCalls,
                       @Value("${howagentic.chapter02.max-tools:16}") int maxTools,
                       @Value("${howagentic.chapter02.max-searches:4}") int maxSearches,
                       @Value("${howagentic.chapter02.task:}") String task,
                       @Value("${howagentic.chapter02.output-dir:./runs}") String outputDir,
                       @Value("${howagentic.chapter02.documents-dir:./documents}") String documentsDir) {
        this(maxCalls, maxTools, maxSearches, task, outputDir, documentsDir, Plugins.NONE);
    }

    private AgentConfig(int maxCalls, int maxTools, int maxSearches, String task,
                        String outputDir, String documentsDir, Plugins plugins) {
        this.maxCalls = maxCalls;
        this.maxTools = maxTools;
        this.maxSearches = maxSearches;
        this.task = task;
        this.outputDir = outputDir;
        this.documentsDir = documentsDir;
        this.plugins = plugins;
    }

    public int maxCalls() {
        return maxCalls;
    }

    public int maxTools() {
        return maxTools;
    }

    public int maxSearches() {
        return maxSearches;
    }

    public String task() {
        return task;
    }

    public String outputDir() {
        return outputDir;
    }

    public String documentsDir() {
        return documentsDir;
    }

    public Plugins plugins() {
        return plugins;
    }

    public boolean mcpEnabled() {
        return plugins.mcp();
    }

    public boolean skillEnabled() {
        return plugins.skill();
    }

    public boolean discoveryEnabled() {
        return plugins.discovery();
    }

    public boolean mapsEnabled() {
        return plugins.maps();
    }

    /** 复制一份并覆盖任务与预算（route/skill/discovery 实验使用）。 */
    public AgentConfig withTaskAndBudgets(String newTask, int calls, int tools) {
        return new AgentConfig(calls, tools, maxSearches, newTask, outputDir, documentsDir, plugins);
    }

    /** 复制一份并替换插件开关。 */
    public AgentConfig withPlugins(Plugins newPlugins) {
        return new AgentConfig(maxCalls, maxTools, maxSearches, task, outputDir, documentsDir, newPlugins);
    }
}
