package com.howagentic.chapter05.feya;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.model.Message;

/**
 * 记忆整理契约：API 整理器、本地整理模型与实验 5-5 共用同一份提示与字段校验，
 * 对应 Python 版 memory_writer.py。
 *
 * <p>{@link #validate} 只做「接口与来源边界」检查（字段格式、范围、原文依据），
 * 不判定语义是否正确——与 Python 注释完全一致。
 */
public final class MemoryWriter {

    private MemoryWriter() {
    }

    /** 整理器系统提示，与 memory_writer.py 的 SYSTEM 逐字一致。 */
    public static final String SYSTEM = """
            你是 Feya 的记忆整理器，只从当前用户消息提出值得后续使用的明确资料，不提取助手自己的回答。\
            输出 JSON {"items":[{"key":"稳定的字段标识","title":"简短名称","value":"内容",\
            "kind":"preference|fact|pending|note","scope":"当前范围","quote":"当前消息中的原文片段"}]}。\
            scope必须等于当前范围，不将项目资料提升为全局偏好。global范围且项目指代不清时不要猜。\
            更新同一属性时复用已有key。只修改部分条件时，合并已有记录中仍有效的其余条件；不要丢失未改动的要求。\
            尚未决定的想法用pending并另建key，不能覆盖已确认的要求；同一未决事项后续明确决定时复用它的key并改为确定的类型。\
            第三方的安排不等于用户的安排；提问、闲聊、请求解释不必保存。重复确认可以复用已有key，不要新建同义属性。\
            quote必须逐字出现在当前消息中，可以引用整条消息。禁止推断人格、诊断或无依据补全。最多6条，无可保存内容时items=[]。""";

    /** 构造整理请求的消息数组，对应 messages(payload)。 */
    public static List<Map<String, Object>> messages(Map<String, Object> payload) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM));
        messages.add(Map.of("role", "user", "content", JsonUtil.toJson(payload)));
        return messages;
    }

    /** 候选校验结果：accepted 为通过接口与来源检查的候选，rejected 为被拒条目及原因。 */
    public record ValidateResult(List<Map<String, Object>> accepted, List<Map<String, Object>> rejected) {
    }

    private static final Set<String> KINDS = Set.of("preference", "fact", "pending", "note");
    private static final Set<String> FIELD_SET = Set.of("key", "title", "value", "kind", "scope", "quote");

    /** 检查候选的字段、范围与原文依据（不对语义正确性负责）。 */
    @SuppressWarnings("unchecked")
    public static ValidateResult validate(String text, Message source, String scope) {
        String cleaned = JsonUtil.stripFences(text);
        Map<String, Object> obj;
        try {
            obj = JsonUtil.parseObject(cleaned);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("候选列表格式不符合要求");
        }
        Object itemsValue = obj.get("items");
        if (!(itemsValue instanceof List) || ((List<?>) itemsValue).size() > 6) {
            throw new IllegalArgumentException("候选列表格式不符合要求");
        }
        List<Map<String, Object>> items = (List<Map<String, Object>>) itemsValue;
        List<Map<String, Object>> accepted = new ArrayList<>();
        List<Map<String, Object>> rejected = new ArrayList<>();
        for (Object rawItem : items) {
            if (!(rawItem instanceof Map)) {
                rejected.add(Map.of("reason", "候选不是对象"));
                continue;
            }
            Map<String, Object> item = (Map<String, Object>) rawItem;
            boolean valid = item.keySet().equals(FIELD_SET)
                    && item.values().stream().allMatch(v -> v instanceof String)
                    && !str(item.get("key")).isEmpty() && str(item.get("key")).length() <= 80
                    && !str(item.get("title")).isEmpty() && str(item.get("title")).length() <= 80
                    && !str(item.get("value")).isEmpty() && str(item.get("value")).length() <= 800
                    && KINDS.contains(str(item.get("kind")))
                    && scope.equals(str(item.get("scope")))
                    && !str(item.get("quote")).isEmpty() && str(item.get("quote")).length() <= 1000
                    && source.text().contains(str(item.get("quote")));
            if (valid) {
                accepted.add(new HashMap<>(item));
            } else {
                rejected.add(Map.of("candidate", item, "reason", "字段、范围或原文依据检查未通过"));
            }
        }
        // 同一批候选重复使用字段标识会相互覆盖，整体拒绝
        Map<String, Integer> counts = new HashMap<>();
        for (Map<String, Object> item : accepted) {
            counts.merge(str(item.get("key")), 1, Integer::sum);
        }
        List<String> duplicates = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > 1) {
                duplicates.add(entry.getKey());
            }
        }
        if (!duplicates.isEmpty()) {
            for (Map<String, Object> item : accepted) {
                if (duplicates.contains(str(item.get("key")))) {
                    rejected.add(Map.of("candidate", item, "reason", "同一批候选重复使用字段标识，会相互覆盖"));
                }
            }
            accepted.removeIf(item -> duplicates.contains(str(item.get("key"))));
        }
        return new ValidateResult(accepted, rejected);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
