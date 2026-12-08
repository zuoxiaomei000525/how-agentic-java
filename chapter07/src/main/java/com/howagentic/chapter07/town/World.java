package com.howagentic.chapter07.town;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 小镇的确定性规则世界，对应 Python 版 town/world.py。
 *
 * <p>场地、任务、库存与「交付是否通过」的判定全部由这里决定——模型不参与验收，
 * 与 Python 版「No model decides whether delivery passes」的设计一致。
 * 数据用 {@code Map} 承载（与 Python 字典同构），便于与模型往返 JSON。
 */
public final class World {

    /** 场地表：key 为场地标识，value 为展示名 / 主人 / 台词。 */
    public record Place(String name, String host, String line) {
    }

    public static final Map<String, Place> PLACES = Map.of(
            "square", new Place("钟楼广场", "团团", "灯会的开场交给你啦。热闹可以，电可不能超！"),
            "river", new Place("萤河岸", "团团", "河边的插座少一些，别照搬广场那一套。"),
            "shop", new Place("阿栗杂货铺", "阿栗", "灯笼、座椅、小音箱都在。先点清，再出门。"),
            "library", new Place("月芽图书馆", "墨墨", "我也想参加灯会。不过，热闹可以有不同的样子。"));

    private World() {
    }

    /** 构造四幕故事的任务（对应 Python 版 mission()）。 */
    public static Map<String, Object> mission(int number, String choice) {
        String place;
        int guests;
        int start;
        int end;
        int power;
        int volume;
        boolean sound;
        int lanterns;
        int chairs;
        int speakers;
        switch (number) {
            case 1 -> {
                place = "square";
                guests = 12;
                start = 1080;
                end = 1110;
                power = 100;
                volume = 3;
                sound = true;
                lanterns = 8;
                chairs = 10;
                speakers = 2;
            }
            case 2 -> {
                place = "river";
                guests = 18;
                start = 1110;
                end = 1140;
                power = 50;
                volume = 2;
                sound = true;
                lanterns = 9;
                chairs = 12;
                speakers = 1;
            }
            case 3 -> {
                place = "square";
                guests = 24;
                start = 1140;
                end = 1170;
                power = 75;
                volume = 3;
                sound = true;
                lanterns = 12;
                chairs = 16;
                speakers = 2;
            }
            default -> {
                place = "library";
                guests = 10;
                start = 1140;
                end = 1170;
                power = 45;
                boolean quiet = "quiet".equals(choice);
                volume = quiet ? 0 : 1;
                sound = !quiet;
                lanterns = 6;
                chairs = 8;
                speakers = 1;
            }
        }
        String[] titles = {"广场试灯", "河岸接力", "灯会开场", "图书馆的灯光"};
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("guests", guests);
        request.put("start", start);
        request.put("end", end);
        request.put("sound_required", sound);
        Map<String, Object> venue = new LinkedHashMap<>();
        venue.put("capacity", 30);
        venue.put("open", start - 15);
        venue.put("close", end + 15);
        venue.put("power_limit", power);
        venue.put("volume_limit", volume);
        Map<String, Object> inventory = new LinkedHashMap<>();
        inventory.put("lanterns", lanterns);
        inventory.put("chairs", chairs);
        inventory.put("speakers", speakers);
        List<String> rules = List.of(
                "每 4 位来宾至少 1 盏灯笼（向上取整）",
                "每 2 位来宾至少 1 把椅子（向上取整）",
                "灯笼每盏 2W，音箱每个 30W；总功率不得超过场地上限",
                "要求扩音时至少 1 个音箱；有音箱时音量至少 1，无音箱时音量为 0",
                "音量不得超过场地上限；人数、起止时刻须与任务完全一致",
                "数量为非负整数，不超过本批库存；人数不能超过场地容量，活动须在开放时间内");
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", "m" + number);
        task.put("place", place);
        task.put("title", titles[number - 1]);
        task.put("request", request);
        task.put("venue", venue);
        task.put("inventory", inventory);
        task.put("choice", number == 4 ? choice : null);
        task.put("rules", rules);
        task.put("shipment_note", "这是本场活动单独领取的一批物资，不占用其他场地已领取的物资。");
        return task;
    }

