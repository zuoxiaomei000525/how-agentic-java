package com.howagentic.chapter07.tools;

import java.util.Map;

/**
 * 工具事件回调：工具执行成功后把回执写入事件账本。
 *
 * <p>独立实验（lab）把回执写入执行循环的事件列表；四幕游戏（journey）把回执写入
 * 小镇状态事件（带 mission 标记）。通过该接口把「记事件」与「执行工具」解耦。
 */
public interface ToolEventSink {

    /**
     * 记录一次工具回执。
     *
     * @param name       工具名
     * @param arguments  参数
     * @param result     结果
     * @param missionId  所属任务 id（独立实验可为 null）
     */
    void recordToolEvent(String name, Map<String, Object> arguments, Map<String, Object> result, String missionId);
}
