package com.howagentic.chapter04.context;

import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 任务状态：本轮明确确认的约束（对应 Python 版 context.TaskState）。
 *
 * <p>只由用户确认入口调用（例如 /walk /budget 命令或配置中的默认约束），
 * 模型工具正文不经过这里。保存后会在每次调用模型前以用户消息的形式注入输入，
 * 让同一字段的确认覆盖较早要求。
 */
public class TaskState {

    private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 确认一个字段（value 为 null 表示撤回）。 */
    public void confirm(String field, Object value, String source) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("value", value);
        item.put("source", source);
        values.put(field, item);
    }

    public void clear() {
        values.clear();
    }

    /** 移除一个字段（记忆确认写入后，临时状态不再覆盖持久记忆）。 */
    public void remove(String field) {
        values.remove(field);
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    /** 当前确认值的快照（字段 -> {value, source}）。 */
    public Map<String, Map<String, Object>> snapshot() {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        values.forEach((field, item) -> copy.put(field, Map.copyOf(item)));
        return copy;
    }

    /** 组装为注入输入的用户消息正文（对应 Python TaskState.message）。 */
    public String messageContent() {
        try {
            return "以下是用户已明确确认的当前约束，同一字段以此替代较早要求；未列出的要求仍按原任务。\n"
                    + objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            throw new IllegalStateException("约束序列化失败", e);
        }
    }
}
