package com.howagentic.chapter02.experiment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter02.agent.AgentLoop;
import com.howagentic.chapter02.agent.Harness;
import com.howagentic.chapter02.core.AgentConfig;
import com.howagentic.chapter02.core.ToolRegistry;
import com.howagentic.chapter02.report.ExperienceReport;
import com.howagentic.chapter02.tools.MapTools;

/**
 * 路线规划实验：在同一旅行助手中查询真实路线，比较技能或工具加载方式。
 *
 * <p>对应 Python 版 travel_assistant/route_experiment.py，三种模式共用：
 * <ul>
 *   <li>mode=route：单组「地图查询」（实验 2-3）；</li>
 *   <li>mode=skill：两组对照「未加载技能 / 按需加载技能」（实验 2-4）；</li>
 *   <li>mode=discovery：两组对照「全部工具定义 / 按需发现工具」（实验 2-5）。</li>
 * </ul>
 * 每组使用独立输出子目录（1/、2/），共用同一套地图工具、任务与主循环，
 * 仅切换 Skill / Discovery 开关。地图服务在本模块为本地模拟实现（MapTools）。
 */
public class RouteExperiment {

    /** 与 Python 版 route_experiment.TASK 一致。 */
    public static final String TASK = """
            查询杭州龙翔桥地铁站、断桥残雪、平湖秋月的准确地点，按这个顺序查询两段步行路线。
            列出各段起终点、距离、预计时间和总距离，标明数据来源。保存 itinerary.md 并回读。
            只使用地图与文件工具，不查网页，不需要读取 A.md、B.md。
            """;

    /** 与 Python 版 route_experiment.CHECK_TASK 一致（带三公里步行上限）。 */
    public static final String CHECK_TASK = TASK + " 本次步行上限为三公里；保留龙翔桥出发和断桥，若超限可以删去最后一站，重新核对并保留改前改后对照。";

    /** 一个对照组：标签 + 是否启用 Skill / Discovery。 */
    record Variant(String label, boolean skill, boolean discovery) {
    }

    /** 运行 route / skill / discovery 三种实验模式。 */
    public void run(String mode, AgentLoop loop, Harness harness, AgentConfig baseConfig) throws Exception {
        List<Variant> variants = switch (mode) {
            case "route" -> List.of(new Variant("地图查询", false, false));
            case "skill" -> List.of(new Variant("未加载技能", false, false),
                    new Variant("按需加载技能", true, false));
            case "discovery" -> List.of(new Variant("全部工具定义", true, false),
                    new Variant("按需发现工具", true, true));
            default -> throw new IllegalArgumentException("未知模式：" + mode);
        };
        // skill 模式使用带三公里上限的检查任务，route/discovery 使用普通任务。
        String task = "skill".equals(mode) ? CHECK_TASK : TASK;
        boolean anyError = false;

        Path output = baseConfig.outputDir().isEmpty()
                ? Path.of("./runs")
                : Path.of(baseConfig.outputDir());
        output = output.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        Files.createDirectories(output);

        List<ExperienceReport.Panel> panels = new ArrayList<>();
        for (int i = 0; i < variants.size(); i++) {
            Variant variant = variants.get(i);
            Path folder = output.resolve(String.valueOf(i + 1));
            Files.createDirectories(folder);

            AgentConfig config = baseConfig
                    .withTaskAndBudgets(task, 20, 32)
                    .withPlugins(new AgentConfig.Plugins(false, variant.skill(), variant.discovery(), true));

            String error = null;
            String answer;
            try {
                answer = harness.runAgent(loop, config, folder);
            } catch (Exception e) {
                answer = "本组未完成，不能作为成功结果。";
                error = ExperienceReport.errorKind(e);
                anyError = true;
            }
            Files.writeString(folder.resolve("answer.md"), answer);

            Path plan = folder.resolve("itinerary.md");
            String text = Files.exists(plan) ? Files.readString(plan) : answer;
            String note = error != null ? "本组停止：" + error
                    : "请核对实际路线、距离及约束；完成回复不等于核验通过。";

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("answer", answer);
            details.put("history", readMessages(folder));
            details.put("error", error);
            panels.add(new ExperienceReport.Panel(variant.label(), text, note, details));
            ExperienceReport.writeReport(output, "旅行路线与行程检查", panels);
        }
        System.out.println("打开结果页：" + output.resolve("experience.html"));
        if (anyError) {
            throw new IllegalStateException("存在未完成的对照组，详见 experience.html");
        }
    }

    /** 地图连接检查（对应 route_experiment 的 --check）：只查一个地点，不调用模型。 */
    public void checkMaps() {
        ToolRegistry registry = new ToolRegistry(32);
        MapTools.register(registry);
        String result = registry.execute("maps_text_search",
                "{\"keywords\": \"龙翔桥\", \"city\": \"杭州\"}");
        System.out.println(result);
        Map<?, ?> parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                .convertValue(parse(result), Map.class);
        if (!Boolean.TRUE.equals(parsed.get("ok"))) {
            throw new IllegalStateException("地点查询未成功，请检查模拟地图服务");
        }
    }

    private Object parse(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Object.class);
        } catch (Exception e) {
            throw new IllegalStateException("结果解析失败", e);
        }
    }

    private List<Map<String, Object>> readMessages(Path folder) {
        Path file = folder.resolve("messages.json");
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                    java.nio.file.Files.readAllBytes(file),
                    new com.fasterxml.jackson.databind.ObjectMapper().getTypeFactory()
                            .constructCollectionType(List.class, Map.class));
        } catch (Exception e) {
            return List.of();
        }
    }
}
