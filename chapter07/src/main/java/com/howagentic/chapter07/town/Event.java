package com.howagentic.chapter07.town;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事件模型，对应 Python 版 engine.py 中 {@code Journey.event()} 产出的事件行。
 *
 * <p>事件是小镇的「唯一事实来源」：旁白（chapter/mission/ending）、对话（speech）、
 * 工具回执（tool）、技能/组件形成（skill/adopt/candidate/version）等都记成事件；
 * 技能提炼与「交付前是否真的读了技能/用了组件」的核查都依赖事件账本。
 * 事件行存为扁平 {@code Map}（与 Python 版 JSON 同构），本类提供类型化的创建与读取视图。
 */
public class Event {

    private String id;
    private double at;
    private String kind;
    private String title;
    private String text;
    private String mission;
    private String tool;
    private Map<String, Object> arguments;
    private Map<String, Object> result;
    /** 其他按 kind 附加的字段（version / policy / regression / actor 等）。 */
    private Map<String, Object> extra = new LinkedHashMap<>();

    public Event() {
    }

    /** 由扁平行 Map 构造事件视图（对应 Python 版事件字典）。 */
    public static Event fromMap(Map<String, Object> row) {
        Event event = new Event();
        event.id = str(row.get("id"));
        event.at = row.get("at") instanceof Number number ? number.doubleValue() : 0.0;
        event.kind = str(row.get("kind"));
        event.title = str(row.get("title"));
        event.text = str(row.get("text"));
        event.mission = str(row.get("mission"));
        event.tool = str(row.get("tool"));
        event.arguments = row.get("arguments") instanceof Map<?, ?> map
                ? JsonDeep.copy(map) : null;
        event.result = row.get("result") instanceof Map<?, ?> map
                ? JsonDeep.copy(map) : null;
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String key = entry.getKey();
            if (!List.of("id", "at", "kind", "title", "text", "mission", "tool", "arguments", "result")
                    .contains(key)) {
                event.extra.put(key, entry.getValue());
            }
        }
        return event;
    }

    /** 转回扁平行 Map（合并 extra 字段，与 Python 版事件行同构）。 */
    public Map<String, Object> toMap() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("at", at);
        row.put("kind", kind);
        row.put("title", title);
        row.put("text", text);
        if (mission != null) {
            row.put("mission", mission);
        }
        if (tool != null) {
            row.put("tool", tool);
        }
        if (arguments != null) {
            row.put("arguments", arguments);
        }
        if (result != null) {
            row.put("result", result);
        }
        row.putAll(extra);
        return row;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    // ---- getters / setters ----

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public double getAt() {
        return at;
    }

    public void setAt(double at) {
        this.at = at;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public String getMission() {
        return mission;
    }

    public void setMission(String mission) {
        this.mission = mission;
    }

    public String getTool() {
        return tool;
    }

    public void setTool(String tool) {
        this.tool = tool;
    }

    public Map<String, Object> getArguments() {
        return arguments;
    }

    public void setArguments(Map<String, Object> arguments) {
        this.arguments = arguments;
    }

    public Map<String, Object> getResult() {
        return result;
    }

    public void setResult(Map<String, Object> result) {
        this.result = result;
    }

    public Map<String, Object> getExtra() {
        return extra;
    }

    public void setExtra(Map<String, Object> extra) {
        this.extra = extra;
    }

    /** 事件是否为某任务的工具回执。 */
    public boolean isToolOf(String missionId) {
        return "tool".equals(kind) && missionId.equals(mission);
    }

    /** 深拷贝小工具。 */
    private static final class JsonDeep {
        static Map<String, Object> copy(Object value) {
            return com.howagentic.chapter07.llm.JsonUtil.deepCopy(value);
        }
    }
}
