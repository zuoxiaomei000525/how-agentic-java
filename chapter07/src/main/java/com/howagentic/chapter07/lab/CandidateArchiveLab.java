package com.howagentic.chapter07.lab;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter07.TownConfig;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.CandidateArchive;
import com.howagentic.chapter07.town.SkillLibrary;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 7-3：用途确认与版本更新（对应 Python 版 7-3_candidate_archive/run.py）。
 *
 * <p>命令：
 * <ul>
 *   <li>{@code prepare}——保存原版与用途确认（--skill 或 --journey，--choice quiet|story）；</li>
 *   <li>{@code propose}——API 生成局部说明，输出可编辑 candidate.md；</li>
 *   <li>{@code compare}——广场 + 图书馆的新旧用途比较（--candidate）；</li>
 *   <li>{@code adopt}——核验通过后采用候选（--report 指向 comparison.json）；</li>
 *   <li>{@code switch}——切换采用版本（--version）；</li>
 *   <li>{@code show}——查看已确认用途和下次任务将收到的手册（不调用模型）；</li>
 *   <li>{@code use}——让当前采用版本实际处理一项新委托（--place square|library）。</li>
 * </ul>
 */
@Component
public class CandidateArchiveLab {

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final TownConfig config;

    public CandidateArchiveLab(ObjectProvider<ChatModel> chatModelProvider, TownConfig config) {
        this.chatModelProvider = chatModelProvider;
        this.config = config;
    }

    public void run(ApplicationArguments args) {
        String command = LabArgs.opt(args, "command");
        if (command == null) {
            throw new IllegalArgumentException("实验 7-3 需要 --command=prepare|propose|compare|adopt|switch|show|use");
        }
        try {
            switch (command) {
                case "prepare" -> prepare(args);
                case "propose" -> propose(args);
                case "compare" -> compare(args);
                case "adopt" -> adopt(args);
                case "switch" -> switchVersion(args);
                case "show" -> show(args);
                case "use" -> use(args);
                default -> throw new IllegalArgumentException("未知命令：" + command);
            }
        } catch (Exception error) {
            System.err.println("未完成：" + error.getMessage());
        }
    }

    private void prepare(ApplicationArguments args) {
        String skillArg = LabArgs.opt(args, "skill");
        String journeyArg = LabArgs.opt(args, "journey");
        String choice = LabArgs.opt(args, "choice");
        // --skill 与 --journey 二选一
        if ((skillArg == null) == (journeyArg == null)) {
            throw new IllegalArgumentException("prepare 需要 --skill 或 --journey 之一");
        }
        if (choice == null || !("quiet".equals(choice) || "story".equals(choice))) {
            throw new IllegalArgumentException("prepare 需要 --choice=quiet|story");
        }
        Path workspace = workspace(args);
        String baseline = skillArg != null
                ? JsonUtil.textFile(Path.of(skillArg))
                : SkillLibrary.skillFromJourney(journeyArg, config.getRunsDirPath());
        LabCore.run(workspace, "scope-prepare", settings(), op -> {
            CandidateArchive.prepare(workspace, op, baseline, choice);
            System.out.println("原版与用途已保存。");
        });
    }

    private void propose(ApplicationArguments args) {
        Path workspace = workspace(args);
        LabCore.run(workspace, "scope-propose", settings(), op -> {
            Path draft = CandidateArchive.propose(op);
            System.out.println("可修改的候选：" + draft);
        });
    }

    private void compare(ApplicationArguments args) {
        String candidateArg = LabArgs.opt(args, "candidate");
        if (candidateArg == null) {
            throw new IllegalArgumentException("compare 需要 --candidate 指向候选技能文本");
        }
        Path workspace = workspace(args);
        String candidate = JsonUtil.textFile(Path.of(candidateArg));
        LabCore.run(workspace, "scope-compare", settings(), op -> {
            Map<String, Object> report = evaluate(op, candidate);
            System.out.println("采用条件：" + (Boolean.TRUE.equals(report.get("compatible"))
                    ? "满足，可自行决定是否采用" : "不满足，继续使用当前版本"));
        });
    }

