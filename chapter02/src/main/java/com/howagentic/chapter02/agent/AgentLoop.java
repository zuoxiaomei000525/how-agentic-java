package com.howagentic.chapter02.agent;

import java.util.ArrayList;
import java.util.List;

import com.howagentic.chapter02.core.ToolRegistry;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.stereotype.Component;

/**
 * 行动循环（显式版）：把「调用模型 → 执行工具 → 回传结果 → 再次调用」写出来。
 *
 * <p>对应 Python 版 travel_assistant/loop.py 的 {@code agent_loop}。与第 1 章的
 * ManualAgentLoop 不同，这里的工具执行不直接调用 Spring AI 的 ToolCallback，
 * 而是统一走 {@link ToolRegistry#execute}：预算检查、参数校验、可见性校验与
 * 事件记录都在登记表这一层完成，循环本身不增加特殊分支。
 *
 * <p>每轮的工具定义从登记表动态生成（{@code registry.toolCallbacks()}），
 * 因此按需发现（discover_tools）改变可见集合后，下一轮自动只暴露已加载的工具。
 */
@Component
public class AgentLoop {

    private final ChatModel chatModel;

    public AgentLoop(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    /** 运行行动循环，返回模型最终回答；超出预算抛异常。 */
    public String run(List<Message> messages, ToolRegistry registry, int maxCalls) {
        for (int round = 0; round < maxCalls; round++) {
            ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                    .toolCallbacks(registry.toolCallbacks())
                    .build();
            ChatResponse response = chatModel.call(new Prompt(messages, options));
            AssistantMessage reply = (AssistantMessage) response.getResult().getOutput();
            messages.add(reply);

            if (!reply.hasToolCalls()) {
                String text = reply.getText();
                return text == null ? "" : text;
            }

            List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
            for (AssistantMessage.ToolCall call : reply.getToolCalls()) {
                System.out.println(">>> [工具执行] " + call.name() + "(" + call.arguments() + ")");
                String result = registry.execute(call.name(), call.arguments());
                responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), result));
            }
            messages.add(ToolResponseMessage.builder().responses(responses).build());
        }
        throw new IllegalStateException("已达到模型调用上限 " + maxCalls + " 次");
    }
}
