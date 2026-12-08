package com.howagentic.chapter07.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter07.component.CheckerRunner;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.World;

/**
 * 独立实验（lab_core.execute）的工具语义，对应 Python 版 lab_core.py 中 execute() 的分派。
 *
 * <p>与旅程语义的关键差别：
 * <ul>
 *   <li>load_skill 直接返回技能文本与摘要（不关心版本状态）；</li>
 *   <li>run_component 直接运行传入的组件源码（不校验 artifacts 归档）；</li>
 *   <li>deliver 在 require_check 模式下要求「本任务事件账本里已有同一方案的组件回执」才放行。</li>
 * </ul>
 */
public class LabToolExecutor implements ToolExecutor {

    private final Map<String, Object> task;
    private final String skill;
    private final String component;
    private final String componentHash;
    private final boolean requireCheck;
    /** 与执行循环共享的事件账本（每个工具回执追加一行）。 */
    private final List<Map<String, Object>> events;
    /** deliver 通过后记录的方案（值为拷贝，用于判读交付成功）。 */
    private Map<String, Object> deliveredPlan;

    public LabToolExecutor(Map<String, Object> task, String skill, String component,
                           String componentHash, boolean requireCheck,
                           List<Map<String, Object>> events) {
        this.task = task;
        this.skill = skill;
        this.component = component;
        this.componentHash = componentHash;
        this.requireCheck = requireCheck;
        this.events = events;
    }

    @Override
    public Map<String, Object> inspect(String place) {
        if ("shop".equals(place)) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("inventory", task.get("inventory"));
            result.put("note", task.get("shipment_note"));
            return result;
        }
        if (place != null && place.equals(task.get("place"))) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (String key : List.of("place", "request", "venue", "rules", "choice")) {
                result.put(key, task.get(key));
            }
            return result;
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "请查阅当前场地或 shop");
        return error;
    }

    @Override
    public Map<String, Object> loadSkill() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("skill", skill);
        result.put("sha256", JsonUtil.sha256(skill));
        return result;
    }

    @Override
    public Map<String, Object> preview(Map<String, Object> plan) {
        return World.checkPlan(plan, task);
    }

    @Override
    public Map<String, Object> runComponent(Map<String, Object> plan) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("plan", plan);
        input.put("task", task);
        List<Boolean> values = CheckerRunner.runMany(component, List.of(input));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accepted", values.get(0));
        result.put("sha256", JsonUtil.sha256(component));
        return result;
    }

    @Override
    public Map<String, Object> deliver(Map<String, Object> plan) {
        Map<String, Object> result = World.checkPlan(plan, task);
        boolean ok = Boolean.TRUE.equals(result.get("ok"));
        if (!ok) {
            return result;
        }
        if (requireCheck && !checkedPlan(events, plan, componentHash)) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("ok", false);
            denied.put("plan_valid", true);
            denied.put("errors", List.of("请先用 run_component 检查即将提交的这份方案，再交付。"));
            return denied;
        }
        deliveredPlan = JsonUtil.deepCopy(plan);
        return result;
    }

    /** 交付后的方案（仅当环境检查通过且满足 require_check 时才非空）。 */
    public Map<String, Object> getDeliveredPlan() {
        return deliveredPlan;
    }

    /** 事件账本中是否存在「同一方案」的组件通过回执（对应 Python 版 checked_plan）。 */
    public static boolean checkedPlan(List<Map<String, Object>> events,
                                      Map<String, Object> plan, String componentHash) {
        if (plan == null || componentHash == null) {
            return false;
        }
        String submitted = JsonUtil.canonical(plan);
        for (Map<String, Object> event : events) {
            if (!"run_component".equals(event.get("tool"))) {
                continue;
            }
            Map<String, Object> result = asMap(event.get("result"));
            if (!Boolean.TRUE.equals(result.get("accepted"))) {
                continue;
            }
            if (!componentHash.equals(result.get("sha256"))) {
                continue;
            }
            Map<String, Object> arguments = asMap(event.get("arguments"));
            if (arguments != null && arguments.get("plan") instanceof Map<?, ?> eventPlan
                    && JsonUtil.canonical(eventPlan).equals(submitted)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : Map.of();
    }
}
