package com.howagentic.chapter04.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.config.Chapter04Properties;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.stereotype.Component;

/**
 * 本地知识库（内存实现）：文档读取、文本切分、BM25 词项检索与按位置回读原文。
 *
 * <p>对应 Python 版 knowledge.py 的 documents / chunks / rank_lexical / search /
 * read_source / refresh_evidence。按转换规则第 4 条，存储采用内存实现：
 * 启动时把资料目录的 Markdown 一次性读入内存（文件名 + 正文 + SHA-256 版本号），
 * 运行中不依赖任何外部数据库或向量库；修改资料文件需重启生效（Python 版每次调用都会重读磁盘）。
 */
@Component
public class KnowledgeService {

    /** 单篇文档：文件名 + 正文 + SHA-256 版本号。 */
    public record Document(String name, String text, String version) {
    }

    /** 切分后的片段：所属文档、版本、字符区间与正文。 */
    public record Chunk(String name, String version, int start, int end, String text) {
    }

    /** 检索命中：片段信息 + 排序分数（不同模式分数含义不同，见 RetrievalRanker）。 */
    public record Hit(String name, String version, int start, int end, String text, double score) {
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Path knowledgeDir;
    private final int size;
    private final int overlap;

    /** 内存文档表（按文件名索引），启动时加载。 */
    private Map<String, Document> documents = new LinkedHashMap<>();
    private List<Chunk> chunks = List.of();

    public KnowledgeService(Chapter04Properties properties) {
        this.knowledgeDir = Path.of(properties.getKnowledgeDir()).toAbsolutePath().normalize();
        this.size = properties.getChunkSize();
        this.overlap = properties.getChunkOverlap();
        if (overlap < 0 || overlap >= size) {
            throw new IllegalArgumentException("重叠量须小于片段长度");
        }
        reload();
    }

    /**
     * 加载资料目录（仅 *.md），计算版本号并切分片段。
     * 目录不存在或为空时保持空库，工具调用会返回明确的错误，不影响启动。
     */
    public synchronized void reload() {
        Map<String, Document> loaded = new LinkedHashMap<>();
        if (Files.isDirectory(knowledgeDir)) {
            try (var stream = Files.list(knowledgeDir)) {
                List<Path> files = stream
                        .filter(path -> path.getFileName().toString().endsWith(".md"))
                        .sorted()
                        .toList();
                for (Path path : files) {
                    String name = path.getFileName().toString();
                    String text = Files.readString(path, StandardCharsets.UTF_8);
                    loaded.put(name, new Document(name, text, sha256(text)));
                }
            } catch (IOException e) {
                throw new IllegalStateException("资料目录读取失败：" + e.getMessage(), e);
            }
        }
        this.documents = loaded;
        this.chunks = split(loaded.values().stream().toList());
    }

    /** 当前内存中的文档表（只读视图）。 */
    public synchronized Map<String, Document> documents() {
        return Map.copyOf(documents);
    }

    /** 当前内存中的片段列表。 */
    public synchronized List<Chunk> chunks() {
        return chunks;
    }

    /**
     * 词项化：中文采用相邻双字，英文按词切分；查询和材料使用相同规则。
     * 与 Python 版 knowledge.terms 完全一致。
     */
    public static List<String> terms(String text) {
        List<String> result = new ArrayList<>();
        Matcher latin = Pattern.compile("[a-z0-9]+").matcher(text.toLowerCase());
        while (latin.find()) {
            result.add(latin.group());
        }
        Matcher han = Pattern.compile("[\\u4e00-\\u9fff]+").matcher(text);
        while (han.find()) {
            String part = han.group();
            for (int i = 0; i < part.length() - 1; i++) {
                result.add(part.substring(i, i + 2));
            }
            if (part.length() == 1) {
                result.add(part);
            }
        }
        return result;
    }

    /** 滑动窗口切分（size 窗口、overlap 重叠），边界处理与 Python 版一致。 */
    public List<Chunk> split(List<Document> docs) {
        List<Chunk> result = new ArrayList<>();
        for (Document doc : docs) {
            String text = doc.text();
            for (int start = 0; start < text.length(); start += size - overlap) {
                int end = Math.min(start + size, text.length());
                result.add(new Chunk(doc.name(), doc.version(), start, end, text.substring(start, end)));
                if (end == text.length()) {
                    break;
                }
            }
        }
        return result;
    }

    /**
     * 词项检索（BM25）：无共同词项的片段不进入候选，按分数降序。
     * 对应 Python 版 knowledge.rank_lexical。
     */
    public List<Hit> rankLexical(List<Chunk> candidates, String query) {
        List<List<String>> corpus = candidates.stream().map(c -> terms(c.text())).toList();
        Set<String> queryTerms = new HashSet<>(terms(query));
        if (queryTerms.isEmpty() || corpus.stream().noneMatch(words -> !words.isEmpty())) {
            return List.of();
        }
        double[] scores = new Bm25Okapi(corpus).scores(new ArrayList<>(queryTerms));
        List<Hit> scored = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            List<String> words = corpus.get(i);
            if (queryTerms.stream().anyMatch(words::contains)) {
                Chunk c = candidates.get(i);
                scored.add(new Hit(c.name(), c.version(), c.start(), c.end(), c.text(), scores[i]));
            }
        }
        scored.sort(Comparator.comparingDouble(Hit::score).reversed());
        return scored;
    }

