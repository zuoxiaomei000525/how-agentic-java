package com.howagentic.chapter04.memory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.agent.InputRefresher;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.ToolCallback;

/**
 * 记忆输入刷新器：对应 Python 版 memory.build_with_memory。
 *
 * <p>每次调用模型前：
 * <ol>
 *   <li>把当前生效（含已撤回）的偏好以一条用户消息注入到系统消息之后，
 *       让模型始终基于最新确认值作答（撤回也要进入当前状态，避免旧工具结果继续充当有效偏好）；</li>
 *   <li>把历史中过期的 read_memory 工具结果替换为当前记录（Python 版在 deepcopy 上做同样刷新）。</li>
 * </ol>
 */
public final class MemoryRefresher {

    private MemoryRefresher() {
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** 创建记忆模式的输入刷新器。 */
    public static InputRefresher create(PreferenceMemory memory, String userId, String trip) {
        return (messages, tools) -> {
            Map<String, Map<String, Object>> current = memory.current(userId, trip, true, null);
            String content = "以下是用户已明确确认的当前约束，同一字段以此替代较早要求；未列出的要求仍按原任务。\n"
                    + payloadOf(current);
            List<Message> view = new ArrayList<>();
            boolean injected = false;
            for (Message message : messages) {
                view.add(message);
                if (message instanceof SystemMessage && !injected) {
                    view.add(new UserMessage(content));
                    injected = true;
                }
            }
            if (!injected) {
                view.add(0, new UserMessage(content));
            }
            return refreshReadMemory(view, memory, userId, trip);
        };
    }

    /** 偏好记录 -> {field: {value, source}}（与 Python TaskState.values 形状一致）。 */
    private static String payloadOf(Map<String, Map<String, Object>> current) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : current.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", entry.getValue().get("value"));
            item.put("source", entry.getValue().get("source"));
            payload.put(entry.getKey(), item);
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("偏好序列化失败", e);
        }
    }

    /** 把历史中 read_memory 的旧结果替换为当前记录。 */
    private static List<Message> refreshReadMemory(List<Message> messages, PreferenceMemory memory,
                                                   String userId, String trip) {
        Map<String, String> calls = new HashMap<>();
        for (Message message : messages) {
            if (message instanceof AssistantMessage assistant) {
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    calls.put(call.id(), call.name());
                }
            }
        }
        List<Message> view = new ArrayList<>(messages.size());
        for (Message message : messages) {
            if (!(message instanceof ToolResponseMessage toolMessage)) {
                view.add(message);
                continue;
            }
            List<ToolResponseMessage.ToolResponse> kept = new ArrayList<>();
            boolean changed = false;
            for (ToolResponseMessage.ToolResponse response : toolMessage.getResponses()) {
                if ("read_memory".equals(calls.get(response.id()))) {
                    try {
                        Map<String, Object> records = Map.of("ok", true, "records",
                                memory.current(userId, trip, false, null));
                        kept.add(new ToolResponseMessage.ToolResponse(response.id(), response.name(),
                                OBJECT_MAPPER.writeValueAsString(records)));
                        changed = true;
                        continue;
                    } catch (Exception e) {
                        // 序列化失败时保留原结果。
                    }
                }
                kept.add(response);
            }
            view.add(changed ? ToolResponseMessage.builder().responses(kept).build() : message);
        }
        return view;
    }
}
