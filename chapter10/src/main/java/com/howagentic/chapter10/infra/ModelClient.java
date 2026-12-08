package com.howagentic.chapter10.infra;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 模型客户端封装（对应 Python 版 {@code agent.py} 中的 Model 类）。
 *
 * <p>底层使用 Spring AI 的 {@link ChatModel}（spring-ai-starter-model-openai），
 * 服务地址 / 模型 / 密钥来自 {@code spring.ai.openai.*} 配置（环境变量缺省）。
 * 关键差异：Java 版通过独立执行器给每次调用施加超时（Python 版在
 * {@code urllib.request.urlopen} 上设置 timeout），超时后按「用量未知」处理，
 * 与 Python 版 {@code request_timeout(budget)} 的准入语义保持一致。
 */
@Component
public class ModelClient {

    /** 模型调用结果。 */
    public record Completion(Message message, long tokens, boolean usageKnown) {
    }

    private final ChatModel chatModel;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final ExecutorService callExecutor = Executors.newSingleThreadExecutor(
            r -> {
                Thread t = new Thread(r, "model-call");
                t.setDaemon(true);
                return t;
            });

    @org.springframework.beans.factory.annotation.Autowired
    public ModelClient(ChatModel chatModel,
                       @Value("${spring.ai.openai.base-url:}") String baseUrl,
                       @Value("${spring.ai.openai.chat.options.model:}") String model,
                       @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.chatModel = chatModel;
        this.baseUrl = baseUrl;
        this.model = model;
        this.apiKey = apiKey;
    }

    /**
     * 运行时构建（供工作台界面动态连接模型，对应 Python server.py 的 /api/model）。
     * 通过 OpenAI Java SDK 的 ClientOptions 直接指定 base-url / api-key，
     * 再交给 Spring AI 的 OpenAiChatModel，与 Spring 自动装配的 Bean 行为一致。
     */
    public ModelClient(String baseUrl, String model, String apiKey) {
        this(buildChatModel(baseUrl, apiKey, model), baseUrl, model, apiKey);
    }

    /** 用显式配置构建 ChatModel（base-url 含 /v1 前缀时按原样使用）。 */
    public static org.springframework.ai.chat.model.ChatModel buildChatModel(String baseUrl, String apiKey, String model) {
        com.openai.core.http.HttpClient httpClient =
                org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient.builder().build();
        com.openai.credential.Credential credential = com.openai.credential.BearerTokenCredential.create(apiKey);
        com.openai.core.ClientOptions options = new com.openai.core.ClientOptions.Builder()
                .baseUrl(baseUrl)
                .httpClient(httpClient)
                .credential(credential)
                .build();
        com.openai.client.OpenAIClient client = new com.openai.client.OpenAIClientImpl(options);
        // 除了显式 client，OpenAiChatModel 内部还会为异步客户端走 OpenAiSetup，
        // 因此 options 上同样需要 baseUrl 与 apiKey。
        org.springframework.ai.openai.OpenAiChatOptions chatOptions =
                org.springframework.ai.openai.OpenAiChatOptions.builder()
                        .model(model)
                        .baseUrl(baseUrl)
                        .apiKey(apiKey)
                        .build();
        return org.springframework.ai.openai.OpenAiChatModel.builder()
                .openAiClient(client)
                .options(chatOptions)
                .build();
    }

    /** 服务身份（任务绑定原服务地址与模型，恢复时校验一致）。 */
    public Map<String, Object> identity() {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("base", baseUrl);
        identity.put("model", model);
        return identity;
    }

    public String modelName() {
        return model;
    }

    /** 发送一次对话请求并返回模型消息 + token 用量。 */
    public Completion complete(List<Message> messages, List<ToolCallback> tools, double timeoutSeconds) {
        // 必须使用 OpenAiChatOptions（OpenAiChatModel 会强转 prompt 的 options 类型）。
        org.springframework.ai.openai.OpenAiChatOptions options =
                org.springframework.ai.openai.OpenAiChatOptions.builder()
                        .model(model)
                        .toolCallbacks(tools)
                        .build();
        Prompt prompt = new Prompt(messages, options);
        Future<ChatResponse> future = callExecutor.submit(() -> chatModel.call(prompt));
        ChatResponse response;
        try {
            response = future.get(Math.max(1, (long) Math.ceil(timeoutSeconds)), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new ModelException("模型响应超时；用量未知。连接设置和失败记录已保留");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new ModelException("模型请求被中断；用量未知");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new ModelException("模型请求未取得完整响应；用量未知。请检查网络与服务配置后继续（"
                    + sanitize(cause.getMessage()) + "）");
        }
        var metadata = response.getMetadata();
        Integer totalTokens = metadata == null || metadata.getUsage() == null
                ? null : metadata.getUsage().getTotalTokens();
        boolean known = totalTokens != null;
        return new Completion(response.getResult().getOutput(), known ? totalTokens : 0, known);
    }

    /** 模型请求异常（对应 Python 版 RuntimeError 家族；用量一律未知）。 */
    public static class ModelException extends RuntimeException {
        public ModelException(String message) {
            super(message);
        }
    }

    /** 服务端错误信息可能回显凭据，清理后再进入日志/界面。 */
    private static String sanitize(String message) {
        if (message == null) {
            return "无详细信息";
        }
        return message.replaceAll("(?i)(sk-|key[=: ])[A-Za-z0-9_\\-]{8,}", "$1***");
    }
}
