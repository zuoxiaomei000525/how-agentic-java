package com.howagentic.chapter03.context;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.common.SimpleTokenizer;

/**
 * 上下文组装器：从完整历史生成下一次模型调用的输入。
 * 对应 Python 版 context.py 的 {@code ContextBuilder}，是本章核心机制：
 *
 * <ol>
 *   <li>{@link #splitTurns}：以用户消息分轮，工具请求与结果保持成对完整；</li>
 *   <li>{@link #estimate}：统一参考口径估算输入 token 数（含工具定义）；</li>
 *   <li>{@link #compact}：把旧轮次中的长工具正文归档为"预览 + 标识"；</li>
 *   <li>{@link #build}：必选部分（系统 + 当前约束 + 最新一轮）优先，
 *       旧轮次按从近到远在预算内逐个加入，超限即停止；
 *       必选内容超限时抛出 {@link ContextBudgetExceeded}，绝不静默截断。</li>
 * </ol>
 */
public class ContextBuilder {

    private final TaskState state;
    private final Archive archive;
    private final int maxTokens;
    private final int reserveTokens;
    private final SimpleTokenizer encoding;

    /** 长工具正文超过该长度即归档（对应 Python 版 500 字符阈值）。 */
    public static final int ARCHIVE_THRESHOLD = 500;

    public ContextBuilder(TaskState state, Archive archive, int maxTokens, int reserveTokens) {
        if (reserveTokens < 0 || reserveTokens >= maxTokens) {
            throw new IllegalArgumentException("预留量必须小于总预算");
        }
        this.state = state;
        this.archive = archive;
        this.maxTokens = maxTokens;
        this.reserveTokens = reserveTokens;
        this.encoding = new SimpleTokenizer(SimpleTokenizer.Profile.CL100K_SIM);
    }

    /** 输入预算上限（总预算扣除预留量）。 */
    public int limit() {
        return maxTokens - reserveTokens;
    }

