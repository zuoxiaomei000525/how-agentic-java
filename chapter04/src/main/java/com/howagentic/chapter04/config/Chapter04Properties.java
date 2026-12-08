package com.howagentic.chapter04.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 第 4 章实验配置（前缀 howagentic.chapter04，缺省值见 application.yml）。
 *
 * <p>对应 Python 版 config.toml 的常用字段：检索切分参数、范围标识与运行预算。
 * 缺省路径以「在 chapter04 目录下运行 mvn spring-boot:run」为基准，与第 1 章一致。
 */
@ConfigurationProperties(prefix = "howagentic.chapter04")
public class Chapter04Properties {

    /** 本地资料目录（杭州、苏州维基导游快照）。 */
    private String knowledgeDir = "./src/main/resources/knowledge";

    /** 旅行资料目录（A.md / B.md）。 */
    private String documentsDir = "./src/main/resources/documents";

    /** 实验输出目录。 */
    private String outputDir = "./runs";

    /** 检索模式：lexical / dense / hybrid / rerank。 */
    private String retrievalMode = "lexical";

    /** 模型 embedding 服务名；留空表示使用内存近似向量。 */
    private String embeddingModel = "";

    /** 记忆作用范围：用户标识。 */
    private String userId = "reader";

    /** 记忆作用范围：行程标识。 */
    private String trip = "hangzhou";

    /** 单轮行动循环的模型调用上限（config.toml 的 max_calls）。 */
    private int maxCalls = 10;

    /** 工具调用总数上限。 */
    private int maxTools = 16;

    /** 文本切分窗口字符数（实验 4-1 默认 420）。 */
    private int chunkSize = 420;

    /** 切分重叠字符数（实验 4-1 默认 100）。 */
    private int chunkOverlap = 100;

    /** 融合/重排的候选窗口（retrieval.py 的 window）。 */
    private int rerankWindow = 10;

    public String getKnowledgeDir() {
        return knowledgeDir;
    }

    public void setKnowledgeDir(String knowledgeDir) {
        this.knowledgeDir = knowledgeDir;
    }

    public String getDocumentsDir() {
        return documentsDir;
    }

    public void setDocumentsDir(String documentsDir) {
        this.documentsDir = documentsDir;
    }

    public String getOutputDir() {
        return outputDir;
    }

    public void setOutputDir(String outputDir) {
        this.outputDir = outputDir;
    }

    public String getRetrievalMode() {
        return retrievalMode;
    }

    public void setRetrievalMode(String retrievalMode) {
        this.retrievalMode = retrievalMode;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getTrip() {
        return trip;
    }

    public void setTrip(String trip) {
        this.trip = trip;
    }

    public int getMaxCalls() {
        return maxCalls;
    }

    public void setMaxCalls(int maxCalls) {
        this.maxCalls = maxCalls;
    }

    public int getMaxTools() {
        return maxTools;
    }

    public void setMaxTools(int maxTools) {
        this.maxTools = maxTools;
    }

    public int getChunkSize() {
        return chunkSize;
    }

    public void setChunkSize(int chunkSize) {
        this.chunkSize = chunkSize;
    }

    public int getChunkOverlap() {
        return chunkOverlap;
    }

    public void setChunkOverlap(int chunkOverlap) {
        this.chunkOverlap = chunkOverlap;
    }

    public int getRerankWindow() {
        return rerankWindow;
    }

    public void setRerankWindow(int rerankWindow) {
        this.rerankWindow = rerankWindow;
    }
}
