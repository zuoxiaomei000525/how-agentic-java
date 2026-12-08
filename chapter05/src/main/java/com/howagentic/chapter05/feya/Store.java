package com.howagentic.chapter05.feya;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.howagentic.chapter05.model.Call;
import com.howagentic.chapter05.model.Memory;
import com.howagentic.chapter05.model.Message;
import com.howagentic.chapter05.model.Proposal;
import com.howagentic.chapter05.model.Run;
import com.howagentic.chapter05.model.Session;

/**
 * Feya 的内存版持久存储，对应 Python 版 store.py 的 SQLite Store。
 *
 * <p>用内存集合替代 SQLite 表：sessions / messages / proposals / memories /
 * runs / calls / settings 各一张「表」，插入顺序即 rowid，用于复刻
 * {@code ORDER BY created,rowid} 之类的排序语义。版本管理、范围隔离与
 * 时间事件冲突检查等全部算法按 store.py 原样移植。
 */
public class Store {

    /** 会话表（包级可见，供 TemporalMemory.record 建立「安排来源」会话）。 */
    final Map<String, Session> sessions = new LinkedHashMap<>();

    /** 全部会话（按创建顺序）。 */
    public List<Session> sessions() {
        return new ArrayList<>(sessions.values());
    }

    /** 消息表（包级可见，供 TemporalMemory.record 写入来源原话）。 */
    final Map<String, Message> messages = new LinkedHashMap<>();
    private final Map<String, Proposal> proposals = new LinkedHashMap<>();
    private final Map<String, Memory> memories = new LinkedHashMap<>();
    private final Map<String, Run> runs = new LinkedHashMap<>();
    private final Map<String, Call> calls = new LinkedHashMap<>();
    private final Map<String, Object> settings = new LinkedHashMap<>();

    private final TemporalMemory temporal;

    /** 全局自增序号，模拟 SQLite 的 rowid。 */
    private long rowid = 0;

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_INSTANT;

    public Store() {
        this.temporal = new TemporalMemory(this);
    }

    /** 当前 UTC 时间（毫秒精度 ISO 字符串），对应 store.py 的 now()。 */
    public String now() {
        return Instant.now().atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX"));
    }

    /** 生成 32 位十六进制 id，对应 store.py 的 uid()。 */
    public String uid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private long nextRowid() {
        return ++rowid;
    }

    // ---------- 设置 ----------

    public Map<String, Object> settings() {
        return new LinkedHashMap<>(settings);
    }

