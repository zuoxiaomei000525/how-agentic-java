package com.howagentic.chapter06.exp65;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 协作过程事件日志（对应 Python 版 {@code lab.py} 中的 {@code Trace}），
 * 记录领取、补丁、测试、外部编辑、合并等事件，供 events.json 导出。
 */
public class Trace {

    private final List<Map<String, Object>> events = new ArrayList<>();

    public synchronized void add(String kind, Map<String, Object> fields) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("kind", kind);
        event.putAll(fields);
        events.add(event);
    }

    public synchronized List<Map<String, Object>> events() {
        return new ArrayList<>(events);
    }

    public synchronized long count(String kind) {
        return events.stream().filter(e -> kind.equals(e.get("kind"))).count();
    }
}