    /** 估算一组消息 + 工具定义的 token 数（统一参考口径，不是远端模型的精确计数）。 */
    public int estimate(List<ViewMessage> messages, List<Map<String, Object>> tools) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messages", messages);
        body.put("tools", tools);
        return encoding.count(JsonUtil.compact(body));
    }

    /**
     * 以用户消息分轮；同一轮内的工具请求与结果不得被拆开。
     * 返回（系统消息, 轮次列表）。
     */
    public static SplitResult splitTurns(List<ViewMessage> messages) {
        List<ViewMessage> system = new ArrayList<>();
        List<List<ViewMessage>> turns = new ArrayList<>();
        Set<String> pending = new HashSet<>();
        for (ViewMessage message : messages) {
            if (message.isSystem()) {
                if (!turns.isEmpty()) {
                    throw new IllegalArgumentException("系统消息应位于开头");
                }
                system.add(message);
                continue;
            }
            if (message.isUser()) {
                if (!pending.isEmpty()) {
                    throw new IllegalArgumentException("上一轮仍有未配对的工具请求");
                }
                turns.add(new ArrayList<>());
            }
            if (turns.isEmpty()) {
                throw new IllegalArgumentException("交互必须从用户消息开始");
            }
            if (message.isTool()) {
                String callId = message.toolCallId();
                if (callId == null || !pending.remove(callId)) {
                    throw new IllegalArgumentException("工具结果没有对应的请求");
                }
            } else {
                if (!pending.isEmpty()) {
                    throw new IllegalArgumentException("工具请求尚未取得全部结果");
                }
                List<ViewMessage.ToolCall> calls = message.toolCalls();
                if (calls != null && !calls.isEmpty()) {
                    List<String> ids = calls.stream().map(ViewMessage.ToolCall::id).toList();
                    if (new HashSet<>(ids).size() != ids.size()
                            || ids.stream().anyMatch(id -> id == null || id.isEmpty())) {
                        throw new IllegalArgumentException("调用标识缺失或重复");
                    }
                    pending.addAll(ids);
                }
            }
            turns.get(turns.size() - 1).add(message);
        }
        if (!pending.isEmpty()) {
            throw new IllegalArgumentException("工具请求尚未取得全部结果");
        }
        return new SplitResult(system, turns);
    }

    /** 压缩一轮：把长工具正文替换为"归档预览 + 标识"（深拷贝，不改动原历史）。 */
    public List<ViewMessage> compact(List<ViewMessage> turn) {
        List<ViewMessage> result = new ArrayList<>();
        for (ViewMessage message : turn) {
            if (message.isTool() && message.content() != null && message.content().length() > ARCHIVE_THRESHOLD) {
                String key = archive.save(message.content());
                Map<String, Object> placeholder = new LinkedHashMap<>();
                placeholder.put("archived", true);
                placeholder.put("preview", message.content().substring(0, Math.min(200, message.content().length())));
                placeholder.put("archive_key", key);
                placeholder.put("read_with", "read_archive");
                result.add(ViewMessage.tool(message.toolCallId(), JsonUtil.compact(placeholder)));
            } else {
                result.add(message);
            }
        }
        return result;
    }

    /**
     * 组装一次输入：必选部分（系统 + 当前约束 + 最新一轮）先核验预算，
     * 旧轮次按从近到远压缩后尝试加入，直到预算放不下为止。
     * 返回（输入视图, 诊断信息）。
     */
    public AssembledView build(List<ViewMessage> messages, List<Map<String, Object>> tools) {
        SplitResult split = splitTurns(messages);
        List<ViewMessage> system = split.system();
        List<List<ViewMessage>> turns = split.turns();
        if (turns.isEmpty()) {
            throw new IllegalArgumentException("缺少当前用户任务");
        }
        List<ViewMessage> stateMessages = state.isEmpty() ? List.of() : List.of(state.message());
        List<ViewMessage> currentTurn = turns.get(turns.size() - 1);

        // 必选部分超预算：明确停止，不静默截断
        List<ViewMessage> required = concat(system, stateMessages, currentTurn);
        if (estimate(required, tools) > limit()) {
            throw new ContextBudgetExceeded("当前任务、约束与新结果已超预算，停止提交。");
        }

        // 旧轮次：从近到远，压缩后逐个尝试加入
        List<ViewMessage> selected = new ArrayList<>();
        for (int i = turns.size() - 2; i >= 0; i--) {
            List<ViewMessage> candidate = compact(turns.get(i));
            List<ViewMessage> trial = concat(system, candidate, selected, stateMessages, currentTurn);
            if (estimate(trial, tools) > limit()) {
                break;
            }
            selected.addAll(0, candidate);
        }

        List<ViewMessage> view = concat(system, selected, stateMessages, currentTurn);
        return new AssembledView(view, new Diagnostics(
                estimate(view, tools), limit(), messages.size(), view.size()));
    }

    private static List<ViewMessage> concat(List<ViewMessage>... parts) {
        List<ViewMessage> out = new ArrayList<>();
        for (List<ViewMessage> part : parts) {
            out.addAll(part);
        }
        return out;
    }

    /** 分轮结果。 */
    public record SplitResult(List<ViewMessage> system, List<List<ViewMessage>> turns) {
    }

    /** 组装结果：输入视图 + 诊断。 */
    public record AssembledView(List<ViewMessage> view, Diagnostics diagnostics) {
    }

    /** 组装诊断信息（序列化字段与 Python 版一致）。 */
    public static class Diagnostics {
        @JsonProperty("estimated_tokens")
        public int estimatedTokens;
        @JsonProperty("input_limit")
        public int inputLimit;
        @JsonProperty("history_messages")
        public int historyMessages;
        @JsonProperty("input_messages")
        public int inputMessages;
        /** 练习用附加字段：完整历史（未组装）的估算值。 */
        @JsonProperty("full_history_estimate")
        public int fullHistoryEstimate;
        /** 练习用附加字段：归档回读是否成功（null 表示不适用）。 */
        @JsonProperty("recovered")
        public Boolean recovered;

        public Diagnostics(int estimatedTokens, int inputLimit, int historyMessages, int inputMessages) {
            this.estimatedTokens = estimatedTokens;
            this.inputLimit = inputLimit;
            this.historyMessages = historyMessages;
            this.inputMessages = inputMessages;
        }
    }
}
