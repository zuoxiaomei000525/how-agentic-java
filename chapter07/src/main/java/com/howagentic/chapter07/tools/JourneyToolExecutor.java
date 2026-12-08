package com.howagentic.chapter07.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter07.component.CheckerRunner;
import com.howagentic.chapter07.llm.JsonUtil;
import com.howagentic.chapter07.town.World;

/**
 * 四幕游戏（engine.execute_tool）的工具语义，对应 Python 版 engine.py 中 execute_tool()。
 *
 * <p>与独立实验的差别：
 * <ul>
 *   <li>inspect 会更新小灯的当前位置并附带场地主人台词；</li>
 *   <li>load_skill 从小镇技能库按版本读取；</li>
 *   <li>run_component 只运行「已采用且源码未被改写」的组件（校验归档哈希）；</li>
 *   <li>deliver 要求先实际读取当前技能、先用已采用组件核对同一份方案，并记录交付。</li>
 * </ul>
 */
public class JourneyToolExecutor implements ToolExecutor {

    private final Map<String, Object> state;
    private final Map<String, Object> task;
    private final Path journeyPath;
    private final ToolEventSink sink;

    public JourneyToolExecutor(Map<String, Object> state, Map<String, Object> task,
                               Path journeyPath, ToolEventSink sink) {
        this.state = state;
        this.task = task;
        this.journeyPath = journeyPath;
        this.sink = sink;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> inspect(String place) {
        World.Place placeInfo = World.PLACES.get(place);
        if (placeInfo == null) {
            throw new IllegalArgumentException("未知地点");
        }
        state.put("location", place);
        if ("shop".equals(place)) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("inventory", task.get("inventory"));
            result.put("note", task.get("shipment_note"));
            result.put("npc", placeInfo.line());
            return result;
        }
        if (place.equals(task.get("place"))) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (String key : List.of("id", "place", "request", "venue", "rules", "choice")) {
                result.put(key, task.get(key));
            }
            result.put("npc", placeInfo.line());
            return result;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("npc", placeInfo.line());
        result.put("note", "当前任务在 " + World.PLACES.get(task.get("place")).name());
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> loadSkill() {
        Object version = task.get("skill_version");
        if (version == null) {
            version = state.get("active_skill");
        }
        Map<String, Object> skills = (Map<String, Object>) state.get("skills");
        Map<String, Object> skill = skills == null ? null
                : (Map<String, Object>) skills.get(version);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("skill", skill);
        result.put("note", "此处是已保存的文档，不包含之前的对话历史。");
        return result;
    }

    @Override
    public Map<String, Object> preview(Map<String, Object> plan) {
        return World.checkPlan(plan, task);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> runComponent(Map<String, Object> plan) {
        String component = (String) state.get("component");
        if (component == null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("accepted", false);
            result.put("error", "尚未采用组件");
            return result;
        }
        Path sourceFile = journeyPath.resolve("artifacts").resolve(component).resolve("checker.java");
        String source;
        try {
            source = Files.readString(sourceFile);
        } catch (Exception e) {
            throw new IllegalArgumentException("组件源码读取失败：" + sourceFile);
        }
        if (!JsonUtil.sha256(source).equals(state.get("component_hash"))) {
            throw new IllegalArgumentException("组件源码与通过检查的版本不符，请重新形成并检查候选");
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("plan", plan);
        input.put("task", task);
        List<Boolean> values = CheckerRunner.runMany(source, List.of(input));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accepted", values.get(0));
        result.put("version", component);
        result.put("source_sha256", JsonUtil.sha256(source));
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> deliver(Map<String, Object> plan) {
        Map<String, Object> result = World.checkPlan(plan, task);
        boolean ok = Boolean.TRUE.equals(result.get("ok"));
        if (!ok) {
            return result;
        }
        String missionId = (String) task.get("id");
        Map<String, Object> deliveries = (Map<String, Object>) state.get("deliveries");
        if (deliveries != null && deliveries.containsKey(missionId)) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("ok", true);
            already.put("already_delivered", true);
            return already;
        }
        Object selectedSkill = task.get("skill_version");
        if (selectedSkill == null) {
            selectedSkill = state.get("active_skill");
        }
        List<Map<String, Object>> events = missionEvents(missionId);
        // 交付门槛 1：采用了技能时必须先实际读取过该技能（保留复用依据）
        if (selectedSkill != null && !hasLoadedSkill(events, selectedSkill)) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("ok", false);
            denied.put("errors", List.of("请先实际读取当前技能，保留复用依据"));
            return denied;
        }
        // 交付门槛 2：已采用组件时必须先用组件核对这份方案（保留程序调用依据）
        if (state.get("component") != null && !hasCheckedPlan(events, plan)) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("ok", false);
            denied.put("errors", List.of("请先用已采用组件核对这份方案，保留程序调用依据"));
            return denied;
        }
        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("plan", JsonUtil.deepCopy(plan));
        delivery.put("task", JsonUtil.deepCopy(task));
        delivery.put("grade", result);
        delivery.put("skill_version", selectedSkill);
        delivery.put("component", state.get("component"));
        delivery.put("at", JsonUtil.now());
        deliveries.put(missionId, delivery);
        state.put("location", task.get("place"));
        return result;
    }

    /** 当前任务的事件子集。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> missionEvents(String missionId) {
        List<Map<String, Object>> events = (List<Map<String, Object>>) state.get("events");
        if (events == null) {
            return List.of();
        }
        return events.stream()
                .filter(e -> missionId.equals(e.get("mission")))
                .toList();
    }

    private boolean hasLoadedSkill(List<Map<String, Object>> events, Object version) {
        for (Map<String, Object> event : events) {
            if (!"load_skill".equals(event.get("tool"))) {
                continue;
            }
            Map<String, Object> result = asMap(event.get("result"));
            if (version != null && version.equals(result.get("version"))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasCheckedPlan(List<Map<String, Object>> events, Map<String, Object> plan) {
        if (plan == null) {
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
            Map<String, Object> arguments = asMap(event.get("arguments"));
            if (arguments.get("plan") instanceof Map<?, ?> eventPlan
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
