package com.howagentic.chapter02.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * 对话记录落盘：把内存中的 Message 列表转成 OpenAI 风格的 messages.json。
 *
 * <p>对应 Python 版 run_agent 里 finally 块写入的 messages.json——
 * 用于查看每轮实际输入与工具结果，其中不包含连接凭据。
 * 转换规则：SystemMessage / UserMessage → role=system / user；
 * AssistantMessage → role=assistant（含 tool_calls）；
 * ToolResponseMessage → 每条 role=tool（含 tool_call_id 与结果正文）。
 */
public final class TranscriptWriter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TranscriptWriter() {
    }

    /** 把消息列表写成 messages.json（失败不中断主流程）。 */
    public static void write(Path target, List<Message> messages) {
        try {
            List<Map<String, Object>> transcript = new ArrayList<>();
            for (Message message : messages) {
                transcript.addAll(toOpenAi(message));
            }
            java.nio.file.Files.writeString(target,
                    MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(transcript));
        } catch (Exception e) {
            System.err.println("messages.json 写入失败：" + e.getMessage());
        }
    }

    private static List<Map<String, Object>> toOpenAi(Message message) {
        if (message instanceof SystemMessage system) {
            return List.of(entry("system", system.getText(), null, null));
        }
        if (message instanceof UserMessage user) {
            return List.of(entry("user", user.getText(), null, null));
        }
        if (message instanceof AssistantMessage assistant) {
            List<Map<String, Object>> calls = new ArrayList<>();
            if (assistant.hasToolCalls()) {
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    calls.add(new LinkedHashMap<>(Map.of(
                            "id", call.id(), "type", call.type(), "function",
                            Map.of("name", call.name(), "arguments", call.arguments()))));
                }
            }
            return List.of(entry("assistant", assistant.getText(), calls.isEmpty() ? null : calls, null));
        }
        if (message instanceof ToolResponseMessage toolResponse) {
            List<Map<String, Object>> entries = new ArrayList<>();
            for (ToolResponseMessage.ToolResponse response : toolResponse.getResponses()) {
                entries.add(entry("tool", response.responseData(), null, response.id()));
            }
            return entries;
        }
        return List.of(entry("unknown", message.getText(), null, null));
    }

    private static Map<String, Object> entry(String role, String content,
                                             List<Map<String, Object>> toolCalls, String toolCallId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("role", role);
        if (content != null) {
            item.put("content", content);
        }
        if (toolCalls != null) {
            item.put("tool_calls", toolCalls);
        }
        if (toolCallId != null) {
            item.put("tool_call_id", toolCallId);
        }
        return item;
    }
}
