package com.howagentic.chapter06.exp63;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter06.film.FilmPlanService;
import com.howagentic.chapter06.shared.Member;
import com.howagentic.chapter06.shared.ModelSession;
import com.howagentic.chapter06.util.Json;

import org.springframework.stereotype.Component;

/**
 * 实验 6-3：协调动作、时长与声音（对应 Python 版
 * {@code 6-3_team_negotiation/run.py}）。
 *
 * <p>协作模式：分镜成员先提出节奏方案 → 剪辑与声音成员指出冲突与可操作的调整 →
 * 分镜成员保留双方限制形成共同修改候选 → 程序用独立时长计算（整帧往返）核对
 * 成员给出的冲突数据，避免「局部通过被当作整体交付」。三个角色各自一个 ChatClient。
 */
@Component
public class TeamNegotiationRunner {

    public static final String CASE_RESOURCE = "data/exp63/case.json";

    private static final String STORY_INSTRUCTION = "负责叙事与动作完整性。根据自己的保留条件提出节奏方案，收到剪辑反馈后修订；不能假称已看过画面。";
    private static final String EDITOR_INSTRUCTION = "负责成片时长、现有素材与声音范围。指出具体冲突与可操作的调整，直接写给分镜成员。";

    private final FilmPlanService filmPlan;

    public TeamNegotiationRunner(FilmPlanService filmPlan) {
        this.filmPlan = filmPlan;
    }

    /** 预览：展示任务材料与调用范围，不调用模型。 */
    public void preview() {
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("title", "协调短片动作、时长与声音");
        preview.put("input", Json.parseObject(Json.readResource(CASE_RESOURCE)));
        preview.put("request_cap", 3);
        preview.put("next", "Add --run to obtain real model output.");
        System.out.println(Json.pretty(preview));
    }

    /** 运行完整协商流程。 */
    public Map<String, Object> run(ModelSession session, Path outputDir) {
        Map<String, Object> caseData = Json.parseObject(Json.readResource(CASE_RESOURCE));
        Json.save(outputDir.resolve("case.json"), caseData);
        Map<String, Object> result;
        try {
            result = run(caseData, session, outputDir);
        } catch (Exception error) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("status", "failed");
            failed.put("error_type", error.getClass().getSimpleName());
            failed.putAll(session.usage());
            Json.save(outputDir.resolve("summary.json"), failed);
            throw new IllegalStateException("Stopped; input and partial call records retained in " + outputDir,
                    error);
        }
        Json.save(outputDir.resolve("result.json"), result);
        writeOutputMd(outputDir, result);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("status", "completed");
        summary.putAll(session.usage());
        summary.put("scope", "Pattern execution, not independent quality approval or collaboration benefit.");
        Json.save(outputDir.resolve("summary.json"), summary);
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> run(Map<String, Object> caseData, ModelSession session, Path outputDir) {
        ObjectNode original = filmPlan.originalPlan();
        Map<String, Object> material = filmPlan.loadMaterial();
        Json.save(outputDir.resolve("source-plan.json"), Json.toJava(original));

        Member story = new Member("分镜成员", STORY_INSTRUCTION, session, false);
        Member editor = new Member("剪辑与声音成员", EDITOR_INSTRUCTION, session, false);

        Map<String, Object> proposalMaterial = new LinkedHashMap<>();
        proposalMaterial.put("goal", caseData.get("goal"));
        proposalMaterial.put("your_constraints", caseData.get("story"));
        proposalMaterial.put("shots", material.get("shots"));
        Object proposal = story.ask(proposalMaterial);

        Map<String, Object> editorMaterial = new LinkedHashMap<>();
        editorMaterial.put("goal", caseData.get("goal"));
        editorMaterial.put("your_constraints", caseData.get("editing"));
        editorMaterial.put("timeline", material);
        editorMaterial.put("from_story", proposal);
        Object reply = editor.ask(editorMaterial);

        Map<String, Object> finalMaterial = new LinkedHashMap<>();
        finalMaterial.put("from_editor", reply);
        finalMaterial.put("task", "保留双方限制，形成共同修改候选。" + FilmPlanService.PATCH_SCHEMA
                + "若判断为时长冲突，再填写 fixed_seconds（固定三镜时长之和）、shortest_total_seconds"
                + "（按整帧往返计算的最短总长）、extra_seconds_needed（超出总长上限多少秒，未超填0）。"
                + "在 reason 中提出一项可交给委托人决定的取舍。");
        Object finalReply = story.ask(finalMaterial);

        Map<String, Object> constraints = new LinkedHashMap<>();
        constraints.put("min_wait_seconds",
                ((Map<String, Object>) caseData.get("story")).get("min_wait_seconds"));
        constraints.put("max_total_seconds",
                ((Map<String, Object>) caseData.get("editing")).get("max_total_seconds"));

        Map<String, Object> timing = filmPlan.durationCheck(original, constraints);
        Json.save(outputDir.resolve("duration-check.json"), timing);

        Map<String, Object> exported = filmPlan.exportProposal(finalReply, session, original, constraints);

        if ("conflict".equals(exported.get("status"))) {
            Map<String, Object> patch = Json.parseObject((String) finalReply);
            String[] fields = {"fixed_seconds", "shortest_total_seconds", "extra_seconds_needed"};
            boolean agrees = true;
            for (String field : fields) {
                Object v = patch.get(field);
                double expected = ((Number) timing.get(field)).doubleValue();
                if (!(v instanceof Number n) || Math.abs(n.doubleValue() - expected) > 1e-8) {
                    agrees = false;
                    break;
                }
            }
            if (Boolean.TRUE.equals(timing.get("duration_feasible"))) {
                exported.put("status", "时长可满足，请复核成员提出的冲突");
            } else if (!agrees) {
                exported.put("status", "时长确有冲突，成员给出的计算尚未核对通过");
            } else {
                exported.put("status", "时长冲突已核实，等待你决定放宽哪项要求");
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("分镜提议", proposal);
        result.put("剪辑与声音回应", reply);
        result.put("共同修改候选", finalReply);
        result.put("独立时长计算", timing);
        result.put("计划交付", exported);
        return result;
    }

    private void writeOutputMd(Path outputDir, Map<String, Object> result) {
        StringBuilder sb = new StringBuilder("# 协调短片动作、时长与声音\n\n");
        result.forEach((label, value) -> {
            sb.append("## ").append(label).append("\n\n");
            if (value instanceof String s) {
                sb.append(s).append("\n\n");
            } else {
                sb.append("```json\n").append(Json.pretty(value)).append("\n```\n\n");
            }
        });
        try {
            java.nio.file.Files.writeString(outputDir.resolve("OUTPUT.md"), sb.toString(),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("OUTPUT.md 写入失败：" + e.getMessage(), e);
        }
    }
}
