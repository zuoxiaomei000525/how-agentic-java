package com.howagentic.chapter07.town;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.howagentic.chapter07.lab.LabCore;
import com.howagentic.chapter07.llm.JsonUtil;

/**
 * 经验库：负责「采集经历 → 提炼技能」，对应 Python 版 lab_core.py 的 collect 与 distill。
 *
 * <p>两条采集路径：
 * <ul>
 *   <li>导入已有旅程（--journey）：取广场（m1）交付留下的工具回执作为证据；</li>
 *   <li>现场执行（不传 --journey）：用 API 独立完成一次广场任务，回执即证据。</li>
 * </ul>
 * 提炼时由模型从事件账本整理候选，做「格式与来源编号」的机械检查——
 * 文字是否真的由证据支持，仍需要阅读判断（与 Python 版语义一致）。
 */
public final class ExperienceLibrary {

    private ExperienceLibrary() {
    }

    /**
     * 采集经验证据（对应 Python 版 collect）。
     *
     * @param op       实验工作目录
     * @param journey  旅程编号或目录（为空则用 API 现场执行一次广场任务）
     * @param runsDir  旅程存档根目录
     * @return 证据文件路径（工作副本，可编辑）
     */
    public static Path collect(LabCore.Operation op, String journey, Path runsDir) {
        Map<String, Object> origin;
        List<Map<String, Object>> events;
        if (journey != null && !journey.isBlank()) {
            var loaded = JourneyIo.loadJourney(journey, runsDir);
            Map<String, Object> state = loaded.getValue();
            List<Map<String, Object>> all = JsonUtil.castMapList(state.get("events"));
            events = new ArrayList<>();
            for (Map<String, Object> event : all) {
                if ("m1".equals(event.get("mission")) && "tool".equals(event.get("kind"))) {
                    events.add(event);
                }
            }
            Map<String, Object> deliveries = JsonUtil.castMap(state.get("deliveries"));
            if (deliveries == null || !deliveries.containsKey("m1")) {
                throw new IllegalArgumentException("请先完成广场交付，或不传 --journey 用 API 单独执行");
            }
            origin = new LinkedHashMap<>();
            origin.put("journey", state.get("id"));
            origin.put("imported", true);
        } else {
            Map<String, Object> result = LabCore.execute(op, World.mission(1, null), null, null, "source-task", false);
            if (!Boolean.TRUE.equals(result.get("passed"))) {
                throw new IllegalArgumentException("基础任务尚未完成，保留反馈；检查后显式重新采集");
            }
            events = JsonUtil.readMapList(op.folder().resolve("source-task/events.json"));
            origin = new LinkedHashMap<>();
            origin.put("imported", false);
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("origin", origin);
        evidence.put("events", events);
        op.save("evidence.json", evidence);
        return op.draft("evidence.json", JsonUtil.pretty(evidence));
    }

    /**
     * 从证据提炼技能（对应 Python 版 distill）。
     *
     * @param op            实验工作目录
     * @param evidenceFile  证据文件（collect 的产物）
     * @return 技能 Markdown 工作副本路径
     */
    public static Path distill(LabCore.Operation op, Path evidenceFile) {
        Map<String, Object> data = JsonUtil.readMap(evidenceFile);
        List<Map<String, Object>> events = JsonUtil.castMapList(data.get("events"));
        Set<String> ids = new TreeSet<>();
        for (Map<String, Object> event : events) {
            if ("tool".equals(event.get("kind")) && event.get("id") != null) {
                ids.add(String.valueOf(event.get("id")));
            }
        }
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("events", events);
        Map<String, Object> proposal = op.object(
                "从工具记录整理可复用技能，不照抄当前库存和人数，也不编写未来任务答案。"
                        + "返回 title、steps（2至12条非空步骤）、lessons（每条有 lesson 与 source_event_ids）。"
                        + "来源只引用实际工具记录编号。",
                material);
        op.save("proposal.json", proposal);
        List<String> errors = validate(proposal, ids);
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("passed", errors.isEmpty());
        review.put("meaning", "格式与来源编号检查；文字是否由证据支持仍需阅读判断");
        op.save("source-review.json", review);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("候选格式或来源未通过检查，proposal.json 已保留");
        }
        String skill = markdown(proposal);
        op.text("skill.md", skill);
        op.save("evidence.json", data);
        return op.draft("skill.md", skill);
    }

    /** 提炼候选校验（复用 {@link SkillLibrary#validateProposal} 的规则）。 */
    private static List<String> validate(Map<String, Object> proposal, Set<String> ids) {
        return SkillLibrary.validateProposal(proposal, ids);
    }

    /** 技能文本（复用 SkillLibrary）。 */
    private static String markdown(Map<String, Object> proposal) {
        Object title = proposal.get("title");
        Object stepsValue = proposal.get("steps");
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title == null ? "筹备技能" : title).append("\n\n");
        if (stepsValue instanceof List<?> steps) {
            int number = 1;
            for (Object step : steps) {
                sb.append(number++).append(". ").append(step).append("\n");
            }
        }
        return sb.toString();
    }
}
