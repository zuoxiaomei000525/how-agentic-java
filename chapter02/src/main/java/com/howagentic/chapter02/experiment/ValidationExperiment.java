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
 * 实验 2-1：参数检查与版本冲突（无需模型）。
 *
 * <p>对应 Python 版 2-1_validation_update/run_experiment.py，直接用旅行助手的
 * ToolRegistry 与行程保存工具，对比两种拒绝情形：
 * <ol>
 *   <li>参数格式不符合 Schema（text 传数值）→ 直接拒绝且原文件未受影响；</li>
 *   <li>参数格式合法但携带过期版本 → version_conflict 拒绝覆盖；</li>
 *   <li>重新读取最新内容合并后再提交 → 保存成功。</li>
 * </ol>
 * 在临时目录真实写入行程文件，产出 result.json、experience.html 与 itinerary.md。
 */
public class ValidationExperiment {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 运行实验，root 为输出目录（会真实写入 itinerary.md）。 */
    public void run(Path root) throws Exception {
        ToolRegistry registry = new ToolRegistry(16);
        PlanTools.register(registry, root);

        // 1. 首次保存（新建传 missing）。
        Map<String, Object> first = invoke(registry, "save_plan",
                Map.of("name", "itinerary.md", "text", "上午参观，下午散步。", "expected_version", "missing"));
        byte[] before = Files.readAllBytes(root.resolve("itinerary.md"));

        // 2. 参数格式校验：text 传数值 42，Schema 要求字符串 → 拒绝且文件未受影响。
        Map<String, Object> invalid = invoke(registry, "save_plan",
                Map.of("name", "itinerary.md", "text", 42, "expected_version", first.get("version")));
        assertFalse(invalid);
        assertEqualBytes(before, Files.readAllBytes(root.resolve("itinerary.md")));

        // 3. 在旧版本被读出后，用户先完成了另一项修改（返程要求）。
        Map<String, Object> peer = invoke(registry, "save_plan",
                Map.of("name", "itinerary.md", "text", "上午参观，16:00 前返程。", "expected_version", first.get("version")));

        // 4. 携带旧版本提交修改 → 版本校验拒绝覆盖。
        Map<String, Object> stale = invoke(registry, "save_plan",
                Map.of("name", "itinerary.md", "text", "下午改为室内活动。", "expected_version", first.get("version")));
        require(stale.get("error") != null && "version_conflict".equals(stale.get("error")));

        // 5. 重新读取最新内容，合并后再提交。
        Map<String, Object> latest = invoke(registry, "read_plan", Map.of("name", "itinerary.md"));
        require(peer.get("version").equals(latest.get("version")));
        Map<String, Object> fixed = invoke(registry, "save_plan",
                Map.of("name", "itinerary.md", "text", "上午参观，下午改为室内活动，16:00 前返程。",
                        "expected_version", latest.get("version")));
        Map<String, Object> after = invoke(registry, "read_plan", Map.of("name", "itinerary.md"));
        require(Boolean.TRUE.equals(fixed.get("ok")));
        require(after.get("text") != null && after.get("text").toString().contains("16:00"));

        // 报告与产物。
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("invalid_parameters", invalid);
        report.put("stale_write", stale);
        report.put("fresh_read", latest);
        report.put("revised", after);
        report.put("events", registry.events().stream()
                .map(e -> Map.of("tool", e.tool(), "result", e.result())).toList());

        Files.writeString(root.resolve("itinerary.md"), after.get("text").toString());
        ExperienceReport.writeReport(root, "行程修改：冲突与合并", java.util.List.of(
                new ExperienceReport.Panel("用户先补充的要求", latest.get("text").toString(),
                        "参数格式校验拒绝数值正文；版本校验拒绝过期修改。",
                        Map.of("invalid_parameters", invalid, "stale_write", stale)),
                new ExperienceReport.Panel("重新读取后的合并", after.get("text").toString(),
                        "版本一致只代表修改依据未过期，并不保证写入内容本身满足业务要求。",
                        report)));
        Files.writeString(root.resolve("result.json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        System.out.println("打开结果页：" + root.resolve("experience.html"));
        System.out.println("格式校验拒绝数值正文；版本校验拒绝过期修改；重新读取后保留了返程要求。");
        System.out.println("实际读写结果：" + root.resolve("result.json"));
    }

    /** 序列化参数并执行工具（对应 Python 版 invoke：json.dumps(arguments) 后 execute）。 */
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

    private static void assertFalse(Map<String, Object> result) {
        require(result.get("ok") == null || !Boolean.TRUE.equals(result.get("ok")));
    }

    private static void assertEqualBytes(byte[] a, byte[] b) {
        require(java.util.Arrays.equals(a, b));
    }
}
