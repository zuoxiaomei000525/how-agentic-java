package com.howagentic.chapter10.infra;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.howagentic.chapter10.infra.Budget.BudgetExceeded;
import com.howagentic.chapter10.tasks.TaskKinds;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

/**
 * 工具调用 Harness（对应 Python 版 {@code workbench/agent.py} 的 Harness 类）。
 *
 * <p>{@code step} 一次只做一件事：要么执行上一条模型回复中尚未答复的工具调用，
 * 要么发起一次新的模型请求。所有操作都登记到持久化操作账本：
 * <ul>
 *   <li>工具结果按「任务:回复轮次:调用ID」联合存储，重启后直接复用
 *       （即便不同轮次出现相同调用 ID 也不会误取旧结果）；</li>
 *   <li>模型请求发起前先 {@link Store#reserveModel} 原子预占额度，
 *       失败或用量未知均不退还；</li>
 *   <li>模型响应与对话在同一「事务」内落盘（{@link Store#commitModel}）。</li>
 * </ul>
 */
public class Harness {

    private final Store store;
    private final SandboxRuntime runtime;
    private final int maxCalls;

    /** 工具名 → 阶段文案。 */
    private static final Map<String, String> STAGES = Map.of(
            "write_file", "编写交付文件",
            "read_file", "读取任务材料",
            "run_command", "在沙盒执行命令",
            "check_page", "检查浏览器页面",
            "list_files", "查看工作空间");

    public Harness(Store store, SandboxRuntime runtime, int maxCalls) {
        this.store = store;
        this.runtime = runtime;
        this.maxCalls = maxCalls;
    }

