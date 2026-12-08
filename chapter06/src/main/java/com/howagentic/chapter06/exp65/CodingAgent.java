package com.howagentic.chapter06.exp65;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter06.util.Json;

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

/**
 * 代码修复成员（对应 Python 版 {@code lab.py} 的 {@code CodingAgent}）。
 *
 * <p>与 Python 版一致：必须实际使用工具读取约定与代码、修改文件、运行测试并提交，
 * 不能只描述修复。这里复用第 1 章的「手动工具循环」教学模式（直接用底层
 * {@link ChatModel} + {@link ToolCallingChatOptions} 驱动），以便精确控制
 * 轮次预算（18 轮）与工具调用预算（50 次），并把工具执行结果显式回填到消息列表；
 * ChatClient 的自动工具循环无法提供这种粒度控制。
 */
public class CodingAgent {

    public static final String SYSTEM = """
            你是代码修复成员。必须实际使用工具读取约定与代码、修改文件、运行测试并提交。
            不要只描述修复。不能修改约定和测试。工具错误是反馈：版本冲突时重新读取，测试失败时修订。
            候选文件只允许定义一个类、若干静态方法，无需 import；运行环境提供
            Row、RawRow、Ledger、Summary（全限定名 com.howagentic.chapter06.exp65.contract.*）、
            BigDecimal（java.math.BigDecimal）。
            patch_file 的 old 必须是文件中原样的一段，推荐小块修改以免输出截断。
            只完成允许写入的模块，交付需要当前版本的通过报告。""";

    private final RepairWorkspace workspace;
    private final ChatModel chatModel;
    private final String group;
    private final List<ToolCallback> toolCallbacks;
    private final List<Message> messages = new ArrayList<>();
    private final CallBudget budget;

    public CodingAgent(RepairWorkspace workspace, ChatModel chatModel, String group, CallBudget budget) {
        this.workspace = workspace;
        this.chatModel = chatModel;
        this.group = group;
        this.budget = budget;
        this.toolCallbacks = List.of(ToolCallbacks.from(workspace));
    }

    /** 运行成员循环直到 submit 或预算耗尽，返回提交信息。 */
    public Map<String, Object> run() {
        messages.add(new SystemMessage(SYSTEM));
        String allowed = new ArrayList<>(workspace.allowedNames()).stream()
                .sorted().toList().toString();
        messages.add(new UserMessage(
                "修复订单事件对账。先读 CONTRACT.md。可读取文件：" + Evaluator.FILES
                + "；你可修改：" + allowed
                + "。你的验收测试组为 " + group
                + "。先运行该组观察失败，再修复；完成后运行测试并 submit。"
                + "优先满足整个约定而不是只满足已展示用例，最终还有边界输入检查。"));

        int actions = 0;
        for (int turn = 0; turn < 18; turn++) {
            budget.acquire();
            ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                    .toolCallbacks(toolCallbacks)
                    .maxTokens(2200)
                    .build();
            ChatResponse response = chatModel.call(new Prompt(messages, options));
            AssistantMessage reply = (AssistantMessage) response.getResult().getOutput();
            messages.add(reply);

            List<AssistantMessage.ToolCall> calls = reply.getToolCalls();
            if (calls == null || calls.isEmpty()) {
                // 与 Python 版一致：不提交就继续强制使用工具。
                messages.add(new UserMessage("请实际使用工具，取得当前版本的测试凭据后 submit。"));
                continue;
            }
            for (AssistantMessage.ToolCall call : calls) {
                actions++;
                if (actions > 50) {
                    throw new IllegalStateException("member_tool_budget_exhausted");
                }
                Map<String, Object> args = new LinkedHashMap<>();
                try {
                    Map<String, Object> parsed = Json.parseObject(call.arguments());
                    args = parsed;
                } catch (Exception ignored) {
                    // 参数不是 JSON 对象时交给工具处理（等价于 Python 的 json.loads 失败）。
                }
                Map<String, Object> result;
                if (workspace.isSubmitted()) {
                    result = Map.of("error", "already_submitted");
                } else {
                    result = executeTool(call.name(), args);
                }
                workspace.trace().add("tool", Map.of("actor", workspace.name(),
                        "name", call.name(), "arguments", args, "result", result));
                messages.add(ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse(call.id(), call.name(), Json.compact(result)))).build());
            }
            if (workspace.isSubmitted()) {
                return workspace.submittedInfo();
            }
        }
        throw new IllegalStateException("member_turn_budget_exhausted");
    }

    /** 按工具名找到对应 ToolCallback 并执行；任何失败都以 {"error": ...} 回馈给模型。 */
    private Map<String, Object> executeTool(String name, Map<String, Object> args) {
        for (ToolCallback callback : toolCallbacks) {
            if (callback.getToolDefinition().name().equals(name)) {
                try {
                    String json = callback.call(Json.compact(args));
                    return Json.parseObject(json);
                } catch (Exception error) {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("error", error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage());
                    return failure;
                }
            }
        }
        return Map.of("error", "unknown_tool:" + name);
    }

    /** 附加一条用户消息（团队模式把前置成员的交接摘要注入 final 成员）。 */
    public void appendUserMessage(String text) {
        messages.add(new UserMessage(text));
    }

    /** 共享模型调用预算（对应 Python 版 Backend.max_calls=48）。 */
    public static final class CallBudget {
        private final int max;
        private int used = 0;

        public CallBudget(int max) {
            this.max = max;
        }

        public synchronized void acquire() {
            used++;
            if (used > max) {
                throw new IllegalStateException("model_call_budget_exhausted");
            }
        }

        public synchronized int used() {
            return used;
        }
    }
}
