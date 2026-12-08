package com.howagentic.chapter02.experiment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.howagentic.chapter02.core.ToolRegistry;
import com.howagentic.chapter02.report.ExperienceReport;
import com.howagentic.chapter02.tools.PlanTools;

/**
 * 实验 2-2：未知结果与回读恢复（无需模型）。
 *
 * <p>对应 Python 版 2-2_result_recovery/run_experiment.py：保存请求没有收到成功
 * 响应，并不代表文件没有写入。本实验真实写入完成后人为丢弃一次返回结果，
 * 再对比「按原参数直接重试（版本冲突）」与「调用 read_plan 回读真实状态」。
 *
 * <p>注入的异常仅用于模拟响应在返回途中丢失，并不构建远程网络服务。
 * 恢复流程完全复用既有 read_plan / save_plan，行动循环无需增加特殊分支。
 */
public class RecoveryExperiment {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 运行实验，root 为输出目录。 */
    public void run(Path root) throws Exception {
        ToolRegistry registry = new ToolRegistry(16);
        PlanTools.register(registry, root);

        // 替换 save_plan：保存真实发生，但抛异常模拟「结果没有返回」。
        ToolRegistry.Handler original = registry.getHandler("save_plan");
        registry.replaceHandler("save_plan", arguments -> {
            // 保存真实发生；异常只模拟反馈在返回途中丢失，不模拟网络服务。
            Map<String, Object> result = original.apply(arguments);
            registry.replaceHandler("save_plan", original);
            throw new RuntimeException("实验注入：保存结果没有返回");
        });

        Map<String, Object> arguments = Map.of(
                "name", "itinerary.md", "text", "第二天 16:00 前返程。", "expected_version", "missing");

        // 1. 首次调用：接口返回失败（工具已经实际保存文件）。
        Map<String, Object> unknown = invoke(registry, "save_plan", arguments);
        require(unknown.get("ok") == null || !Boolean.TRUE.equals(unknown.get("ok")));

        // 2. 按原参数直接重试：触发版本冲突。
        Map<String, Object> retried = invoke(registry, "save_plan", arguments);
        require(retried.get("error") != null && "version_conflict".equals(retried.get("error")));

        // 3. 回读：确认预期内容已经落盘。
        Map<String, Object> observed = invoke(registry, "read_plan", Map.of("name", "itinerary.md"));
        require(Boolean.TRUE.equals(observed.get("exists")));
        require(observed.get("text") != null && observed.get("text").equals(arguments.get("text")));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("first_feedback", unknown);
        report.put("blind_retry", retried);
        report.put("readback", observed);
        report.put("desired_state_reached", observed.get("text").equals(arguments.get("text")));
        report.put("events", registry.events().stream()
                .map(e -> Map.of("tool", e.tool(), "result", e.result())).toList());

        Files.writeString(root.resolve("itinerary.md"), observed.get("text").toString());
        ExperienceReport.writeReport(root, "保存没有反馈，文件是否已经改变？", java.util.List.of(
                new ExperienceReport.Panel("第一次收到的反馈", String.valueOf(unknown.get("error")),
                        "工具已经实际保存文件，这里故意丢掉返回结果。",
                        Map.of("blind_retry", retried)),
                new ExperienceReport.Panel("回读得到的实际文件", observed.get("text").toString(),
                        "只有完成回读，调用方才能确认预期内容已经落盘。", report)));
        Files.writeString(root.resolve("result.json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        System.out.println("打开结果页：" + root.resolve("experience.html"));
        System.out.println("第一次反馈失败，但文件已经保存。原参数重试发生版本冲突，回读确认目标状态已经达到。");
        System.out.println("结果：" + root.resolve("result.json"));
    }

    private Map<String, Object> invoke(ToolRegistry registry, String name, Map<String, Object> arguments) throws Exception {
        String json = MAPPER.writeValueAsString(arguments);
        String result = registry.execute(name, json);
        return MAPPER.readValue(result, MAPPER.getTypeFactory()
                .constructMapType(LinkedHashMap.class, String.class, Object.class));
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalStateException("实验断言失败，请检查工具行为");
        }
    }
}
