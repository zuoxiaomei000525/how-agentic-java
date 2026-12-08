package com.howagentic.chapter04.experiment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.agent.AgentLoop;
import com.howagentic.chapter04.agent.SystemPrompts;
import com.howagentic.chapter04.config.Chapter04Properties;
import com.howagentic.chapter04.context.TaskState;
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
import org.springframework.stereotype.Component;

/**
 * 旅行助手交互模式（对应 Python 版 travel_assistant/run.py 的完整 CLI）：
 * 同时接入本地知识检索、跨会话偏好记忆与行程文件工具，支持命令式确认约束
 * （/walk 数值、/budget 数值、/return HH:MM）与 /new、/memory、/quit。
 * 运行方式：--mode=assistant。
 */
@Component
public class AssistantExperiment {

    /** 默认任务（与 config.toml 的 knowledge_task 保持一致，只依据本地资料）。 */
    public static final String DEFAULT_TASK =
            "只根据本地杭州指南，解释杭州东站接人为什么容易走错出口，区分地铁 1、4 号线与 6、19 号线的车站，"
                    + "引用原文位置并说明资料的时间限制，不查询网页。将方案保存为 itinerary.md，再回读确认。";

    private static final Pattern HH_MM = Pattern.compile("(?:[01]\\d|2[0-3]):[0-5]\\d");

    private final Chapter04Properties properties;
    private final AgentLoop loop;
    private final KnowledgeService knowledge;
    private final RetrievalRankerFactory rankerFactory;
    private final TravelTools travelTools;
    private final PreferenceMemory memory;
    private final ConversationMemory conversationMemory;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AssistantExperiment(Chapter04Properties properties, AgentLoop loop, KnowledgeService knowledge,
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
     * 运行交互助手。
     *
     * @param retrievalMode 检索模式
     * @param customTask    首轮自定义任务；空则用默认任务
     * @param once          完成首轮后退出
     * @param scanner       交互输入
     * @param output        输出目录
     */
    public void run(String retrievalMode, String customTask, boolean once, Scanner scanner, Path output) throws Exception {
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
        String conversationId = "assistant-" + userId + "-" + trip;
        RetrievalRanker ranker = rankerFactory.create(retrievalMode);
        TaskState state = new TaskState();

        List<Message> messages = new ArrayList<>();
        String task = customTask == null || customTask.isBlank() ? DEFAULT_TASK : customTask;
        int turns = 0;
        while (true) {
            turns++;
            String user = turns == 1 && customTask != null && !customTask.isBlank() ? task : prompt(scanner);
            if (user == null || "/quit".equals(user)) {
                break;
            }
            if ("/new".equals(user)) {
                conversationMemory.clear(conversationId);
                messages.clear();
                state.clear();
                System.out.println("已开始新会话。对话历史已清空，已确认记忆仍保留。");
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
            String finalTask;
            try {
                finalTask = userUpdate(user, state);
            } catch (IllegalArgumentException e) {
                System.out.println(e.getMessage());
                continue;
            }
            System.out.println("\n你：" + finalTask);
            MemoryReview review = new MemoryReview(memory, userId, trip, finalTask, scanner);
            KnowledgeTools knowledgeTools = new KnowledgeTools(knowledge, ranker);
            PlanTools planTools = new PlanTools(output);
            MemoryTools memoryTools = new MemoryTools(review, memory, userId, trip);
            List<ToolCallback> tools = List.of(
                    ToolCallbacks.from(knowledgeTools)[0],
                    ToolCallbacks.from(travelTools)[0],
                    ToolCallbacks.from(planTools)[0],
                    ToolCallbacks.from(memoryTools)[0]);
            try {
                String answer = loop.run(SystemPrompts.memory(), finalTask, messages, tools,
                        MemoryRefresher.create(memory, userId, trip),
                        properties.getMaxCalls(), properties.getMaxTools());
                System.out.println(answer);
                List<Map<String, Object>> accepted = new ArrayList<>();
                if (!review.pendingCandidates().isEmpty() && !once) {
                    accepted = review.ask();
                    for (Map<String, Object> item : accepted) {
                        state.remove((String) item.get("field"));
                    }
                }
                if (!accepted.isEmpty()) {
                    messages.add(new UserMessage("我已在确认入口保存以下偏好："
                            + objectMapper.writeValueAsString(accepted)));
                }
            } catch (Exception e) {
                System.err.println("运行停止（" + e.getClass().getSimpleName() + "）。检查预算、配置和本次 messages.json。");
                break;
            }
            conversationMemory.save(conversationId, messages);
            if (once) {
                break;
            }
            System.out.println("继续聊天；/memory 查看已保存偏好；/new 新会话；/quit 退出。/walk 等命令只改当前任务。");
        }
        Files.writeString(output.resolve("messages.json"), MessageLog.toJson(messages), StandardCharsets.UTF_8);
        System.out.println("本次输出：" + output);
    }

    private String prompt(Scanner scanner) {
        System.out.print("你：");
        return scanner.hasNextLine() ? scanner.nextLine().strip() : null;
    }

    /**
     * 命令式确认：/walk 数值、/budget 数值、/return HH:MM。
     * 只修改当前会话的任务状态（对应 Python run.user_update），持久保存走记忆确认入口。
     */
    private String userUpdate(String text, TaskState state) {
        int space = text.indexOf(' ');
        String command = space < 0 ? text : text.substring(0, space);
        Map<String, String[]> fields = Map.of(
                "/walk", new String[]{"walk_km_per_day", "每日步行上限"},
                "/budget", new String[]{"budget_yuan", "总预算"},
                "/return", new String[]{"return_by", "第二天返回龙翔桥取行李的截止时间"});
        if (!fields.containsKey(command)) {
            if (text.startsWith("/")) {
                throw new IllegalArgumentException("可用命令：/walk 数值、/budget 数值、/return HH:MM、/quit");
            }
            return text;
        }
        if (space < 0) {
            throw new IllegalArgumentException("命令缺少参数");
        }
        String value = text.substring(space + 1).strip();
        String field = fields.get(command)[0];
        String label = fields.get(command)[1];
        Object confirmed;
        if ("/return".equals(command)) {
            if (!HH_MM.matcher(value).matches()) {
                throw new IllegalArgumentException("时间请填写 HH:MM，例如 16:00");
            }
            confirmed = "第二天 " + value + " 前返回龙翔桥取行李";
        } else {
            try {
                confirmed = Double.parseDouble(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("请填写大于 0 的数值");
            }
            if (!Double.isFinite((Double) confirmed) || (Double) confirmed <= 0) {
                throw new IllegalArgumentException("请填写大于 0 的数值");
            }
        }
        state.confirm(field, confirmed, text);
        return "我确认将" + label + "改为 " + value + "，其余要求不变。请读取当前行程，修改后保存并回读。";
    }
}
