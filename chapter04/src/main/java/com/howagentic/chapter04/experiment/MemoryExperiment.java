package com.howagentic.chapter04.experiment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.agent.AgentLoop;
import com.howagentic.chapter04.agent.SystemPrompts;
import com.howagentic.chapter04.config.Chapter04Properties;
import com.howagentic.chapter04.knowledge.KnowledgeService;
import com.howagentic.chapter04.knowledge.KnowledgeTools;
import com.howagentic.chapter04.knowledge.RetrievalRanker;
import com.howagentic.chapter04.knowledge.RetrievalRankerFactory;
import com.howagentic.chapter04.memory.ConversationMemory;
import com.howagentic.chapter04.memory.MemoryRefresher;
import com.howagentic.chapter04.memory.MemoryReview;
import com.howagentic.chapter04.memory.MemoryTools;
import com.howagentic.chapter04.memory.PreferenceMemory;
import com.howagentic.chapter04.tools.PlanTools;
import com.howagentic.chapter04.tools.TravelTools;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 实验 4-3：记忆怎样影响下一次建议（跨会话偏好记忆）。
 *
 * <p>对应 Python 版 4-3_conversation_memory/run_experiment.py（复用 experience.main）：
 * 模型从本轮原话提出候选（propose_memory），用户逐项确认后写入偏好库；新会话
 * （/new）清空对话历史但保留已确认记忆；观察推荐理由随兴趣/步行上限更新而变化。
 * 运行方式：--mode=memory（--replay 按 dialogue.json 回放，--once 只跑一轮）。
 */
@Component
public class MemoryExperiment {

    private final Chapter04Properties properties;
    private final AgentLoop loop;
    private final KnowledgeService knowledge;
    private final RetrievalRankerFactory rankerFactory;
    private final TravelTools travelTools;
    private final PreferenceMemory memory;
    private final ConversationMemory conversationMemory;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MemoryExperiment(Chapter04Properties properties, AgentLoop loop, KnowledgeService knowledge,
                            RetrievalRankerFactory rankerFactory, TravelTools travelTools,
                            PreferenceMemory memory, ConversationMemory conversationMemory) {
        this.properties = properties;
        this.loop = loop;
        this.knowledge = knowledge;
        this.rankerFactory = rankerFactory;
        this.travelTools = travelTools;
        this.memory = memory;
        this.conversationMemory = conversationMemory;
    }

