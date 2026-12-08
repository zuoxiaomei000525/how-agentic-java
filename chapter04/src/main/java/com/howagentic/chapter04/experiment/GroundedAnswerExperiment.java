package com.howagentic.chapter04.experiment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.agent.AgentLoop;
import com.howagentic.chapter04.agent.InputRefresher;
import com.howagentic.chapter04.agent.SystemPrompts;
import com.howagentic.chapter04.config.Chapter04Properties;
import com.howagentic.chapter04.knowledge.KnowledgeService;
import com.howagentic.chapter04.knowledge.KnowledgeTools;
import com.howagentic.chapter04.knowledge.RetrievalRanker;
import com.howagentic.chapter04.knowledge.RetrievalRankerFactory;
import com.howagentic.chapter04.tools.PlanTools;
import com.howagentic.chapter04.tools.TravelTools;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 实验 4-2：让回答有据可查（grounded answers）。
 *
 * <p>对应 Python 版 4-2_grounded_answers/run_experiment.py：复用完整助手，让模型沿既有
 * 行动循环自主调用 search_knowledge 与 read_source，基于本地杭州指南作答；程序不预设
 * 查询顺序、不提供参考答案。运行后把回答与检索命中、回读范围整理为 experience.html。
 * 运行方式：--mode=rag（--question east_station/canal_history/missing_live_status/all，
 * --task 自定义问题，--retrieval 切换排序器）。
 */
@Component
public class GroundedAnswerExperiment {

    private final Chapter04Properties properties;
    private final AgentLoop loop;
    private final KnowledgeService knowledge;
    private final RetrievalRankerFactory rankerFactory;
    private final TravelTools travelTools;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public GroundedAnswerExperiment(Chapter04Properties properties, AgentLoop loop,
                                    KnowledgeService knowledge, RetrievalRankerFactory rankerFactory,
                                    TravelTools travelTools) {
        this.properties = properties;
        this.loop = loop;
        this.knowledge = knowledge;
        this.rankerFactory = rankerFactory;
        this.travelTools = travelTools;
    }

    /**
     * 运行有据回答实验。
     *
     * @param questionId   题目 id（east_station / canal_history / missing_live_status / all）
     * @param customTask   自定义问题；非空时忽略 questionId
     * @param retrievalMode 检索模式（lexical/dense/hybrid/rerank）
     * @param output       输出目录
     */
    public void run(String questionId, String customTask, String retrievalMode, Path output) throws Exception {
        Files.createDirectories(output);
        // 保存本次资料副本与来源清单（与 Python 版一致，便于对照核对）。
        Path knowledgeCopy = output.resolve("knowledge");
        Files.createDirectories(knowledgeCopy);
        for (KnowledgeService.Document doc : knowledge.documents().values()) {
            Files.writeString(knowledgeCopy.resolve(doc.name()), doc.text(), StandardCharsets.UTF_8);
        }
        Path sources = Path.of(properties.getKnowledgeDir()).resolve("sources.json");
        if (Files.isRegularFile(sources)) {
            Files.copy(sources, output.resolve("sources.json"));
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        if (customTask != null && !customTask.isBlank()) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("id", "own_question");
            step.put("question", customTask);
            steps.add(step);
        } else {
            ClassPathResource resource = new ClassPathResource("questions.json");
            JsonNode root;
            try (var in = resource.getInputStream()) {
                root = objectMapper.readTree(in);
            }
            for (JsonNode node : root) {
                if ("all".equals(questionId) || questionId.equals(node.path("id").asText())) {
                    Map<String, Object> step = new LinkedHashMap<>();
                    step.put("id", node.path("id").asText());
                    step.put("question", node.path("question").asText());
                    steps.add(step);
                }
            }
        }
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("未知题目 ID：" + questionId);
        }

