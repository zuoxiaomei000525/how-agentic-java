package com.howagentic.chapter01.agent;

import java.util.ArrayList;
import java.util.List;

import com.howagentic.chapter01.tools.TravelTools;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * 手动 Agent Loop（教学版）：把「模型 → 工具 → 反馈 → 继续」的循环显式写出来。
 *
 * <p>对应 Python 版 main.py 中的 {@code agent_loop}。这里不依赖 ChatClient 的自动工具循环，
 * 而是直接使用底层 {@link ChatModel}，每轮：
 * <ol>
 *   <li>把当前全部消息发给模型；</li>
 *   <li>若模型返回工具调用，则逐一执行并把结果以 {@link ToolResponseMessage} 追加回消息列表；</li>
 *   <li>若无工具调用，则返回模型最终回答。</li>
 * </ol>
 * 通过这种方式可以看到每一步消息如何累积，便于对照正文 1.3.3 的轨迹分析。
 */
@Component
public class ManualAgentLoop {

    private final ChatModel chatModel;
    private final List<ToolCallback> toolCallbacks;

    public ManualAgentLoop(ChatModel chatModel, TravelTools tools) {
        this.chatModel = chatModel;
        this.toolCallbacks = List.of(ToolCallbacks.from(tools));
    }

    /** 运行手动工具循环，返回最终回答。 */
    public String run(String system, String task, int maxCalls) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(system));
        messages.add(new UserMessage(task));

        for (int round = 0; round < maxCalls; round++) {
            // 使用模型专属 OpenAiChatOptions 而非泛型 ToolCallingChatOptions，
            // 保证运行时与 OpenAI 兼容接口（含工具调用）完全匹配。
            OpenAiChatOptions options = OpenAiChatOptions.builder().model(chatModel.getDefaultOptions().getModel())
                    .toolCallbacks(toolCallbacks)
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
                String result = execute(call);
                responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), result));
            }
            messages.add(ToolResponseMessage.builder().responses(responses).build());
        }
        throw new IllegalStateException("已达到模型调用上限 " + maxCalls + " 次");
    }

    /** 按工具名找到对应 ToolCallback 并执行。 */
    private String execute(AssistantMessage.ToolCall call) {
        for (ToolCallback callback : toolCallbacks) {
            if (callback.getToolDefinition().name().equals(call.name())) {
                return callback.call(call.arguments());
            }
        }
        return "{\"ok\": false, \"error\": \"未知工具名称：" + call.name() + "\"}";
    }
}
