package com.howagentic.chapter05.experiment;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;
import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.feya.ModelProvider;
import com.howagentic.chapter05.model.ProviderResult;

/**
 * 实验 5-4 摘要与原文回查的运行入口，对应 Python 版 5-4 qa.py / summary.py 的离线部分。
 *
 * <p>{@link #demo} 不调用模型：用内置样例会话展示「摘要请求构造 → 规划器请求构造
 * → 回读选择」的完整链路（plan 用固定示例，标注来源需人工核验）。
 * {@link #executeSummaries} / {@link #executeQa} 为真实模型调用路径。
 */
public final class ReadbackRunner {

    private ReadbackRunner() {
    }

    /** 读取实验数据（src/main/resources/data/readback_demo.json，5-4 离线演示专用会话 conv-01）。 */
    public static Map<String, Object> loadData() {
        try (InputStream in = ReadbackRunner.class.getResourceAsStream("/data/readback_demo.json")) {
            if (in == null) {
                throw new IllegalStateException("找不到内置样例数据 /data/readback_demo.json");
            }
            return JsonUtil.MAPPER.readValue(in, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("样例数据解析失败：" + e.getMessage(), e);
        }
    }

    /**
     * 离线演示：构造摘要请求与规划器请求，再用固定 plan 跑一遍回读选择，
     * 展示「命中行 + 同会话相邻行 + 预算控制」的算法（plan 与摘要仅作演示用）。
     */
    public static Map<String, Object> demo() {
        Map<String, Object> data = loadData();
        @SuppressWarnings("unchecked")
        Map<String, Object> histories = (Map<String, Object>) data.get("histories");
        String conversation = "conv-01";
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> history = (List<Map<String, Object>>) histories.get(conversation);
        if (history == null) {
            throw new IllegalStateException("样例数据缺少会话 " + conversation);
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> questions = (List<Map<String, Object>>) data.get("questions");
        Map<String, Object> q = questions.stream()
                .filter(x -> conversation.equals(x.get("conversation")))
                .findFirst().orElseThrow(() -> new IllegalStateException("样例数据缺少问题"));

        // 摘要请求与规划器请求（不调用模型）
        Map<String, Object> summaryRequest = SummaryGenerator.requestFor(history, "configure-model");
        String question = String.valueOf(q.get("question"));
        Map<String, Object> demoSummary = Map.of("facts", List.of(
                Map.of("text", "用户计划花约 2000 美元购买笔记本电脑，主要用于编程和旅行。",
                        "evidence", List.of("D1:3")),
                Map.of("text", "用户只使用过 Java 一种编程语言。",
                        "evidence", List.of("D1:11"))));
        Map<String, Object> planRequest = SummaryProtocol.planRequest(question, demoSummary, "configure-model");

        // 回读选择：命中行及其相邻行进入候选，按预算挑选
        Map<String, Object> demoPlan = new LinkedHashMap<>();
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("answer", "用户只使用过 Java。");
        draft.put("evidence", List.of("D1:11"));
        demoPlan.put("draft", draft);
        demoPlan.put("queries", List.of("programming language", "laptop budget"));
        Map<String, Object> readback = SummaryProtocol.readback(history, question, demoSummary, demoPlan,
                "configure-model");

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("conversation", conversation);
        report.put("question", question);
        report.put("summary_request_messages", summaryRequest.get("messages"));
        report.put("plan_request_messages", planRequest.get("messages"));
        report.put("readback_selected_ids", readback.get("selected_ids"));
        report.put("readback_trace", readback.get("trace"));
        return report;
    }

    /** 用模型为每个会话生成并校验摘要。 */
    public static Map<String, Object> executeSummaries(ModelProvider provider) {
        Map<String, Object> data = loadData();
        @SuppressWarnings("unchecked")
        Map<String, Object> histories = (Map<String, Object>) data.get("histories");
        Map<String, Object> summaries = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : histories.entrySet()) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> history = (List<Map<String, Object>>) entry.getValue();
            try {
                Map<String, Object> request = SummaryGenerator.requestFor(history, "configure-model");
                ProviderResult result = provider.call("summary-" + entry.getKey(), "summary",
                        (List<Map<String, Object>>) request.get("messages"), null, 4096);
                if (!"stop".equals(result.finishReason()) || result.content() == null) {
                    summaries.put(entry.getKey(), Map.of("status", "incomplete_response"));
                } else {
                    Map<String, Object> validated = SummaryGenerator.validate(result.content(), history);
                    if ("ready_for_source_review".equals(validated.get("status"))) {
                        summaries.put(entry.getKey(), validated.get("summary"));
                    } else {
                        summaries.put(entry.getKey(), validated);
                    }
                }
            } catch (Exception e) {
                summaries.put(entry.getKey(), Map.of("status", "api_error", "message", e.getMessage()));
            }
        }
        return summaries;
    }

