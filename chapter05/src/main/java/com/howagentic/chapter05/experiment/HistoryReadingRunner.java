package com.howagentic.chapter05.experiment;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.common.TokenEstimator;
import com.howagentic.chapter05.feya.ModelProvider;
import com.howagentic.chapter05.model.ProviderResult;

/**
 * 实验 5-1 运行入口，对应 Python 版 run.py 的离线部分。
 *
 * <p>固定「2 次重复 × 全部问题 × 3 种读取条件」的计划，先做无调用的
 * 选取与证据覆盖诊断（{@link #demo}）；配置模型后可执行真实调用
 * （{@link #executeJobs}，非流式 + 字符近似估算，替代 Python 的流式 + tiktoken）。
 */
public final class HistoryReadingRunner {

    private HistoryReadingRunner() {
    }

    /** 单个读取任务。 */
    public record Job(String id, String questionId, String condition, int repeat,
                      List<String> selectedIds, List<Map<String, Object>> ranking,
                      Map<String, Object> coverage, String reference, int inputEstimate,
                      List<Map<String, Object>> request) {
    }

    /** 读取实验数据（src/main/resources/data/history_dev.json）。 */
    public static Map<String, Object> loadData() {
        try (InputStream in = HistoryReadingRunner.class.getResourceAsStream("/data/history_dev.json")) {
            if (in == null) {
                throw new IllegalStateException("找不到内置样例数据 /data/history_dev.json");
            }
            return JsonUtil.MAPPER.readValue(in, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("样例数据解析失败：" + e.getMessage(), e);
        }
    }

    /** 生成任务计划：2 次重复 × 每问 × 3 种条件。 */
    public static List<Job> plan(Map<String, Object> data, String model) {
        List<Job> jobs = new ArrayList<>();
        @SuppressWarnings("unchecked")
        Map<String, Object> histories = (Map<String, Object>) data.get("histories");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> questions = (List<Map<String, Object>>) data.get("questions");
        for (int repeat = 1; repeat <= 2; repeat++) {
            for (Map<String, Object> question : questions) {
                String questionId = String.valueOf(question.get("id"));
                String conversation = String.valueOf(question.get("conversation"));
                String questionText = String.valueOf(question.get("question"));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> history = (List<Map<String, Object>>) histories.get(conversation);
                for (String condition : HistoryReading.CONDITIONS) {
                    HistoryReading.SelectResult selected = HistoryReading.select(history, questionText, condition, 16);
                    List<String> ids = selected.rows().stream().map(r -> String.valueOf(r.get("id"))).toList();
                    @SuppressWarnings("unchecked")
                    List<String> evidence = (List<String>) question.get("evidence");
                    List<Map<String, Object>> messages = HistoryReading.messages(questionText, selected.rows());
                    int estimate = TokenEstimator.estimateJson(messages);
                    jobs.add(new Job(questionId + "_" + condition + "_" + repeat, questionId, condition, repeat,
                            ids, selected.ranking(), HistoryReading.coverage(ids, evidence),
                            String.valueOf(question.get("answer")), estimate, messages));
                }
            }
        }
        return jobs;
    }

    /** 离线演示：打印计划规模与各条件的证据覆盖，不调用模型。 */
    public static Map<String, Object> demo() {
        Map<String, Object> data = loadData();
        List<Job> jobs = plan(data, "configure-model");
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("jobs", jobs.size());
        report.put("histories", data.get("histories") == null ? Map.of() : data.get("histories"));
        Map<String, Object> conditions = new LinkedHashMap<>();
        for (String condition : HistoryReading.CONDITIONS) {
            int complete = 0;
            for (Job job : jobs) {
                if (job.condition().equals(condition) && Boolean.TRUE.equals(job.coverage().get("complete"))) {
                    complete++;
                }
            }
            conditions.put(condition, Map.of("requests", jobs.size() / HistoryReading.CONDITIONS.size(),
                    "complete_coverage", complete));
        }
        report.put("conditions", conditions);
        return report;
    }

    /** 用模型执行全部任务（需配置 API 密钥）。 */
    public static List<Map<String, Object>> executeJobs(ModelProvider provider) {
        Map<String, Object> data = loadData();
        List<Job> jobs = plan(data, "configure-model");
        List<Map<String, Object>> results = new ArrayList<>();
        for (Job job : jobs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", job.id());
            row.put("condition", job.condition());
            row.put("repeat", job.repeat());
            row.put("selected_ids", job.selectedIds());
            row.put("coverage", job.coverage());
            row.put("input_token_estimate", job.inputEstimate());
            if (job.inputEstimate() > 60000) {
                row.put("status", "input_estimate_exceeds_cap");
                results.add(row);
                continue;
            }
            try {
                ProviderResult result = provider.call("history-" + job.id(), "answer",
                        job.request(), null, 4096);
                String content = result.content();
                boolean complete = "stop".equals(result.finishReason()) && content != null && !content.isBlank();
                row.put("status", complete ? "completed" : "incomplete_response");
                row.put("usage", result.usage());
                if (complete) {
                    row.put("assessment", HistoryReading.scoreAnswer(content, job.selectedIds(), job.reference()));
                }
            } catch (Exception e) {
                row.put("status", "api_error");
                row.put("error_type", e.getClass().getSimpleName());
                row.put("message", e.getMessage());
            }
            results.add(row);
        }
        return results;
    }
}
