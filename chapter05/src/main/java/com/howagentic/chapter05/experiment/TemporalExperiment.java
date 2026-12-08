package com.howagentic.chapter05.experiment;

import java.util.LinkedHashMap;
import java.util.Map;

import com.howagentic.chapter05.feya.Store;
import com.howagentic.chapter05.model.Resolution;

/**
 * 实验 5-2 时间与版本，对应 Python 版 5-2_temporal_memory/run.py。
 *
 * <p>与 Feya 共用同一套 {@link Store} 与 {@link com.howagentic.chapter05.feya.TemporalMemory}：
 * 先把安排按「生效日期 + 收到日期」逐条写入，再用两个日期条件查询适用版本，
 * 区分迟到（补录）与预告，观察 release 撤销专属安排后回退到一般偏好。
 * 存储与查询不调用模型。
 */
public final class TemporalExperiment {

    private TemporalExperiment() {
    }

    /** 写入五条构造来源（与 Python run.py 的 seed 完全一致）。 */
    public static void seed(Store store) {
        writeEvent(store, "general", "global", "2026-06-01", "2026-06-01", "set", "20",
                "一般每天读书二十分钟。");
        writeEvent(store, "initial", "读书计划", "2026-06-05", "2026-06-05", "set", "10",
                "这项读书计划从六月五日起每天十分钟。");
        writeEvent(store, "new", "读书计划", "2026-06-18", "2026-06-16", "set", "25",
                "六月十八日起每天改成二十五分钟。");
        writeEvent(store, "late", "读书计划", "2026-06-10", "2026-06-19", "set", "12",
                "补充：六月十日起曾改成每天十二分钟。");
        writeEvent(store, "release", "读书计划", "2026-06-25", "2026-06-24", "release", "",
                "六月二十五日起撤销专属安排，恢复一般偏好。");
        store.newSession("和 Feya 查询读书安排", "读书计划");
    }

    private static void writeEvent(Store store, String id, String scope, String validFrom,
                                   String receivedOn, String operation, String value, String text) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", id);
        event.put("key", "daily_reading_minutes");
        event.put("scope", scope);
        event.put("valid_from", validFrom);
        event.put("received_on", receivedOn);
        event.put("operation", operation);
        event.put("value", value);
        event.put("quote", text);
        event.put("source_text", text);
        store.temporal().record(event);
    }

    /**
     * 离线演示：在四个关键日期下解析同一安排的适用版本。
     * 返回 {日期 → Resolution}，用于观察补录（late）如何改变一次回答。
     */
    public static Map<String, Object> resolveDemo() {
        Store store = new Store();
        seed(store);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("2026-06-03（只有一般偏好）", resolve(store, "2026-06-03", "2026-06-03"));
        out.put("2026-06-10（初始专属安排生效）", resolve(store, "2026-06-10", "2026-06-10"));
        out.put("2026-06-20（最新生效日 25 分钟）", resolve(store, "2026-06-20", "2026-06-20"));
        out.put("2026-06-12/收到 06-20（补录 12 分钟覆盖旧日期）", resolve(store, "2026-06-12", "2026-06-20"));
        out.put("2026-06-25（撤销专属，回退一般偏好 20）", resolve(store, "2026-06-25", "2026-06-25"));
        return out;
    }

    private static Resolution resolve(Store store, String effectiveAt, String knownAt) {
        return store.temporal().resolve("daily_reading_minutes", "读书计划", effectiveAt, knownAt);
    }
}
