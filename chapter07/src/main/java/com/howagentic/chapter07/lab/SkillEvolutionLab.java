package com.howagentic.chapter07.lab;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;

import com.howagentic.chapter07.TownConfig;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.ExperienceLibrary;
import com.howagentic.chapter07.town.World;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

/**
 * 实验 7-1：从筹备经历到技能复用（对应 Python 版 7-1_skill_evolution/run.py）。
 *
 * <p>命令：
 * <ul>
 *   <li>{@code review}——离线：用广场原方案检验一条经验的解释（不需要模型）；</li>
 *   <li>{@code collect}——导入广场记录（--journey），或现场用 API 完成一次广场任务；</li>
 *   <li>{@code distill}——用 API 从实际记录整理技能（--evidence）；</li>
 *   <li>{@code compare}——同一新任务分别使用原版与候选（--candidate [--baseline]）。</li>
 * </ul>
 */
@Component
public class SkillEvolutionLab {

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final TownConfig config;

    public SkillEvolutionLab(ObjectProvider<ChatModel> chatModelProvider, TownConfig config) {
        this.chatModelProvider = chatModelProvider;
        this.config = config;
    }

    public void run(ApplicationArguments args) {
        String command = LabArgs.opt(args, "command");
        if (command == null) {
            throw new IllegalArgumentException("实验 7-1 需要 --command=review|collect|distill|compare");
        }
        try {
            switch (command) {
                case "review" -> review();
                case "collect" -> collect(args);
                case "distill" -> distill(args);
                case "compare" -> compare(args);
                default -> throw new IllegalArgumentException("未知命令：" + command);
            }
        } catch (Exception error) {
            System.err.println("未完成：" + error.getMessage());
        }
    }

    /** 离线审查：用广场原方案重放三种情形，检验经验「功率与音量联动」的解释是否成立。 */
    private void review() {
        Map<String, Object> excerpt = loadResource("/data/square_excerpt.json");
        Map<String, Object> task = World.mission(1, null);
        Map<String, Object> original = JsonUtil.castMap(excerpt.get("plan"));
        List<?> sourceIds = excerpt.get("source_event_ids") instanceof List<?> list ? list : List.of();
        Map<String, Object> result = JsonUtil.castMap(excerpt.get("result"));
        System.out.println("经验原文（据 " + String.join(", ", sourceIds.stream().map(String::valueOf).toList())
                + "）：" + excerpt.get("lesson"));
        System.out.println("所引规则：" + excerpt.get("source_rule"));
        System.out.println("原交付 " + excerpt.get("delivery_event_id") + "：" + original.get("lanterns")
                + " 盏灯，" + original.get("speakers") + " 个音箱，音量 " + original.get("volume")
                + "，回执 " + result.get("watts") + " W。");
        Map<String, Object> louder = JsonUtil.deepCopy(original);
        louder.put("volume", ((Integer) original.get("volume")) + 1);
        Map<String, Object> extraSpeaker = JsonUtil.deepCopy(original);
        extraSpeaker.put("speakers", ((Integer) original.get("speakers")) + 1);
        List<Object[]> scenarios = List.of(
                new Object[]{"重放原方案", Map.of()},
                new Object[]{"只调高一档音量", louder},
                new Object[]{"只增加一个音箱", extraSpeaker});
        for (Object[] scenario : scenarios) {
            String label = (String) scenario[0];
            Map<String, Object> changes = JsonUtil.castMap(scenario[1]);
            Map<String, Object> merged = JsonUtil.deepCopy(original);
            merged.putAll(changes);
            Map<String, Object> check = World.checkPlan(merged, task);
            boolean ok = Boolean.TRUE.equals(check.get("ok"));
            List<String> errors = check.get("errors") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.of();
            String outcome = ok ? "通过" : String.join("、", errors);
            System.out.println(label + "：" + check.get("watts") + " W，" + outcome);
        }
    }

    private void collect(ApplicationArguments args) {
        Path workspace = workspace(args);
        String journey = LabArgs.opt(args, "journey");
        LabCore.run(workspace, "skill-collect", settings(), op -> {
            Path evidence = ExperienceLibrary.collect(op, journey, config.getRunsDirPath());
            System.out.println("输入记录：" + evidence);
        });
    }

    private void distill(ApplicationArguments args) {
        String evidenceArg = LabArgs.opt(args, "evidence");
        if (evidenceArg == null) {
            throw new IllegalArgumentException("distill 需要 --evidence 指向证据文件");
        }
        Path workspace = workspace(args);
        LabCore.run(workspace, "skill-distill", settings(), op -> {
            Path skill = ExperienceLibrary.distill(op, Path.of(evidenceArg));
            System.out.println("可修改的技能：" + skill);
        });
    }

    private void compare(ApplicationArguments args) {
        String baselineArg = LabArgs.opt(args, "baseline");
        String candidateArg = LabArgs.opt(args, "candidate");
        if (candidateArg == null) {
            throw new IllegalArgumentException("compare 需要 --candidate 指向候选技能文本");
        }
        Path workspace = workspace(args);
        // 省略 --baseline 时原版不加载技能，工具与请求上限相同
        String baseline = baselineArg != null ? JsonUtil.textFile(Path.of(baselineArg)) : "";
        String candidate = JsonUtil.textFile(Path.of(candidateArg));
        LabCore.run(workspace, "skill-compare", settings(), op -> {
            Map<String, Object> report = LabCore.compare(op, baseline, candidate,
                    List.of(LabCore.newTask("river", null)));
            System.out.println("候选交付："
                    + (Boolean.TRUE.equals(report.get("compatible")) ? "通过" : "未通过或请求未完成"));
            System.out.println("对照结果：" + op.folder().resolve("RESULTS.md"));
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

    private Map<String, Object> loadResource(String path) {
        try (InputStream in = SkillEvolutionLab.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("缺少资源：" + path);
            }
            return JsonUtil.mapper().readValue(in, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("资源读取失败：" + path, e);
        }
    }
}
