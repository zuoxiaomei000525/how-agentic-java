package com.howagentic.chapter03.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.context.ContextBuilder;
import com.howagentic.chapter03.context.TaskState;
import com.howagentic.chapter03.context.ViewMessage;
import com.howagentic.chapter03.tools.TravelPlanTools;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

/**
 * 带上下文组装的手动 Agent Loop（教学版）。
 *
 * <p>对应 Python 版 harness.py 中 {@code model()} 与 loop.py 中 {@code agent_loop} 的组合：
 * 循环里每次调用模型之前，先用 {@link ContextBuilder} 从完整历史组装"本轮输入视图"，
 * 再调用模型、执行工具、把结果追加回完整历史——组装只影响发给模型的内容，
 * 完整对话始终保留在历史记录中。通过打印每轮组装诊断，可以看到
 * 预算如何决定旧轮次的去留、长工具正文如何被压缩为归档预览。
 */
@Component
public class ContextAwareManualLoop {

    private final ChatModel chatModel;
    private final TravelPlanTools tools;
    private final List<ToolCallback> toolCallbacks;

    public ContextAwareManualLoop(ChatModel chatModel, TravelPlanTools tools) {
        this.chatModel = chatModel;
        this.tools = tools;
        this.toolCallbacks = List.of(ToolCallbacks.from(tools));
    }

    /**
     * 运行带上下文组装的手动循环，返回最终回答。
     *
     * @param system    系统提示词
     * @param task      用户任务
     * @param state     已确认约束状态（可预先 confirm）
     * @param builder   上下文组装器（决定每轮输入视图）
     * @param history   完整会话历史（调用方传入，运行中就地追加）
     * @param maxCalls  最大模型调用轮数
     * @param requestLog 每轮实际输入视图的落盘文件（可为 null，仅用于查看）
     */
    public String run(String system, String task, TaskState state, ContextBuilder builder,
                      List<ViewMessage> history, int maxCalls, Path requestLog) throws Exception {
        if (history.isEmpty()) {
            history.add(ViewMessage.system(system));
        }
        history.add(ViewMessage.user(task));

        for (int round = 0; round < maxCalls; round++) {
            // —— 组装本轮的输入视图（对应 harness.py 中 builder.build）——
            List<Map<String, Object>> toolDefs = toolDefinitions();
            ContextBuilder.AssembledView assembled;
            try {
                assembled = builder.build(history, toolDefs);
            } catch (com.howagentic.chapter03.context.ContextBudgetExceeded e) {
                System.out.println(">>> [预算超限] " + e.getMessage());
                throw e;
            }
            ContextBuilder.Diagnostics d = assembled.diagnostics();
            System.out.println(">>> [组装] 历史 " + d.historyMessages + " 条 -> 输入 " + d.inputMessages
                    + " 条，估算 token " + d.estimatedTokens + " / 上限 " + d.inputLimit);
            if (requestLog != null) {
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("messages", assembled.view());
                record.put("tools", toolDefs);
                record.put("diagnostics", assembled.diagnostics());
                Files.writeString(requestLog, JsonUtil.compact(record) + "\n",
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }

            // —— 调用模型（发给模型的只有组装后的输入视图）——
            List<Message> springMessages = toSpringMessages(assembled.view());
            ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                    .toolCallbacks(toolCallbacks)
                    .build();
            ChatResponse response = chatModel.call(new Prompt(springMessages, options));
            AssistantMessage reply = (AssistantMessage) response.getResult().getOutput();

            // —— 把模型回复追加回完整历史（历史始终完整，不因组装而丢失）——
            if (!reply.hasToolCalls()) {
                String text = reply.getText();
                history.add(ViewMessage.assistant(text == null ? "" : text));
                return text == null ? "" : text;
            }
            history.add(ViewMessage.assistantWithToolCalls(toViewCalls(reply.getToolCalls())));

            // —— 执行工具并把结果追加回历史 ——
            List<ViewMessage.ToolCall> executed = new ArrayList<>();
            for (AssistantMessage.ToolCall call : reply.getToolCalls()) {
                System.out.println(">>> [工具执行] " + call.name() + "(" + call.arguments() + ")");
                String result = execute(call);
                history.add(ViewMessage.tool(call.id(), result));
                executed.add(new ViewMessage.ToolCall(call.id(), call.type(),
                        new ViewMessage.ToolCall.Function(call.name(), call.arguments())));
            }
        }
        throw new IllegalStateException("已达到模型调用上限 " + maxCalls + " 次");
    }

    /** 从 @Tool 方法生成 OpenAI 兼容的工具定义（对应 Python 版 registry.definitions()）。 */
    public List<Map<String, Object>> toolDefinitions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ToolCallback callback : toolCallbacks) {
            ToolDefinition def = callback.getToolDefinition();
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", def.name());
            function.put("description", def.description());
            function.put("parameters", parseJson(def.inputSchema()));
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("type", "function");
            wrapper.put("function", function);
            out.add(wrapper);
        }
        return out;
    }

    /** 把组装视图转成 Spring AI 消息（发给 ChatModel）。 */
    private List<Message> toSpringMessages(List<ViewMessage> view) {
        List<Message> out = new ArrayList<>();
        for (ViewMessage vm : view) {
            switch (vm.role()) {
                case "system" -> out.add(new SystemMessage(vm.content()));
                case "user" -> out.add(new UserMessage(vm.content()));
                case "assistant" -> {
                    if (vm.toolCalls() != null && !vm.toolCalls().isEmpty()) {
                        List<AssistantMessage.ToolCall> calls = vm.toolCalls().stream()
                                .map(c -> new AssistantMessage.ToolCall(c.id(), c.type(),
                                        c.function().name(), c.function().arguments()))
                                .toList();
                        out.add(AssistantMessage.builder().content(null).toolCalls(calls).build());
                    } else {
                        out.add(new AssistantMessage(vm.content()));
                    }
                }
                case "tool" -> {
                    List<ToolResponseMessage.ToolResponse> responses = List.of(
                            new ToolResponseMessage.ToolResponse(vm.toolCallId(), null, vm.content()));
                    out.add(ToolResponseMessage.builder().responses(responses).build());
                }
                default -> throw new IllegalArgumentException("未知消息角色：" + vm.role());
            }
        }
        return out;
    }

    private List<ViewMessage.ToolCall> toViewCalls(List<AssistantMessage.ToolCall> calls) {
        return calls.stream()
                .map(c -> new ViewMessage.ToolCall(c.id(), c.type(),
                        new ViewMessage.ToolCall.Function(c.name(), c.arguments())))
                .toList();
    }

    /** 按工具名找到对应 ToolCallback 并执行。 */
    private String execute(AssistantMessage.ToolCall call) {
        for (ToolCallback callback : toolCallbacks) {
            if (callback.getToolDefinition().name().equals(call.name())) {
                try {
                    return callback.call(call.arguments());
                } catch (Exception e) {
                    // 外部服务异常可能带有凭据，不把原始异常正文交给模型
                    return JsonUtil.compact(Map.of("ok", false, "error", "执行失败，请检查连接或回读当前结果。"));
                }
            }
        }
        return JsonUtil.compact(Map.of("ok", false, "error", "未知工具名称：" + call.name()));
    }

    private static JsonNode parseJson(String json) {
        try {
            return JsonUtil.mapper().readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
