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

/**
 * 技能库：负责技能的「形成校验、版本化、文本生成与旅程导入」，对应 Python 版
 * engine.py 中 form_skill / version_skill 的校验部分与 lab_core.skill_from_journey。
 *
 * <p>技能是小镇经验沉淀的载体：从真实任务的事件账本中提炼「步骤 + 有来源的经验」，
 * 通过格式与来源编号校验后形成 v1；针对图书馆新用途在通用步骤之后追加局部说明形成 v2。
 */
public final class SkillLibrary {

    private SkillLibrary() {
    }

    /** 从旅程状态导入 v1 技能文本（对应 Python 版 lab_core.skill_from_journey）。 */
    public static String skillFromJourney(String value, Path runsDir) {
        var loaded = JourneyIo.loadJourney(value, runsDir);
        Map<String, Object> state = loaded.getValue();
        Map<String, Object> skills = asMap(state.get("skills"));
        Map<String, Object> v1 = skills == null ? null : asMap(skills.get("v1"));
        if (v1 == null) {
            throw new IllegalArgumentException("旅程尚未形成 v1 技能");
        }
        return markdown(v1);
    }

    /**
     * 校验技能提炼候选（对应 Python 版 form_skill 的检查逻辑）：
     * steps 2~12 条非空文字；lessons 至少一条，每条含非空 lesson 与只引用工具回执编号的
     * source_event_ids。返回错误列表（为空表示通过）。
     */
    public static List<String> validateProposal(Map<String, Object> proposal, Set<String> allowedIds) {
        List<String> errors = new ArrayList<>();
        Object stepsValue = proposal.get("steps");
        if (!(stepsValue instanceof List<?> steps)
                || steps.size() < 2 || steps.size() > 12
                || steps.stream().anyMatch(x -> !(x instanceof String s) || s.isBlank())) {
            errors.add("steps 应包含 2 至 12 条非空文字步骤");
        }
        Object lessonsValue = proposal.get("lessons");
        if (!(lessonsValue instanceof List<?> lessons) || lessons.isEmpty()) {
            errors.add("lessons 应包含至少一条有来源的经验");
        } else {
            for (int index = 0; index < lessons.size(); index++) {
                Object item = lessons.get(index);
                int number = index + 1;
                if (!(item instanceof Map<?, ?> lessonMap)) {
                    errors.add("第 " + number + " 条经验缺少非空文字");
                    continue;
                }
                Map<String, Object> lesson = asMap(lessonMap);
                Object lessonText = lesson.get("lesson");
                if (!(lessonText instanceof String text) || text.isBlank()) {
                    errors.add("第 " + number + " 条经验缺少非空文字");
                }
                Object sourcesValue = lesson.get("source_event_ids");
                if (!(sourcesValue instanceof List<?> sources) || sources.isEmpty()
                        || sources.stream().anyMatch(x -> !(x instanceof String))) {
                    errors.add("第 " + number + " 条经验的来源必须是非空编号列表");
                } else {
                    Set<String> sourceIds = sources.stream().map(String::valueOf).collect(Collectors.toSet());
                    TreeSet<String> invalid = new TreeSet<>();
                    for (String id : sourceIds) {
                        if (!allowedIds.contains(id)) {
                            invalid.add(id);
                        }
                    }
                    if (!invalid.isEmpty()) {
                        errors.add("第 " + number + " 条经验引用了非工具回执编号："
                                + String.join(", ", invalid));
                    }
                }
            }
        }
        return errors;
    }

    /** 生成技能 Markdown 文本（对应 Python 版 '# '+title+'\n\n'+编号步骤）。 */
    public static String markdown(Map<String, Object> skill) {
        Object title = skill.get("title");
        Object stepsValue = skill.get("steps");
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title == null ? "筹备技能" : title).append("\n\n");
        if (stepsValue instanceof List<?> steps) {
            int number = 1;
            for (Object step : steps) {
                sb.append(number++).append(". ").append(step).append("\n");
            }
        }
        String text = sb.toString();
        return text.endsWith("\n") ? text : text + "\n";
    }

    /**
     * 按用途确认补充图书馆专属步骤（对应 Python 版 version_skill 的组装逻辑）：
     * 在 v1 基础上追加版本号、策略与 library_steps，不动通用步骤。
     */
    public static Map<String, Object> version(String choice, Map<String, Object> v1,
                                              List<String> librarySteps) {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("scope", "library");
        policy.put("mode", choice);
        policy.put("volume_limit", "quiet".equals(choice) ? 0 : 1);
        Map<String, Object> skill = JsonDeep.copy(v1);
        skill.put("version", "v2");
        skill.put("library_policy", policy);
        skill.put("library_steps", librarySteps);
        return skill;
    }

    /** 图书馆专属 SKILL.md 追加段（对应 Python 版 '## 仅限图书馆' + 步骤）。 */
    public static String libraryAppendix(List<String> librarySteps) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n## 仅限图书馆\n");
        for (String step : librarySteps) {
            sb.append(step).append("\n");
        }
        return sb.toString();
    }

    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map
                ? com.howagentic.chapter07.llm.JsonUtil.castMap(map) : null;
    }

    private static final class JsonDeep {
        static Map<String, Object> copy(Object value) {
            return com.howagentic.chapter07.llm.JsonUtil.deepCopy(value);
        }
    }
}
