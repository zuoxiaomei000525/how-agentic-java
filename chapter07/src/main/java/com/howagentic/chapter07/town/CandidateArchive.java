package com.howagentic.chapter07.town;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.howagentic.chapter07.lab.LabCore;
import com.howagentic.chapter07.llm.JsonUtil;

/**
 * 候选归档：管理「用途确认 + 版本更新」的归档机制，对应 Python 版 7-3_candidate_archive/run.py
 * 中的 prepare / context / scope_check / propose / adopt / switch / current_skill。
 *
 * <p>三个归档文件都位于实验工作目录根：
 * <ul>
 *   <li>{@code confirmed.json}——图书馆用途确认（quiet / story）；</li>
 *   <li>{@code versions.json}——所有可用版本（baseline + candidate-&lt;操作&gt;）及其快照摘要；</li>
 *   <li>{@code active.json}——下一次任务实际采用哪个版本。</li>
 * </ul>
 * 采用（adopt）前必须：候选在广场 + 图书馆的新旧用途上都通过、输入未被改写、
 * 完整执行记录与结果文件逐条一致；回退（switch）只改变 active，不撤销已发生的交付与确认。
 */
public final class CandidateArchive {

    /** 范围标记：候选必须保留原通用步骤，仅在「仅限图书馆」下追加。 */
    public static final String SCOPE_MARKER = "\n\n## 仅限图书馆\n";

    private CandidateArchive() {
    }

    /** 准备原版与用途确认（对应 Python 版 prepare）。 */
    public static void prepare(Path root, LabCore.Operation op, String baseline, String choice) {
        if (Files.exists(root.resolve("versions.json"))) {
            throw new IllegalArgumentException("此工作目录已有版本，请继续使用或另建工作目录");
        }
        op.text("baseline.md", baseline);
        // 与 Python 版一致：记录相对路径 + 摘要
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", relativeString(op.root(), op.folder().resolve("baseline.md")));
        entry.put("sha256", JsonUtil.sha256(baseline));
        Map<String, Object> versions = new LinkedHashMap<>();
        versions.put("baseline", entry);
        JsonUtil.writeJson(root.resolve("versions.json"), versions);
        JsonUtil.writeJson(root.resolve("confirmed.json"), Map.of("place", "library", "choice", choice));
        Map<String, Object> active = new LinkedHashMap<>();
        active.put("version", "baseline");
        active.putAll(entry);
        JsonUtil.writeJson(root.resolve("active.json"), active);
    }