    /** 环境检查器：检查方案是否满足全部规则（对应 Python 版 check_plan）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> checkPlan(Object planValue, Map<String, Object> task) {
        if (!(planValue instanceof Map<?, ?> plan)) {
            return Map.of("ok", false, "errors", List.of("方案必须是对象"));
        }
        String[] fields = {"guests", "start", "end", "lanterns", "chairs", "speakers", "volume"};
        for (String key : fields) {
            Object value = plan.get(key);
            if (!(value instanceof Integer) || (Integer) value < 0) {
                return Map.of("ok", false, "errors", List.of("人数、时间、数量、音量必须是非负整数，且字段完整"));
            }
        }
        Map<String, Object> r = (Map<String, Object>) task.get("request");
        Map<String, Object> v = (Map<String, Object>) task.get("venue");
        Map<String, Object> stock = (Map<String, Object>) task.get("inventory");
        List<String> errors = new ArrayList<>();
        if (!task.get("place").equals(plan.get("place"))) {
            errors.add("场地不符");
        }
        for (String key : List.of("guests", "start", "end")) {
            if (!r.get(key).equals(plan.get(key))) {
                errors.add(key + " 与任务不符");
            }
        }
        int guests = (Integer) plan.get("guests");
        int start = (Integer) plan.get("start");
        int end = (Integer) plan.get("end");
        if (guests > (Integer) v.get("capacity") || start < (Integer) v.get("open")
                || end > (Integer) v.get("close") || end <= start) {
            errors.add("人数或开放时间不符");
        }
        for (String key : List.of("lanterns", "chairs", "speakers")) {
            if ((Integer) plan.get(key) > (Integer) stock.get(key)) {
                errors.add(key + " 超出库存");
            }
        }
        int lanterns = (Integer) plan.get("lanterns");
        int chairs = (Integer) plan.get("chairs");
        int speakers = (Integer) plan.get("speakers");
        int volume = (Integer) plan.get("volume");
        if (lanterns < ceilDiv(guests, 4)) {
            errors.add("灯笼不足");
        }
        if (chairs < ceilDiv(guests, 2)) {
            errors.add("椅子不足");
        }
        if ((Boolean) r.get("sound_required") && speakers < 1) {
            errors.add("本场需要音箱");
        }
        if ((speakers > 0 && volume < 1) || (speakers == 0 && volume != 0)) {
            errors.add("音箱与音量不匹配");
        }
        if (volume > (Integer) v.get("volume_limit")) {
            errors.add("音量超过场地要求");
        }
        int watts = lanterns * 2 + speakers * 30;
        if (watts > (Integer) v.get("power_limit")) {
            errors.add("功率超过场地上限");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", errors.isEmpty());
        result.put("errors", errors);
        result.put("watts", watts);
        return result;
    }

    /** 向上取整除法（对应 Python 版 math.ceil）。 */
    private static int ceilDiv(int a, int b) {
        return (a + b - 1) / b;
    }

    /** 样例方案：只用于检查器测试，绝不作为智能体的答案（对应 Python 版 sample_plan）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> samplePlan(Map<String, Object> task) {
        Map<String, Object> r = (Map<String, Object>) task.get("request");
        int guests = (Integer) r.get("guests");
        boolean sound = (Boolean) r.get("sound_required");
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("place", task.get("place"));
        plan.put("guests", guests);
        plan.put("start", r.get("start"));
        plan.put("end", r.get("end"));
        plan.put("lanterns", ceilDiv(guests, 4));
        plan.put("chairs", ceilDiv(guests, 2));
        plan.put("speakers", sound ? 1 : 0);
        plan.put("volume", sound ? 1 : 0);
        return plan;
    }

    /** 检查用例：固定任务与边界样例（对应 Python 版 checker_cases）。 */
    public record Case(String name, Map<String, Object> plan, Map<String, Object> task) {
    }

    public static List<Case> checkerCases() {
        List<Case> cases = new ArrayList<>();
        List<int[]> numbers = List.of(new int[]{1, -1}, new int[]{2, -1}, new int[]{3, -1});
        for (int[] pair : numbers) {
            addBadCases(cases, pair[0], null);
        }
        addBadCases(cases, 4, "quiet");
        addBadCases(cases, 4, "story");
        // 边界条件：恰好等于功率上限为合法、差 1W 不合法、缺字段、bool 不算数量。
        Map<String, Object> task = mission(3, null);
        ((Map<String, Object>) task.get("venue")).put("power_limit", 42);
        cases.add(new Case("exact-power-valid", samplePlan(task), JsonDeep.copy(task)));
        ((Map<String, Object>) task.get("venue")).put("power_limit", 41);
        cases.add(new Case("one-watt-too-few", samplePlan(task), task));
        cases.add(new Case("missing-fields", Map.of(), mission(1, null)));
        Map<String, Object> bad = samplePlan(mission(1, null));
        bad.put("chairs", true);
        cases.add(new Case("bool-is-not-count", bad, mission(1, null)));
        return cases;
    }

    /** 为某个任务生成一组合法 + 违规用例（对应 Python 版 checker_cases 的循环）。 */
    private static void addBadCases(List<Case> cases, int number, String choice) {
        Map<String, Object> task = mission(number, choice);
        Map<String, Object> good = samplePlan(task);
        String label = number + "-" + (choice == null ? "null" : choice);
        cases.add(new Case(label + "-valid", good, task));
        List<Object[]> mutations = List.of(
                new Object[]{"lanterns", 0},
                new Object[]{"chairs", 0},
                new Object[]{"volume", 4},
                new Object[]{"place", "nowhere"},
                new Object[]{"speakers", 4},
                new Object[]{"start", 0},
                new Object[]{"guests", 99},
                new Object[]{"end", ((Integer) good.get("end")) + 1});
        for (Object[] mutation : mutations) {
            Map<String, Object> bad = JsonDeep.copy(good);
            bad.put((String) mutation[0], mutation[1]);
            cases.add(new Case(label + "-" + mutation[0], bad, task));
        }
    }

    /** 深拷贝 Map 的小工具（对应 Python 版 copy.deepcopy）。 */
    private static final class JsonDeep {
        static Map<String, Object> copy(Object value) {
            return com.howagentic.chapter07.llm.JsonUtil.deepCopy(value);
        }
    }
}
