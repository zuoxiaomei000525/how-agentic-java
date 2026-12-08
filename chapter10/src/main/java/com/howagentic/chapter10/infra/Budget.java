package com.howagentic.chapter10.infra;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 任务级运行预算：模型请求次数上限 {@code max_calls} 与绝对截止时间 {@code deadline}。
 *
 * <p>对应 Python 版 {@code workbench/budget.py}。预算与任务记录保存在同一状态库中，
 * 每次模型请求发出前先原子预占一次额度；调用失败或返回未知结果均不退还额度。
 * 截止时间属于「新操作的准入边界」，而非对远端请求的强行中止——已经发出的请求
 * 仍可能在服务端继续处理，因此本类只负责在发起下一步操作前拦截。
 */
public final class Budget {

    /** 预算字段白名单。 */
    private static final Set<String> ALLOWED_KEYS = Set.of("max_calls", "deadline");

    /** 模型请求次数上限的合法区间（与 Python 版一致：1–200）。 */
    private static final int MIN_CALLS = 1;
    private static final int MAX_CALLS = 200;

    private Budget() {
    }

    /** 预算超限（调用次数用尽或已到截止时间）。对应 Python 的 BudgetExceeded。 */
    public static class BudgetExceeded extends RuntimeException {
        public BudgetExceeded(String message) {
            super(message);
        }
    }

    /**
     * 规范化预算：校验键集合、次数上限与 deadline，并补齐缺省值。
     * 返回包含 {@code max_calls} 与 {@code deadline}（可能为 null）的新 Map。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> normalize(Map<String, Object> value, int defaultCalls) {
        Map<String, Object> source = value == null ? Map.of() : value;
        if (!(source.keySet().equals(ALLOWED_KEYS) || source.keySet().stream().allMatch(ALLOWED_KEYS::contains))) {
            throw new IllegalArgumentException("预算只接受 max_calls 和绝对时间 deadline");
        }
        Object callsValue = source.get("max_calls");
        int calls;
        if (callsValue == null) {
            calls = defaultCalls;
        } else if (callsValue instanceof Integer i) {
            calls = i;
        } else {
            throw new IllegalArgumentException("模型请求次数上限需要为整数");
        }
        if (calls < MIN_CALLS || calls > MAX_CALLS) {
            throw new IllegalArgumentException("模型请求次数上限需要在 1–200 之间");
        }
        Double deadline = null;
        if (source.containsKey("deadline") && source.get("deadline") != null) {
            Object d = source.get("deadline");
            if (!(d instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() <= 0) {
                throw new IllegalArgumentException("deadline 需要为有效的 Unix 绝对时间");
            }
            deadline = n.doubleValue();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("max_calls", calls);
        result.put("deadline", deadline);
        return result;
    }

    /** 若已到截止时间则抛出 {@link BudgetExceeded}；否则静默通过。 */
    public static void checkDeadline(Map<String, Object> budget) {
        Object deadline = budget == null ? null : budget.get("deadline");
        if (deadline instanceof Number n && System.currentTimeMillis() / 1000.0 >= n.doubleValue()) {
            throw new BudgetExceeded("任务已到截止时间；已有成果保留，不再开始新操作");
        }
    }

    /**
     * 依据剩余时间计算模型请求的超时秒数：默认 100 秒，受 deadline 约束。
     * 若已过截止时间由 {@link #checkDeadline} 先行拦截，这里不再重复检查。
     */
    public static double requestTimeout(Map<String, Object> budget, double defaultSeconds) {
        Object deadline = budget == null ? null : budget.get("deadline");
        if (deadline == null) {
            return defaultSeconds;
        }
        double remaining = deadline instanceof Number n
                ? n.doubleValue() - System.currentTimeMillis() / 1000.0 : defaultSeconds;
        return Math.min(defaultSeconds, Math.max(0.001, remaining));
    }
}
