package com.howagentic.chapter05.model;

/**
 * 模型返回的工具调用，对应 OpenAI 响应中 message.tool_calls 的一项：
 * {id, type, function: {name, arguments}}。这里只保留需要的字段。
 */
public record ToolCallArg(
        String id,
        String name,
        String arguments) {
}
