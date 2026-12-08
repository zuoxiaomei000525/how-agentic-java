package com.howagentic.chapter07.lab;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter07.TownConfig;
import com.howagentic.chapter07.component.CheckerRunner;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.World;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 7-2：把核对方法写成程序（对应 Python 版 7-2_program_evolution/run.py）。
 *
 * <p>命令：
 * <ul>
 *   <li>{@code generate}——真实 API 生成一份 Java 核对组件候选并检查（每次只生成一份）；</li>
 *   <li>{@code check}——检查自己修改的源码，不调用模型（--source）；</li>
 *   <li>{@code use}——真实新任务调用已验证组件，环境独立验收（--gate [--skill] [--require-check]）。</li>
 * </ul>
 * 生成的组件是 {@code GeneratedChecker} 类（单一 {@code check(plan, task)} 方法），
 * 由 {@link CheckerRunner} 运行时编译并对照「开发样例 → 验证样例」两级检查。
 */
@Component
public class ProgramEvolutionLab {

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final TownConfig config;

    public ProgramEvolutionLab(ObjectProvider<ChatModel> chatModelProvider, TownConfig config) {
        this.chatModelProvider = chatModelProvider;
        this.config = config;
    }

    public void run(ApplicationArguments args) {
        String command = LabArgs.opt(args, "command");
        if (command == null) {
            throw new IllegalArgumentException("实验 7-2 需要 --command=generate|check|use");
        }
        try {
            switch (command) {
                case "generate" -> generate(args);
                case "check" -> check(args);
                case "use" -> use(args);
                default -> throw new IllegalArgumentException("未知命令：" + command);
            }
        } catch (Exception error) {
            System.err.println("未完成：" + error.getMessage());
        }
    }

    private void generate(ApplicationArguments args) {
        Path workspace = workspace(args);
        String skillArg = LabArgs.opt(args, "skill");
        String feedbackArg = LabArgs.opt(args, "feedback");
        String skill = skillArg != null ? JsonUtil.textFile(Path.of(skillArg)) : "";
        Path feedbackPath = feedbackArg != null
                ? LabCore.reportPath(workspace, Path.of(feedbackArg)) : null;
        LabCore.run(workspace, "program-generate", settings(), op -> {
            String source = propose(op, skill, feedbackPath);
            Map<String, Object> gate = check(op, source);
            System.out.println("检查：" + (Boolean.TRUE.equals(gate.get("passed"))
                    ? "通过" : "未通过，开发反馈已保留"));
        });
    }

    /** 生成一份候选（对应 Python 版 propose）。 */
    private String propose(LabCore.Operation op, String skill, Path feedbackPath) {
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("rules", World.mission(1, null).get("rules"));
        material.put("schema_example", World.mission(1, null));
        material.put("skill", skill);
        if (feedbackPath != null) {
            String source = JsonUtil.textFile(feedbackPath.getParent().resolve("checker.java"));
            Map<String, Object> feedback = JsonUtil.readMap(feedbackPath);
            if (!"development".equals(feedback.get("phase"))) {
                throw new IllegalArgumentException("修订只接收开发反馈；验证记录不能冒充开发材料");
            }
            Map<String, Object> previous = new LinkedHashMap<>();
            previous.put("source", source);
            previous.put("feedback", feedback);
            material.put("previous", previous);
        }
        Map<String, Object> proposal = op.object(
                "生成纯函数 check(plan, task)，返回 bool，完整检查所提供的规则。"
                        + "返回 source 与 explanation。"
                        + "源码必须是 public class GeneratedChecker，内含唯一方法 public boolean check(Map plan, Map task)；"
                        + "不导入包或仅 import java.util.*;，禁止注解、lambda、stream、反射、进程、线程与对象构造。"
                        + "可用 if/for/try/catch、字典 get、整数运算与比较，内置方法限 len/min/max/sum/int/bool/str/isinstance/dict/list/type。"
                        + "plan 字段为 place, guests, start, end, lanterns, chairs, speakers, volume。"
                        + "数量和时间必须为非负整数，bool 不算整数，缺字段或异常返回 false。"
                        + "规则来自 task，每次重新读取，不写死本任务答案。若有开发反馈，根据它修订。",
                material);
        op.save("proposal.json", proposal);
        Object sourceValue = proposal.get("source");
        if (!(sourceValue instanceof String)) {
            throw new IllegalArgumentException("候选缺少 source");
        }
        String source = ((String) sourceValue).strip();
        op.text("checker.java", source);
        Path draft = op.draft("checker.java", source);
        System.out.println("可修改的源码：" + draft);
        return source;
    }

