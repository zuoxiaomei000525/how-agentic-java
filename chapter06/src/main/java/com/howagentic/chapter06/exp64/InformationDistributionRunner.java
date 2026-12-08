package com.howagentic.chapter06.exp64;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.howagentic.chapter06.shared.Member;
import com.howagentic.chapter06.shared.ModelSession;
import com.howagentic.chapter06.util.Json;

import org.springframework.stereotype.Component;

/**
 * 实验 6-4：信息分散以后，怎样形成共同判断（对应 Python 版
 * {@code 6-4_information_distribution/run.py}）。
 *
 * <p>同一份公开日程、三种信息安排：单体拿到全部日程（solo_full）、单体只拿一半
 * （solo_split）、两人各持一半并互传消息（team）。三种条件使用相同的请求配额，
 * 程序用确定性计算 {@code earliest()} 核对模型给出的最早空闲时间，验证
 * 「信息如何分布」对共同判断的影响。
 */
@Component
public class InformationDistributionRunner {

    public static final String CASE_RESOURCE = "data/exp64/case.json";

    private static final String ANSWER_RULE =
            "返回 start_utc (HH:MM；无解为 null) 与 explanation。核对全部已知参与者的忙碌区间。";

    /** 分钟 → HH:MM（可选 12 小时制），对应 Python 版 time_text。 */
    public static String timeText(int minutes, boolean twelve) {
        int h = minutes / 60;
        int m = minutes % 60;
        if (twelve) {
            int hour12 = h % 12;
            if (hour12 == 0) {
                hour12 = 12;
            }
            String suffix = (h % 24 < 12) ? "AM" : "PM";
            return String.format("%02d:%02d %s", hour12, m, suffix);
        }
        return String.format("%02d:%02d", h, m);
    }

    /** 四种视图：共同任务、全员日程、甲组（UTC-8，12 小时制）、乙组（UTC+8）。 */
    public record Views(Map<String, Object> common, Map<String, Object> full,
                        Map<String, Object> groupA, Map<String, Object> groupB) {
    }

    @SuppressWarnings("unchecked")
    public Views views(Map<String, Object> data) {
        Map<String, Object> common = new LinkedHashMap<>();
        common.put("meeting_minutes", data.get("duration"));
        common.put("search_window_utc", List.of(
                timeText((Integer) data.get("search_start_utc"), false),
                timeText((Integer) data.get("search_end_utc"), false)));
        common.put("start_step_minutes", data.get("tick"));
        common.put("goal", "最早的全员共同空闲时段；输出 UTC 开始时间。区间左闭右开。");

        List<Object> fullBusy = new ArrayList<>();
        for (int i = 0; i < (Integer) data.get("n"); i++) {
            fullBusy.add(busyRow(data, i, 0, false));
        }
        Map<String, Object> full = new LinkedHashMap<>();
        full.put("timezone", "UTC+0");
        full.put("busy", fullBusy);

        Map<String, Object> groupA = group(data, (List<Integer>) data.get("ids1"), -480, true);
        Map<String, Object> groupB = group(data, (List<Integer>) data.get("ids2"), 480, false);
        return new Views(common, full, groupA, groupB);
    }

