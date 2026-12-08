package com.howagentic.chapter06.shared;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.howagentic.chapter06.util.Json;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

/**
 * 模型会话（对应 Python 版 {@code shared/chat.py} 的 {@code Session}）。
 *
 * <p>职责：
 * <ul>
 *   <li>强制每次运行的总调用上限（{@code call cap}），超限即抛错；</li>
 *   <li>为每个角色创建独立的 {@link ChatClient} 实例（见 {@link #newClient}），
 *       JSON 输出模式通过 OpenAI 的 {@code response_format=json_object} 强制；</li>
 *   <li>把每次调用的输入、状态、耗时等原样写入 {@code calls/NN.json}，不保存认证头；</li>
 *   <li>返回解析后的 JSON 对象（{@code asJson=true}）或原始文本（{@code asJson=false}）。</li>
 * </ul>
 *
 * <p>与 Python 版一致：单次运行一个输出目录，接口失败、格式错误与部分产物都原样保留，
 * 不自动重试直到成功。
 */
public class ModelSession {

    private final Path output;
    private final int cap;
    private final ChatClient.Builder builder;
    private final String baseUrl;
    private final String modelId;
    private final AtomicInteger count = new AtomicInteger(0);
    private final List<Map<String, Object>> records = new ArrayList<>();

    public ModelSession(Path output, int cap, ChatClient.Builder builder, String baseUrl, String modelId) {
        this.output = output;
        this.cap = cap;
        this.builder = builder;
        this.baseUrl = baseUrl == null ? "" : baseUrl;
        this.modelId = modelId == null ? "" : modelId;
        if (java.nio.file.Files.exists(output)) {
            throw new IllegalArgumentException("输出目录已存在，请选择新目录以保留已有工作：" + output);
        }
        try {
            java.nio.file.Files.createDirectories(output);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法创建输出目录：" + output + "：" + e.getMessage(), e);
        }
        // 记录本次会话的模型配置（对应 Python 版 config.json，不包含密钥）。
        Json.save(output.resolve("config.json"), Map.of(
                "base_url", this.baseUrl,
                "model", this.modelId,
                "call_cap", cap,
                "max_output_tokens", 1600,
                "automatic_retries", 0));
    }

    /**
     * 为某个角色创建一个专属 ChatClient：自带角色 system prompt，
     * 可选 JSON 对象输出模式与单次 1600 token 上限（对应 Python 版 max_tokens=1600）。
     */
    public ChatClient newClient(String system, boolean asJson) {
        ChatClient.Builder b = builder.clone();
        b.defaultSystem(system);
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().maxTokens(1600);
        if (asJson) {
            options.responseFormat(OpenAiChatModel.ResponseFormat.builder()
                    .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build());
        }
        b.defaultOptions(options);
        return b.build();
    }

    /**
     * 发起一次角色调用（对应 Python 版 {@code Session.call}）。
     *
     * @param role        角色名（写入调用记录）
     * @param instruction 角色 system 提示词（写入调用记录；实际提示词已由 ChatClient 注入）
     * @param client      该角色的 ChatClient 实例
     * @param material    任务材料，序列化为 user 消息
     * @param asJson      是否要求 JSON 对象输出
     */
    public Object call(String role, String instruction, ChatClient client, Object material, boolean asJson) {
        int number;
        synchronized (this) {
            if (count.get() >= cap) {
                throw new IllegalStateException("Call budget exhausted");
            }
            number = count.incrementAndGet();
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", instruction
                + (asJson ? "\n只返回一个 JSON 对象。" : "")));
        messages.add(Map.of("role", "user", "content", Json.compact(material)));

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("call", number);
        record.put("role", role);
        record.put("messages", messages);
        record.put("status", "started");
        Path target = output.resolve("calls").resolve(String.format("%02d.json", number));
        Json.save(target, record);

        long start = System.nanoTime();
        try {
            String content = client.prompt().user(Json.compact(material)).call().content();
            record.put("phase", "validating_content");
            Object result = asJson ? Json.parseObject(content) : content;
            record.put("status", "returned");
            record.put("phase", "completed");
            return result;
        } catch (Exception error) {
            record.put("status", "failed");
            record.put("error_type", error.getClass().getSimpleName());
            record.put("error_code", "invalid_content");
            record.put("error_message", error.getMessage());
            throw new RuntimeException(role + ": invalid_content (validating_content); see saved call record: "
                    + target, error);
        } finally {
            record.put("seconds", round((System.nanoTime() - start) / 1_000_000_000.0));
            Json.save(target, record);
            synchronized (this) {
                records.add(record);
            }
        }
    }

    /** 用量汇总（对应 Python 版 {@code Session.usage()}）。 */
    public Map<String, Object> usage() {
        return Map.of(
                "requests", count.get(),
                "reported_total_tokens", 0,
                "requests_with_unknown_usage", count.get());
    }

    public Path output() {
        return output;
    }

    private static double round(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