    private void check(ApplicationArguments args) {
        String sourceArg = LabArgs.opt(args, "source");
        if (sourceArg == null) {
            throw new IllegalArgumentException("check 需要 --source 指向源码文件");
        }
        Path workspace = workspace(args);
        LabCore.run(workspace, "program-check", settings(), op -> {
            Map<String, Object> gate = check(op, JsonUtil.textFile(Path.of(sourceArg)));
            System.out.println("检查：" + (Boolean.TRUE.equals(gate.get("passed")) ? "通过" : "未通过"));
        });
    }

    /** 两级检查：开发样例 → 验证样例（对应 Python 版 check）。 */
    private Map<String, Object> check(LabCore.Operation op, String source) {
        source = source.strip();
        op.text("checker.java", source);
        Map<String, Object> development = evaluate(source, World.checkerCases());
        development.put("phase", "development");
        op.save("development.json", development);
        Map<String, Object> validation;
        if (Boolean.TRUE.equals(development.get("passed"))) {
            validation = evaluate(source, validationCases());
            validation.put("phase", "validation");
            op.save("validation.json", validation);
        } else {
            validation = new LinkedHashMap<>();
            validation.put("passed", false);
            validation.put("not_run", true);
        }
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("passed", Boolean.TRUE.equals(development.get("passed"))
                && Boolean.TRUE.equals(validation.get("passed")));
        gate.put("source_sha256", JsonUtil.sha256(source));
        gate.put("meaning", "这些规则样例上的通过，不代表任意输入正确；继续修订后需另留新任务作最终评价。");
        op.save("gate.json", gate);
        List<String> lines = new ArrayList<>();
        lines.add("检查结果");
        lines.add("");
        lines.add("| 样例 | 有效方案 | 违规方案 | 误拒绝 | 漏检 | 执行失败 |");
        lines.add("|---|---:|---:|---:|---:|---:|");
        for (Object[] pair : List.of(
                new Object[]{"开发", development}, new Object[]{"验证", validation})) {
            String label = (String) pair[0];
            Map<String, Object> report = JsonUtil.castMap(pair[1]);
            if (report.containsKey("valid_cases")) {
                lines.add("| " + label + " | "
                        + report.get("valid_cases") + " | " + report.get("invalid_cases") + " | "
                        + report.get("false_rejections") + " | " + report.get("missed_violations") + " | "
                        + report.get("execution_failures") + " |");
            }
        }
        lines.add("");
        lines.add(Boolean.TRUE.equals(gate.get("passed")) ? "可以进入实际任务。" : "尚不可采用，查看反馈后修订。");
        lines.add(String.valueOf(gate.get("meaning")));
        op.text("RESULTS.md", String.join("\n", lines) + "\n");
        return gate;
    }

