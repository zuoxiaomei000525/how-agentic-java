package com.howagentic.chapter07.llm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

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

/**
 * 模型客户端，对应 Python 版 town/llm.py 的 {@code Client}。
 *
 * <p>职责与 Python 版一致：
 * <ul>
 *   <li>以「工作目录」为单位冻结服务与模型配置（写 {@code service.json}，冻结后不得更换）；</li>
 *   <li>每次 HTTP 尝试在 {@code calls/NNN.json} 留下一份持久记录（请求账本）；</li>
 *   <li>按请求上限（cap）做预算控制，超限即失败且不自动重置；</li>
 *   <li>{@link #object} 以 JSON 对象模式向模型要结构化结果（对应 Python 版 object()）。</li>
 * </ul>
 *
 * <p>与 Python 版直接拼 HTTP 不同，这里通过 Spring AI 的 {@link ChatModel} 与模型通信；
 * 工具循环是「显式」的（模型返回工具调用、由调用方逐项执行并回传），与第 1 章
 * {@code ManualAgentLoop} 的模式一致，不依赖 ChatClient 的自动工具循环。
 */
public class LlmClient {

    /** 单次请求的 max_tokens 上限（对应 Python 版 payload 中的 3600）。 */
    private static final int MAX_TOKENS = 3600;

    private final ChatModel chatModel;
    private final Path directory;
    private final int cap;
    private final String baseUrl;
    private final String model;

    /**
     * @param chatModel Spring AI 聊天模型（未配置模型服务时为 null，此时构造即失败）
     * @param directory 工作目录（旅程或实验工作目录的根）
     * @param cap       HTTP 请求上限
     * @param baseUrl   模型服务地址（来自 spring.ai.openai.base-url）
     * @param model     模型名（来自 spring.ai.openai.chat.options.model）
     */
    public LlmClient(ChatModel chatModel, Path directory, int cap, String baseUrl, String model) {
        if (chatModel == null) {
            throw new IllegalStateException("未配置模型服务（BOOK_BASE_URL / BOOK_MODEL / BOOK_API_KEY），无法发起请求");
        }
        if (baseUrl == null || baseUrl.isBlank() || model == null || model.isBlank()) {
            throw new IllegalStateException("请在启动前配置有效的 BOOK_BASE_URL、BOOK_MODEL、BOOK_API_KEY");
        }
        this.chatModel = chatModel;
        this.directory = directory.toAbsolutePath().normalize();
        this.cap = cap;
        this.baseUrl = baseUrl;
        this.model = model;
        freezeService();
    }

    /** 冻结服务与模型配置：与 Python 版一致，已有冻结配置不一致时报错。 */
    private void freezeService() {
        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("base_url", baseUrl);
        frozen.put("model", model);
        Path configPath = directory.resolve("service.json");
        if (Files.isRegularFile(configPath)) {
            Map<String, Object> existing = JsonUtil.readMap(configPath);
            if (!JsonUtil.canonical(existing).equals(JsonUtil.canonical(frozen))) {
                throw new IllegalStateException("已有工作目录的服务和模型已冻结，请另建工作目录使用新配置");
            }
        }
        JsonUtil.writeJson(configPath, frozen);
    }

    /**
     * 调用模型（可携带工具定义），返回助手消息。
     *
     * @param messages  当前消息列表（含系统与历史）
     * @param callbacks 工具回调（用于生成随请求发送的工具定义；执行由调用方负责）
     */
    public AssistantMessage call(List<Message> messages, List<ToolCallback> callbacks) {
        int number = nextNumber();
        if (number > cap) {
            throw new IllegalStateException("本次工作目录已达 HTTP 请求上限，已有记录保留；不会自动重置预算");
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("number", number);
        record.put("started_at", JsonUtil.now());
        record.put("status", "started");
        record.put("request", buildRequest(messages, callbacks));
        Path target = directory.resolve("calls").resolve(String.format("%03d.json", number));
        JsonUtil.writeJson(target, record);
        try {
            // OpenAI 模型要求 OpenAiChatOptions（其实现了 ToolCallingChatOptions）；
            // parallelToolCalls(false) 对应 Python 版 payload 中的 parallel_tool_calls=False。
            OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder()
                    .maxTokens(MAX_TOKENS)
                    .parallelToolCalls(false);
            if (callbacks != null && !callbacks.isEmpty()) {
                builder.toolCallbacks(callbacks.toArray(new ToolCallback[0]));
            }
            ChatResponse response = chatModel.call(new Prompt(messages, builder.build()));
            AssistantMessage reply = (AssistantMessage) response.getResult().getOutput();
            Integer totalTokens = extractTotalTokens(response);
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("total_tokens", totalTokens);
            record.put("usage", usage);
            record.put("response", Map.of("total_tokens", totalTokens == null ? null : totalTokens));
            record.put("status", "returned");
            return reply;
        } catch (Exception error) {
            record.put("status", "failed");
            record.put("error_type", error.getClass().getSimpleName());
            throw new IllegalStateException("模型请求未完成：" + error.getClass().getSimpleName()
                    + "。日志已保留，可显式继续。", error);
        } finally {
            record.put("finished_at", JsonUtil.now());
            JsonUtil.writeJson(target, record);
        }
    }

    /**
     * 以 JSON 对象模式向模型要结构化结果（对应 Python 版 Client.object）。
     * 指令要求模型只返回 JSON 对象，随后清理围栏并解析。
     */
    public Map<String, Object> object(String instruction, Object material) {
        List<Message> messages = List.of(
                new SystemMessage(instruction + "\n只返回 JSON 对象。"),
                new UserMessage(JsonUtil.json(material)));
        AssistantMessage reply = call(messages, List.of());
        String text = reply.getText();
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("模型返回空消息");
        }
        Map<String, Object> value = JsonUtil.parseObject(text);
        if (value == null) {
            throw new IllegalStateException("候选必须是 JSON 对象");
        }
        return value;
    }