        RetrievalRanker ranker = rankerFactory.create(retrievalMode);
        int corpusCharacters = knowledge.documents().values().stream().mapToInt(d -> d.text().length()).sum();
        System.out.println("资料：" + knowledge.documents().size() + " 篇，共 " + corpusCharacters + " 字符，切为 "
                + knowledge.chunks().size() + " 个片段。检索模式：" + retrievalMode);

        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> step : steps) {
            String id = (String) step.get("id");
            String question = (String) step.get("question");
            System.out.println("\n======== 题目 " + id + "：" + question);
            Path stepDir = output.resolve(id);
            Files.createDirectories(stepDir);

            List<Message> messages = new ArrayList<>();
            KnowledgeTools knowledgeTools = new KnowledgeTools(knowledge, ranker);
            PlanTools planTools = new PlanTools(stepDir);
            List<ToolCallback> tools = List.of(
                    ToolCallbacks.from(knowledgeTools)[0],
                    ToolCallbacks.from(travelTools)[0],
                    ToolCallbacks.from(planTools)[0]);
            // 每次调用模型前刷新已失效的资料证据（对应 harness.build_input）。
            InputRefresher refresher = (view, callbacks) -> knowledge.refreshEvidence(view);

            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", id);
            record.put("question", question);
            try {
                String answer = loop.run(SystemPrompts.rag(), question, messages, tools, refresher,
                        properties.getMaxCalls(), properties.getMaxTools());
                Files.writeString(stepDir.resolve("answer.md"), answer, StandardCharsets.UTF_8);
                Files.writeString(stepDir.resolve("messages.json"), MessageLog.toJson(messages), StandardCharsets.UTF_8);
                record.put("answer", answer);
                record.put("evidence", EvidenceCollector.collect(messages));
                System.out.println(answer);
            } catch (Exception e) {
                record.put("error", e.getClass().getSimpleName() + "；本轮未完成，请检查调用轨迹和候选。");
                System.err.println("本轮失败：" + e.getMessage());
            }
            records.add(record);
            page(output, records, corpusCharacters);
        }
        Files.writeString(output.resolve("transcript.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(records), StandardCharsets.UTF_8);
        System.out.println("\n完成。打开： " + output.resolve("experience.html"));
    }

    /** 渲染 experience.html：回答 + 检索命中与回读原文（对应 Python experience.page）。 */
    private void page(Path output, List<Map<String, Object>> records, int corpusCharacters) throws Exception {
        StringBuilder panels = new StringBuilder();
        for (Map<String, Object> record : records) {
            StringBuilder sections = new StringBuilder();
            int readCount = 0;
            int readChars = 0;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> evidence = (List<Map<String, Object>>) record.getOrDefault("evidence", List.of());
            for (Map<String, Object> item : evidence) {
                if ("回读原文".equals(item.get("action"))) {
                    readCount++;
                    readChars += ((String) item.get("text")).length();
                }
                String label = item.get("action") + " · " + item.get("name")
                        + " · [" + item.get("start") + ", " + item.get("end") + ")";
                sections.append("<details><summary>").append(HtmlUtil.escape(label)).append("</summary>")
                        .append("<pre>").append(HtmlUtil.escape(item.get("text"))).append("</pre></details>");
            }
            String glance = readCount > 0
                    ? "<p class='measure'>本轮回读 " + readCount + " 段原文，累计 " + readChars + " 字符（含重复，不含检索片段）。</p>"
                    : "";
            String answer = record.containsKey("error") ? String.valueOf(record.get("error"))
                    : String.valueOf(record.getOrDefault("answer", ""));
            panels.append("<section><small>").append(HtmlUtil.escape(record.get("id"))).append("</small>")
                    .append("<h2>").append(HtmlUtil.escape(record.get("question"))).append("</h2>")
                    .append(glance)
                    .append("<small>助手回复</small><div class='answer'>")
                    .append(HtmlUtil.renderMarkdown(answer))
                    .append("</div>").append(sections).append("</section>");
        }
        String html = """
                <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
                <title>让回答有据可查</title><style>
                body{margin:0;background:#f4f5ef;color:#203d35;font-family:system-ui,'Microsoft YaHei',sans-serif;line-height:1.75}
                main{max-width:1000px;margin:auto;padding:38px 24px}h1{font-size:32px}h2{font-size:21px;font-weight:600}small{color:#658076}
                section{padding:28px;margin:24px 0;background:white;border:1px solid #dce4dc;border-radius:16px}
                .answer{padding:18px;background:#f3f7f2;border-radius:10px;color:#263a33;overflow-wrap:anywhere;overflow-x:auto}
                .answer table{border-collapse:collapse;font-size:14px}.answer td,.answer th{padding:8px;border:1px solid #dce4dc}
                .measure{color:#587164;font-size:14px}
                details{border-top:1px solid #e5ebe4;margin-top:16px;padding-top:12px}summary{cursor:pointer;color:#315f50}
                pre{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.7 ui-monospace,monospace}a{color:#315f50}
                blockquote{border-left:4px solid #dce4dc;margin:8px 0;padding-left:12px;color:#587164}
                </style><main><small>第 4 章 · 旅行助手</small><h1>让回答有据可查</h1>
                <p>本次资料共 """ + corpusCharacters + " 字符。以下是实际模型回答与工具结果，回答是否正确仍需结合原文核对。</p>"
                + "<p><a href=\"transcript.json\">查看完整对照数据</a> · <a href=\"sources.json\">资料来源与许可</a></p>"
                + panels
                + "<footer><p>指南原文及其整理内容来自维基导游杭州、苏州条目贡献者，按 "
                + "<a href=\"https://creativecommons.org/licenses/by-sa/4.0/deed.zh-hans\">CC BY-SA 4.0</a> 提供；"
                + "固定版本和贡献历史见来源清单。该快照不代表实时运营信息。</p></footer></main></html>";
        Files.writeString(output.resolve("experience.html"), html, StandardCharsets.UTF_8);
    }
}
