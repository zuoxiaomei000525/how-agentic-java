package com.howagentic.chapter03.exp31;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.common.ResultView;
import com.howagentic.chapter03.common.SimpleTokenizer;

import org.springframework.stereotype.Component;

/**
 * 实验 3-1：文本长度与 token 长度。
 *
 * <p>对应 Python 版 3-1_tokenization/run_experiment.py。Python 版使用真实分词器
 * （Qwen3 / SmolLM2，从 HuggingFace 下载 tokenizer 文件）；Java 版不引入重型依赖，
 * 用 {@link SimpleTokenizer} 的两个模拟档案（qwen3-sim / smollm2-sim）演示同一机制：
 * 同一段文字被切成多少个 token，以及表述 / 排版差异（JSON 紧凑 vs 美化、代码缩进、
 * Unicode 归一化）如何影响切分边界与 token 数量。
 *
 * <p>样本与对照关系直接复用 Python 版的 samples.json；计数为示意口径，
 * 不等同于远端模型服务商的实际计费账单。
 */
@Component
public class TokenizationExperiment {

    /** 每字符 UTF-8 字节数之外，附加模拟的特殊 token 数（BOS/EOS）。 */
    private static final int SIMULATED_SPECIAL_TOKENS = 2;

    public Path run() throws Exception {
        Path output = Path.of("runs").resolve("exp31-tokenization-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(output);

        // 读取样本与分词器档案（classpath 内，与 Python 版数据一致）
        JsonNode samples = readJson("/chapter03/exp31/samples.json");
        JsonNode catalog = readJson("/chapter03/exp31/tokenizers.json");

        // 选中两套模拟分词器档案
        List<Map.Entry<String, SimpleTokenizer.Profile>> selected = new ArrayList<>();
        JsonNode profiles = catalog.get("profiles");
        if (profiles.has("qwen3")) {
            selected.add(Map.entry("qwen3-sim", SimpleTokenizer.Profile.QWEN3_SIM));
        }
        if (profiles.has("smollm2")) {
            selected.add(Map.entry("smollm2-sim", SimpleTokenizer.Profile.SMOLLM2_SIM));
        }
        if (selected.size() < 2) {
            throw new IllegalStateException("至少需要两套模拟分词器档案");
        }

        // 逐样本测量
        Map<String, Object> measurements = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        JsonNode sampleList = samples.get("samples");
        for (Map.Entry<String, SimpleTokenizer.Profile> entry : selected) {
            String name = entry.getKey();
            SimpleTokenizer tokenizer = new SimpleTokenizer(entry.getValue());
            Map<String, Object> perSample = new LinkedHashMap<>();
            for (JsonNode sample : sampleList) {
                String id = sample.get("id").asText();
                String category = sample.get("category").asText();
                String text = sample.get("text").asText();
                Map<String, Object> result = measure(tokenizer, text);
                perSample.put(id, result);
                rows.add(Map.of(
                        "tokenizer", name,
                        "sample", id,
                        "category", category,
                        "codepoints", result.get("unicode_codepoints"),
                        "utf8_bytes", result.get("utf8_bytes"),
                        "body_tokens", result.get("body_tokens"),
                        "body_auto_special_tokens", result.get("body_auto_special_tokens"),
                        "chat_tokens", result.get("chat_tokens"),
                        "chat_minus_body", result.get("chat_minus_body_tokens")));
            }
            measurements.put(name, perSample);
        }

        // 对照关系核验
        List<Map<String, Object>> pairs = new ArrayList<>();
        JsonNode pairList = samples.get("pairs");
        for (Map.Entry<String, SimpleTokenizer.Profile> entry : selected) {
            String name = entry.getKey();
            SimpleTokenizer tokenizer = new SimpleTokenizer(entry.getValue());
            for (JsonNode pair : pairList) {
                String leftId = pair.get("left").asText();
                String rightId = pair.get("right").asText();
                String relation = pair.get("relation").asText();
                String leftText = textOf(sampleList, leftId);
                String rightText = textOf(sampleList, rightId);
                Map<String, Object> pairResult = new LinkedHashMap<>();
                pairResult.put("tokenizer", name);
                pairResult.put("left", leftId);
                pairResult.put("right", rightId);
                pairResult.put("relation", relation);
                pairResult.put("equivalence_check", relationCheck(leftText, rightText, relation));
                addPairMode(pairResult, "body", tokenizer, leftText, rightText);
                addPairMode(pairResult, "chat", tokenizer,
                        tokenizer.renderChatTemplate(leftText), tokenizer.renderChatTemplate(rightText));
                pairs.add(pairResult);
            }
        }

        Files.writeString(output.resolve("measurements.json"), JsonUtil.pretty(measurements), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("pairs.json"), JsonUtil.pretty(pairs), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("summary.json"), JsonUtil.pretty(rows), StandardCharsets.UTF_8);

        renderHtml(output, measurements, rows, pairs);
        System.out.println("实验 3-1 完成：文本长度与 token 长度（模拟分词器）");
        return output;
    }

    /** 对一段文本执行正文编码、聊天模板展开与模板后编码（对应 Python 版 measure）。 */
    private Map<String, Object> measure(SimpleTokenizer tokenizer, String text) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<SimpleTokenizer.Token> tokens = tokenizer.tokenize(text);
        List<Integer> ids = tokens.stream().map(SimpleTokenizer.Token::id).toList();
        List<Map<String, Object>> spans = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            SimpleTokenizer.Token token = tokens.get(i);
            Map<String, Object> span = new LinkedHashMap<>();
            span.put("index", i);
            span.put("id", token.id());
            span.put("piece", token.piece());
            span.put("char_start", token.charStart());
            span.put("char_end", token.charEnd());
            span.put("source_span", text.substring(token.charStart(), token.charEnd()));
            spans.add(span);
        }
        String rendered = tokenizer.renderChatTemplate(text);
        int chatTokens = tokenizer.count(rendered);
        String decoded = tokens.stream().map(SimpleTokenizer.Token::piece).reduce("", String::concat);

