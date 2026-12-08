package com.howagentic.chapter06.exp62;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter06.film.FilmPlanService;
import com.howagentic.chapter06.shared.Member;
import com.howagentic.chapter06.shared.ModelSession;
import com.howagentic.chapter06.util.Json;

import org.springframework.stereotype.Component;

/**
 * 实验 6-2：让剪辑成员接续修改与追问（对应 Python 版
 * {@code 6-2_specialist_handoff/run.py}）。
 *
 * <p>协作模式：接待成员把用户请求整理成剪辑委托 → 剪辑成员给出两种等待时长不同的
 * 剪法 → 用同一个追问分别问「保有上一轮方案的成员」与「只看到交接摘要的新成员」，
 * 观察缺少上轮方案时成员只能追问（clarify）、保有方案时能直接选择（choose）。
 * 最后把所选方案导出为新版计划（含全部范围校验）。
 */
@Component
public class SpecialistHandoffRunner {

    public static final String CASE_RESOURCE = "data/exp62/case.json";

    private static final String RECEPTION_INSTRUCTION = "将用户的请求整理为剪辑委托。不要替剪辑成员制定方案。";
    private static final String EDITOR_INSTRUCTION = "你是接手本次修改的剪辑成员。只能依据收到的材料工作，不猜测以前说过的内容。";

    private final FilmPlanService filmPlan;

    public SpecialistHandoffRunner(FilmPlanService filmPlan) {
        this.filmPlan = filmPlan;
    }

    /** 预览：展示任务材料与调用范围，不调用模型。 */
    public void preview() {
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("title", "让剪辑成员接续修改与追问");
        preview.put("input", Json.parseObject(Json.readResource(CASE_RESOURCE)));
        preview.put("request_cap", 4);
        preview.put("next", "Add --run to obtain real model output.");
        System.out.println(Json.pretty(preview));
    }

    /** 运行完整流程。 */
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
        Object choiceObj = caseData.get("choice");
        if (!(choiceObj instanceof Integer choice) || (choice != 1 && choice != 2)
                || !String.valueOf(caseData.get("followup")).contains("{choice}")) {
            throw new IllegalArgumentException("请用 choice 指定 1 或 2，并在追问中保留 {choice}");
        }

        ObjectNode original = filmPlan.originalPlan();
        Map<String, Object> material = filmPlan.loadMaterial();
        Json.save(outputDir.resolve("source-plan.json"), Json.toJava(original));

        Member reception = new Member("接待成员", RECEPTION_INSTRUCTION, session, false);
        Map<String, Object> receptionMaterial = new LinkedHashMap<>();
        receptionMaterial.put("request", caseData.get("request"));
        receptionMaterial.put("film", material.get("title"));
        String handoff = (String) reception.ask(receptionMaterial);

        Member editor = new Member("剪辑成员", EDITOR_INSTRUCTION, session, false);
        Map<String, Object> brief = new LinkedHashMap<>();
        brief.put("handoff", handoff);
        brief.put("timeline", material);
        brief.put("constraints", caseData.get("constraints"));
        brief.put("task", "提出两种都可执行但等待时长不同的剪法，分别说明节奏意图。只返回 {\"options\":[第一种,第二种]}。"
                + "每项都用下面的 ready 方案格式。" + FilmPlanService.PATCH_SCHEMA);
        String raw = (String) editor.ask(brief);

        Map<String, Object> parsed = Json.parseObject(raw);
        Object optionsObj = parsed.get("options");
        if (!(optionsObj instanceof List<?> options) || options.size() != 2) {
            throw new IllegalArgumentException("需要两个有序剪法");
        }
        List<Map<String, Object>> optionMaps = new ArrayList<>();
        for (Object o : options) {
            Map<String, Object> option = (Map<String, Object>) o;
            ObjectNode patch = (ObjectNode) Json.MAPPER.valueToTree(option);
            filmPlan.buildPlan(original, patch, (Map<String, Object>) caseData.get("constraints"));
            optionMaps.add(option);
        }
        double w0 = filmPlan.number(optionMaps.get(0).get("wait_seconds"));
        double w1 = filmPlan.number(optionMaps.get(1).get("wait_seconds"));
        if (w0 == w1) {
            throw new IllegalArgumentException("两个剪法必须有不同的等待时长");
        }
        Json.save(outputDir.resolve("options.json"), optionMaps);

        Map<String, Object> followup = new LinkedHashMap<>();
        followup.put("followup", String.valueOf(caseData.get("followup")).replace("{choice}", String.valueOf(choice)));
        followup.put("task", "知道所指剪法时返回 {\"status\":\"choose\",\"wait_seconds\":实际数值,\"reason\":\"依据\"}；"
                + "缺少所指方案时返回 {\"status\":\"clarify\",\"reason\":\"你要问用户的问题\"}。");

        // 新成员只“看到”交接摘要这一轮（history = [{'task': brief}]），没有方案回执。
        Member fresh = new Member("剪辑成员", EDITOR_INSTRUCTION, session, false);
        Map<String, Object> briefOnly = new LinkedHashMap<>();
        briefOnly.put("task", brief);
        fresh.replaceHistory(List.of(briefOnly));

        Map<String, Object> selected = optionMaps.get(choice - 1);

        Map<String, Object> reports = new LinkedHashMap<>();
        Member[] holders = {fresh, editor};
        boolean[] visible = {false, true};
        String[] labels = {"未收到上轮方案", "保有上轮方案"};
        for (int i = 0; i < labels.length; i++) {
            Object reply = holders[i].ask(followup);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("回答", reply);
            row.put("检查", assess(reply, visible[i], selected));
            reports.put(labels[i], row);
            Json.save(outputDir.resolve("handoff.json"), reports);
        }

        Map<String, Object> exported = new LinkedHashMap<>();
        exported.put("plan_exported", false);
        if ("与所选方案吻合".equals(((Map<String, Object>) reports.get("保有上轮方案")).get("检查"))) {
            exported = filmPlan.exportProposal(Json.compact(selected), session, original,
                    (Map<String, Object>) caseData.get("constraints"));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("交接摘要", handoff);
        result.put("两种剪法", optionMaps);
        result.put("追问对照", reports);
        result.put("计划交付", exported);
        return result;
    }

    /** 判断追问回答是否与「是否可见方案」吻合（对应 Python 版 assess）。 */
    @SuppressWarnings("unchecked")
    private String assess(Object reply, boolean visible, Map<String, Object> selected) {
        Map<String, Object> decision = Json.parseObject((String) reply);
        Object status = decision.get("status");
        Object reason = decision.get("reason");
        if ((!"clarify".equals(status) && !"choose".equals(status))
                || !(reason instanceof String str) || str.isBlank()) {
            throw new IllegalArgumentException("需要 choose 或 clarify，并说明依据");
        }
        if ("clarify".equals(status)) {
            return visible ? "有方案仍需追问" : "缺少方案，已追问";
        }
        if (!visible) {
            return "缺少方案，选择无依据";
        }
        if (filmPlan.number(decision.get("wait_seconds")) != filmPlan.number(selected.get("wait_seconds"))) {
            return "与用户所选方案不符";
        }
        return "与所选方案吻合";
    }

    /** 生成 OUTPUT.md（对应 Python 版 member.main 中的输出文档）。 */
    private void writeOutputMd(Path outputDir, Map<String, Object> result) {
        StringBuilder sb = new StringBuilder("# 让剪辑成员接续修改与追问\n\n");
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
