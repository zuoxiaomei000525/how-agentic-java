package com.howagentic.chapter05.feya;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.common.JsonUtil;
import com.howagentic.chapter05.model.MemoryView;
import com.howagentic.chapter05.model.Resolution;
import com.howagentic.chapter05.model.TemporalEvent;
import com.howagentic.chapter05.model.TemporalQueryResult;

/**
 * 持久化时间记忆，Feya 与实验 5-2 共用，对应 Python 版 temporal.py。
 *
 * <p>核心语义：
 * <ul>
 *   <li>日期按天精度：valid_from 是生效时间，received_on 是收到时间（知识时间）；</li>
 *   <li>事件不可变：同编号重复写入必须内容一致（幂等），release 只是撤销专属覆盖，不删除历史；</li>
 *   <li>查询用「生效日期 + 收到日期」两个条件挑选适用版本（迟到与预告都能正确处理）。</li>
 * </ul>
 */
public class TemporalMemory {

    private final Store store;
    private final Map<String, TemporalEvent> eventsById = new LinkedHashMap<>();
    private final List<TemporalEvent> events = new ArrayList<>();

    public TemporalMemory(Store store) {
        this.store = store;
    }

    /** 校验日期字符串必须是 YYYY-MM-DD（对应 day()）。 */
    static String day(String value) {
        if (value == null) {
            throw new IllegalArgumentException("日期须为 YYYY-MM-DD");
        }
        String normalized;
        try {
            normalized = LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE).format(DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (Exception e) {
            throw new IllegalArgumentException("日期须为 YYYY-MM-DD");
        }
        if (!normalized.equals(value)) {
            throw new IllegalArgumentException("日期须为 YYYY-MM-DD");
        }
        return value;
    }

    /** 字段与业务规则校验，对应 validate()。 */
    public void validate(TemporalEvent event) {
        Map<String, String> fields = Map.of(
                "id", event.id(), "key", event.key(), "scope", event.scope(),
                "valid_from", event.validFrom(), "received_on", event.receivedOn(),
                "operation", event.operation(), "value", event.value(),
                "source_id", event.sourceId(), "quote", event.quote());
        // 标识与来源不能为空（与 Python 一致，value 允许为空以支持 release）
        for (String field : List.of("id", "key", "scope", "source_id", "quote")) {
            String v = fields.get(field);
            if (v == null || v.isBlank()) {
                throw new IllegalArgumentException("标识与来源不能为空");
            }
        }
        day(event.validFrom());
        day(event.receivedOn());
        if (!("set".equals(event.operation()) || "release".equals(event.operation()))
                || ("release".equals(event.operation()) && "global".equals(event.scope()))) {
            throw new IllegalArgumentException("撤销只适用于专属范围");
        }
        if ("set".equals(event.operation()) && (event.value() == null || event.value().isBlank())) {
            throw new IllegalArgumentException("设置值不能为空");
        }
    }

    /**
     * 幂等写入事件：同编号内容必须一致；同一 key+scope+生效日冲突则拒绝。
     * 返回是否真正新增（对应 insert()）。
     */
    public boolean insert(TemporalEvent event) {
        String payload = canonical(event);
        TemporalEvent old = eventsById.get(event.id());
        if (old != null) {
            if (!canonical(old).equals(payload)) {
                throw new IllegalArgumentException("同一事件编号的内容发生冲突");
            }
            return false;
        }
        for (TemporalEvent existing : events) {
            if (existing.key().equals(event.key()) && existing.scope().equals(event.scope())
                    && existing.validFrom().equals(event.validFrom())) {
                throw new IllegalArgumentException("同一范围与生效日存在冲突，请先明确采用哪项要求");
            }
        }
        eventsById.put(event.id(), event);
        events.add(event);
        return true;
    }

    /** 由已有来源消息关联一条事件，对应 put()。 */
    public boolean put(TemporalEvent event) {
        validate(event);
        com.howagentic.chapter05.model.Message source = store.source(event.sourceId(), event.scope());
        // Python 版 source() 会 JOIN 会话表返回 scope 字段（即来源消息所属会话的范围），
        // 这里等价地取来源会话的范围与事件范围比较
        if (!scopeOf(source.sessionId()).equals(event.scope()) || !source.text().contains(event.quote())) {
            throw new IllegalArgumentException("来源范围或逐字引用不匹配");
        }
        return insert(event);
    }

    private String scopeOf(String sessionId) {
        return store.session(sessionId).scope();
    }

    /** 范围内出现过的全部安排标识（global + 事项），对应 keys()。 */
    public List<String> keys(String scope) {
        List<String> result = new ArrayList<>();
        for (TemporalEvent event : events) {
            if (event.scope().equals("global") || event.scope().equals(scope)) {
                if (!result.contains(event.key())) {
                    result.add(event.key());
                }
            }
        }
        return result;
    }

    /**
     * 导入一条明确确认的来源（含原话），对应 record()。
     * 重放时保留原来源编号；新事件会建立「安排来源」会话并写入用户原话。
     */
    public boolean record(Map<String, Object> rawEvent) {
        Map<String, Object> event = new LinkedHashMap<>(rawEvent);
        Object sourceTextValue = event.remove("source_text");
        String text = sourceTextValue == null ? null : String.valueOf(sourceTextValue);
        String quote = event.get("quote") == null ? null : String.valueOf(event.get("quote"));
        if (text == null || text.isBlank() || quote == null || !text.contains(quote)) {
            throw new IllegalArgumentException("逐字引用不在原文中");
        }
        String eventId = String.valueOf(event.get("id"));
        TemporalEvent old = eventsById.get(eventId);
        String sourceId;
        if (old != null) {
            sourceId = old.sourceId();
            com.howagentic.chapter05.model.Message source = store.messages.get(sourceId);
            if (source == null || !source.text().equals(text)) {
                throw new IllegalArgumentException("同编号来源内容冲突");
            }
        } else {
            sourceId = store.uid();
        }
        event.put("source_id", sourceId);
        TemporalEvent parsed = toEvent(event);
        validate(parsed);
        boolean inserted = insert(parsed);
        if (inserted) {
            String sessionId = store.uid();
            String created = store.now();
            store.sessions.put(sessionId, new com.howagentic.chapter05.model.Session(
                    sessionId, "安排来源", parsed.scope(), created));
            store.messages.put(sourceId, new com.howagentic.chapter05.model.Message(
                    sourceId, sessionId, "user", text,
                    parsed.receivedOn() + "T00:00:00+00:00", created));
        }
        return inserted;
    }

    /**
     * 解析某安排在某两个日期下的适用版本，对应 resolve()。
     * 规则：先按生效日、收到日、编号排序筛选两个日期条件内的事件，再按范围覆盖
     * （专属 set 优先于 global；专属 release 撤销专属覆盖、回退 global）。
     */
    public Resolution resolve(String key, String scope, String effectiveAt, String knownAt) {
        day(effectiveAt);
        day(knownAt);
        List<TemporalEvent> rows = new ArrayList<>();
        for (TemporalEvent event : events) {
            boolean scopeMatch = event.scope().equals("global") || event.scope().equals(scope);
            if (key.equals(event.key()) && scopeMatch
                    && event.receivedOn().compareTo(knownAt) <= 0
                    && event.validFrom().compareTo(effectiveAt) <= 0) {
                rows.add(event);
            }
        }
        rows.sort(Comparator.comparing(TemporalEvent::validFrom)
                .thenComparing(TemporalEvent::receivedOn)
                .thenComparing(TemporalEvent::id));
        Map<String, TemporalEvent> latest = new LinkedHashMap<>();
        for (TemporalEvent event : rows) {
            latest.put(event.scope(), event); // 同范围后者覆盖前者
        }
        TemporalEvent local = latest.get(scope);
        List<TemporalEvent> selected = new ArrayList<>();
        if (local != null && "set".equals(local.operation())) {
            selected.add(local);
        } else {
            if (latest.containsKey("global")) {
                selected.add(latest.get("global"));
            }
            if (local != null && !"global".equals(scope)) {
                selected.add(local);
            }
        }
        String value = null;
        for (TemporalEvent event : selected) {
            if ("set".equals(event.operation())) {
                value = event.value();
                break;
            }
        }
        return new Resolution(key, scope, effectiveAt, knownAt, value, selected,
                value != null ? "known" : "unknown");
    }

    /**
     * 生成可进入模型输入的时间记忆视图列表 + 解析明细，对应 memories() 返回的二元组。
     */
    public TemporalQueryResult query(String scope, String effectiveAt, String knownAt, String key) {
        List<String> keys = key != null ? List.of(key) : keys(scope);
        List<MemoryView> records = new ArrayList<>();
        List<Resolution> resolutions = new ArrayList<>();
        for (String k : keys) {
            Resolution result = resolve(k, scope, effectiveAt, knownAt);
            resolutions.add(result);
            for (TemporalEvent event : result.events()) {
                records.add(MemoryView.from(event));
            }
        }
        return new TemporalQueryResult(records, resolutions);
    }

    /** 供 Store.writeMemory 判断某 key 是否已纳入时间事件管理。 */
    public boolean hasManaged(String key, String scope) {
        for (TemporalEvent event : events) {
            if (event.key().equals(key) && (event.scope().equals("global") || event.scope().equals(scope))) {
                return true;
            }
        }
        return false;
    }

    /** 全部时间事件（用于导出）。 */
    public List<TemporalEvent> allEvents() {
        return new ArrayList<>(events);
    }

    /** 事件按 key 排序后的规范 JSON（对应 json.dumps(sort_keys=True) 的冲突比较）。 */
    private static String canonical(TemporalEvent event) {
        Map<String, String> sorted = new LinkedHashMap<>();
        sorted.put("id", event.id());
        sorted.put("key", event.key());
        sorted.put("operation", event.operation());
        sorted.put("quote", event.quote());
        sorted.put("received_on", event.receivedOn());
        sorted.put("scope", event.scope());
        sorted.put("source_id", event.sourceId());
        sorted.put("valid_from", event.validFrom());
        sorted.put("value", event.value());
        return JsonUtil.toJson(sorted);
    }

    private static TemporalEvent toEvent(Map<String, Object> map) {
        return new TemporalEvent(
                str(map.get("id")), str(map.get("key")), str(map.get("scope")),
                str(map.get("valid_from")), str(map.get("received_on")),
                str(map.get("operation")), str(map.get("value")),
                str(map.get("source_id")), str(map.get("quote")));
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
