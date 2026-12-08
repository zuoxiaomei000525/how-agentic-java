package com.howagentic.chapter04.knowledge;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * BM25Okapi 的纯 Java 实现，对应 Python 版 rank_bm25 的 BM25Okapi。
 *
 * <p>采用默认参数 k1=1.5、b=0.75、epsilon=0.25（idf 下限为 epsilon × 平均 idf）。
 * 打分只用于对候选片段排序，分数本身不是相关概率——与 Python 版注释保持一致。
 * 中文词项由 {@link KnowledgeService#terms} 生成（相邻双字 + 英文单词），查询与材料使用同一规则。
 */
public final class Bm25Okapi {

    private final List<List<String>> corpus;
    private final double k1;
    private final double b;
    private final int corpusSize;
    private final double avgdl;
    private final List<Integer> docLengths;
    private final List<Map<String, Integer>> termFrequencies;
    private final Map<String, Double> idf;

    public Bm25Okapi(List<List<String>> corpus) {
        this(corpus, 1.5, 0.75, 0.25);
    }

    public Bm25Okapi(List<List<String>> corpus, double k1, double b, double epsilon) {
        this.corpus = corpus;
        this.k1 = k1;
        this.b = b;
        this.corpusSize = corpus.size();
        long total = 0;
        this.docLengths = new java.util.ArrayList<>(corpusSize);
        this.termFrequencies = new java.util.ArrayList<>(corpusSize);
        Map<String, Integer> df = new HashMap<>();
        for (List<String> document : corpus) {
            docLengths.add(document.size());
            total += document.size();
            Map<String, Integer> frequencies = new HashMap<>();
            for (String word : document) {
                frequencies.merge(word, 1, Integer::sum);
            }
            // 文档频率：统计包含该词项的文档数（每个文档只计一次）。
            frequencies.keySet().forEach(word -> df.merge(word, 1, Integer::sum));
            termFrequencies.add(frequencies);
        }
        this.avgdl = corpusSize == 0 ? 0 : (double) total / corpusSize;

        Map<String, Double> raw = new HashMap<>();
        for (Map.Entry<String, Integer> entry : df.entrySet()) {
            double freq = entry.getValue();
            double x = (corpusSize - freq + 0.5) / (freq + 0.5);
            raw.put(entry.getKey(), Math.log(1 + x));
        }
        if (epsilon > 0 && !raw.isEmpty()) {
            double sum = raw.values().stream().mapToDouble(Double::doubleValue).sum();
            double floor = epsilon * sum / raw.size();
            this.idf = new HashMap<>();
            for (Map.Entry<String, Double> entry : raw.entrySet()) {
                idf.put(entry.getKey(), Math.max(entry.getValue(), floor));
            }
        } else {
            this.idf = raw;
        }
    }

    /**
     * 为每条候选计算总分；不含查询词项的片段得 0 分。
     *
     * @param query 查询词项列表（可含重复）
     * @return 与 corpus 等长的分数数组
     */
    public double[] scores(List<String> query) {
        double[] scores = new double[corpusSize];
        for (int i = 0; i < corpusSize; i++) {
            scores[i] = score(query, i, docLengths.get(i));
        }
        return scores;
    }

    /** 单条文档的 BM25 分数（与 rank_bm25 的 _score 一致）。 */
    private double score(List<String> query, int docIndex, int docLen) {
        double score = 0;
        Map<String, Integer> frequencies = termFrequencies.get(docIndex);
        for (String q : query) {
            Integer freq = frequencies.get(q);
            if (freq == null) {
                continue;
            }
            Double idfValue = idf.get(q);
            if (idfValue == null) {
                continue;
            }
            double denom = freq + k1 * (1 - b + b * docLen / avgdl);
            score += idfValue * freq * (k1 + 1) / denom;
        }
        return score;
    }
}