    /**
     * 检索入口：校验查询与数量后切分当前资料、按排序器排序、截取前 limit 条。
     * 默认只用词项检索；加入其他排序器不改变工具协议（对应 Python 版 knowledge.search）。
     *
     * @param limit  候选数量 1 到 10
     * @param ranker 排序器；null 表示仅词项检索
     */
    public synchronized List<Hit> search(String query, int limit, RetrievalRanker ranker) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("查询不能为空");
        }
        if (limit < 1 || limit > 10) {
            throw new IllegalArgumentException("候选数量为 1 到 10");
        }
        List<Chunk> candidates = chunks;
        List<Hit> ranking = (ranker == null ? rankLexical(candidates, query) : ranker.rank(candidates, query));
        return ranking.size() > limit ? ranking.subList(0, limit) : ranking;
    }

    /**
     * 按文件名、版本和字符位置回读原文。每次最多 2000 字符；end 不包含在范围内。
     * 对应 Python 版 knowledge.read_source，返回结构保持一致（含错误分支）。
     */
    public synchronized Map<String, Object> readSource(String name, String version, Integer start, Integer end) {
        Document doc = documents.get(name);
        if (doc == null) {
            return Map.of("ok", false, "error", "source_not_found");
        }
        if (!doc.version().equals(version)) {
            return Map.of("ok", false, "error", "source_changed", "hint", "资料已更新，请重新检索。");
        }
        int length = doc.text().length();
        int from = start == null ? 0 : start;
        int to = end == null ? Math.min(from + 2000, length) : end;
        if (from < 0 || to <= from || to > length || to - from > 2000) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("ok", false);
            error.put("error", "invalid_range");
            error.put("length", length);
            error.put("hint", "按检索命中的字符位置回读，每次最多 2000 字符；end 不包含在范围内。");
            return error;
        }
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("ok", true);
        ok.put("name", name);
        ok.put("version", version);
        ok.put("text", doc.text().substring(from, to));
        ok.put("start", from);
        ok.put("end", to);
        ok.put("length", length);
        ok.put("partial", from > 0 || to < length);
        return ok;
    }

    /**
     * 在提交新输入前移除已失效的工具证据（完整历史保持原样）。
     * 对应 Python 版 knowledge.refresh_evidence：检查 search_knowledge / read_source
     * 结果中引用的文件名与版本，若与当前内存资料不符，则把该工具结果替换为 source_changed 错误。
     * 由于 Java 版资料在启动时加载一次，运行中资料不变，该逻辑主要为防御性实现。
     *
     * @return 过滤后的新消息列表（工具结果可能被替换）
     */
    public List<Message> refreshEvidence(List<Message> messages) {
        Map<String, String> calls = new HashMap<>();
        for (Message message : messages) {
            if (message instanceof AssistantMessage assistant) {
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    calls.put(call.id(), call.name());
                }
            }
        }
        List<Message> view = new ArrayList<>(messages.size());
        for (Message message : messages) {
            if (!(message instanceof ToolResponseMessage toolMessage)) {
                view.add(message);
                continue;
            }
            List<ToolResponseMessage.ToolResponse> kept = new ArrayList<>();
            boolean changed = false;
            for (ToolResponseMessage.ToolResponse response : toolMessage.getResponses()) {
                String tool = calls.get(response.id());
                if (tool == null || !(tool.equals("search_knowledge") || tool.equals("read_source"))) {
                    kept.add(response);
                    continue;
                }
                String staleJson = staleSources(response.responseData());
                if (staleJson == null) {
                    kept.add(response);
                } else {
                    kept.add(new ToolResponseMessage.ToolResponse(response.id(), response.name(), staleJson));
                    changed = true;
                }
            }
            if (changed) {
                view.add(ToolResponseMessage.builder().responses(kept).build());
            } else {
                view.add(message);
            }
        }
        return view;
    }

    /**
     * 若工具结果引用了已失效的文档版本，返回替换用的错误 JSON；否则返回 null。
     */
    private String staleSources(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            List<JsonNode> items = new ArrayList<>();
            if (root.has("hits") && root.get("hits").isArray()) {
                root.get("hits").forEach(items::add);
            } else if (root.isObject() && root.has("name")) {
                items.add(root);
            }
            Set<String> stale = new HashSet<>();
            for (JsonNode item : items) {
                if (item.isObject() && item.hasNonNull("name") && item.hasNonNull("version")) {
                    Document latest = documents.get(item.get("name").asText());
                    if (latest == null || !latest.version().equals(item.get("version").asText())) {
                        stale.add(item.get("name").asText());
                    }
                }
            }
            if (stale.isEmpty()) {
                return null;
            }
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("ok", false);
            error.put("error", "source_changed");
            error.put("sources", new ArrayList<>(stale));
            error.put("hint", "这些资料已更新或删除，请重新检索并回读；旧结果不再作为当前依据。");
            return objectMapper.writeValueAsString(error);
        } catch (Exception e) {
            return null;
        }
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }
}
