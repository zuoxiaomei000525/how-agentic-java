package com.howagentic.chapter10.infra;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * 对话消息的中性序列化编解码。
 *
 * <p>任务状态库中的 {@code messages} 以与 Python 版一致的中性 JSON 结构保存：
 * <pre>
 *   {"role":"system","content":"..."}
 *   {"role":"user","content":"..."}
 *   {"role":"assistant","content":"...","tool_calls":[{"id","type","name","arguments"}]}
 *   {"role":"tool","tool_call_id":"...","content":"..."}
 * </pre>
 * 模型请求前再还原为 Spring AI 的 {@link Message} 对象（SystemMessage /
 * UserMessage / AssistantMessage / ToolResponseMessage）。这样对话既能在磁盘上
 * 持久化、跨重启恢复，又能直接交给 {@link org.springframework.ai.chat.model.ChatModel}。
 */
public final class MessageCodec {

    private MessageCodec() {
    }

    /** 构造 system 消息的中性结构。 */
    public static Map<String, Object> system(String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "system");
        m.put("content", content == null ? "" : content);
        return m;
    }

    /** 构造 user 消息的中性结构。 */
    public static Map<String, Object> user(String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "user");
        m.put("content", content == null ? "" : content);
        return m;
    }

    /** 构造 tool 消息的中性结构（对应 Python 的 {role:tool, tool_call_id, content}）。 */
    public static Map<String, Object> tool(String callId, String name, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "tool");
        m.put("tool_call_id", callId);
        m.put("name", name == null ? "" : name);
        m.put("content", content == null ? "" : content);
        return m;
    }

    /** Spring AI 消息对象 → 中性 JSON Map。 */
    public static Map<String, Object> toNeutral(Message message) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (message.getMessageType()) {
            case SYSTEM -> {
                m.put("role", "system");
                m.put("content", message.getText() == null ? "" : message.getText());
            }
            case USER -> {
                m.put("role", "user");
                m.put("content", message.getText() == null ? "" : message.getText());
            }
            case ASSISTANT -> {
                AssistantMessage assistant = (AssistantMessage) message;
                m.put("role", "assistant");
                m.put("content", assistant.getText() == null ? "" : assistant.getText());
                if (assistant.hasToolCalls()) {
                    List<Map<String, Object>> calls = new ArrayList<>();
                    for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("id", call.id());
                        c.put("type", call.type());
                        c.put("name", call.name());
                        c.put("arguments", call.arguments());
                        calls.add(c);
                    }
                    m.put("tool_calls", calls);
                }
            }
            case TOOL -> {
                ToolResponseMessage tool = (ToolResponseMessage) message;
                ToolResponseMessage.ToolResponse response = tool.getResponses().get(0);
                m.put("role", "tool");
                m.put("tool_call_id", response.id());
                m.put("content", response.responseData());
            }
            default -> throw new IllegalStateException("不支持的消息类型：" + message.getMessageType());
        }
        return m;
    }

    /** 中性 JSON Map → Spring AI 消息对象。 */
    @SuppressWarnings("unchecked")
    public static Message fromNeutral(Map<String, Object> m) {
        String role = (String) m.get("role");
        String content = m.get("content") == null ? "" : String.valueOf(m.get("content"));
        switch (role) {
            case "system" -> {
                return new SystemMessage(content);
            }
            case "user" -> {
                return new UserMessage(content);
            }
            case "assistant" -> {
                List<Map<String, Object>> calls = (List<Map<String, Object>>) m.getOrDefault("tool_calls", List.of());
                List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
                for (Map<String, Object> c : calls) {
                    toolCalls.add(new AssistantMessage.ToolCall(
                            String.valueOf(c.get("id")),
                            c.get("type") == null ? "function" : String.valueOf(c.get("type")),
                            String.valueOf(c.get("name")),
                            c.get("arguments") == null ? "{}" : String.valueOf(c.get("arguments"))));
                }
                AssistantMessage.Builder<?> builder = AssistantMessage.builder().content(content);
                if (!toolCalls.isEmpty()) {
                    builder.toolCalls(toolCalls);
                }
                return builder.build();
            }
            case "tool" -> {
                ToolResponseMessage.ToolResponse response = new ToolResponseMessage.ToolResponse(
                        String.valueOf(m.get("tool_call_id")),
                        m.get("name") == null ? "" : String.valueOf(m.get("name")),
                        content);
                return ToolResponseMessage.builder().responses(List.of(response)).build();
            }
            default -> throw new IllegalStateException("未知消息角色：" + role);
        }
    }

    /** 中性 JSON 列表 → Spring AI 消息列表。 */
    public static List<Message> toSpringMessages(List<Map<String, Object>> neutral) {
        List<Message> messages = new ArrayList<>();
        for (Map<String, Object> m : neutral) {
            messages.add(fromNeutral(m));
        }
        return messages;
    }
}