    /**
     * 用模型跑完整 QA 阶段：规划器 → 自检（self_check）与回读（readback）成对回答。
     * 仅当摘要可用时执行（摘要生成调用单独计入）。
     */
    public static List<Map<String, Object>> executeQa(ModelProvider provider, Map<String, Object> summaries) {
        Map<String, Object> data = loadData();
        @SuppressWarnings("unchecked")
        Map<String, Object> histories = (Map<String, Object>) data.get("histories");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> questions = (List<Map<String, Object>>) data.get("questions");
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> q : questions) {
            String conversation = String.valueOf(q.get("conversation"));
            Object summary = summaries.get(conversation);
            if (!(summary instanceof Map) || ((Map<?, ?>) summary).containsKey("status")) {
                results.add(Map.of("question_id", q.get("id"), "status", "blocked_by_summary"));
                continue;
            }
            String question = String.valueOf(q.get("question"));
            @SuppressWarnings("unchecked")
            Map<String, Object> summaryMap = (Map<String, Object>) summary;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> history = (List<Map<String, Object>>) histories.get(conversation);
            try {
                // 规划器
                Map<String, Object> planRequest = SummaryProtocol.planRequest(question, summaryMap, "configure-model");
                ProviderResult planResult = provider.call("planner-" + q.get("id"), "planner",
                        (List<Map<String, Object>>) planRequest.get("messages"), null, 4096);
                Map<String, Object> plan;
                if (!"stop".equals(planResult.finishReason()) || planResult.content() == null) {
                    results.add(Map.of("question_id", q.get("id"), "status", "planner_incomplete"));
                    continue;
                }
                Set<String> available = new java.util.HashSet<>();
                for (Map<String, Object> row : history) {
                    available.add(String.valueOf(row.get("id")));
                }
                try {
                    plan = SummaryProtocol.parsePlan(planResult.content(), available);
                } catch (IllegalArgumentException e) {
                    results.add(Map.of("question_id", q.get("id"), "status", "invalid_plan",
                            "validation_error", e.getMessage()));
                    continue;
                }
                // 回读选择
                Map<String, Object> readback = SummaryProtocol.readback(history, question, summaryMap, plan,
                        "configure-model");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> records = (List<Map<String, Object>>) readback.get("records");
                // 自检与回读成对请求
                Map<String, Object> paired = SummaryProtocol.pairedRequests(question, summaryMap, plan, records,
                        "configure-model");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("question_id", q.get("id"));
                row.put("plan", plan);
                row.put("readback_selected_ids", readback.get("selected_ids"));
                row.put("readback_trace", readback.get("trace"));
                for (String stage : List.of("self_check", "readback")) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> request = (Map<String, Object>) paired.get(stage);
                    ProviderResult result = provider.call(stage + "-" + q.get("id"), "answer:" + stage,
                            (List<Map<String, Object>>) request.get("messages"), null, 4096);
                    Map<String, Object> stageRow = new LinkedHashMap<>();
                    stageRow.put("status", "stop".equals(result.finishReason()) ? "completed" : "incomplete_response");
                    stageRow.put("usage", result.usage());
                    if (result.content() != null) {
                        stageRow.put("score", HistoryReading.scoreAnswer(result.content(),
                                (List<String>) row.getOrDefault("readback_selected_ids", List.of()),
                                String.valueOf(q.get("answer"))));
                    }
                    row.put(stage, stageRow);
                }
                results.add(row);
            } catch (Exception e) {
                results.add(Map.of("question_id", q.get("id"), "status", "api_error", "message", e.getMessage()));
            }
        }
        return results;
    }
}
