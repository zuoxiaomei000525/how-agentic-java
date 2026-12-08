package com.howagentic.chapter04.experiment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;

/**
 * 证据收集：只统计实际取得的工具结果，不把离线参考答案算进模型取得的证据。
 * 对应 Python 版 experience.evidence：从 messages 中抽取 search_knowledge 命中
 * 与 read_source 回读，供 experience.html 与 transcript.json 展示。
 */
public final class EvidenceCollector {

    private EvidenceCollector() {
    }

    /** 从完整消息历史中抽取工具证据（检索命中 / 回读原文）。 */
    public static List<Map<String, Object>> collect(List<Message> messages) {
        Map<String, String> calls = new HashMap<>();
        for (Message message : messages) {
            if (message instanceof AssistantMessage assistant) {
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    calls.put(call.id(), call.name());
                }
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        ObjectMapper mapper = new ObjectMapper();
        for (Message message : messages) {
            if (!(message instanceof ToolResponseMessage toolMessage)) {
                continue;
            }
            for (ToolResponseMessage.ToolResponse response : toolMessage.getResponses()) {
                String name = calls.get(response.id());
                if (name == null) {
                    continue;
                }
                JsonNode data;
                try {
                    data = mapper.readTree(response.responseData());
                } catch (Exception e) {
                    continue;
                }
                if ("search_knowledge".equals(name) && data.has("hits")) {
                    for (JsonNode hit : data.get("hits")) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("action", "检索命中");
                        item.put("name", hit.path("name").asText());
                        item.put("version", hit.path("version").asText());
                        item.put("start", hit.path("start").asInt(0));
                        item.put("end", hit.path("end").asInt(0));
                        item.put("text", hit.path("text").asText());
                        item.put("score", hit.path("score").asDouble(0));
                        result.add(item);
                    }
                } else if ("read_source".equals(name) && data.path("ok").asBoolean(false)) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("action", "回读原文");
                    item.put("name", data.path("name").asText());
                    item.put("version", data.path("version").asText());
                    item.put("start", data.path("start").asInt(0));
                    item.put("end", data.path("end").asInt(0));
                    item.put("text", data.path("text").asText());
                    result.add(item);
                }
            }
        }
        return result;
    }
}
