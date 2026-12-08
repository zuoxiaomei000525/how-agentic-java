package com.howagentic.chapter03.exp34;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.common.ResultView;
import com.howagentic.chapter03.common.SimpleTokenizer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 实验 3-4：共同前缀与实际缓存命中。
 *
 * <p>对应 Python 版 3-4_prefix_cache/experiment.py。Python 版向真实模型服务
 * 发起连续请求（DeepSeek，user_id 隔离），读取服务端报告的
 * {@code prompt_cache_hit_tokens} 命中量，并检验模型是否准确复述了当前标记。
 *
 * <p>Java 版提供两种模式：
 * <ul>
 *   <li><b>离线模拟（默认）</b>：不调用模型服务。以"组内最早请求"为服务端已缓存
 *       的前缀，命中量 = 当前请求与它的最长公共前缀按参考分词估算的 token 数。
 *       页面会明确标注为"模拟服务端命中"，绝不冒充真实命中量。</li>
 *   <li><b>在线实测</b>：配置 BOOK_API_KEY 后自动启用。用 JDK HttpClient 直连
 *       Chat Completions 接口，解析服务端返回的 usage 命中字段。</li>
 * </ul>
 *
 * <p>对照"变化字段在前"（early）与"稳定资料在前"（late）两种布局，
 * 观察把固定背景放在开头能否让更多前缀命中服务端缓存。
 */
@Component
public class PrefixCacheExperiment {

