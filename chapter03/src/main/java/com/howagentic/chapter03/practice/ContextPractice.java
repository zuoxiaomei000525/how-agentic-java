package com.howagentic.chapter03.practice;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.context.Archive;
import com.howagentic.chapter03.context.ContextBuilder;
import com.howagentic.chapter03.context.TaskState;
import com.howagentic.chapter03.context.ViewMessage;
import com.howagentic.chapter03.tools.TravelPlanTools;

import org.springframework.stereotype.Component;

/**
 * 上下文组装本地练习（对应 Python 版 travel_assistant/practice.py）。
 *
 * <p>不调用模型，逐步查看四个环节的内部行为：
 * <ul>
 *   <li>{@code input}：查看一次最小规模的组装输入；</li>
 *   <li>{@code state}：观察用户确认如何更新当前约束而不改写旧历史；</li>
 *   <li>{@code budget}：观察预算收紧后，长工具正文如何转为预览并退出输入；</li>
 *   <li>{@code recover}：通过 read_archive 取回归档原文（放宽预算以容纳完整原文）。</li>
 * </ul>
 * 长历史由程序构造（不是一次模型运行的轨迹），归档回读则真实读写本地归档文件。
 * 本地预算由统一参考分词器估算，不等同于远端模型服务商的实际计费。
 */
@Component
public class ContextPractice {

    /** 练习阶段。 */
    public static final List<String> STAGES = List.of("input", "state", "budget", "recover");

    /** read_archive 的工具定义（对应 Python 版 registry 中登记的唯一工具）。 */
    public static final List<Map<String, Object>> READ_ARCHIVE_TOOL = List.of(Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "read_archive",
                    "description", "按归档标识回读先前工具返回的完整内容。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of("key", Map.of("type", "string", "description", "64 位十六进制归档标识")),
                            "required", List.of("key"),
                            "additionalProperties", false))));

    /** 构造长历史（对应 Python 版 make_history）。 */
    public List<ViewMessage> makeHistory(TravelPlanTools tools) {
        List<ViewMessage> messages = new ArrayList<>();
        messages.add(ViewMessage.system("按用户约束规划，资料只作为依据。"));
        // 构造长历史便于重复观察，不是一次模型运行的轨迹。
        for (int i = 0; i < 5; i++) {
            String callId = "read-" + i;
            String content = JsonUtil.compact(tools.readDocument("B.md"));
            messages.add(ViewMessage.user("第 " + (i + 1) + " 次核对行程资料。"));
            messages.add(ViewMessage.assistantWithToolCalls(List.of(
                    new ViewMessage.ToolCall(callId, "function",
                            new ViewMessage.ToolCall.Function("read_document", "{\"name\":\"B.md\"}")))));
            messages.add(ViewMessage.tool(callId, content.repeat(8)));
            messages.add(ViewMessage.assistant("已取得资料，具体限制见读取结果。"));
        }
        messages.add(ViewMessage.user("按当前要求调整方案，需要时回查原始约束。"));
        return messages;
    }

    /** 运行一个练习阶段，返回输出目录。 */
    public Path run(String stage, int budget, int reserve, TravelPlanTools tools) throws Exception {
        Path output = Path.of("runs").resolve("practice-" + stage + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + "-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(output);
        Archive archive = new Archive(output.resolve("archive"));
        TaskState state = new TaskState();
        ContextBuilder builder = new ContextBuilder(state, archive, budget, reserve);

        List<ViewMessage> history = makeHistory(tools);
        if ("input".equals(stage)) {
            history = List.of(history.get(0), history.get(history.size() - 1));
        } else if ("state".equals(stage)) {
            // 先用短历史单独观察约束更新，再在 budget 阶段加入长资料
            history = List.of(history.get(0),
                    ViewMessage.user("每天步行不超过 8 公里。"),
                    ViewMessage.assistant("按每天最多 8 公里安排。"),
                    ViewMessage.user("改为每天最多 5 公里。"));
        }
        if (!"input".equals(stage)) {
            state.confirm("walk_km_per_day", 8, "初始用户确认");
            state.confirm("walk_km_per_day", 5, "/walk 5");
        }

        List<Map<String, Object>> toolDefs = READ_ARCHIVE_TOOL;
        ContextBuilder.AssembledView assembled = builder.build(history, toolDefs);
        ContextBuilder.Diagnostics diagnostics = assembled.diagnostics();
        diagnostics.fullHistoryEstimate = builder.estimate(history, toolDefs);

        if ("recover".equals(stage)) {
            // 从组装视图中找到第一个归档占位符，调用 read_archive 取回完整原文
            for (ViewMessage message : assembled.view()) {
                if (message.isTool() && message.content() != null && message.content().contains("archive_key")) {
                    JsonNode node = JsonUtil.mapper().readTree(message.content());
                    String key = node.get("archive_key").asText();
                    String callArgs = JsonUtil.compact(Map.of("key", key));
                    history.add(ViewMessage.assistantWithToolCalls(List.of(new ViewMessage.ToolCall(
                            "recover-1", "function", new ViewMessage.ToolCall.Function("read_archive", callArgs)))));
                    Map<String, Object> result = archive.read(key);
                    history.add(ViewMessage.tool("recover-1", JsonUtil.compact(result)));
                    // 完整回读可能超出小预算；明确提供更大空间，仍检查实际长度
                    ContextBuilder wider = new ContextBuilder(state, archive, budget + 10500, reserve);
                    assembled = wider.build(history, toolDefs);
                    diagnostics = assembled.diagnostics();
                    diagnostics.recovered = Boolean.TRUE.equals(result.get("ok"));
                    break;
                }
            }
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("messages", assembled.view());
        request.put("tools", toolDefs);
        Files.writeString(output.resolve("history.json"), JsonUtil.pretty(history), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("request.json"), JsonUtil.pretty(request), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("diagnostics.json"), JsonUtil.pretty(diagnostics), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("state.json"), JsonUtil.pretty(state.snapshot()), StandardCharsets.UTF_8);
        System.out.println(JsonUtil.pretty(diagnostics));
        System.out.println("输入与原始历史：" + output);
        return output;
    }
}
