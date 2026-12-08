package com.howagentic.chapter05.experiment;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;
import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.feya.ModelProvider;
import com.howagentic.chapter05.model.ProviderResult;

/**
 * 实验 5-3 关联读取的运行入口，对应 Python 版 5-3 run.py / experiment.py 的离线部分。
 *
 * <p>{@link #demo} 不调用模型：展示关联构建任务规划、内容检索与「oracle 图」
 * 干预下的差异（oracle 边由标注构造，用于诊断；自动图需先跑链接阶段）。
 * {@link #executeLinks} / {@link #executeAnswers} 为真实模型调用路径。
 */
public final class RelationRunner {

    private RelationRunner() {
    }

    /** 读取实验数据（src/main/resources/data/relation_dev.json）。 */
    public static Map<String, Object> loadData() {
        try (InputStream in = RelationRunner.class.getResourceAsStream("/data/relation_dev.json")) {
            if (in == null) {
                throw new IllegalStateException("找不到内置样例数据 /data/relation_dev.json");
            }
            return JsonUtil.MAPPER.readValue(in, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("样例数据解析失败：" + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> historyOf(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("history");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> questionsOf(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("questions");
    }

    /** 从标注构造 oracle 边（仅诊断用）。 */
    public static List<RelationRetrieval.EdgePair> oracleEdges(Map<String, Object> data) {
        Set<RelationRetrieval.EdgePair> edges = new java.util.TreeSet<>();
        for (Map<String, Object> q : questionsOf(data)) {
            List<String> evidence = new ArrayList<>((List<String>) q.get("evidence"));
            evidence.sort(String::compareTo);
            for (int i = 0; i < evidence.size(); i++) {
                for (int j = i + 1; j < evidence.size(); j++) {
                    edges.add(RelationRetrieval.EdgePair.of(evidence.get(i), evidence.get(j)));
                }
            }
        }
        return new ArrayList<>(edges);
    }

    /** 离线演示：关联任务规划 + content / oracle 两种条件的选择差异。 */
    public static Map<String, Object> demo() {
        Map<String, Object> data = loadData();
        List<Map<String, Object>> history = historyOf(data);
        List<Map<String, Object>> questions = questionsOf(data);
        List<Map<String, Object>> batches = RelationLinking.batches(history, "configure-model", 8, 6, 8192);
        List<RelationRetrieval.EdgePair> oracle = oracleEdges(data);
        Map<String, Object> interventions = RelationRetrieval.interventions(history, oracle, questions, 20261009);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("history_turns", history.size());
        report.put("questions", questions.size());
        report.put("link_batches", batches.size());
        report.put("oracle_edges", oracle.size());
        report.put("interventions", interventions.get("info"));

        List<Map<String, Object>> perQuestion = new ArrayList<>();
        for (Map<String, Object> q : questions) {
            String question = String.valueOf(q.get("question"));
            Map<String, Object> content = RelationRetrieval.select(history, question, List.of(),
                    "configure-model", 1024, 2, 2);
            Map<String, Object> automatic = RelationRetrieval.select(history, question, oracle,
                    "configure-model", 1024, 2, 2);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("question_id", q.get("id"));
            row.put("content_selected_ids", content.get("selected_ids"));
            row.put("oracle_selected_ids", automatic.get("selected_ids"));
            row.put("content_input_estimate", content.get("input_estimate"));
            row.put("oracle_input_estimate", automatic.get("input_estimate"));
            perQuestion.add(row);
        }
        report.put("per_question", perQuestion);
        return report;
    }

    /** 用模型执行链接阶段：为每条记录生成自动关联边。 */
    public static List<Map<String, Object>> executeLinks(ModelProvider provider) {
        Map<String, Object> data = loadData();
        List<Map<String, Object>> history = historyOf(data);
        List<Map<String, Object>> batches = RelationLinking.batches(history, "configure-model", 8, 6, 8192);
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> batch : batches) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", batch.get("id"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) batch.get("tasks");
            row.put("sources", tasks.stream().map(t -> t.get("source")).toList());
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> request = (Map<String, Object>) batch.get("request");
                ProviderResult result = provider.call("links-" + batch.get("id"), "link",
                        (List<Map<String, Object>>) request.get("messages"), null, 8192);
                if (!"stop".equals(result.finishReason()) || result.content() == null || result.content().isBlank()) {
                    row.put("status", "incomplete_response");
                } else {
                    List<Map<String, Object>> decisions = RelationLinking.parseLinks(result.content(), tasksFrom(tasks));
                    row.put("status", "completed");
                    row.put("decisions", decisions);
                    row.put("edges", decisions.stream()
                            .map(d -> List.of(d.get("source"), d.get("target"))).toList());
                }
                row.put("usage", result.usage());
            } catch (Exception e) {
                row.put("status", "api_error");
                row.put("error_type", e.getClass().getSimpleName());
                row.put("message", e.getMessage());
            }
            results.add(row);
        }
        return results;
    }

    private static List<RelationLinking.LinkTask> tasksFrom(List<Map<String, Object>> tasks) {
        List<RelationLinking.LinkTask> result = new ArrayList<>();
        for (Map<String, Object> task : tasks) {
            @SuppressWarnings("unchecked")
            List<String> candidates = (List<String>) task.get("candidates");
            result.add(new RelationLinking.LinkTask(String.valueOf(task.get("source")), candidates));
        }
        return result;
    }

    /** 用模型执行回答阶段（图用标注 oracle 构造，供诊断；自动图请先跑 executeLinks）。 */
    public static List<Map<String, Object>> executeAnswers(ModelProvider provider) {
        Map<String, Object> data = loadData();
        List<Map<String, Object>> history = historyOf(data);
        List<Map<String, Object>> questions = questionsOf(data);
        List<RelationRetrieval.EdgePair> oracle = oracleEdges(data);
        Map<String, Object> interventions = RelationRetrieval.interventions(history, oracle, questions, 20261009);
        @SuppressWarnings("unchecked")
        Map<String, List<RelationRetrieval.EdgePair>> graphs =
                (Map<String, List<RelationRetrieval.EdgePair>>) interventions.get("graphs");
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> q : questions) {
            String question = String.valueOf(q.get("question"));
            List<String> gold = new ArrayList<>((List<String>) q.get("evidence"));
            for (String condition : RelationRetrieval.CONDITIONS) {
                Map<String, Object> selected = RelationRetrieval.select(history, question,
                        graphs.get(condition), "configure-model", 1024, 2, 2);
                @SuppressWarnings("unchecked")
                List<String> selectedIds = (List<String>) selected.get("selected_ids");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("question_id", q.get("id"));
                row.put("condition", condition);
                row.put("selected_ids", selectedIds);
                row.put("annotated_recall", gold.isEmpty() ? 0.0
                        : (double) new java.util.HashSet<>(selectedIds).stream()
                        .filter(gold::contains).count() / gold.size());
                row.put("annotated_complete", new java.util.HashSet<>(selectedIds).containsAll(gold));
                row.put("input_estimate", selected.get("input_estimate"));
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> request = (Map<String, Object>) selected.get("request");
                    ProviderResult result = provider.call("answer-" + condition + "-" + q.get("id"),
                            "answer:" + condition, (List<Map<String, Object>>) request.get("messages"),
                            null, 4096);
                    row.put("status", "stop".equals(result.finishReason()) ? "completed" : "incomplete_response");
                    row.put("usage", result.usage());
                    if (result.content() != null) {
                        row.put("grade", grade(result.content(), q, selectedIds));
                    }
                } catch (Exception e) {
                    row.put("status", "api_error");
                    row.put("message", e.getMessage());
                }
                results.add(row);
            }
        }
        return results;
    }

    /** 回答评分（与 5-1 score_answer 同款格式）。 */
    private static Map<String, Object> grade(String content, Map<String, Object> q, List<String> ids) {
        Map<String, Object> score = HistoryReading.scoreAnswer(content, ids,
                String.valueOf(q.get("answer")));
        return score;
    }
}
