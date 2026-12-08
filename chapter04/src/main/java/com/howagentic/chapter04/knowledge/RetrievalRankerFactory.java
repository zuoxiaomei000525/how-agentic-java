package com.howagentic.chapter04.knowledge;

import com.howagentic.chapter04.config.Chapter04Properties;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 检索排序器工厂：按配置创建指定模式的 {@link RetrievalRanker}。
 *
 * <p>对应 Python 版 retrieval.make_ranker：dense/hybrid/rerank 需要嵌入能力。
 * 是否真正使用模型 embedding 接口由 BOOK_EMBEDDING_MODEL 是否配置决定；
 * 未配置时 {@link RetrievalRanker} 内部自动退化为内存近似向量，无需任何外部服务。
 */
@Component
public class RetrievalRankerFactory {

    private final ObjectProvider<EmbeddingModel> embeddingModelProvider;
    private final Chapter04Properties properties;
    private final KnowledgeService knowledge;

    public RetrievalRankerFactory(ObjectProvider<EmbeddingModel> embeddingModelProvider,
                                  Chapter04Properties properties, KnowledgeService knowledge) {
        this.embeddingModelProvider = embeddingModelProvider;
        this.properties = properties;
        this.knowledge = knowledge;
    }

    /** 配置中的默认检索模式（howagentic.chapter04.retrieval-mode）。 */
    public String defaultMode() {
        return properties.getRetrievalMode();
    }

    /** 按模式字符串创建排序器。 */
    public RetrievalRanker create(String mode) {
        RetrievalMode parsed = RetrievalMode.parse(mode);
        boolean useModel = properties.getEmbeddingModel() != null
                && !properties.getEmbeddingModel().isBlank();
        EmbeddingModel model = useModel ? embeddingModelProvider.getIfAvailable() : null;
        return new RetrievalRanker(parsed, properties.getRerankWindow(), model, useModel, knowledge);
    }
}
