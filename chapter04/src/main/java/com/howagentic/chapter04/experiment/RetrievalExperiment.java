package com.howagentic.chapter04.experiment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.config.Chapter04Properties;
import com.howagentic.chapter04.knowledge.KnowledgeService;
import com.howagentic.chapter04.knowledge.RetrievalRanker;
import com.howagentic.chapter04.knowledge.RetrievalRankerFactory;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 实验 4-1：不同说法能否找到同一份资料（检索对比）。
 *
 * <p>对应 Python 版 4-1_semantic_retrieval/run_experiment.py：同一组问题、同一批资料，
 * 对比 lexical（BM25）/ dense（向量）/ hybrid（RRF 融合）/ rerank（重排）四种模式
 * 各自召回的前三名片段，并围绕命中位置回读原文，生成 experience.html。
 * 运行方式：--mode=retrieval（--modes 逗号分隔、--case、--query 可自定义）。
 */
@Component
public class RetrievalExperiment {

    private static final Map<String, String> MODE_LABELS = Map.of(
            "lexical", "关键词 · BM25",
            "dense", "语义 · Embedding",
            "hybrid", "融合 · RRF",
            "rerank", "重排 · Reranker");

    private final Chapter04Properties properties;
    private final KnowledgeService knowledge;
    private final RetrievalRankerFactory factory;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public RetrievalExperiment(Chapter04Properties properties, KnowledgeService knowledge,
                               RetrievalRankerFactory factory) {
        this.properties = properties;
        this.knowledge = knowledge;
        this.factory = factory;
    }