    private Map<String, Object> group(Map<String, Object> data, List<Integer> ids, int offset, boolean twelve) {
        List<Object> busy = new ArrayList<>();
        for (int i : ids) {
            busy.add(busyRow(data, i, offset, twelve));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timezone", String.format("UTC%+d", offset / 60));
        result.put("busy", busy);
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> busyRow(Map<String, Object> data, int index, int offset, boolean twelve) {
        List<String> names = (List<String>) data.get("names");
        List<List<List<Integer>>> busyUtc = (List<List<List<Integer>>>) data.get("participants_busy_utc");
        List<Object> intervals = new ArrayList<>();
        for (List<Integer> pair : busyUtc.get(index)) {
            intervals.add(List.of(
                    timeText(pair.get(0) + offset, twelve),
                    timeText(pair.get(1) + offset, twelve)));
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", names.get(index));
        row.put("intervals", intervals);
        return row;
    }

    /** 候选开始时刻（区间左闭右开、按步长对齐），对应 Python 版 starts。 */
    public List<Integer> starts(Map<String, Object> data) {
        int start = (Integer) data.get("search_start_utc");
        int end = (Integer) data.get("search_end_utc");
        int duration = (Integer) data.get("duration");
        int tick = (Integer) data.get("tick");
        List<Integer> out = new ArrayList<>();
        for (int t = start; t <= end - duration; t += tick) {
            out.add(t);
        }
        return out;
    }

    /** 该开始时刻的冲突列表 [(成员索引, busyStart, busyEnd)]。 */
    @SuppressWarnings("unchecked")
    public List<int[]> conflicts(Map<String, Object> data, int start) {
        int duration = (Integer) data.get("duration");
        List<List<List<Integer>>> busyUtc = (List<List<List<Integer>>>) data.get("participants_busy_utc");
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < busyUtc.size(); i++) {
            for (List<Integer> pair : busyUtc.get(i)) {
                int a = pair.get(0);
                int b = pair.get(1);
                if (start < b && start + duration > a) {
                    out.add(new int[]{i, a, b});
                }
            }
        }
        return out;
    }

    /** 确定性答案：最早全员共同空闲时刻（无解为 null）。 */
    public String earliest(Map<String, Object> data) {
        for (int t : starts(data)) {
            if (conflicts(data, t).isEmpty()) {
                return timeText(t, false);
            }
        }
        return null;
    }

    /** 一次求解：同一份事实、三种信息安排，分别对应 Python 版 solve()。 */
    public Map<String, Object> solve(Map<String, Object> data, String condition, ModelSession session) {
        Views v = views(data);
        if ("team".equals(condition)) {
            Member memberA = new Member("成员甲",
                    "你只持有部分人的日程。将其换算为 UTC，告知成员乙这些人的共同可行时段及限制。"
                            + "不要臆测另一组的安排。返回 message 字符串。", session, false);
            Map<String, Object> msgMaterial = new LinkedHashMap<>();
            msgMaterial.put("task", v.common());
            msgMaterial.put("your_schedule", v.groupA());
            Object msg = memberA.ask(msgMaterial);
            if (!(msg instanceof Map<?, ?> m) || !(m.get("message") instanceof String)) {
                throw new IllegalArgumentException("Missing member message");
            }
            Member memberB = new Member("成员乙",
                    "结合自己的日程与成员甲的消息求全员最早空闲时间。" + ANSWER_RULE, session, false);
            Map<String, Object> bMaterial = new LinkedHashMap<>();
            bMaterial.put("task", v.common());
            bMaterial.put("your_schedule", v.groupB());
            bMaterial.put("message_from_a", ((Map<?, ?>) msg).get("message"));
            return (Map<String, Object>) memberB.ask(bMaterial);
        }
        List<Object> schedules = "solo_full".equals(condition) ? List.of(v.full()) : List.of(v.groupA(), v.groupB());
        Map<String, Object> materials = new LinkedHashMap<>();
        materials.put("task", v.common());
        materials.put("schedules", schedules);
        Member initial = new Member("单体初答", ANSWER_RULE, session, false);
        Object first = initial.ask(materials);
        Member recheck = new Member("单体复核", "重新核对日程与初答，必要时修正。" + ANSWER_RULE, session, false);
        Map<String, Object> recheckMaterial = new LinkedHashMap<>(materials);
        recheckMaterial.put("initial_answer", first);
        return (Map<String, Object>) recheck.ask(recheckMaterial);
    }

    /** 预览：打印三种条件、变体与输入视图。 */
    @SuppressWarnings("unchecked")
    public void preview(List<String> conditions, List<String> variants) {
        Map<String, Object> caseData = Json.parseObject(Json.readResource(CASE_RESOURCE));
        Map<String, Object> inputs = new LinkedHashMap<>();
        for (String variant : variants) {
            inputs.put(variant, views((Map<String, Object>) caseData.get(variant)));
        }
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("conditions", conditions);
        preview.put("variants", variants);
        preview.put("requests", 2 * conditions.size() * variants.size());
        preview.put("inputs", inputs);
        System.out.println(Json.pretty(preview));
    }

    /** 本地核对一个拟议 UTC 开始时间及双方各自可见的冲突（对应 --check-start）。 */
    @SuppressWarnings("unchecked")
    public boolean checkStart(String startText, List<String> variants) {
        if (!Pattern.matches("(?:[01]\\d|2[0-3]):[0-5]\\d", startText)) {
            throw new IllegalArgumentException("请以 HH:MM 填写 UTC 时间");
        }
        String[] parts = startText.split(":");
        int start = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
        Map<String, Object> caseData = Json.parseObject(Json.readResource(CASE_RESOURCE));
        for (String variant : variants) {
            Map<String, Object> data = (Map<String, Object>) caseData.get(variant);
            if (!starts(data).contains(start)) {
                throw new IllegalArgumentException("该开始时间不在搜索窗口内或未对齐会议步长");
            }
            System.out.println(("original".equals(variant) ? "原日程" : "修改后")
                    + " · UTC " + startText + "–" + timeText(start + (Integer) data.get("duration"), false));
            List<int[]> busy = conflicts(data, start);
            for (Object[] pair : new Object[][]{{"甲", data.get("ids1")}, {"乙", data.get("ids2")}}) {
                String label = (String) pair[0];
                List<Integer> ids = (List<Integer>) pair[1];
                List<String> overlaps = new ArrayList<>();
                List<String> names = (List<String>) data.get("names");
                for (int[] c : busy) {
                    if (ids.contains(c[0])) {
                        overlaps.add(names.get(c[0]) + " " + timeText(c[1], false) + "–" + timeText(c[2], false));
                    }
                }
                System.out.println(label + "组：" + (overlaps.isEmpty() ? "可参加" : String.join("、", overlaps)));
            }
            System.out.println(busy.isEmpty() ? "全员可参加" : "有时间冲突");
        }
        return true;
    }

    /** 运行指定条件/变体的全部组合并输出结果文件。 */
    @SuppressWarnings("unchecked")
    public void run(List<String> conditions, List<String> variants, ModelSession session, Path outputDir) {
        Map<String, Object> caseData = Json.parseObject(Json.readResource(CASE_RESOURCE));
        Json.save(outputDir.resolve("case.json"), caseData);
        List<Map<String, Object>> results = new ArrayList<>();
        try {
            for (String variant : variants) {
                for (String condition : conditions) {
                    Map<String, Object> data = Json.deepCopy((Map<String, Object>) caseData.get(variant));
                    Map<String, Object> answer = solve(data, condition, session);
                    String expected = earliest(data);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("variant", variant);
                    row.put("condition", condition);
                    row.put("answer", answer);
                    row.put("expected_utc", expected);
                    row.put("valid_format", answer.containsKey("start_utc"));
                    row.put("correct", answer.containsKey("start_utc")
                            && java.util.Objects.equals(answer.get("start_utc"), expected));
                    results.add(row);
                    Json.save(outputDir.resolve(variant + "-" + condition + ".json"), row);
                }
            }
        } catch (Exception error) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("status", "failed");
            failed.put("partial_results", results);
            failed.put("error_type", error.getClass().getSimpleName());
            failed.putAll(session.usage());
            Json.save(outputDir.resolve("summary.json"), failed);
            throw new IllegalStateException("Experiment stopped; no automatic retries; partial results retained.",
                    error);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("status", "completed");
        summary.put("results", results);
        summary.putAll(session.usage());
        summary.put("boundary",
                "One case (or a paired constraint change), equal request caps, not equal token cost or paper replication.");
        Json.save(outputDir.resolve("summary.json"), summary);
        System.out.println(Json.pretty(Map.of("output", outputDir.toString(), "results", results) ));
    }
}