    /** 读取归档上下文：校验原版快照未被改写（对应 Python 版 context）。 */
    public static Context context(Path root) {
        Map<String, Object> versions = JsonUtil.readMap(root.resolve("versions.json"));
        Map<String, Object> baselineEntry = asMap(versions.get("baseline"));
        Path path = root.resolve(String.valueOf(baselineEntry.get("path"))).toAbsolutePath().normalize();
        if (!path.startsWith(root.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("版本路径超出工作目录");
        }
        String baseline = JsonUtil.textFile(path);
        if (!JsonUtil.sha256(baseline).equals(baselineEntry.get("sha256"))) {
            throw new IllegalArgumentException("原版快照被修改，请恢复原件或重新 prepare");
        }
        String choice = String.valueOf(JsonUtil.readMap(root.resolve("confirmed.json")).get("choice"));
        return new Context(baseline, choice);
    }

    /** 归档上下文（原版文本 + 用途确认）。 */
    public record Context(String baseline, String choice) {
    }

    /** 范围检查：候选保留原通用步骤，仅在「仅限图书馆」下补充（对应 Python 版 scope_check）。 */
    public static boolean scopeCheck(String baseline, String candidate) {
        if (candidate == null || !candidate.startsWith(baseline + SCOPE_MARKER)) {
            return false;
        }
        String addition = candidate.substring((baseline + SCOPE_MARKER).length());
        return addition != null && !addition.isBlank();
    }

    /** 用 API 生成局部附加说明并拼成候选（对应 Python 版 propose）。 */
    public static Path propose(LabCore.Operation op) {
        Context context = context(op.root());
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("skill", context.baseline());
        material.put("confirmed_use", context.choice());
        material.put("meaning", "quiet".equals(context.choice())
                ? "灯下静读，不使用音箱"
                : "轻声故事会，音量为 1");
        Map<String, Object> result = op.object(
                "为已有技能补充仅适用于图书馆的操作说明。返回 addition（文字）和 reason。"
                        + "不重写通用步骤，不把图书馆条件推广到其他场地。",
                material);
        op.save("proposal.json", result);
        Object additionValue = result.get("addition");
        if (!(additionValue instanceof String addition) || addition.isBlank()) {
            throw new IllegalArgumentException("缺少附加说明");
        }
        String candidate = context.baseline() + SCOPE_MARKER + addition.strip();
        op.text("candidate.md", candidate);
        return op.draft("candidate.md", candidate);
    }

    /**
     * 采用候选：全部核验通过后写入 versions.json 并切换 active（对应 Python 版 adopt）。
     *
     * @param reportPath comparison.json 的路径（位于 operations 内）
     * @return 新版本名 candidate-&lt;操作目录名&gt;
     */
    public static String adopt(Path root, LabCore.Operation op, Path reportPath) {
        Context context = context(root);
        Map<String, Object> report = JsonUtil.readMap(reportPath);
        String candidate = JsonUtil.textFile(reportPath.getParent().resolve("candidate.md"));
        boolean compatible = Boolean.TRUE.equals(report.get("compatible"));
        boolean choiceMatches = context.choice().equals(report.get("choice"));
        boolean candidateMatches = report.get("candidate_sha256") != null
                && JsonUtil.sha256(candidate).equals(report.get("candidate_sha256"));
        boolean baselineMatches = report.get("baseline_sha256") != null
                && JsonUtil.sha256(context.baseline()).equals(report.get("baseline_sha256"));
        if (!compatible || !choiceMatches || !candidateMatches || !baselineMatches
                || !scopeCheck(context.baseline(), candidate)) {
            throw new IllegalArgumentException("候选未通过、输入不匹配或评价后已修改，保留当前版本");
        }
        // 校验四条完整执行记录（广场/图书馆 × 原版/候选）与结果文件逐条一致
        Set<String> expected = Set.of("lab-square/baseline", "lab-square/candidate",
                "lab-library/baseline", "lab-library/candidate");
        List<Map<String, Object>> rows = JsonUtil.castMapList(report.get("rows"));
        if (rows.size() != 4) {
            throw new IllegalArgumentException("缺少新旧用途的完整执行记录");
        }
        for (Map<String, Object> row : rows) {
            String condition = String.valueOf(row.get("condition"));
            String task = String.valueOf(row.get("task"));
            if (!expected.contains(task + "/" + condition)) {
                throw new IllegalArgumentException("缺少新旧用途的完整执行记录");
            }
            Path resultFile = reportPath.getParent().resolve(task).resolve(condition).resolve("result.json");
            Map<String, Object> stored = JsonUtil.readMap(resultFile);
            Map<String, Object> rowCopy = new LinkedHashMap<>(row);
            rowCopy.remove("condition");
            if (!JsonUtil.canonical(stored).equals(JsonUtil.canonical(rowCopy))) {
                throw new IllegalArgumentException("比较记录与任务结果不一致");
            }
            if (row.get("error_type") != null
                    || ("candidate".equals(condition) && !Boolean.TRUE.equals(row.get("passed")))) {
                throw new IllegalArgumentException("候选未完成全部用途检查");
            }
        }
        op.text("candidate.md", candidate);
        String version = "candidate-" + op.folder().getFileName();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", relativeString(root, op.folder().resolve("candidate.md")));
        entry.put("sha256", JsonUtil.sha256(candidate));
        entry.put("evaluation", relativeString(root, reportPath));
        Map<String, Object> versions = JsonUtil.readMap(root.resolve("versions.json"));
        versions.put(version, entry);
        JsonUtil.writeJson(root.resolve("versions.json"), versions);
        switchVersion(root, op, version);
        return version;
    }

    /** 切换采用版本（对应 Python 版 switch）：只改 active，已发生的执行与确认保留。 */
    public static void switchVersion(Path root, LabCore.Operation op, String version) {
        Map<String, Object> versions = JsonUtil.readMap(root.resolve("versions.json"));
        if (!versions.containsKey(version)) {
            throw new IllegalArgumentException("只能选择原版或已经采用的候选版本");
        }
        Map<String, Object> entry = asMap(versions.get(version));
        Path path = root.resolve(String.valueOf(entry.get("path"))).toAbsolutePath().normalize();
        if (!path.startsWith(root.toAbsolutePath().normalize())
                || !JsonUtil.sha256(JsonUtil.textFile(path)).equals(entry.get("sha256"))) {
            throw new IllegalArgumentException("版本快照已变更");
        }
        Map<String, Object> prior = JsonUtil.readMap(root.resolve("active.json"));
        Map<String, Object> active = new LinkedHashMap<>();
        active.put("version", version);
        active.putAll(entry);
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("before", prior);
        change.put("after", active);
        op.save("version-change.json", change);
        JsonUtil.writeJson(root.resolve("active.json"), active);
    }

    /** 读取当前采用版本与技能文本（对应 Python 版 current_skill）。 */
    public static Map.Entry<String, String> currentSkill(Path root) {
        root = root.toAbsolutePath().normalize();
        Map<String, Object> active = JsonUtil.readMap(root.resolve("active.json"));
        Path path = root.resolve(String.valueOf(active.get("path"))).toAbsolutePath().normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("版本路径超出工作目录");
        }
        String skill = JsonUtil.textFile(path);
        if (!JsonUtil.sha256(skill).equals(active.get("sha256"))) {
            throw new IllegalArgumentException("当前版本已改变，请重新检查");
        }
        return Map.entry(String.valueOf(active.get("version")), skill);
    }

    private static String relativeString(Path root, Path path) {
        return String.valueOf(root.relativize(path.toAbsolutePath().normalize()));
    }

    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? JsonUtil.castMap(map) : Map.of();
    }
}
