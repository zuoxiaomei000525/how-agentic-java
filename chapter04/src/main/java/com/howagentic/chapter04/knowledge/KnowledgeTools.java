package com.howagentic.chapter04.knowledge;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 本地知识检索工具，对应 Python 版 knowledge.register_knowledge 登记的两个工具：
 * search_knowledge（召回候选）与 read_source（按出处区间回读原文）。
 *
 * <p>工具协议与 Python 版一致：候选命中自带文件名、版本与字符位置，回读校验版本，
 * 保证模型只能依据实际取得的原文作答（为下一实验的"依据溯源"打基础）。
 *
 * <p>本类不是 Spring 单例：排序器按实验要求创建（lexical/dense/hybrid/rerank），
 * 因此由实验每轮 new 一个实例；@Tool 注解在普通对象上同样生效。
 */
public class KnowledgeTools {

    private final KnowledgeService knowledge;
    private final RetrievalRanker ranker;

    public KnowledgeTools(KnowledgeService knowledge, RetrievalRanker ranker) {
        this.knowledge = knowledge;
        this.ranker = ranker;
    }

    @Tool(description = "检索本地资料，返回候选片段、文件名、版本和字符位置。")
    public Map<String, Object> searchKnowledge(
            @ToolParam(description = "1 到 200 个字符的查询文本") String query) {
        if (query == null || query.isBlank() || query.length() > 200) {
            return Map.of("ok", false, "error", "query 必须为 1 到 200 个字符的查询文本");
        }
        List<KnowledgeService.Hit> hits = knowledge.search(query, 3, ranker);
        List<Map<String, Object>> serialized = hits.stream().map(hit -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", hit.name());
            item.put("version", hit.version());
            item.put("start", hit.start());
            item.put("end", hit.end());
            item.put("text", hit.text());
            item.put("score", hit.score());
            return item;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("query", query);
        result.put("hits", serialized);
        return result;
    }

    @Tool(description = "按文件名、版本和字符位置回读原文。短文可省略位置；长文应围绕命中 start/end 扩展上下文，每次最多 2000 字符。partial 表示尚未读完整篇；版本变化须重新检索。")
    public Map<String, Object> readSource(
            @ToolParam(description = "文件名，例如 hangzhou.md") String name,
            @ToolParam(description = "资料版本（检索结果中的 version 字段）") String version,
            @ToolParam(description = "起始字符位置，省略表示 0", required = false) Integer start,
            @ToolParam(description = "结束字符位置，省略表示 start+2000（不超过全文）", required = false) Integer end) {
        return knowledge.readSource(name, version, start, end);
    }
}