    /**
     * 执行一步：处理待办工具或发起模型请求。
     *
     * @return "finished"（模型已给出最终答复）/"continue"（继续循环）/"interrupted"（任务停止）
     */
    @SuppressWarnings("unchecked")
    public String step(String ident, ModelClient model) {
        Map<String, Object> task = store.get(ident);
        String kind = (String) task.getOrDefault("kind", "webpage");
        List<Map<String, Object>> messages = new ArrayList<>((List<Map<String, Object>>) task.get("messages"));
        Budget.checkDeadline((Map<String, Object>) task.get("budget"));
        if (messages.isEmpty()) {
            messages.add(MessageCodec.system(TaskKinds.systemPrompt(kind)));
            messages.add(MessageCodec.user((String) task.get("prompt")));
            store.update(ident, Map.of("messages", messages));
        }
        int assistantIndex = lastAssistantIndex(messages);
        Map<String, Object> lastAssistant = assistantIndex >= 0 ? messages.get(assistantIndex) : null;
        Set<String> answered = new HashSet<>();
        for (int i = assistantIndex + 1; i < messages.size(); i++) {
            Map<String, Object> m = messages.get(i);
            if ("tool".equals(m.get("role")) && m.get("tool_call_id") != null) {
                answered.add(String.valueOf(m.get("tool_call_id")));
            }
        }
        List<Map<String, Object>> toolCalls = lastAssistant == null
                ? List.of() : (List<Map<String, Object>>) lastAssistant.getOrDefault("tool_calls", List.of());
        List<Map<String, Object>> pending = new ArrayList<>();
        for (Map<String, Object> call : toolCalls) {
            if (!answered.contains(String.valueOf(call.get("id")))) {
                pending.add(call);
            }
        }

        if (!pending.isEmpty()) {
            // 执行上一条模型回复中尚未答复的工具调用。
            for (Map<String, Object> call : pending) {
                if (!"running".equals(store.get(ident).get("status"))) {
                    return "interrupted";
                }
                String callId = String.valueOf(call.get("id"));
                String name = String.valueOf(call.get("name"));
                // 作用域限定在当前回复轮次，避免误用其他轮次的同名调用结果。
                String opId = ident + ":" + assistantIndex + ":" + callId;
                Map<String, Object> prior = store.operation(opId);
                if (prior != null && "started".equals(prior.get("status"))) {
                    throw new IllegalStateException("工具结果尚未确认，需先核对任务");
                }
                Object result;
                if (prior != null) {
                    // 已落盘的工具结果直接复用，不再重复执行有副作用的操作。
                    result = prior.get("result");
                    store.event(ident, "result_reused", Map.of("name", name, "operation_id", opId));
                } else {
                    Budget.checkDeadline((Map<String, Object>) store.get(ident).get("budget"));
                    Map<String, Object> args;
                    boolean invalidArgs;
                    try {
                        Object parsed = Json.MAPPER.readValue(String.valueOf(call.get("arguments")), Object.class);
                        if (parsed instanceof Map<?, ?> map) {
                            args = (Map<String, Object>) map;
                            invalidArgs = false;
                        } else {
                            args = Map.of();
                            invalidArgs = true;
                        }
                    } catch (Exception e) {
                        args = Map.of();
                        invalidArgs = true;
                    }
                    store.beginOperation(ident, name, args, opId);
                    store.update(ident, Map.of("stage", STAGES.getOrDefault(name, "调用工具")));
                    Map<String, Object> startedBody = new LinkedHashMap<>();
                    startedBody.put("name", name);
                    startedBody.put("path", args.get("path"));
                    startedBody.put("command", args.get("command"));
                    store.event(ident, "tool_started", startedBody);
                    if (invalidArgs) {
                        result = Map.of("error", "工具参数必须是 JSON 对象，请修正参数后重试");
                    } else {
                        result = executeTool(ident, name, args);
                    }
                    store.finishOperation(opId, result);
                    Map<String, Object> returnedBody = new LinkedHashMap<>();
                    returnedBody.put("name", name);
                    returnedBody.put("result", "read_file".equals(name) ? "内容已交给模型" : result);
                    store.event(ident, "tool_returned", returnedBody);
                }
                messages.add(MessageCodec.tool(callId, name, Json.toCompactJson(result)));
                store.update(ident, Map.of("messages", messages));
            }
            return "continue";
        }

        if (lastAssistant != null && "assistant".equals(messages.get(messages.size() - 1).get("role"))) {
            return "finished";
        }

        // 发起新的模型请求：先原子预占额度。
        String opId = store.reserveModel(ident, model.modelName(), maxCalls);
        store.update(ident, Map.of("stage", "模型正在处理"));
        runtime.activity(ident, "模型正在处理", "等待模型响应；完成后执行下一步工具调用。");
        ModelClient.Completion completion;
        try {
            double timeout = Budget.requestTimeout((Map<String, Object>) store.get(ident).get("budget"), 100);
            completion = model.complete(
                    MessageCodec.toSpringMessages(messages), callbacksFor(ident), timeout);
        } catch (RuntimeException e) {
            // 请求失败：占用额度，用量标记未知，不退还。
            store.failedModel(ident, opId);
            throw e;
        }
        store.commitModel(ident, opId, MessageCodec.toNeutral(completion.message()),
                completion.tokens(), completion.usageKnown());
        Map<String, Object> returnedBody = new LinkedHashMap<>();
        String text = completion.message().getText() == null ? "" : completion.message().getText();
        returnedBody.put("text", text.length() > 1600 ? text.substring(0, 1600) : text);
        returnedBody.put("tools", completion.message() instanceof org.springframework.ai.chat.messages.AssistantMessage a
                ? a.getToolCalls().size() : 0);
        returnedBody.put("tokens", completion.usageKnown() ? completion.tokens() : null);
        store.event(ident, "model_returned", returnedBody);
        return "continue";
    }

    /** 按工具名找到对应 ToolCallback 并执行，异常转为错误结果（Python execute_tool）。 */
    @SuppressWarnings("unchecked")
    private Object executeTool(String ident, String name, Map<String, Object> args) {
        ToolCallback callback = null;
        for (ToolCallback c : callbacksFor(ident)) {
            if (c.getToolDefinition().name().equals(name)) {
                callback = c;
                break;
            }
        }
        if (callback == null) {
            return Map.of("error", "未知工具名称：" + name);
        }
        try {
            String raw = callback.call(Json.toCompactJson(args));
            return Json.MAPPER.readValue(raw, Object.class);
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return Map.of("error", message.length() > 1200 ? message.substring(0, 1200) : message);
        }
    }

    /** 每个任务绑定一份工具实例（check_delivery 需要读取当前任务）。 */
    private List<ToolCallback> callbacksFor(String ident) {
        Map<String, Object> task = store.get(ident);
        return List.of(ToolCallbacks.from(new WorkbenchTools(runtime, store, task)));
    }

    /** 从后往前找最后一个 assistant 消息的下标。 */
    private static int lastAssistantIndex(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("assistant".equals(messages.get(i).get("role"))) {
                return i;
            }
        }
        return -1;
    }
}