    /** 范围检查 + 新旧用途配对比较（对应 Python 版 evaluate）。 */
    private Map<String, Object> evaluate(LabCore.Operation op, String candidate) {
        CandidateArchive.Context context = CandidateArchive.context(op.root());
        String baseline = context.baseline();
        if (!CandidateArchive.scopeCheck(baseline, candidate)) {
            op.text("candidate.md", candidate);
            op.save("scope-review.json", Map.of("passed", false));
            throw new IllegalArgumentException("候选须保留原通用步骤，仅在“仅限图书馆”下补充；候选已保留");
        }
        op.save("scope-review.json", Map.of("passed", true,
                "meaning", "宿主保证原文未变；实际行为由新任务检查"));
        Map<String, Object> report = LabCore.compare(op, baseline, candidate,
                List.of(LabCore.newTask("square", null), LabCore.newTask("library", context.choice())));
        report.put("choice", context.choice());
        op.save("comparison.json", report);
        StringBuilder table = new StringBuilder();
        table.append("| 场地 | 手册 | 音箱数 | 音量 | 交付 |\n");
        table.append("| --- | --- | ---: | ---: | --- |\n");
        for (Map<String, Object> row : JsonUtil.castMapList(report.get("rows"))) {
            Map<String, Object> plan = row.get("plan") instanceof Map<?, ?> map
                    ? JsonUtil.castMap(map) : Map.of();
            String place = "lab-square".equals(row.get("task")) ? "广场" : "图书馆";
            String version = "baseline".equals(row.get("condition")) ? "原版" : "候选";
            table.append("| ").append(place).append(" | ").append(version).append(" | ")
                    .append(plan.getOrDefault("speakers", "—")).append(" | ")
                    .append(plan.getOrDefault("volume", "—")).append(" | ")
                    .append(Boolean.TRUE.equals(row.get("passed")) ? "通过" : "未交付").append(" |\n");
        }
        String summary;
        try {
            summary = Files.readString(op.folder().resolve("RESULTS.md"));
        } catch (Exception e) {
            summary = "";
        }
        op.text("RESULTS.md", summary + "\n" + table + "\n");
        System.out.print(table);
        return report;
    }

    private void adopt(ApplicationArguments args) {
        String reportArg = LabArgs.opt(args, "report");
        if (reportArg == null) {
            throw new IllegalArgumentException("adopt 需要 --report 指向 comparison.json");
        }
        Path workspace = workspace(args);
        LabCore.run(workspace, "scope-adopt", settings(), op -> {
            Path reportPath = LabCore.reportPath(workspace, Path.of(reportArg));
            String version = CandidateArchive.adopt(workspace, op, reportPath);
            System.out.println("已采用：" + version);
        });
    }

    private void switchVersion(ApplicationArguments args) {
        String versionArg = LabArgs.opt(args, "version");
        if (versionArg == null) {
            throw new IllegalArgumentException("switch 需要 --version");
        }
        Path workspace = workspace(args);
        LabCore.run(workspace, "scope-switch", settings(), op -> {
            CandidateArchive.switchVersion(workspace, op, versionArg);
            System.out.println("当前版本：" + versionArg + "；已发生的执行与确认保留。");
        });
    }

    private void show(ApplicationArguments args) {
        Path workspace = workspace(args);
        Map.Entry<String, String> current = CandidateArchive.currentSkill(workspace);
        String choice = String.valueOf(JsonUtil.readMap(workspace.resolve("confirmed.json")).get("choice"));
        System.out.println("图书馆用途：" + ("quiet".equals(choice) ? "灯下静读" : "轻声故事会"));
        System.out.println("下次使用的版本：" + current.getKey() + "\n\n" + current.getValue());
    }

    private void use(ApplicationArguments args) {
        String placeArg = LabArgs.opt(args, "place");
        if (placeArg == null || !("square".equals(placeArg) || "library".equals(placeArg))) {
            throw new IllegalArgumentException("use 需要 --place=square|library");
        }
        Path workspace = workspace(args);
        LabCore.run(workspace, "scope-use", settings(), op -> {
            Map.Entry<String, String> current = CandidateArchive.currentSkill(workspace);
            String choice = CandidateArchive.context(workspace).choice();
            Map<String, Object> result = LabCore.execute(op,
                    LabCore.newTask(placeArg, choice), current.getValue(), null, "task", false);
            System.out.println("采用 " + current.getKey() + "："
                    + (Boolean.TRUE.equals(result.get("passed")) ? "交付通过" : "尚未交付"));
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