    /** 评估组件在一组样例上的表现（对应 Python 版 evaluate）。 */
    private Map<String, Object> evaluate(String source, List<World.Case> cases) {
        List<Map<String, Object>> inputs = new ArrayList<>();
        for (World.Case item : cases) {
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("plan", item.plan());
            input.put("task", item.task());
            inputs.add(input);
        }
        List<Boolean> actual;
        String error = null;
        try {
            actual = CheckerRunner.runMany(source, inputs);
        } catch (Exception e) {
            actual = new ArrayList<>();
            for (int i = 0; i < cases.size(); i++) {
                actual.add(null);
            }
            error = e.getClass().getSimpleName();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int valid = 0;
        int invalid = 0;
        int falseRejections = 0;
        int missedViolations = 0;
        int executionFailures = 0;
        boolean allMatch = true;
        for (int i = 0; i < cases.size(); i++) {
            Map<String, Object> grade = World.checkPlan(cases.get(i).plan(), cases.get(i).task());
            boolean expected = Boolean.TRUE.equals(grade.get("ok"));
            Boolean got = actual.get(i);
            if (!Boolean.valueOf(expected).equals(got)) {
                allMatch = false;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("case", cases.get(i).name());
            row.put("expected", expected);
            row.put("actual", got);
            row.put("feedback", grade.get("errors"));
            row.put("plan", cases.get(i).plan());
            row.put("task", cases.get(i).task());
            rows.add(row);
            if (expected) {
                valid++;
                if (Boolean.FALSE.equals(got)) {
                    falseRejections++;
                }
            } else {
                invalid++;
                if (Boolean.TRUE.equals(got)) {
                    missedViolations++;
                }
            }
            if (got == null) {
                executionFailures++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("passed", error == null && allMatch);
        result.put("error_type", error);
        result.put("valid_cases", valid);
        result.put("invalid_cases", invalid);
        result.put("false_rejections", falseRejections);
        result.put("missed_violations", missedViolations);
        result.put("execution_failures", executionFailures);
        result.put("cases", rows);
        return result;
    }

    /** 验证样例：新任务数值，检查时公开而非隐藏基准（对应 Python 版 validation_cases）。 */
    private List<World.Case> validationCases() {
        List<World.Case> cases = new ArrayList<>();
        for (String kind : List.of("river", "square", "library")) {
            Map<String, Object> task = LabCore.newTask(kind, "quiet");
            Map<String, Object> plan = World.samplePlan(task);
            cases.add(new World.Case(kind + "-valid", plan, task));
            Map<String, Object> tight = JsonUtil.deepCopy(task);
            int watts = (Integer) plan.get("lanterns") * 2 + (Integer) plan.get("speakers") * 30;
            JsonUtil.castMap(tight.get("venue")).put("power_limit", watts - 1);
            cases.add(new World.Case(kind + "-power", plan, tight));
            Map<String, Object> missing = JsonUtil.deepCopy(plan);
            missing.remove("chairs");
            cases.add(new World.Case(kind + "-missing", missing, task));
        }
        return cases;
    }

    private void use(ApplicationArguments args) {
        String gateArg = LabArgs.opt(args, "gate");
        if (gateArg == null) {
            throw new IllegalArgumentException("use 需要 --gate 指向 gate.json");
        }
        Path workspace = workspace(args);
        boolean requireCheck = LabArgs.flag(args, "require-check");
        String skillArg = LabArgs.opt(args, "skill");
        String skill = skillArg != null ? JsonUtil.textFile(Path.of(skillArg)) : "";
        LabCore.run(workspace, "program-use", settings(), op -> {
            Path gatePath = LabCore.reportPath(workspace, Path.of(gateArg));
            Map<String, Object> gate = JsonUtil.readMap(gatePath);
            String source = JsonUtil.textFile(gatePath.getParent().resolve("checker.java"));
            if (!Boolean.TRUE.equals(gate.get("passed"))
                    || !JsonUtil.sha256(source).equals(gate.get("source_sha256"))) {
                throw new IllegalArgumentException("组件未通过或已被改写，请先重新 check");
            }
            op.save("delivery-policy.json", Map.of("require_checked_plan", requireCheck));
            Map<String, Object> result = LabCore.execute(op, LabCore.newTask("square", null),
                    skill, source, "task", requireCheck);
            System.out.println("实际交付：" + (Boolean.TRUE.equals(result.get("passed")) ? "通过" : "未通过"));
            Map<String, Object> observed = JsonUtil.castMap(result.get("observed"));
            System.out.println("组件是否核对同一交付方案：" + observed.get("component_checked_delivery"));
        });
    }

    private Path workspace(ApplicationArguments args) {
        String workspace = LabArgs.opt(args, "workspace");
        return Path.of(workspace != null ? workspace : config.getWorkspaceDir());
    }

    private LabCore.Settings settings() {
        return new LabCore.Settings(chatModelProvider.getIfAvailable(),
                config.getBaseUrl(), config.getModel(), config.getCallCap(),
                config.getSourceDirPath(), config.getRunsDirPath());
    }
}