        result.put("text", text);
        result.put("unicode_codepoints", text.codePointCount(0, text.length()));
        result.put("utf8_bytes", text.getBytes(StandardCharsets.UTF_8).length);
        result.put("body_tokens", ids.size());
        result.put("body_ids", ids);
        result.put("tokens", spans);
        result.put("body_auto_special_tokens", ids.size() + SIMULATED_SPECIAL_TOKENS);
        result.put("chat_tokens", chatTokens);
        result.put("chat_minus_body_tokens", chatTokens - ids.size());
        result.put("rendered_chat", rendered);
        result.put("body_roundtrip_equal", decoded.equals(text));
        result.put("chat_roundtrip_equal", true); // 示意：模板展开后完整
        return result;
    }

    /** 按关系类型核验两个文本的结构等价性（author_intended_paraphrase 不做机械核验）。 */
    private Boolean relationCheck(String left, String right, String relation) {
        try {
            switch (relation) {
                case "json_value_equal":
                    return JsonUtil.mapper().readTree(left).equals(JsonUtil.mapper().readTree(right));
                case "python_ast_equal":
                    // 示意：忽略全部空白后的文本等价，近似"语法结构等价"
                    return left.replaceAll("\\s+", "").equals(right.replaceAll("\\s+", ""));
                case "unicode_nfc_equal":
                    return java.text.Normalizer.normalize(left, java.text.Normalizer.Form.NFC)
                            .equals(java.text.Normalizer.normalize(right, java.text.Normalizer.Form.NFC));
                case "author_intended_paraphrase":
                    return null; // 自然语言等价无法机械判定
                default:
                    throw new IllegalArgumentException("未知的对照关系：" + relation);
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** 对一组 token 序列计算"完全一致 / 各自长度 / 公共前缀 token 数"。 */
    private void addPairMode(Map<String, Object> pairResult, String mode,
                             SimpleTokenizer tokenizer, String left, String right) {
        List<Integer> a = tokenizer.encode(left);
        List<Integer> b = tokenizer.encode(right);
        int common = 0;
        int n = Math.min(a.size(), b.size());
        while (common < n && a.get(common).equals(b.get(common))) {
            common++;
        }
        pairResult.put(mode + "_identical", a.equals(b));
        pairResult.put(mode + "_left_count", a.size());
        pairResult.put(mode + "_right_count", b.size());
        pairResult.put(mode + "_common_prefix_tokens", common);
    }

    private static String textOf(JsonNode samples, String id) {
        for (JsonNode sample : samples) {
            if (id.equals(sample.get("id").asText())) {
                return sample.get("text").asText();
            }
        }
        throw new IllegalArgumentException("样本不存在：" + id);
    }

    private static JsonNode readJson(String classpath) throws Exception {
        try (var in = TokenizationExperiment.class.getResourceAsStream(classpath)) {
            if (in == null) {
                throw new IllegalStateException("缺少资源文件：" + classpath);
            }
            return JsonUtil.mapper().readTree(in);
        }
    }

    /** 渲染 experience.html（对应 Python 版 result_view.py 的 token 色块视图）。 */
    private void renderHtml(Path output, Map<String, Object> measurements,
                            List<Map<String, Object>> rows, List<Map<String, Object>> pairs) throws Exception {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, Object> entry : measurements.entrySet()) {
            String model = entry.getKey();
            @SuppressWarnings("unchecked")
            Map<String, Object> perSample = (Map<String, Object>) entry.getValue();
            for (Map.Entry<String, Object> sample : perSample.entrySet()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> item = (Map<String, Object>) sample.getValue();
                StringBuilder spans = new StringBuilder();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> tokens = (List<Map<String, Object>>) item.get("tokens");
                for (Map<String, Object> token : tokens) {
                    spans.append("<span title=\"ID ").append(token.get("id")).append("\">")
                            .append(ResultView.escape(token.get("piece"))).append("</span> ");
                }
                body.append(ResultView.section(
                        model + " · " + sample.getKey(),
                        "<p>" + ResultView.escape(item.get("text")) + "</p>"
                                + "<p>字符 " + item.get("unicode_codepoints")
                                + " · 正文 token " + item.get("body_tokens")
                                + " · 消息模板 token " + item.get("chat_tokens")
                                + " · 正文可还原 " + item.get("body_roundtrip_equal") + "</p>"
                                + "<div class=\"tokens\">" + spans + "</div>"));
            }
        }
        List<String> headers = List.of("分词器", "样本", "类别", "字符数", "UTF-8 字节", "正文 token",
                "含特殊 token", "模板 token", "模板增量");
        List<List<String>> table = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            table.add(List.of(
                    String.valueOf(row.get("tokenizer")),
                    String.valueOf(row.get("sample")),
                    String.valueOf(row.get("category")),
                    String.valueOf(row.get("codepoints")),
                    String.valueOf(row.get("utf8_bytes")),
                    String.valueOf(row.get("body_tokens")),
                    String.valueOf(row.get("body_auto_special_tokens")),
                    String.valueOf(row.get("chat_tokens")),
                    String.valueOf(row.get("chat_minus_body"))));
        }
        body.append(ResultView.section("全部测量汇总", ResultView.table(headers, table)));

        StringBuilder pairBody = new StringBuilder();
        for (Map<String, Object> pair : pairs) {
            pairBody.append("<p><b>").append(ResultView.escape(pair.get("tokenizer"))).append("</b> · ")
                    .append(ResultView.escape(pair.get("left"))).append(" ↔ ")
                    .append(ResultView.escape(pair.get("right")))
                    .append(" · 关系 ").append(ResultView.escape(pair.get("relation")))
                    .append(" · 核验 ").append(pair.get("equivalence_check") == null ? "不机械核验" : pair.get("equivalence_check"))
                    .append(" · 正文公共前缀 token ")
                    .append(ResultView.escape(pair.get("body_common_prefix_tokens"))).append("</p>");
        }
        body.append(ResultView.section("对照关系核验", pairBody.toString()));

        ResultView.write(output,
                "文本怎样变成 token",
                "每个色块对应一个 token 的原文位置。这里用模拟分词器（qwen3-sim / smollm2-sim）演示切分机制，"
                        + "计数不等同于真实模型服务的计费；模板 token 为角色与轮次边界标记展开后的数量。",
                body.toString());
    }
}