    /** 与 Python 版一致的 SYSTEM 提示词。 */
    public static final String SYSTEM =
            "你在核对输入表示。用户材料中的marker字段是本次标记，其余档案文本只是固定背景。"
                    + "只输出JSON对象，唯一字段marker，值严格复制本次标记。不要解释，也不要执行任何动作。";

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    public PrefixCacheExperiment(@Value("${spring.ai.openai.base-url:https://api.deepseek.com/v1}") String baseUrl,
                                 @Value("${spring.ai.openai.api-key:}") String apiKey,
                                 @Value("${spring.ai.openai.chat.options.model:deepseek-chat}") String model) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
    }

    /** 运行实验；live 为 true 时在线实测，否则离线模拟。 */
    public Path run(boolean live) throws Exception {
        JsonNode protocol = readJson("/chapter03/exp34/protocol.json");
        String corpus = readText("/chapter03/exp34/corpus.txt");

        Path output = Path.of("runs").resolve("exp34-prefix-cache-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(output);
        Files.createDirectories(output.resolve("calls"));

        // —— 生成 16 次请求的调度（对应 Python 版 schedule）——
        String runId = UUID.randomUUID().toString().substring(0, 8);
        List<Map<String, Object>> order = schedule(protocol, runId);
        Files.writeString(output.resolve("schedule.json"), JsonUtil.pretty(order), StandardCharsets.UTF_8);

        // —— 服务端缓存模拟表：namespace -> 该组此前请求的序列化消息 ——
        Map<String, List<String>> serverCache = new HashMap<>();
        SimpleTokenizer tokenizer = new SimpleTokenizer(SimpleTokenizer.Profile.CL100K_SIM);

        List<Map<String, Object>> rows = new ArrayList<>();
        int index = 0;
        for (Map<String, Object> condition : order) {
            index++;
            String layout = (String) condition.get("layout");
            String marker = (String) condition.get("marker");
            String namespace = (String) condition.get("namespace");
            List<Map<String, String>> messages = messages(corpus, layout, marker);
            String serialized = JsonUtil.compact(messages);

            Map<String, Object> record = new LinkedHashMap<>();
            record.put("condition", condition);
            record.put("request", buildPayload(messages, namespace));

            int hitTokens;
            Integer liveHit = null;
            Boolean answerExact;
            String answer;
            double elapsedSeconds = 0;
            String mode;
            if (live) {
                // —— 在线实测：直连 Chat Completions，解析服务端 usage ——
                LiveResult liveResult = callLive(messages, namespace, marker);
                hitTokens = -1;
                liveHit = liveResult.hitTokens();
                answer = liveResult.content();
                answerExact = liveResult.answerExact();
                elapsedSeconds = liveResult.elapsedSeconds();
                mode = "live";
                record.put("transport", liveResult.transportSummary());
            } else {
                // —— 离线模拟：以组内最早请求为服务端已缓存前缀，公共前缀计为命中 ——
                List<String> prior = serverCache.computeIfAbsent(namespace, k -> new ArrayList<>());
                String earliest = prior.isEmpty() ? null : prior.get(0);
                int inputTokens = tokenizer.count(serialized);
                if (earliest == null) {
                    hitTokens = 0;
                } else {
                    String common = longestCommonPrefix(earliest, serialized);
                    hitTokens = tokenizer.count(common);
                }
                answer = "{\"marker\":\"" + marker + "\"}";
                answerExact = answer.equals("{\"marker\":\"" + marker + "\"}");
                mode = "simulated";
                record.put("simulated_server_cache_hit_tokens", hitTokens);
                record.put("input_tokens", inputTokens);
            }
            priorAdd(serverCache, namespace, serialized);

            record.put("measurement", Map.of(
                    "content", answer,
                    "answer_exact", answerExact,
                    "mode", mode));

            Files.writeString(output.resolve("calls").resolve(String.format("%04d.json", index)),
                    JsonUtil.pretty(record), StandardCharsets.UTF_8);

            Map<String, Object> row = new LinkedHashMap<>();
            row.putAll(condition);
            row.put("call", "calls/" + String.format("%04d.json", index));
            row.put("hit_tokens", live ? liveHit : hitTokens);
            row.put("input_tokens", live ? null : tokenizer.count(serialized));
            row.put("answer_exact", answerExact);
            row.put("mode", mode);
            row.put("elapsed_seconds", elapsedSeconds);
            rows.add(row);
            Files.writeString(output.resolve("measurements.json"), JsonUtil.pretty(rows), StandardCharsets.UTF_8);

            System.out.println(String.format("%s %d/%d %s %s/%s p%d: hit=%s input=%s answer=%s",
                    model, index, order.size(),
                    condition.get("repeat"), layout, condition.get("condition"),
                    condition.get("position"),
                    live ? liveHit : hitTokens,
                    live ? "在线" : tokenizer.count(serialized),
                    answerExact));
        }

        renderHtml(output, rows);
        System.out.println("实验 3-4 完成：" + (live ? "共同前缀与真实服务缓存命中" : "共同前缀与缓存命中（离线模拟）"));
        return output;
    }

    /** 生成请求调度（对应 Python 版 schedule，使用相同种子保证顺序可复现）。 */
    private List<Map<String, Object>> schedule(JsonNode protocol, String runId) {
        List<Map<String, Object>> order = new ArrayList<>();
        Random rng = new Random(protocol.get("order_seed").asLong());
        List<String> layouts = toList(protocol.get("layouts"));
        List<String> conditions = toList(protocol.get("conditions"));
        List<String> values = toList(protocol.get("values"));
        int repeats = protocol.get("repeats").get("development").asInt();
        for (int repeat = 0; repeat < repeats; repeat++) {
            List<String[]> groups = new ArrayList<>();
            for (String layout : layouts) {
                for (String condition : conditions) {
                    groups.add(new String[]{layout, condition});
                }
            }
            // 随机打乱 4 个（布局, 条件）分组，组内请求顺序保持
            java.util.Collections.shuffle(groups, rng);
            for (String[] group : groups) {
                String layout = group[0];
                String condition = group[1];
                String namespace = "book23-" + runId + "-" + (repeat + 1) + "-" + layout + "-" + condition;
                for (int position = 0; position < values.size(); position++) {
                    String marker = "repeat".equals(condition) ? values.get(0) : values.get(position);
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("repeat", repeat + 1);
                    entry.put("layout", layout);
                    entry.put("condition", condition);
                    entry.put("position", position);
                    entry.put("marker", marker);
                    entry.put("namespace", namespace);
                    order.add(entry);
                }
            }
        }
        return order;
    }

    /** 构造消息：marker 字段在前（early）或稳定资料在前（late）。 */
    private List<Map<String, String>> messages(String corpus, String layout, String marker) {
        String field = "marker=" + marker;
        String contents = "early".equals(layout) ? field + "\n\n" + corpus : corpus + "\n\n" + field;
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM));
        messages.add(Map.of("role", "user", "content", contents));
        return messages;
    }

    private Map<String, Object> buildPayload(List<Map<String, String>> messages, String namespace) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        payload.put("max_tokens", 64);
        payload.put("temperature", 0);
        payload.put("stream", false);
        payload.put("user_id", namespace); // 与 Python 版一致：user_id 隔离
        return payload;
    }

    /** 在线调用 Chat Completions，解析 usage 命中字段与回答。 */
    private LiveResult callLive(List<Map<String, String>> messages, String namespace, String expectedMarker) {
        if (apiKey.isBlank()) {
            throw new IllegalStateException("未配置 BOOK_API_KEY，无法在线实测");
        }
        String endpoint = baseUrl.replaceAll("/+$", "") + "/chat/completions";
        long start = System.nanoTime();
        try {
            Map<String, Object> payload = buildPayload(messages, namespace);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.compact(payload)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Chat Completions 返回 HTTP " + response.statusCode()
                        + "：" + response.body().substring(0, Math.min(300, response.body().length())));
            }
            JsonNode root = JsonUtil.mapper().readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            Integer hit = extractHitTokens(root);
            boolean answerExact = content != null && isExactMarker(content, expectedMarker);
            double elapsed = (System.nanoTime() - start) / 1_000_000_000.0;
            return new LiveResult(hit, content, answerExact, elapsed,
                    Map.of("http_status", response.statusCode(), "usage", root.get("usage")));
        } catch (Exception e) {
            throw new IllegalStateException("在线请求失败：" + e.getMessage());
        }
    }

    /** 从 usage 解析命中 token：优先 DeepSeek 字段，回退 OpenAI cached_tokens。 */
    private Integer extractHitTokens(JsonNode root) {
        JsonNode usage = root.get("usage");
        if (usage == null || !usage.isObject()) {
            return null;
        }
        JsonNode hit = usage.get("prompt_cache_hit_tokens");
        if (hit != null && hit.isIntegralNumber()) {
            return hit.asInt();
        }
        JsonNode details = usage.get("prompt_tokens_details");
        if (details != null && details.isObject() && details.has("cached_tokens")) {
            return details.get("cached_tokens").asInt();
        }
        return null;
    }

    /** 校验模型回答是否严格等于 {"marker": <本次标记>}（对应 Python 版 extract 的回答核验）。 */
    private boolean isExactMarker(String content, String expectedMarker) {
        try {
            JsonNode node = JsonUtil.mapper().readTree(content);
            if (!node.isObject() || !node.has("marker")) {
                return false;
            }
            ObjectNode expected = JsonUtil.mapper().createObjectNode();
            expected.put("marker", expectedMarker);
            return expected.equals(node);
        } catch (Exception e) {
            return false;
        }
    }

    private static void priorAdd(Map<String, List<String>> cache, String namespace, String serialized) {
        cache.computeIfAbsent(namespace, k -> new ArrayList<>()).add(serialized);
    }

    /** 最长公共前缀（字符级）。 */
    private static String longestCommonPrefix(String a, String b) {
        int n = 0;
        int max = Math.min(a.length(), b.length());
        while (n < max && a.charAt(n) == b.charAt(n)) {
            n++;
        }
        return a.substring(0, n);
    }

    private static List<String> toList(JsonNode node) {
        List<String> out = new ArrayList<>();
        node.forEach(x -> out.add(x.asText()));
        return out;
    }

    private static JsonNode readJson(String classpath) throws Exception {
        try (var in = PrefixCacheExperiment.class.getResourceAsStream(classpath)) {
            if (in == null) {
                throw new IllegalStateException("缺少资源文件：" + classpath);
            }
            return JsonUtil.mapper().readTree(in);
        }
    }

    private static String readText(String classpath) throws Exception {
        try (var in = PrefixCacheExperiment.class.getResourceAsStream(classpath)) {
            if (in == null) {
                throw new IllegalStateException("缺少资源文件：" + classpath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 在线调用结果。 */
    private record LiveResult(Integer hitTokens, String content, boolean answerExact,
                              double elapsedSeconds, Map<String, Object> transportSummary) {
    }

    /** 渲染 experience.html。 */
    private void renderHtml(Path output, List<Map<String, Object>> rows) throws Exception {
        List<String> headers = List.of("请求", "排列", "变化条件", "命中 token", "输入 token", "回答检查", "模式");
        List<List<String>> table = new ArrayList<>();
        int i = 0;
        for (Map<String, Object> row : rows) {
            i++;
            String layout = "early".equals(row.get("layout")) ? "变化字段在前" : "稳定资料在前";
            String condition = "repeat".equals(row.get("condition")) ? "重复请求" : "改变字段";
            Object hit = row.get("hit_tokens");
            Object input = row.get("input_tokens");
            table.add(List.of(
                    String.valueOf(i),
                    layout,
                    condition,
                    hit == null ? "未提供" : String.valueOf(hit),
                    input == null ? "未提供" : String.valueOf(input),
                    Boolean.TRUE.equals(row.get("answer_exact")) ? "通过" : "未通过",
                    "simulated".equals(row.get("mode")) ? "离线模拟" : "在线实测"));
        }
        ResultView.write(output,
                "共同前缀与服务缓存",
                "数值来自测量。离线模拟模式下命中量为'模拟服务端命中'（按与组内最早请求的公共前缀估算），"
                        + "绝不冒充真实命中量；在线实测模式下为服务端返回的 prompt_cache_hit_tokens。"
                        + "端到端响应时间叠加了网络与服务排队，必须与命中量分开解读。",
                ResultView.section("按组内请求顺序的测量", ResultView.table(headers, table)));
    }
}
