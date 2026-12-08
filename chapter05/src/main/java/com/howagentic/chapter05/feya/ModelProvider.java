package com.howagentic.chapter05.feya;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.model.ProviderResult;
import com.howagentic.chapter05.model.ToolCallArg;

/**
 * 模型调用提供者，对应 engine.py 的 Provider。
 *
 * <p>与 Python 版一致：直接以 JDK {@link HttpClient} + Jackson 调用
 * OpenAI 兼容的 {@code /chat/completions} 接口（非流式），并把每次请求、
 * 响应与用量写入 {@link Store} 的 calls 表，供「本次记忆」核查。
 *
 * <p>规则与 Python 完全对齐：
 * <ul>
 *   <li>未配置密钥或单次运行调用超过 12 次直接抛 {@link ModelError}；</li>
 *   <li>HTTP 状态码 >= 300 不自动重试；</li>
 *   <li>finish_reason 不在 stop / tool_calls 视为回复未完整结束。</li>
 * </ul>
 */
public class ModelProvider {

    private final Store store;
    private final ModelSettings settings;
    private final String apiKey;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    public ModelProvider(Store store, ModelSettings settings, String apiKey) {
        this.store = store;
        this.settings = settings;
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    /**
     * 发起一次模型调用并记录。
     *
     * @param runId     所属运行编号（对应 Python 的 run_id）
     * @param label     调用标签（例如 "answer:readback" / "extract" / "connection"）
     * @param messages  OpenAI 消息数组（role/content 字典列表）
     * @param tools     工具定义数组（可为 null，对应 Python 的 tools 参数）
     * @param maxTokens 回复最大 token 数
     */
    public ProviderResult call(String runId, String label, List<Map<String, Object>> messages,
                               List<Map<String, Object>> tools, int maxTokens) {
        if (apiKey.isBlank()) {
            throw new ModelError("请先在设置中填写模型 API 密钥。");
        }
        if (store.countCalls(runId) >= 12) {
            throw new ModelError("本次请求已达到调用上限，请查看记录。");
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", settings.getModel());
        request.put("messages", messages);
        request.put("temperature", 0);
        request.put("max_tokens", maxTokens);
        if (tools != null && !tools.isEmpty()) {
            request.put("tools", tools);
        }
        if (settings.isThinkingDisabled()) {
            request.put("thinking", Map.of("type", "disabled"));
        }
        Map<String, Object> record = new LinkedHashMap<>(request);
        record.put("endpoint", settings.getBaseUrl().replaceAll("/+$", "") + "/chat/completions");
        record.put("transport", settings.getTransport());
        String callId = store.beginCall(runId, label, record);

        long start = System.nanoTime();
        try {
            String body = JsonUtil.toJson(request);
            HttpRequest httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(settings.getBaseUrl().replaceAll("/+$", "") + "/chat/completions"))
                    .timeout(Duration.ofSeconds(75))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                Map<String, Object> failed = new LinkedHashMap<>();
                failed.put("http_status", response.statusCode());
                failed.put("elapsed_seconds", elapsed(start));
                store.endCall(callId, failed, "failed");
                throw new ModelError("模型服务返回 HTTP " + response.statusCode() + "，未自动重试。");
            }
            ChatCompletion parsed = JsonUtil.MAPPER.readValue(response.body(), ChatCompletion.class);
            ChatCompletion.Choice choice = parsed.choices().isEmpty() ? null : parsed.choices().get(0);
            Map<String, Object> publicMessage = new LinkedHashMap<>();
            if (choice != null && choice.message() != null) {
                publicMessage.put("content", choice.message().content());
                publicMessage.put("tool_calls", choice.message().toolCalls() == null
                        ? List.of() : choice.message().toolCalls());
            }
            Map<String, Object> usage = new LinkedHashMap<>();
            if (parsed.usage() != null) {
                if (parsed.usage().promptTokens() != null) {
                    usage.put("prompt_tokens", parsed.usage().promptTokens());
                }
                if (parsed.usage().completionTokens() != null) {
                    usage.put("completion_tokens", parsed.usage().completionTokens());
                }
                if (parsed.usage().totalTokens() != null) {
                    usage.put("total_tokens", parsed.usage().totalTokens());
                }
            }
            Map<String, Object> completed = new LinkedHashMap<>();
            completed.put("message", publicMessage);
            completed.put("usage", usage);
            completed.put("finish_reason", choice == null ? null : choice.finishReason());
            completed.put("elapsed_seconds", elapsed(start));
            store.endCall(callId, completed, "completed");

            String finishReason = choice == null ? null : choice.finishReason();
            if (!"stop".equals(finishReason) && !"tool_calls".equals(finishReason)) {
                throw new ModelError("模型回复未完整结束，已保留记录。");
            }
            List<ToolCallArg> toolCalls = new ArrayList<>();
            if (choice != null && choice.message() != null && choice.message().toolCalls() != null) {
                for (ChatCompletion.ToolCall tc : choice.message().toolCalls()) {
                    toolCalls.add(new ToolCallArg(tc.id(), tc.function().name(), tc.function().arguments()));
                }
            }
            String content = choice == null ? null : choice.message().content();
            return new ProviderResult(content, toolCalls, finishReason, usage);
        } catch (ModelError e) {
            throw e;
        } catch (Exception e) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("error_type", e.getClass().getSimpleName());
            failed.put("elapsed_seconds", elapsed(start));
            store.endCall(callId, failed, "failed");
            throw new ModelError("模型连接或响应格式异常，未自动重试。请查看本次记录。", e);
        }
    }

    /** 是否已配置 API 密钥（用于演示中判断是否可调用模型）。 */
    public boolean configured() {
        return !apiKey.isBlank() && settings.getBaseUrl() != null && !settings.getBaseUrl().isBlank();
    }

    /** 记录内不应保留 API 密钥：替换为占位符（对应 Python 的 [REDACTED]）。 */
    public String redact(String text) {
        return apiKey.isBlank() ? text : text.replace(apiKey, "[REDACTED]");
    }

    private static double elapsed(long startNanos) {
        return Math.round((System.nanoTime() - startNanos) / 1_000_000_000.0 * 1000.0) / 1000.0;
    }

    /** OpenAI Chat Completions 响应（只取用到的字段，蛇形命名与协议一致）。 */
    record ChatCompletion(List<Choice> choices, Usage usage) {
        record Choice(Message message, @com.fasterxml.jackson.annotation.JsonProperty("finish_reason") String finishReason) {
        }

        record Message(String content, @com.fasterxml.jackson.annotation.JsonProperty("tool_calls") List<ToolCall> toolCalls) {
        }

        record ToolCall(String id, String type, Function function) {
            record Function(String name, String arguments) {
            }
        }

        record Usage(@com.fasterxml.jackson.annotation.JsonProperty("prompt_tokens") Integer promptTokens,
                     @com.fasterxml.jackson.annotation.JsonProperty("completion_tokens") Integer completionTokens,
                     @com.fasterxml.jackson.annotation.JsonProperty("total_tokens") Integer totalTokens) {
        }
    }
}
