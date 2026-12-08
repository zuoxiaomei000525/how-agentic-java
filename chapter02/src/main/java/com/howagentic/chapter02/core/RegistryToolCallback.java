package com.howagentic.chapter02.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * 把登记表中的一个工具适配成 Spring AI 的 {@link ToolCallback}。
 *
 * <p>定义（名称/说明/参数 Schema）来自登记表条目，随请求发给模型；
 * 执行 {@link #call} 则路由回 {@link ToolRegistry#execute}，保证工具调用
 * 始终经过同一套预算检查、参数校验与事件记录（对应 Python 版 execute 的统一入口）。
 */
public class RegistryToolCallback implements ToolCallback {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ToolRegistry registry;
    private final ToolRegistry.Entry entry;

    public RegistryToolCallback(ToolRegistry registry, ToolRegistry.Entry entry) {
        this.registry = registry;
        this.entry = entry;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder()
                .name(entry.name())
                .description(entry.description())
                .inputSchema(writeSchema(entry.schema()))
                .build();
    }

    @Override
    public String call(String toolInput) {
        // 与 Python 版一致：定义展示走 definitions()，执行统一走 execute()。
        return registry.execute(entry.name(), toolInput);
    }

    private static String writeSchema(com.fasterxml.jackson.databind.node.ObjectNode schema) {
        try {
            return MAPPER.writeValueAsString(schema);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("工具 Schema 序列化失败", e);
        }
    }
}