    /**
     * 运行检索对比。
     *
     * @param modes       要对比的模式（保留顺序、去重）
     * @param caseId      案例 id（tea/history/station/all）
     * @param customQuery 自定义问题；非空时忽略案例
     * @param output      输出目录
     */
    public void run(List<String> modes, String caseId, String customQuery, Path output) throws Exception {
        Files.createDirectories(output);
        // 保存本次输入的资料副本与来源清单，使原文变化以后仍能核对本次结果。
        Path knowledgeCopy = output.resolve("knowledge");
        Files.createDirectories(knowledgeCopy);
        for (KnowledgeService.Document doc : knowledge.documents().values()) {
            Files.writeString(knowledgeCopy.resolve(doc.name()), doc.text(), StandardCharsets.UTF_8);
        }
        Path sources = Path.of(properties.getKnowledgeDir()).resolve("sources.json");
        if (Files.isRegularFile(sources)) {
            Files.copy(sources, output.resolve("sources.json"));
        }

        List<Map<String, Object>> cases = loadCases();
        List<Map<String, Object>> records = new ArrayList<>();
        if (customQuery != null && !customQuery.isBlank()) {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("title", "自己的问题");
            record.put("query", customQuery);
            record.put("observe", "核对返回原文能否支持你的问题，留意对象和条件。");
            record.put("rankings", new LinkedHashMap<String, Object>());
            records.add(record);
        } else {
            for (Map<String, Object> caseItem : cases) {
                if (!"all".equals(caseId) && !caseId.equals(caseItem.get("id"))) {
                    continue;
                }
                for (JsonNode query : (JsonNode) caseItem.get("queries")) {
                    Map<String, Object> record = new LinkedHashMap<>();
                    record.put("title", caseItem.get("title"));
                    record.put("query", query.asText());
                    record.put("observe", caseItem.get("observe"));
                    record.put("rankings", new LinkedHashMap<String, Object>());
                    records.add(record);
                }
            }
        }
        if (records.isEmpty()) {
            throw new IllegalArgumentException("未知案例 ID：" + caseId);
        }

        int size = properties.getChunkSize();
        int overlap = properties.getChunkOverlap();
        int limit = 3;
        for (String mode : modes) {
            System.out.println("计算 " + MODE_LABELS.getOrDefault(mode, mode) + "……");
            RetrievalRanker ranker = factory.create(mode);
            for (Map<String, Object> record : records) {
                String query = (String) record.get("query");
                List<KnowledgeService.Hit> hits = knowledge.search(query, limit, ranker);
                List<Map<String, Object>> serialized = new ArrayList<>();
                for (KnowledgeService.Hit hit : hits) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", hit.name());
                    item.put("version", hit.version());
                    item.put("start", hit.start());
                    item.put("end", hit.end());
                    item.put("text", hit.text());
                    item.put("score", hit.score());
                    // 围绕命中位置回读附近原文（前后各 250 字符，总长不超过 2000）。
                    KnowledgeService.Document doc = knowledge.documents().get(hit.name());
                    if (doc != null) {
                        int from = Math.max(0, hit.start() - 250);
                        int to = Math.min(doc.text().length(), Math.min(hit.end() + 250, from + 2000));
                        Map<String, Object> source = new LinkedHashMap<>();
                        source.put("ok", true);
                        source.put("name", doc.name());
                        source.put("version", doc.version());
                        source.put("start", from);
                        source.put("end", to);
                        source.put("text", doc.text().substring(from, to));
                        item.put("source", source);
                    }
                    serialized.add(item);
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> rankings = (Map<String, Object>) record.get("rankings");
                rankings.put(mode, serialized);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("size", size);
        result.put("overlap", overlap);
        result.put("models", Map.of("embedding", modelNote(), "reranker", "简化实现（无 CrossEncoder）"));
        result.put("modes", modes);
        result.put("records", records);
        Files.writeString(output.resolve("result.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result), StandardCharsets.UTF_8);

        render(output, records, modes, knowledge.documents().size(), size, overlap);
        printSummary(records, modes);
        System.out.println("打开： " + output.resolve("experience.html"));
    }

    /** 模型说明：使用了真实 embedding 接口还是内存近似向量。 */
    private String modelNote() {
        boolean useModel = properties.getEmbeddingModel() != null && !properties.getEmbeddingModel().isBlank();
        return useModel ? "模型 embedding 接口（" + properties.getEmbeddingModel() + "）"
                : "内存字符二元组近似向量（未配置 BOOK_EMBEDDING_MODEL）";
    }

    private List<Map<String, Object>> loadCases() throws Exception {
        ClassPathResource resource = new ClassPathResource("queries.json");
        JsonNode root;
        try (var in = resource.getInputStream()) {
            root = objectMapper.readTree(in);
        }
        List<Map<String, Object>> cases = new ArrayList<>();
        for (JsonNode node : root) {
            Map<String, Object> caseItem = new LinkedHashMap<>();
            caseItem.put("id", node.path("id").asText());
            caseItem.put("title", node.path("title").asText());
            caseItem.put("queries", node.get("queries"));
            caseItem.put("observe", node.path("observe").asText());
            cases.add(caseItem);
        }
        return cases;
    }

    /** 终端摘要：每个查询每种模式的前三名。 */
    private void printSummary(List<Map<String, Object>> records, List<String> modes) {
        for (Map<String, Object> record : records) {
            System.out.println("\n======== " + record.get("title") + "：" + record.get("query"));
            for (String mode : modes) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rankings = (Map<String, Object>) record.get("rankings");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> hits = (List<Map<String, Object>>) rankings.get(mode);
                System.out.println("  [" + MODE_LABELS.getOrDefault(mode, mode) + "]");
                if (hits == null || hits.isEmpty()) {
                    System.out.println("    没有匹配片段");
                    continue;
                }
                for (int i = 0; i < hits.size(); i++) {
                    Map<String, Object> hit = hits.get(i);
                    System.out.printf("    #%d · %s · 分数 %.4f · 字符 [%s, %s)%n",
                            i + 1, hit.get("name"), hit.get("score"), hit.get("start"), hit.get("end"));
                    String text = (String) hit.get("text");
                    System.out.println("      " + (text.length() > 60 ? text.substring(0, 60) + "…" : text));
                }
            }
        }
    }

    /** 渲染 experience.html（简化版，样式与 Python 版一致）。 */
    private void render(Path output, List<Map<String, Object>> records, List<String> modes,
                        int corpusCount, int size, int overlap) throws Exception {
        StringBuilder sections = new StringBuilder();
        for (Map<String, Object> record : records) {
            StringBuilder columns = new StringBuilder();
            for (String mode : modes) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rankings = (Map<String, Object>) record.get("rankings");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> hits = (List<Map<String, Object>>) rankings.get(mode);
                StringBuilder cards = new StringBuilder();
                if (hits == null || hits.isEmpty()) {
                    cards.append("<p>没有匹配片段</p>");
                } else {
                    int number = 1;
                    for (Map<String, Object> hit : hits) {
                        String text = (String) hit.get("text");
                        String preview = text.length() > 180 ? text.substring(0, 180) + "…" : text;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> source = (Map<String, Object>) hit.get("source");
                        String context = "";
                        if (source != null) {
                            String sourceText = (String) source.get("text");
                            int left = ((Number) hit.get("start")).intValue() - ((Number) source.get("start")).intValue();
                            int right = ((Number) hit.get("end")).intValue() - ((Number) source.get("start")).intValue();
                            left = Math.max(0, Math.min(left, sourceText.length()));
                            right = Math.max(left, Math.min(right, sourceText.length()));
                            context = HtmlUtil.escape(sourceText.substring(0, left))
                                    + "<mark>" + HtmlUtil.escape(sourceText.substring(left, right)) + "</mark>"
                                    + HtmlUtil.escape(sourceText.substring(right));
                        }
                        cards.append("<article><small>#").append(number)
                                .append(" · ").append(HtmlUtil.escape(hit.get("name"))).append(" · 片段预览</small>")
                                .append("<p>").append(HtmlUtil.escape(preview)).append("</p>")
                                .append("<details><summary>完整片段与附近原文</summary>")
                                .append("<small>字符 [").append(hit.get("start")).append(", ").append(hit.get("end"))
                                .append(")</small><pre>").append(context).append("</pre></details></article>");
                        number++;
                    }
                }
                columns.append("<div class=\"column\"><h3>").append(HtmlUtil.escape(MODE_LABELS.getOrDefault(mode, mode)))
                        .append("</h3>").append(cards).append("</div>");
            }
            sections.append("<section><small>").append(HtmlUtil.escape(record.get("title"))).append("</small>")
                    .append("<h2>").append(HtmlUtil.escape(record.get("query"))).append("</h2>")
                    .append("<p class=\"hint\">").append(HtmlUtil.escape(record.get("observe"))).append("</p>")
                    .append("<div class=\"columns\">").append(columns).append("</div></section>");
        }
        String html = """
                <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'">
                <title>不同说法能否找到同一份资料</title><style>
                *{box-sizing:border-box}body{margin:0;background:#f4f5ef;color:#203d35;font:16px/1.8 system-ui,'Microsoft YaHei',sans-serif}
                main{max-width:1280px;margin:auto;padding:40px 24px}h1{font-size:32px}h2{font-size:22px}h3{font-size:17px;margin:0 0 14px}
                section{margin:36px 0}.hint,small{color:#60796b}.columns{display:grid;grid-template-columns:repeat(auto-fit,minmax(270px,1fr));gap:18px}
                article{padding:18px;margin:12px 0;background:white;border:1px solid #dce4dc;border-radius:12px;overflow-wrap:anywhere}
                article p{font-size:15px;white-space:pre-wrap}pre{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.8 system-ui}
                summary,a{color:#315f50}summary{cursor:pointer}mark{background:#fff0bd;color:inherit}footer{font-size:14px;border-top:1px solid #dce4dc;padding-top:18px}
                @media(max-width:600px){main{padding:22px 16px}.columns{grid-template-columns:1fr}h1{font-size:27px}}
                </style><main><small>实验 4-1 · 真实检索结果</small><h1>换个说法，还能找到吗？</h1>
                <p>""" + corpusCount + " 篇资料 · 每段 " + size + " 字符，重叠 " + overlap
                + " 字符。</p><p>先对照原文是否有用，再看排名变化。两种说法成组排列；每个片段都可展开回读。</p>"
                + sections
                + "<footer><a href=\"result.json\">查看数值与完整数据</a> · <a href=\"sources.json\">资料来源</a>"
                + "<p>默认指南来自维基导游杭州、苏州条目贡献者，原文及整理内容按 CC BY-SA 4.0 提供。固定快照不代表当前运营信息。</p>"
                + "</footer></main></html>";
        Files.writeString(output.resolve("experience.html"), html, StandardCharsets.UTF_8);
    }
}
