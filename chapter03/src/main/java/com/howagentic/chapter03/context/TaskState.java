package com.howagentic.chapter03.context;

import java.util.LinkedHashMap;
import java.util.Map;

import com.howagentic.chapter03.common.JsonUtil;

/**
 * 已确认约束状态。对应 Python 版 context.py 的 {@code TaskState}。
 *
 * <p>约束只由"用户确认入口"写入（例如命令 {@code /walk 5}），
 * 工具正文不经过这里；同一字段的新确认覆盖旧值，但历史消息不被改写。
 * 组装输入时，已确认约束以一条 user 消息的形式优先进入本轮输入。
 */
public class TaskState {

    private final Map<String, Entry> values = new LinkedHashMap<>();

    /** 进入输入时附加的说明前缀（与 Python 版一致）。 */
    public static final String MESSAGE_PREFIX =
            "以下是用户已明确确认的当前约束，同一字段以此替代较早要求；未列出的要求仍按原任务。\n";

    /** 确认一项约束；source 记录确认来源（如 "/walk 5"）。 */
    public void confirm(String field, Object value, String source) {
        values.put(field, new Entry(value, source));
    }

    /** 是否已有已确认约束。 */
    public boolean isEmpty() {
        return values.isEmpty();
    }

    /** 生成进入输入的「当前约束」用户消息。 */
    public ViewMessage message() {
        return ViewMessage.user(MESSAGE_PREFIX + JsonUtil.compact(snapshot()));
    }

    /** 约束快照（field -> {value, source}），用于落盘查看。 */
    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        values.forEach((k, e) -> out.put(k, Map.of("value", e.value(), "source", e.source())));
        return out;
    }

    /** 单个约束条目。 */
    record Entry(Object value, String source) {
    }
}