    /**
     * 运行记忆实验。
     *
     * @param retrievalMode 检索模式（默认 rerank，与 Python 版一致）
     * @param replay        按 dialogue.json 回放（模型提取与回答实时调用 API）
     * @param once          完成一轮后退出（不自动确认记忆）
     * @param customTask    第一轮使用自定义问题
     * @param scanner       交互输入
     * @param output        输出目录
     */
    public void run(String retrievalMode, boolean replay, boolean once, String customTask,
                    Scanner scanner, Path output) throws Exception {
        Files.createDirectories(output);
        Path knowledgeCopy = output.resolve("knowledge");
        Files.createDirectories(knowledgeCopy);
        for (KnowledgeService.Document doc : knowledge.documents().values()) {
            Files.writeString(knowledgeCopy.resolve(doc.name()), doc.text(), StandardCharsets.UTF_8);
        }
        Path sources = Path.of(properties.getKnowledgeDir()).resolve("sources.json");
        if (Files.isRegularFile(sources)) {
            Files.copy(sources, output.resolve("sources.json"));
        }

        String userId = properties.getUserId();
        String trip = properties.getTrip();
        String conversationId = "memory-" + userId + "-" + trip;
        RetrievalRanker ranker = rankerFactory.create(retrievalMode);

        List<Map<String, Object>> steps = replay ? loadDialogue() : null;
        List<Map<String, Object>> records = new ArrayList<>();
        int number = 0;
        while (true) {
            Map<String, Object> step;
            if (replay) {
                if (number >= steps.size()) {
                    break;
                }
                step = steps.get(number);
            } else {
                if (number == 0 && customTask != null && !customTask.isBlank()) {
                    step = new LinkedHashMap<>();
                    step.put("message", customTask);
                } else {
                    System.out.print("你：");
                    String user = scanner.hasNextLine() ? scanner.nextLine().strip() : "";
                    if ("/quit".equals(user)) {
                        break;
                    }
                    if ("/new".equals(user)) {
                        conversationMemory.clear(conversationId);
                        System.out.println("已清空对话，保留已确认记忆。");
                        continue;
                    }
                    if ("/memory".equals(user)) {
                        System.out.println(objectMapper.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(memory.current(userId, trip, true, null)));
                        continue;
                    }
                    if (user.isEmpty()) {
                        continue;
                    }
                    step = new LinkedHashMap<>();
                    step.put("message", user);
                }
            }
            number++;
            boolean newSession = Boolean.TRUE.equals(step.get("new_session"));
            if (newSession) {
                conversationMemory.clear(conversationId);
            }
            List<Message> messages = new ArrayList<>(conversationMemory.load(conversationId));
            String question = (String) step.get("message");
            System.out.println("\n你：" + question);

            Map<String, Object> record = new LinkedHashMap<>();
            record.put("id", step.getOrDefault("id", String.format("turn-%02d", number)));
            record.put("question", question);
            record.put("new_session", messages.isEmpty());
            record.put("before", memory.current(userId, trip, true, null));

            MemoryReview review = new MemoryReview(memory, userId, trip, question, scanner);
            KnowledgeTools knowledgeTools = new KnowledgeTools(knowledge, ranker);
            PlanTools planTools = new PlanTools(output);
            MemoryTools memoryTools = new MemoryTools(review, memory, userId, trip);
            List<ToolCallback> tools = List.of(
                    ToolCallbacks.from(knowledgeTools)[0],
                    ToolCallbacks.from(travelTools)[0],
                    ToolCallbacks.from(planTools)[0],
                    ToolCallbacks.from(memoryTools)[0]);

            try {
                String answer = loop.run(SystemPrompts.memory(), question, messages, tools,
                        MemoryRefresher.create(memory, userId, trip),
                        properties.getMaxCalls(), properties.getMaxTools());
                record.put("answer", answer);
                record.put("evidence", EvidenceCollector.collect(messages));
                System.out.println(answer);

                record.put("candidates", review.pendingCandidates());
                List<Map<String, Object>> accepted = new ArrayList<>();
                if (replay && !review.pendingCandidates().isEmpty()) {
                    // 回放模式：模型候选必须与示例用户愿意确认的内容一致。
                    Map<String, Object> expected = approveOf(step);
                    checkApprove(expected, review.pendingCandidates());
                    for (String field : expected.keySet()) {
                        accepted.add(review.accept(field));
                    }
                    System.out.println("示例用户确认：" + objectMapper.writeValueAsString(accepted));
                } else if (!once) {
                    accepted = review.ask();
                }
                record.put("accepted", accepted);
                if (!accepted.isEmpty()) {
                    messages.add(new UserMessage("我已在确认入口保存：" + objectMapper.writeValueAsString(accepted)));
                }
            } catch (Exception e) {
                record.put("error", e.getClass().getSimpleName() + "；本轮未完成，请检查调用轨迹和候选。");
                System.err.println("本轮失败：" + e.getMessage());
            }
            record.put("after", memory.current(userId, trip, true, null));
            conversationMemory.save(conversationId, messages);
            records.add(record);
            page(output, records, retrievalMode, knowledge.documents().size());
            if (once) {
                break;
            }
        }
        Files.writeString(output.resolve("transcript.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(records), StandardCharsets.UTF_8);
        System.out.println("\n完成。打开： " + output.resolve("experience.html"));
    }

    /** 加载回放对话（dialogue.json）。 */
    private List<Map<String, Object>> loadDialogue() throws Exception {
        ClassPathResource resource = new ClassPathResource("dialogue.json");
        JsonNode root;
        try (var in = resource.getInputStream()) {
            root = objectMapper.readTree(in);
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        for (JsonNode node : root) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("message", node.path("message").asText());
            if (node.has("new_session")) {
                step.put("new_session", node.path("new_session").asBoolean());
            }
            step.put("approve", node.get("approve"));
            steps.add(step);
        }
        return steps;
    }

    /** 回放校验：模型候选与示例确认意图一致（列表比较先排序，数字按数值比较）。 */
    private void checkApprove(Map<String, Object> expected, List<Map<String, Object>> candidates) {
        Map<String, Object> actual = new LinkedHashMap<>();
        for (Map<String, Object> candidate : candidates) {
            actual.put((String) candidate.get("field"), candidate.get("value"));
        }
        if (!normalizedEquals(expected, actual)) {
            throw new IllegalStateException(
                    "模型提出的候选与示例用户愿意确认的内容不一致，未自动保存；请查看候选。");
        }
    }

    private Map<String, Object> approveOf(Map<String, Object> step) {
        JsonNode approve = (JsonNode) step.get("approve");
        Map<String, Object> expected = new LinkedHashMap<>();
        if (approve != null && approve.isObject()) {
            approve.fields().forEachRemaining(entry ->
                    expected.put(entry.getKey(), jsonToPlain(entry.getValue())));
        }
        return expected;
    }

    private Object jsonToPlain(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(item -> list.add(jsonToPlain(item)));
            return list;
        }
        return node.asText();
    }

    /** 两图是否等价：列表先排序再逐元素比较，数值按 double 比较。 */
    private boolean normalizedEquals(Map<String, Object> expected, Map<String, Object> actual) {
        if (!expected.keySet().equals(actual.keySet())) {
            return false;
        }
        for (String key : expected.keySet()) {
            if (!valueEquals(normalize(expected.get(key)), normalize(actual.get(key)))) {
                return false;
            }
        }
        return true;
    }

    private Object normalize(Object value) {
        if (value instanceof List<?> list) {
            List<Object> sorted = new ArrayList<>(list);
            sorted.sort((a, b) -> String.valueOf(a).compareTo(String.valueOf(b)));
            return sorted;
        }
        return value;
    }

    private boolean valueEquals(Object a, Object b) {
        if (a == null || b == null) {
            return a == null && b == null;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            return na.doubleValue() == nb.doubleValue();
        }
        if (a instanceof List<?> la && b instanceof List<?> lb) {
            if (la.size() != lb.size()) {
                return false;
            }
            for (int i = 0; i < la.size(); i++) {
                if (!valueEquals(la.get(i), lb.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    /** 渲染 experience.html（记忆模式，含保存前后对照）。 */
    private void page(Path output, List<Map<String, Object>> records, String retrievalMode,
                      int corpusCount) throws Exception {
        StringBuilder panels = new StringBuilder();
        for (Map<String, Object> record : records) {
            @SuppressWarnings("unchecked")
            Map<String, Object> before = (Map<String, Object>) record.getOrDefault("before", Map.of());
            @SuppressWarnings("unchecked")
            Map<String, Object> after = (Map<String, Object>) record.getOrDefault("after", before);
            List<String> fields = new ArrayList<>(before.keySet());
            for (String field : after.keySet()) {
                if (!fields.contains(field)) {
                    fields.add(field);
                }
            }
            java.util.Collections.sort(fields);
            StringBuilder changes = new StringBuilder();
            if (fields.isEmpty()) {
                changes.append("<p class='measure'>当前范围尚无已保存的偏好。</p>");
            } else {
                changes.append("<div class='changes'><b>本轮记忆变化</b><table><thead><tr><th>偏好</th><th>保存前</th><th></th><th>保存后</th></tr></thead><tbody>");
                for (String field : fields) {
                    changes.append("<tr><th>").append(HtmlUtil.escape(MemoryReview.LABELS.getOrDefault(field, field)))
                            .append("</th><td>").append(HtmlUtil.escape(valueOf(before.get(field))))
                            .append("</td><td>→</td><td>").append(HtmlUtil.escape(valueOf(after.get(field))))
                            .append("</td></tr>");
                }
                changes.append("</tbody></table></div>");
            }
            String answer = record.containsKey("error") ? String.valueOf(record.get("error"))
                    : String.valueOf(record.getOrDefault("answer", ""));
            String answerLabel = record.containsKey("accepted") && !((List<?>) record.get("accepted")).isEmpty()
                    ? "助手回复（随后由用户确认保存）" : "助手回复";
            panels.append("<section><small>").append(HtmlUtil.escape(record.get("id")))
                    .append(" · ").append(Boolean.TRUE.equals(record.get("new_session")) ? "新会话" : "当前会话")
                    .append("</small><h2>").append(HtmlUtil.escape(record.get("question"))).append("</h2>")
                    .append(changes)
                    .append("<small>").append(answerLabel).append("</small>")
                    .append("<div class='answer'>").append(HtmlUtil.renderMarkdown(answer)).append("</div>");
            panels.append("<details><summary>完整对话与依据</summary>");
            for (String key : List.of("before", "candidates", "accepted", "after")) {
                panels.append("<details><summary>").append(key).append("</summary><pre>")
                        .append(HtmlUtil.escape(objectMapper.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(record.getOrDefault(key, Map.of()))))
                        .append("</pre></details>");
            }
            panels.append("</details></section>");
        }
        String html = """
                <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
                <title>记忆怎样影响下一次建议</title><style>
                body{margin:0;background:#f4f5ef;color:#203d35;font-family:system-ui,'Microsoft YaHei',sans-serif;line-height:1.75}
                main{max-width:1000px;margin:auto;padding:38px 24px}h1{font-size:32px}h2{font-size:21px;font-weight:600}small{color:#658076}
                section{padding:28px;margin:24px 0;background:white;border:1px solid #dce4dc;border-radius:16px}
                .answer{padding:18px;background:#f3f7f2;border-radius:10px;color:#263a33;overflow-wrap:anywhere;overflow-x:auto}
                .measure{color:#587164;font-size:14px}
                .changes{padding:14px 18px;margin:16px 0;border:1px solid #dce4dc;border-radius:10px;overflow-x:auto}
                .changes table{width:100%;text-align:left;font-size:14px;border-collapse:collapse}.changes th,.changes td{padding:8px}
                details{border-top:1px solid #e5ebe4;margin-top:16px;padding-top:12px}summary{cursor:pointer;color:#315f50}
                pre{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.7 ui-monospace,monospace}a{color:#315f50}
                blockquote{border-left:4px solid #dce4dc;margin:8px 0;padding-left:12px;color:#587164}
                </style><main><small>第 4 章 · 旅行助手</small><h1>记忆怎样影响下一次建议</h1>
                <p>本次资料共 """ + corpusCount + " 篇 · 检索模式 " + retrievalMode
                + "。以下是实际模型回答与记忆记录，回答是否正确仍需结合原文核对。</p>"
                + "<p><a href=\"transcript.json\">查看完整对照数据</a> · <a href=\"sources.json\">资料来源与许可</a></p>"
                + panels
                + "<footer><p>指南原文及其整理内容来自维基导游杭州、苏州条目贡献者，按 "
                + "<a href=\"https://creativecommons.org/licenses/by-sa/4.0/deed.zh-hans\">CC BY-SA 4.0</a> 提供；"
                + "固定版本和贡献历史见来源清单。该快照不代表实时运营信息。</p></footer></main></html>";
        Files.writeString(output.resolve("experience.html"), html, StandardCharsets.UTF_8);
    }

    /** 记忆记录显示：null 显示"已撤回"，列表用顿号连接。 */
    private String valueOf(Object record) {
        if (record == null) {
            return "尚未保存";
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> item = (Map<String, Object>) record;
        Object value = item.get("value");
        if (value == null) {
            return "已撤回";
        }
        if (value instanceof List<?> list) {
            return String.join("、", list.stream().map(String::valueOf).toList());
        }
        return String.valueOf(value);
    }
}