    /** 汇总当前工作目录的用量（对应 Python 版 usage()）。 */
    public Map<String, Object> usage() {
        return usageOf(directory);
    }

    /** 静态用量统计：读取指定目录的 calls 账本（供实验层在无客户端时统计预算）。 */
    public static Map<String, Object> usageOf(Path directory) {
        Path callsDir = directory.resolve("calls");
        int requests = 0;
        long reportedTokens = 0;
        int unknownUsage = 0;
        if (Files.isDirectory(callsDir)) {
            try (Stream<Path> files = Files.list(callsDir)) {
                List<Path> list = files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
                for (Path p : list) {
                    requests++;
                    Map<String, Object> record = JsonUtil.readMap(p);
                    Object usage = record.get("usage");
                    Integer total = null;
                    if (usage instanceof Map<?, ?> usageMap) {
                        Object raw = usageMap.get("total_tokens");
                        if (raw instanceof Number number) {
                            total = number.intValue();
                        }
                    }
                    if (total == null) {
                        unknownUsage++;
                    } else {
                        reportedTokens += total;
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("用量统计失败：" + e.getMessage(), e);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requests", requests);
        result.put("reported_tokens", reportedTokens);
        result.put("unknown_usage", unknownUsage);
        return result;
    }

    /** 下一个请求编号 = 已有记录数 + 1。 */
    private int nextNumber() {
        Map<String, Object> usage = usage();
        return ((Number) usage.get("requests")).intValue() + 1;
    }

    /** 构造账本里的 request 摘要（角色/内容/工具调用，对应 Python 版 payload.messages）。 */
    private Map<String, Object> buildRequest(List<Message> messages, List<ToolCallback> callbacks) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("messages", rawMessages(messages));
        request.put("max_tokens", MAX_TOKENS);
        if (callbacks != null && !callbacks.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (ToolCallback callback : callbacks) {
                names.add(callback.getToolDefinition().name());
            }
            request.put("tools", names);
        }
        return request;
    }

    /** 把 Spring AI 消息列表转换为原始 JSON 形态（供账本与实验记录使用）。 */
    public static List<Object> rawMessages(List<Message> messages) {
        List<Object> raw = new ArrayList<>();
        for (Message message : messages) {
            raw.add(rawMessageMap(message));
        }
        return raw;
    }

    /** 把单条 Spring AI 消息转换为原始 JSON 形态（与 Python 版消息字典同构）。 */
    public static Map<String, Object> rawMessageMap(Message message) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (message instanceof SystemMessage system) {
            map.put("role", "system");
            map.put("content", system.getText());
        } else if (message instanceof UserMessage user) {
            map.put("role", "user");
            map.put("content", user.getText());
        } else if (message instanceof AssistantMessage assistant) {
            map.put("role", "assistant");
            String content = assistant.getText();
            if (content != null) {
                map.put("content", content);
            }
            if (assistant.hasToolCalls()) {
                List<Object> calls = new ArrayList<>();
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    Map<String, Object> function = new LinkedHashMap<>();
                    function.put("name", call.name());
                    function.put("arguments", call.arguments());
                    Map<String, Object> callMap = new LinkedHashMap<>();
                    callMap.put("id", call.id());
                    callMap.put("type", call.type());
                    callMap.put("function", function);
                    calls.add(callMap);
                }
                map.put("tool_calls", calls);
            }
        } else if (message instanceof ToolResponseMessage toolResponse) {
            List<ToolResponseMessage.ToolResponse> responses = toolResponse.getResponses();
            if (!responses.isEmpty()) {
                ToolResponseMessage.ToolResponse response = responses.get(0);
                map.put("role", "tool");
                map.put("tool_call_id", response.id());
                map.put("content", response.responseData());
            }
        }
        return map;
    }

    /** 尽力从响应元数据中提取 total_tokens（服务未报告时为 null）。 */
    private Integer extractTotalTokens(ChatResponse response) {
        try {
            var usage = response.getMetadata().getUsage();
            if (usage == null) {
                return null;
            }
            return usage.getTotalTokens();
        } catch (Exception e) {
            return null;
        }
    }
}
