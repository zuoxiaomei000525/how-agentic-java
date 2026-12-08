package com.howagentic.chapter03.context;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 上下文组装用的极简消息视图。
 *
 * <p>对应 Python 版 context.py 中按字典处理的消息结构
 * （{@code role / content / tool_calls / tool_call_id}）。
 * 这里刻意不直接使用 Spring AI 的 {@code Message} 类型，而是保留一个独立模型，
 * 以便忠实还原「以用户消息分轮、工具请求与结果成对完整」的组装逻辑，
 * 并且字段序列化后与 Python 版消息 JSON 结构一致，便于逐字段对照。
 */
public record ViewMessage(
        @JsonProperty("role") String role,
        @JsonProperty("content") String content,
        @JsonProperty("tool_calls") List<ToolCall> toolCalls,
        @JsonProperty("tool_call_id") String toolCallId) {

    /** 一次工具调用请求（与 OpenAI 兼容接口的 tool_calls 结构一致）。 */
    public record ToolCall(
            @JsonProperty("id") String id,
            @JsonProperty("type") String type,
            @JsonProperty("function") Function function) {

        /** 工具名与 JSON 字符串形式的参数。 */
        public record Function(@JsonProperty("name") String name, @JsonProperty("arguments") String arguments) {
        }
    }

    public static ViewMessage system(String content) {
        return new ViewMessage("system", content, null, null);
    }

    public static ViewMessage user(String content) {
        return new ViewMessage("user", content, null, null);
    }

    public static ViewMessage assistant(String content) {
        return new ViewMessage("assistant", content, null, null);
    }

    public static ViewMessage assistantWithToolCalls(List<ToolCall> calls) {
        return new ViewMessage("assistant", null, calls, null);
    }

    public static ViewMessage tool(String toolCallId, String content) {
        return new ViewMessage("tool", content, null, toolCallId);
    }

    public boolean isSystem() {
        return "system".equals(role);
    }

    public boolean isUser() {
        return "user".equals(role);
    }

    public boolean isTool() {
        return "tool".equals(role);
    }
}
