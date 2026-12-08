package com.howagentic.chapter04.memory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

/**
 * 跨会话偏好记忆（内存实现）：保存用户明确确认的偏好，用「用户 + 行程 + 字段」范围
 * 与版本号选择当前记录，支持撤回（value 为 null）与有效期。
 *
 * <p>对应 Python 版 memory.py 的 database / current / confirm / latest_revision。
 * 按转换规则第 4 条，Java 版用进程内 Map 替代 SQLite 文件持久化：
 * 同一进程内跨会话（/new 清空对话）依然有效，但程序重启后偏好丢失——
 * Python 版存入 SQLite，重启后可从同一 --memory-path 重新读取（README 有差异说明）。
 */
@Component
public class PreferenceMemory {

    /** 一条偏好记录（字段、版本、值、来源原话、时间与有效期）。 */
    public record PreferenceRecord(String userId, String taskId, String field, int revision,
                                   Object value, String source, String recordedAt,
                                   String validFrom, String validUntil) {
    }

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 存储键：userId|taskId|field -> 该字段的全部历史记录。 */
    private final Map<String, List<PreferenceRecord>> store = new HashMap<>();

    /** 当前 UTC 时间（ISO 8601），对应 Python memory.timestamp。 */
    public static String now() {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC));
    }

    private String key(String userId, String taskId, String field) {
        return userId + "|" + taskId + "|" + field;
    }

    /** 某字段当前已写入的最大版本号（无记录时为 0）。 */
    public synchronized int latestRevision(String userId, String taskId, String field) {
        List<PreferenceRecord> records = store.get(key(userId, taskId, field));
        if (records == null || records.isEmpty()) {
            return 0;
        }
        return records.stream().mapToInt(PreferenceRecord::revision).max().orElse(0);
    }

    /**
     * 挑选当前有效记录：validFrom ≤ at 且（validUntil 为空或 at < validUntil），
     * 同一字段取有效期最新、版本最高的记录；默认过滤已撤回（value 为 null）的字段。
     * 先选择版本再过滤撤回，不能让被撤回的旧值重新浮现（对应 Python memory.current）。
     */
    public synchronized Map<String, Map<String, Object>> current(String userId, String taskId,
                                                                 boolean includeRetracted, String at) {
        String instant = at == null ? now() : at;
        List<PreferenceRecord> rows = new ArrayList<>();
        for (List<PreferenceRecord> records : store.values()) {
            for (PreferenceRecord record : records) {
                if (!record.userId().equals(userId) || !record.taskId().equals(taskId)) {
                    continue;
                }
                if (record.validFrom().compareTo(instant) > 0) {
                    continue;
                }
                if (record.validUntil() != null && record.validUntil().compareTo(instant) <= 0) {
                    continue;
                }
                rows.add(record);
            }
        }
        rows.sort(Comparator
                .comparing(PreferenceRecord::field)
                .thenComparing(Comparator.comparing(PreferenceRecord::validFrom).reversed())
                .thenComparing(Comparator.comparingInt(PreferenceRecord::revision).reversed()));
        Map<String, Map<String, Object>> selected = new LinkedHashMap<>();
        for (PreferenceRecord row : rows) {
            selected.putIfAbsent(row.field(), toMap(row));
        }
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : selected.entrySet()) {
            boolean retracted = entry.getValue().get("value") == null;
            if (includeRetracted || !retracted) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private Map<String, Object> toMap(PreferenceRecord record) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("user_id", record.userId());
        item.put("task_id", record.taskId());
        item.put("field", record.field());
        item.put("revision", record.revision());
        item.put("value", record.value());
        item.put("source", record.source());
        item.put("recorded_at", record.recordedAt());
        item.put("valid_from", record.validFrom());
        item.put("valid_until", record.validUntil());
        return item;
    }

    /**
     * 写入一条偏好（追加新版本）。只有明确的用户确认入口调用；工具没有写权限。
     * None 表示撤回（对应 Python memory.confirm 的 None 语义）。
     *
     * @param expectedRevision 乐观锁：写入前的最新版本号，不匹配则拒绝写入
     * @return 新版本号
     */
    public synchronized int confirm(String userId, String taskId, String field, Object value,
                                    String source, int expectedRevision,
                                    String validFrom, String validUntil) {
        if (isBlank(userId) || isBlank(taskId) || isBlank(field) || isBlank(source)) {
            throw new IllegalArgumentException("用户、任务、字段和来源不能为空");
        }
        String recordedAt = now();
        String from = validFrom == null || validFrom.isBlank() ? recordedAt : validFrom;
        String until = (validUntil == null || validUntil.isBlank()) ? null : validUntil;
        if (until != null && until.compareTo(from) <= 0) {
            throw new IllegalArgumentException("有效区间的结束必须晚于开始");
        }
        List<PreferenceRecord> records = store.computeIfAbsent(key(userId, taskId, field), k -> new ArrayList<>());
        int revision = records.stream().mapToInt(PreferenceRecord::revision).max().orElse(0);
        if (revision != expectedRevision) {
            throw new IllegalArgumentException("偏好版本已变化，请回读后再确认");
        }
        records.add(new PreferenceRecord(userId, taskId, field, revision + 1, value, source,
                recordedAt, from, until));
        return revision + 1;
    }

    /** 比较两个偏好值是否相同（按 JSON 序列化结果，列表保持顺序，与 Python == 语义一致）。 */
    public boolean sameValue(Object a, Object b) {
        if (a == null || b == null) {
            return a == null && b == null;
        }
        try {
            return objectMapper.writeValueAsString(a).equals(objectMapper.writeValueAsString(b));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.strip().isEmpty();
    }
}
