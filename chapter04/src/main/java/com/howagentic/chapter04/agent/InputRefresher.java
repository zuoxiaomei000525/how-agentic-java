package com.howagentic.chapter04.agent;

import java.util.List;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tool.ToolCallback;

/**
 * 输入刷新钩子：每次调用模型前调整输入。
 *
 * <p>对应 Python 版 harness.build_input：在提交新输入前刷新资料版本
 * （refreshEvidence）与当前记忆（build_with_memory）。Java 版由各实验提供实现：
 * <ul>
 *   <li>RAG 模式：刷新已失效的知识工具证据；</li>
 *   <li>记忆模式：注入当前偏好状态消息并刷新 read_memory 结果。</li>
 * </ul>
 */
public interface InputRefresher {

    /**
     * 由完整历史生成本次实际发送给模型的输入视图。
     *
     * @param messages 完整历史（模型回复与工具结果会追加到此列表）
     * @param tools    当前可用的工具回调
     * @return 本次发送的输入列表（可以比完整历史多出注入的状态消息）
     */
    List<Message> refresh(List<Message> messages, List<ToolCallback> tools);
}
