package com.howagentic.chapter05.feya;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.model.Memory;
import com.howagentic.chapter05.model.Message;
import com.howagentic.chapter05.model.Proposal;
import com.howagentic.chapter05.model.Session;

/**
 * Feya 跨会话记忆演示（纯内存，不调用模型）。
 *
 * <p>对应 Feya README 的「从一次自己的对话开始」：保存通用偏好 → 范围隔离与
 * 版本更新 → 跨会话读取验证 → 未决事项。真实系统中「候选」由
 * {@link Engine#extract} 提出、经人工确认后由 {@link Store#decide} 写入；
 * 这里直接构造候选以演示存储、版本与检索算法本身。
 */
public final class FeyaDemo {

    private FeyaDemo() {
    }

    /** 运行完整演示，返回可供打印的摘要。 */
    public static Map<String, Object> run(Store store) {
        // 1. 保存通用偏好（global 范围）
        Session daily = store.newSession("日常", "global");
        Message pref = store.addMessage(daily.id(), "user", "回答尽量简短，先说重点。", null);
        proposeAndAccept(store, pref, "response_style", "回答风格",
                "回答尽量简短，先说重点。", "preference", "global");

        // 2. 读书计划：先约定二十分钟，再改成十分钟（同一 key 的版本更新）
        Session reading = store.newSession("读书计划对话", "读书计划");
        Message m1 = store.addMessage(reading.id(), "user", "每天读书二十分钟", null);
        proposeAndAccept(store, m1, "reading_plan", "读书安排",
                "每天读书二十分钟", "preference", "读书计划");
        Message m2 = store.addMessage(reading.id(), "user", "最近忙，改成每天十分钟", null);
        proposeAndAccept(store, m2, "reading_plan", "读书安排",
                "最近忙，改成每天十分钟", "preference", "读书计划");

        // 3. 运动计划（另一事项，互不干扰）
        Session sport = store.newSession("运动计划对话", "运动计划");
        Message s1 = store.addMessage(sport.id(), "user", "每天运动三十分钟", null);
        proposeAndAccept(store, s1, "exercise_plan", "运动安排",
                "每天运动三十分钟", "preference", "运动计划");

        // 4. 未决事项：应标记为 pending，而不是已决定
        Message p1 = store.addMessage(reading.id(), "user", "是否参加周末读书会还没决定", null);
        proposeAndAccept(store, p1, "weekend_reading_club", "周末读书会",
                "是否参加周末读书会还没决定", "pending", "读书计划");

        // 5. 跨会话读取验证：新会话只读到当前有效记忆
        Session newReading = store.newSession("读书计划新会话", "读书计划");
        store.addMessage(newReading.id(), "user", "现在的读书安排是什么？", null);
        List<Memory> readingActive = store.active("读书计划");
        List<Memory> sportActive = store.active("运动计划");
        List<Memory> globalActive = store.active("global");

        // 6. 原文回查：来源原话仍可逐字读取
        Message source = store.source(m1.id(), "读书计划");

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("步骤1_通用偏好", activeView(globalActive));
        report.put("步骤2_读书计划当前版本", activeView(readingActive));
        report.put("步骤3_运动计划（不受读书计划影响）", activeView(sportActive));
        report.put("步骤4_未决事项状态", readingActive.stream()
                .filter(m -> "pending".equals(m.kind())).map(Memory::value).toList());
        report.put("步骤5_读书计划历史版本", store.memories(false).stream()
                .filter(m -> "reading_plan".equals(m.key())).map(m -> Map.of(
                "value", m.value(), "status", m.status())).toList());
        report.put("步骤6_原文回查", Map.of("id", source.id(), "text", source.text()));
        return report;
    }

    private static void proposeAndAccept(Store store, Message source, String key, String title,
                                         String value, String kind, String scope) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("key", key);
        data.put("title", title);
        data.put("value", value);
        data.put("kind", kind);
        data.put("scope", scope);
        data.put("quote", value);
        data.put("source_id", source.id());
        data.put("event_time", source.eventTime());
        Proposal proposal = store.propose(data);
        store.decide(proposal.id(), true);
    }

    private static List<Map<String, Object>> activeView(List<Memory> active) {
        return active.stream().map(m -> Map.<String, Object>of(
                "key", m.key(), "value", m.value(), "kind", m.kind(), "scope", m.scope())).toList();
    }
}
