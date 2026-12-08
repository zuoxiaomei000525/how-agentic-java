package com.howagentic.chapter04.experiment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;

/**
 * 消息日志序列化：把 Spring AI 的消息列表写成与 Python 版 messages.json 相近的 JSON
 * （role / content / tool_calls / tool_call_id），便于对照阅读轨迹。
 */
public final class MessageLog {

    private MessageLog() {
    }

    /** 序列化消息列表为 JSON 字符串（每条工具结果单独一行，带 tool_call_id）。 */
    public static String toJson(List<Message> messages) {
        ObjectMapper mapper = new ObjectMapper();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof ToolResponseMessage toolMessage) {
                // 每条工具结果对应一条 tool 消息（与 OpenAI 协议一致）。
                for (ToolResponseMessage.ToolResponse response : toolMessage.getResponses()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("role", "tool");
                    item.put("tool_call_id", response.id());
                    item.put("content", response.responseData());
                    out.add(item);
                }
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.getMessageType().getValue());
            item.put("content", message.getText());
            if (message instanceof AssistantMessage assistant && !assistant.getToolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    Map<String, Object> function = new LinkedHashMap<>();
                    function.put("name", call.name());
                    function.put("arguments", call.arguments());
                    Map<String, Object> callItem = new LinkedHashMap<>();
                    callItem.put("id", call.id());
                    callItem.put("type", "function");
                    callItem.put("function", function);
                    calls.add(callItem);
                }
                item.put("tool_calls", calls);
            }
            out.add(item);
        }
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(out);
        } catch (Exception e) {
            throw new IllegalStateException("消息序列化失败", e);
        }
    }
}