    public void configure(Map<String, Object> values) {
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (!List.of("base_url", "model", "thinking_disabled", "auto_save", "writer_mode").contains(entry.getKey())) {
                throw new IllegalArgumentException("不支持的设置");
            }
            settings.put(entry.getKey(), entry.getValue());
        }
    }

    // ---------- 会话与消息 ----------

    public Session session(String sessionId) {
        Session session = sessions.get(sessionId);
        if (session == null) {
            throw new IllegalArgumentException("会话不存在");
        }
        return session;
    }

    public Session newSession(String title, String scope) {
        Session session = new Session(uid(), title, scope, now());
        sessions.put(session.id(), session);
        return session;
    }

    public Message addMessage(String sessionId, String role, String text, String eventTime) {
        Message message = new Message(uid(), sessionId, role, text,
                eventTime == null ? now() : eventTime, now());
        messages.put(message.id(), message);
        return message;
    }

    /** 某会话内全部消息，按 (created, rowid) 升序。 */
    public List<Message> messages(String sessionId) {
        List<Message> rows = new ArrayList<>();
        for (Message m : messages.values()) {
            if (sessionId.equals(m.sessionId())) {
                rows.add(m);
            }
        }
        rows.sort(Comparator.comparing(Message::created).thenComparing(m -> indexOf(messages, m.id())));
        return rows;
    }

    /** 读取一条来源原话：必须是用户消息，且会话范围属于当前范围（global 或同事项）。 */
    public Message source(String sourceId, String scope) {
        Message m = messages.get(sourceId);
        if (m == null) {
            throw new IllegalArgumentException("当前范围不可读取这条来源");
        }
        String sessionScope = sessions.get(m.sessionId()).scope();
        if (!"user".equals(m.role()) || !(sessionScope.equals("global") || sessionScope.equals(scope))) {
            throw new IllegalArgumentException("当前范围不可读取这条来源");
        }
        return m;
    }

    /** 范围内全部历史消息（global + 指定事项），按 (created, rowid) 升序。 */
    public List<Message> history(String scope) {
        List<Message> rows = new ArrayList<>();
        for (Message m : messages.values()) {
            String sessionScope = sessions.get(m.sessionId()).scope();
            if (sessionScope.equals("global") || sessionScope.equals(scope)) {
                rows.add(m);
            }
        }
        rows.sort(Comparator.comparing(Message::created).thenComparing(m -> indexOf(messages, m.id())));
        return rows;
    }

    // ---------- 记忆 ----------

    /** 全部记忆；history=true 时包含所有状态，否则只含 active。按 (created desc, rowid desc)。 */
    public List<Memory> memories(boolean history) {
        List<Memory> rows = new ArrayList<>();
        for (Memory m : memories.values()) {
            if (history || "active".equals(m.status())) {
                rows.add(m);
            }
        }
        rows.sort(Comparator.comparing(Memory::created).reversed()
                .thenComparing(Comparator.comparing((Memory m) -> indexOf(memories, m.id())).reversed()));
        return rows;
    }

    /** 某范围当前有效记忆：先按范围排序（global 优先），再按 key 去重（同 key 保留后者）。 */
    public List<Memory> active(String scope) {
        Map<String, Memory> byKey = new LinkedHashMap<>();
        List<Memory> rows = new ArrayList<>();
        for (Memory m : memories.values()) {
            if ("active".equals(m.status()) && (m.scope().equals("global") || m.scope().equals(scope))) {
                rows.add(m);
            }
        }
        // global 排前：False(global) < True(专属)
        rows.sort(Comparator.comparing(m -> !"global".equals(m.scope())));
        for (Memory m : rows) {
            byKey.put(m.key(), m);
        }
        return new ArrayList<>(byKey.values());
    }

    /** 待确认候选的落盘（不直接生效），对应 propose()。 */
    public Proposal propose(Map<String, Object> data) {
        Proposal proposal = new Proposal(uid(), data, "pending", now());
        proposals.put(proposal.id(), proposal);
        return proposal;
    }

    /** 待确认候选列表，按 created 降序。 */
    public List<Proposal> proposals() {
        List<Proposal> rows = new ArrayList<>();
        for (Proposal p : proposals.values()) {
            if ("pending".equals(p.status())) {
                rows.add(p);
            }
        }
        rows.sort(Comparator.comparing(Proposal::created).reversed());
        return rows;
    }

    /**
     * 核心写入逻辑，对应 store.py 的 _write：维护同一 key+scope 的版本链。
     *
     * <ul>
     *   <li>已被时间事件管理的字段禁止由普通候选直接改写；</li>
     *   <li>存在当前版本时：新事件时间更早 → 标记 historical；否则旧版本 superseded，新版本 active；</li>
     *   <li>新版本记录 previous_id 指向前一版本。</li>
     * </ul>
     */
    public Memory writeMemory(Map<String, Object> data) {
        String key = str(data.get("key"));
        String scope = str(data.get("scope"));
        if (temporal.hasManaged(key, scope)) {
            throw new IllegalArgumentException("这项安排已按时间管理，请在“有时间范围的安排”中确认日期后更新。");
        }
        Memory previous = null;
        for (Memory m : memories.values()) {
            if ("active".equals(m.status()) && key.equals(m.key()) && scope.equals(m.scope())) {
                previous = m;
            }
        }
        String status = "active";
        String eventTime = str(data.get("event_time"));
        if (previous != null) {
            if (eventTime != null && eventTime.compareTo(previous.eventTime()) < 0) {
                status = "historical";
            } else {
                replaceMemoryStatus(previous.id(), "superseded");
            }
        }
        Memory memory = new Memory(uid(), key, scope, str(data.get("title")), str(data.get("value")),
                str(data.get("kind")), data.get("source_id") == null ? null : str(data.get("source_id")),
                data.get("quote") == null ? "" : str(data.get("quote")),
                eventTime, now(), status, previous == null ? null : previous.id());
        memories.put(memory.id(), memory);
        return memory;
    }

    /** 确认候选：接受则写入记忆并保留版本链，拒绝则仅标记。对应 decide()。 */
    public Memory decide(String proposalId, boolean accept) {
        Proposal p = proposals.get(proposalId);
        if (p == null || !"pending".equals(p.status())) {
            throw new IllegalArgumentException("候选已处理或不存在");
        }
        Memory result = null;
        if (accept) {
            result = writeMemory(new LinkedHashMap<>(p.data()));
        }
        proposals.put(proposalId, new Proposal(p.id(), p.data(),
                accept ? "accepted" : "rejected", p.created()));
        return result;
    }

    /** 人工编辑当前版本内容：生成一个新版本（source_id 清空、quote 清空、事件时间取当下）。 */
    public Memory edit(String memoryId, String value, String kind) {
        Memory current = memories.get(memoryId);
        if (current == null || !"active".equals(current.status())) {
            throw new IllegalArgumentException("请刷新后编辑当前版本");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("key", current.key());
        data.put("scope", current.scope());
        data.put("title", current.title());
        data.put("kind", kind != null ? kind : current.kind());
        if (kind != null && !List.of("preference", "fact", "pending", "note").contains(kind)) {
            throw new IllegalArgumentException("未知记忆类型");
        }
        data.put("value", value);
        data.put("source_id", null);
        data.put("quote", "");
        data.put("event_time", now());
        return writeMemory(data);
    }

    /** 停用一条记忆（保留历史与原文），对应 withdraw()。 */
    public void withdraw(String memoryId) {
        Memory m = memories.get(memoryId);
        if (m != null && "active".equals(m.status())) {
            replaceMemoryStatus(memoryId, "withdrawn");
        }
    }

    private void replaceMemoryStatus(String id, String status) {
        Memory m = memories.get(id);
        memories.put(id, new Memory(m.id(), m.key(), m.scope(), m.title(), m.value(), m.kind(),
                m.sourceId(), m.quote(), m.eventTime(), m.created(), status, m.previousId()));
    }

    // ---------- 运行与调用记录 ----------

    public String startRun(String kind, String sessionId, Map<String, Object> data, String requestId) {
        Run run = new Run(requestId, kind, sessionId, "running", data, now(), null);
        runs.put(run.id(), run);
        return run.id();
    }

    public void finish(String runId, Map<String, Object> data, String status) {
        Run run = runs.get(runId);
        runs.put(runId, new Run(run.id(), run.kind(), run.sessionId(), status, data, run.created(), null));
    }

    /** 读取一次运行的完整记录（含调用明细）。 */
    public Run run(String runId) {
        Run run = runs.get(runId);
        if (run == null) {
            throw new IllegalArgumentException("记录不存在");
        }
        List<Call> callRows = new ArrayList<>();
        for (Call c : calls.values()) {
            if (runId.equals(c.runId())) {
                callRows.add(c);
            }
        }
        callRows.sort(Comparator.comparing(Call::created).thenComparing(c -> indexOf(calls, c.id())));
        return new Run(run.id(), run.kind(), run.sessionId(), run.status(), run.data(), run.created(), callRows);
    }

    public String beginCall(String runId, String label, Map<String, Object> request) {
        String id = uid();
        Call call = new Call(id, runId, label, "started", request, Map.of(), now());
        calls.put(id, call);
        return id;
    }

    public void endCall(String callId, Map<String, Object> response, String status) {
        Call call = calls.get(callId);
        calls.put(callId, new Call(call.id(), call.runId(), call.label(), status, call.request(), response, call.created()));
    }

    /** 某次运行的调用数（用于 12 次调用上限判断）。 */
    public int countCalls(String runId) {
        int count = 0;
        for (Call c : calls.values()) {
            if (runId.equals(c.runId())) {
                count++;
            }
        }
        return count;
    }

    // ---------- 导出 ----------

    /** 全量导出（不含 API 凭据与连接设置），对应 export()。 */
    public Map<String, Object> export() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessions", new ArrayList<>(sessions.values()));
        result.put("messages", new ArrayList<>(messages.values()));
        result.put("memories", new ArrayList<>(memories.values()));
        result.put("proposals", new ArrayList<>(proposals.values()));
        result.put("runs", new ArrayList<>(runs.values()));
        result.put("calls", new ArrayList<>(calls.values()));
        result.put("temporal_events", temporal.allEvents());
        return result;
    }

    // ---------- 内部工具 ----------

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private int indexOf(Map<?, ?> table, String id) {
        int index = 0;
        for (Object key : table.keySet()) {
            if (id.equals(key)) {
                return index;
            }
            index++;
        }
        return Integer.MAX_VALUE;
    }

    /** 访问时间记忆组件（对应 Python 的 store.temporal 属性）。 */
    public TemporalMemory temporal() {
        return temporal;
    }
}
