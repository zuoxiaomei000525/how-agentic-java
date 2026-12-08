package com.howagentic.chapter04.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

/**
 * 记忆确认环节：模型从本轮原话提出候选，用户逐项确认后，宿主才写入偏好库。
 * 对应 Python 版 memory_review.py 的 MemoryReview（含 LABELS 与 ask / accept）。
 *
 * <p>关键约定：模型只能"提出候选"，不能直接写入；quote 必须逐字引用本轮用户原话；
 * 撤回使用 null 值。默认不确认（口头回复"记住了"不代表写入成功）。
 */
public class MemoryReview {

    /** 字段中文标签（对应 Python memory_review.LABELS）。 */
    public static final Map<String, String> LABELS = Map.of(
            "walk_km_per_day", "每日步行上限（公里）",
            "budget_yuan", "本次行程预算（元）",
            "travel_interests", "旅行兴趣");

    /** 待确认候选。 */
    public record Pending(String field, Object value, String quote, Object previous, int expectedRevision) {
    }

    private final PreferenceMemory memory;
    private final String userId;
    private final String taskId;
    private final String userText;
    private final Scanner scanner;
    private final Map<String, Pending> pending = new LinkedHashMap<>();

    public MemoryReview(PreferenceMemory memory, String userId, String taskId, String userText, Scanner scanner) {
        this.memory = memory;
        this.userId = userId;
        this.taskId = taskId;
        this.userText = userText;
        this.scanner = scanner;
    }

    /** 待确认候选（供实验记录 candidates 字段）。 */
    public List<Map<String, Object>> pendingCandidates() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Pending item : pending.values()) {
            result.add(toMap(item));
        }
        return result;
    }

    /**
     * 提出候选：字段合法、quote 逐字来自本轮原话；与当前值相同则视为已保存。
     * 对应 Python memory_review.propose。
     */
    public Map<String, Object> propose(String field, Object value, String quote) {
        if (!LABELS.containsKey(field) || quote == null || quote.isBlank() || !userText.contains(quote)) {
            return Map.of("ok", false, "error", "quote_must_come_from_current_user_message");
        }
        if (value != null) {
            validateValue(field, value);
        }
        Map<String, Map<String, Object>> before = memory.current(userId, taskId, true, null);
        Map<String, Object> previous = before.get(field);
        if (previous != null && memory.sameValue(previous.get("value"), value)) {
            return Map.of("ok", true, "status", "already_saved", "field", field);
        }
        Pending candidate = new Pending(field, value, quote,
                previous == null ? null : previous.get("value"),
                memory.latestRevision(userId, taskId, field));
        pending.put(field, candidate);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("status", "awaiting_user_confirmation");
        result.put("candidate", toMap(candidate));
        result.put("hint", "仅为候选，尚未保存。宿主会展示候选并请求用户确认，不能宣称已记住。");
        return result;
    }

    /** 校验候选值（对应 Python propose 内的值校验）。 */
    private void validateValue(String field, Object value) {
        if ("travel_interests".equals(field)) {
            if (!(value instanceof List<?> list) || list.size() < 1 || list.size() > 6
                    || list.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank() || s.length() > 40)) {
                throw new IllegalArgumentException("兴趣需要一至六个简短词组");
            }
        } else if (value instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d) || d <= 0) {
                throw new IllegalArgumentException("上限应为大于零的有限数值");
            }
        } else {
            throw new IllegalArgumentException("上限应为大于零的有限数值");
        }
    }

    /** 用户确认后写入（乐观锁版本在 propose 时已记录）。对应 Python accept。 */
    public Map<String, Object> accept(String field) {
        Pending candidate = pending.get(field);
        if (candidate == null) {
            throw new IllegalArgumentException("没有待确认的字段：" + field);
        }
        int revision = memory.confirm(userId, taskId, field, candidate.value(), candidate.quote(),
                candidate.expectedRevision(), null, null);
        pending.remove(field);
        Map<String, Object> result = toMap(candidate);
        result.put("revision", revision);
        return result;
    }

    /** 交互确认：逐项询问用户 y/N（对应 Python ask）。返回被接受的写入记录。 */
    public List<Map<String, Object>> ask() {
        List<Map<String, Object>> accepted = new ArrayList<>();
        for (Map.Entry<String, Pending> entry : new ArrayList<>(pending.entrySet())) {
            Pending item = entry.getValue();
            System.out.println("\n待确认 · " + LABELS.get(item.field()) + "：" + item.previous() + " → " + item.value());
            System.out.println("来自你的原话：" + item.quote());
            System.out.print("保存到本行程的记忆吗？[y/N] ");
            boolean yes = scanner.hasNextLine() && scanner.nextLine().strip().equalsIgnoreCase("y");
            if (yes) {
                accepted.add(accept(item.field()));
                System.out.println(item.value() == null ? "已撤回。" : "已保存。");
            } else {
                System.out.println("未保存。");
            }        }
        return accepted;
    }

    private Map<String, Object> toMap(Pending item) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("field", item.field());
        result.put("value", item.value());
        result.put("quote", item.quote());
        result.put("previous", item.previous());
        result.put("expected_revision", item.expectedRevision());
        return result;
    }
}
