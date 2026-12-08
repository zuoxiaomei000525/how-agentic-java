package com.howagentic.chapter04.agent;

import java.util.ArrayList;
import java.util.List;

import com.howagentic.chapter04.context.ContextWindow;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * 手动 Agent Loop（教学版）：把「模型 → 工具 → 反馈 → 继续」的循环显式写出来。
 *
 * <p>参考第 1 章 {@code ManualAgentLoop}，本章在此基础上加入两个新环节：
 * <ol>
 *   <li>每次调用模型前先由 {@link InputRefresher} 刷新输入（资料证据、偏好记忆）；
 *       对应 Python 版 harness.build_input，是本章"知识 + 记忆"接入循环的入口；</li>
 *   <li>用 {@link ContextWindow} 按字符预算修剪历史轮次（简化版上下文预算）。</li>
 * </ol>
 * 每轮：把当前视图发给模型 → 若返回工具调用则逐一执行并追加结果 → 无工具调用则返回最终回答。
 */
@Component
public class AgentLoop {

    private final ChatModel chatModel;
    private final ContextWindow contextWindow;

    public AgentLoop(ChatModel chatModel, ContextWindow contextWindow) {
        this.chatModel = chatModel;
        this.contextWindow = contextWindow;
    }

    /**
     * 运行行动循环，返回最终回答。
     *
     * @param system        系统提示词（含本章各模式的附加说明）
     * @param task          当前用户任务
     * @param messages      会话消息列表（会被追加模型回复与工具结果；跨轮历史由调用方维护）
     * @param toolCallbacks 本轮可用的工具
     * @param refresher     每次调用模型前的输入刷新钩子；可为 null
     * @param maxCalls      模型调用上限（对应 config.toml 的 max_calls）
     * @param maxTools      工具调用总数上限（对应 max_tools）
     */
    public String run(String system, String task, List<Message> messages,
                      List<ToolCallback> toolCallbacks, InputRefresher refresher,
                      int maxCalls, int maxTools) {
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage)) {
            messages.add(0, new SystemMessage(system));
        }
        messages.add(new UserMessage(task));

        int toolCallsUsed = 0;
        for (int round = 0; round < maxCalls; round++) {
            List<Message> view = refresher == null ? messages : refresher.refresh(messages, toolCallbacks);
            view = contextWindow.window(view);

            // 使用模型专属 OpenAiChatOptions 而非泛型 ToolCallingChatOptions，
            // 保证运行时与 OpenAI 兼容接口（含工具调用）完全匹配。
            OpenAiChatOptions options = OpenAiChatOptions.builder()
                    .toolCallbacks(toolCallbacks)
                    .build();
            ChatResponse response = chatModel.call(new Prompt(view, options));
            AssistantMessage reply = (AssistantMessage) response.getResult().getOutput();
            messages.add(reply);

            if (!reply.hasToolCalls()) {
                String text = reply.getText();
                return text == null ? "" : text;
            }

            List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
            for (AssistantMessage.ToolCall call : reply.getToolCalls()) {
                System.out.println(">>> [工具执行] " + call.name() + "(" + call.arguments() + ")");
                if (toolCallsUsed >= maxTools) {
                    // 超出总预算时停止循环；后续工具不再执行（对应 Python registry.execute）。
                    responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(),
                            "{\"ok\": false, \"error\": \"已达到工具调用上限\"}"));
                    continue;
                }
                toolCallsUsed++;
                String result = execute(call, toolCallbacks);
                responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), result));
            }
            messages.add(ToolResponseMessage.builder().responses(responses).build());
        }
        throw new IllegalStateException("已达到模型调用上限 " + maxCalls + " 次");
    }

    /** 按工具名找到对应 ToolCallback 并执行。 */
    private String execute(AssistantMessage.ToolCall call, List<ToolCallback> toolCallbacks) {
        for (ToolCallback callback : toolCallbacks) {
            if (callback.getToolDefinition().name().equals(call.name())) {
                return callback.call(call.arguments());
            }
        }
        return "{\"ok\": false, \"error\": \"未知工具名称：" + call.name() + "\"}";
    }
}
