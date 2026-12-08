package com.howagentic.chapter05.model;

import java.util.List;
import java.util.Map;

/**
 * 模型调用返回，对应 engine.py Provider.call() 的 public 字段：
 * {content, tool_calls, finish_reason, usage}。
 */
public record ProviderResult(
        String content,
        List<ToolCallArg> toolCalls,
        String finishReason,
        Map<String, Object> usage) {

    /** 是否有工具调用。 */
    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }
}
