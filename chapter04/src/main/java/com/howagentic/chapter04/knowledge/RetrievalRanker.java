package com.howagentic.chapter04.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * 检索排序器，对应 Python 版 retrieval.py 的 make_ranker 与 fusion.py 的 fuse。
 *
 * <p>四种模式共享同一份片段数据结构与工具协议（search 的 ranker 参数可随时切换）：
 * <ul>
 *   <li>lexical：BM25 词项检索（{@link KnowledgeService#rankLexical}）；</li>
 *   <li>dense：向量检索。优先使用 Spring AI 的 {@link EmbeddingModel} 调用模型 embedding
 *       接口（需配置 BOOK_EMBEDDING_MODEL）；未配置或调用失败时退化为
 *       「字符二元组稀疏向量 + 余弦相似度」的内存近似实现（README 有差异说明）；</li>
 *   <li>hybrid：对词项与向量两份候选做 RRF 融合（port of fusion.py）；</li>
 *   <li>rerank：先融合得到候选池，再按「词项分 + 向量相似度」的综合分重排。
 *       简化实现——Python 版使用独立的 CrossEncoder 交叉编码器逐对打分（retrieval.py
 *       中的 mmarco-mMiniLMv2-L12-H384-v1），Java 版不引入外部模型依赖，仅作近似。</li>
 * </ul>
 */
public class RetrievalRanker {

    /** BGE 系模型的查询前缀；模型 embedding 场景不强制使用（服务商各异），内存近似场景不用。 */
    public static final String QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章：";

    private final RetrievalMode mode;
    private final int window;
    private final EmbeddingModel embeddingModel;
    private final boolean modelEmbeddingRequested;
    private final KnowledgeService knowledge;

    /** 片段正文 -> 向量 的简单缓存（内存近似与模型两种实现共用）。 */
    private final Map<String, float[]> vectorCache = new HashMap<>();

    public RetrievalRanker(RetrievalMode mode, int window, EmbeddingModel embeddingModel,
                           boolean modelEmbeddingRequested, KnowledgeService knowledge) {
        this.mode = mode;
        this.window = window;
        this.embeddingModel = embeddingModel;
        this.modelEmbeddingRequested = modelEmbeddingRequested;
        this.knowledge = knowledge;
    }

    /** 对候选片段排序，返回全部排序结果（由调用方截取前 N 条）。 */
    public List<KnowledgeService.Hit> rank(List<KnowledgeService.Chunk> candidates, String query) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        return switch (mode) {
            case LEXICAL -> knowledge.rankLexical(candidates, query);
            case DENSE -> dense(candidates, query);
            case HYBRID -> fuse(knowledge.rankLexical(candidates, query).stream().limit(window).toList(),
                    dense(candidates, query).stream().limit(window).toList(), 60, 2 * window);
            case RERANK -> rerank(candidates, query);
        };
    }

    /** dense 检索：模型 embedding 优先，失败或未配置时退回内存近似向量。 */
    private List<KnowledgeService.Hit> dense(List<KnowledgeService.Chunk> candidates, String query) {
        float[] queryVector = null;
        if (modelEmbeddingRequested && embeddingModel != null) {
            try {
                queryVector = embedWithModel(query);
            } catch (Exception e) {
                System.out.println("[dense] 模型 embedding 调用失败，退化为内存近似向量：" + e.getMessage());
                queryVector = null;
            }
        }
        List<KnowledgeService.Hit> hits = new ArrayList<>();
        float[] fallbackQuery = null;
        for (KnowledgeService.Chunk candidate : candidates) {
            float[] candidateVector = vectorOf(candidate.text());
            if (queryVector == null && fallbackQuery == null) {
                fallbackQuery = vectorOf(query);
            }
            float[] q = queryVector != null ? queryVector : fallbackQuery;
            double similarity = cosine(q, candidateVector);
            hits.add(new KnowledgeService.Hit(candidate.name(), candidate.version(), candidate.start(),
                    candidate.end(), candidate.text(), similarity));
        }
        hits.sort(Comparator.comparingDouble(KnowledgeService.Hit::score).reversed());
        return hits;
    }

    /** rerank（简化）：RRF 融合候选池后按综合分重排。 */
    private List<KnowledgeService.Hit> rerank(List<KnowledgeService.Chunk> candidates, String query) {
        List<KnowledgeService.Hit> lexical = knowledge.rankLexical(candidates, query).stream().limit(window).toList();
        List<KnowledgeService.Hit> dense = dense(candidates, query).stream().limit(window).toList();
        List<KnowledgeService.Hit> pool = fuse(lexical, dense, 60, 2 * window);
        if (pool.isEmpty()) {
            return pool;
        }
        double maxLexical = pool.stream().mapToDouble(h -> lexicalScore(h, query)).max().orElse(1.0);
        double maxDense = pool.stream().mapToDouble(h -> denseScore(h, query)).max().orElse(1.0);
        List<KnowledgeService.Hit> reranked = new ArrayList<>();
        for (KnowledgeService.Hit hit : pool) {
            double lexNorm = maxLexical > 0 ? lexicalScore(hit, query) / maxLexical : 0;
            double denseNorm = maxDense > 0 ? denseScore(hit, query) / maxDense : 0;
            double combined = 0.5 * lexNorm + 0.5 * denseNorm;
            reranked.add(new KnowledgeService.Hit(hit.name(), hit.version(), hit.start(), hit.end(),
                    hit.text(), combined));
        }
        reranked.sort(Comparator.comparingDouble(KnowledgeService.Hit::score).reversed());
        return reranked;
    }

    /** 计算某命中片段的 BM25 词项分（用于 rerank 综合分）。 */
    private double lexicalScore(KnowledgeService.Hit hit, String query) {
        List<KnowledgeService.Hit> all = knowledge.rankLexical(List.of(toChunk(hit)), query);
        return all.isEmpty() ? 0 : all.get(0).score();
    }

    private KnowledgeService.Chunk toChunk(KnowledgeService.Hit hit) {
        return new KnowledgeService.Chunk(hit.name(), hit.version(), hit.start(), hit.end(), hit.text());
    }

    /** 计算某命中片段的向量相似度（用于 rerank 综合分）。 */
    private double denseScore(KnowledgeService.Hit hit, String query) {
        float[] q = modelEmbeddingRequested && embeddingModel != null ? tryModelEmbedding(query) : null;
        float[] candidate = vectorOf(hit.text());
        float[] queryVector = q != null ? q : vectorOf(query);
        return cosine(queryVector, candidate);
    }

    private float[] tryModelEmbedding(String text) {
        try {
            return embedWithModel(text);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * RRF（倒数排名融合）合并多份候选，按来源身份（文件名+版本+区间）去重。
     * 对应 Python 版 fusion.py 的 fuse：score = Σ 1/(k + rank)。
     */
    public static List<KnowledgeService.Hit> fuse(List<KnowledgeService.Hit> first, List<KnowledgeService.Hit> second,
                                                  int k, int limit) {
        Map<String, Double> scores = new HashMap<>();
        Map<String, KnowledgeService.Hit> items = new HashMap<>();
        for (List<KnowledgeService.Hit> ranking : List.of(first, second)) {
            Set<String> seen = new HashSet<>();
            int rank = 1;
            for (KnowledgeService.Hit item : ranking) {
                String key = item.name() + "|" + item.version() + "|" + item.start() + "|" + item.end();
                if (!seen.add(key)) {
                    continue;
                }
                items.putIfAbsent(key, item);
                scores.merge(key, 1.0 / (k + rank), Double::sum);
                rank++;
            }
        }
        List<Map.Entry<String, Double>> ordered = new ArrayList<>(scores.entrySet());
        ordered.sort(Map.Entry.<String, Double>comparingByValue().reversed());
        List<KnowledgeService.Hit> result = new ArrayList<>();
        for (Map.Entry<String, Double> entry : ordered) {
            if (result.size() >= limit) {
                break;
            }
            KnowledgeService.Hit item = items.get(entry.getKey());
            result.add(new KnowledgeService.Hit(item.name(), item.version(), item.start(), item.end(),
                    item.text(), entry.getValue()));
        }
        return result;
    }

    /** 调用模型 embedding 接口（一次一个文本）。 */
    private float[] embedWithModel(String text) {
        EmbeddingResponse response = embeddingModel.embedForResponse(List.of(text));
        return response.getResults().get(0).getOutput();
    }

    /** 取片段向量：优先模型 embedding，失败或未配置时用内存近似向量；带正文缓存。 */
    private float[] vectorOf(String text) {
        float[] cached = vectorCache.get(text);
        if (cached != null) {
            return cached;
        }
        float[] vector = modelEmbeddingRequested && embeddingModel != null
                ? tryModelEmbedding(text)
                : memoryVector(text);
        if (vector == null) {
            vector = memoryVector(text);
        }
        vectorCache.put(text, vector);
        return vector;
    }

    /**
     * 内存近似向量：把词项化结果（中文相邻双字 + 英文单词）作为稀疏向量维度，
     * 权重为词频，用余弦相似度近似语义相关。仅为教学简化，README 有差异说明。
     */
    private float[] memoryVector(String text) {
        Map<String, Integer> frequencies = new HashMap<>();
        for (String term : KnowledgeService.terms(text)) {
            frequencies.merge(term, 1, Integer::sum);
        }
        // 以稳定哈希把词项映射到 512 维桶，做累加得到稠密向量（同词同维，异词大概率异维）。
        float[] vector = new float[512];
        for (Map.Entry<String, Integer> entry : frequencies.entrySet()) {
            int bucket = hash(entry.getKey());
            vector[bucket] += entry.getValue();
        }
        return vector;
    }

    /** 稳定的 0..511 哈希（FNV-1a 变体）。 */
    private int hash(String term) {
        int h = 0x811c9dc5;
        for (int i = 0; i < term.length(); i++) {
            h ^= term.charAt(i);
            h *= 0x01000193;
        }
        return (h & 0x7fffffff) % 512;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
