package com.howagentic.chapter04.memory;

import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 记忆相关工具，对应 Python 版 memory.register_memory 与 memory_review.register：
 * read_memory（读取当前有效偏好）与 propose_memory（从原话提出候选，不直接写入）。
 *
 * <p>注意：本类不是 Spring 单例——MemoryReview 按轮创建（需要本轮用户原话），
 * 因此由实验每轮 new 一个实例并传入 AgentLoop 的工具列表；@Tool 注解在任意
 * 普通对象上同样生效（ToolCallbacks.from 会自动扫描）。
 */
public class MemoryTools {

    private final MemoryReview review;
    private final PreferenceMemory memory;
    private final String userId;
    private final String taskId;

    public MemoryTools(MemoryReview review, PreferenceMemory memory, String userId, String taskId) {
        this.review = review;
        this.memory = memory;
        this.userId = userId;
        this.taskId = taskId;
    }

    @Tool(description = "从本轮用户原话提议保存、修改或撤回偏好。只提出候选，不直接写入。quote 必须逐字引用本轮原话；撤回使用 null。假设、他人的偏好、仅今天有效的临时要求不作为持久记忆。")
    public Map<String, Object> proposeMemory(
            @ToolParam(description = "偏好字段：walk_km_per_day（每日步行上限）/ budget_yuan（预算）/ travel_interests（旅行兴趣）") String field,
            @ToolParam(description = "偏好值：数值字段为大于零的数字，旅行兴趣为一至六个简短词组的数组；撤回传 null", required = false) Object value,
            @ToolParam(description = "逐字引用本轮用户原话中的句子") String quote) {
        return review.propose(field, value, quote);
    }

    @Tool(description = "读取本用户在当前行程中已确认、仍有效的偏好及其来源。")
    public Map<String, Object> readMemory() {
        return Map.of("ok", true, "records", memory.current(userId, taskId, false, null));
    }
}
