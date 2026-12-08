package com.howagentic.chapter04.knowledge;

/**
 * 检索模式枚举，对应 Python 版 retrieval.py 的 mode 参数。
 *
 * <p>lexical：词项检索（BM25）；dense：向量检索；hybrid：RRF 融合；
 * rerank：融合后再按综合分重排（Python 版用 CrossEncoder，Java 版为简化实现，见
 * {@link RetrievalRanker} 与 README）。
 */
public enum RetrievalMode {
    LEXICAL("lexical"),
    DENSE("dense"),
    HYBRID("hybrid"),
    RERANK("rerank");

    private final String value;

    RetrievalMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /** 由配置字符串解析；非法值抛错，与 Python 版 make_ranker 的校验一致。 */
    public static RetrievalMode parse(String mode) {
        for (RetrievalMode candidate : values()) {
            if (candidate.value.equalsIgnoreCase(mode)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("检索模式无效：" + mode + "，可选 lexical/dense/hybrid/rerank");
    }
}
