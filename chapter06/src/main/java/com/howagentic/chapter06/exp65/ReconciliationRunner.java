package com.howagentic.chapter06.exp65;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.howagentic.chapter06.exp65.CodingAgent.CallBudget;
import com.howagentic.chapter06.util.Json;

import org.springframework.ai.chat.model.ChatModel;

/**
 * 实验 6-5：局部通过能否转化为整体交付（对账，对应 Python 版
 * {@code 6-5_reconciliation/lab.py + run.py}）。
 *
 * <p>三种修复模式：
 * <ul>
 *   <li>baseline：只评估给定的有缺陷文件（不调用模型）；</li>
 *   <li>solo：一个成员修复全部三个模块（可选注入外部编辑制造版本冲突）；</li>
 *   <li>team：normalizer / ledger 两个成员并行修复各自的模块 → 合并进 final
 *       工作区 → 第三个成员接手整体验收（记录「局部通过是否意味着整体通过」）。</li>
 * </ul>
 * 每次运行都在独立输出目录中进行，评估器（Evaluator）独立于候选工作区，
 * 最终以未提供给模型的 holdout 用例做验收。
 */
public class ReconciliationRunner {

    public static final String RECORDED_RESOURCE = "data/exp65/recorded/team_live_02";

    private final Evaluator evaluator;
    private final ChatModel chatModel;

    public ReconciliationRunner(Evaluator evaluator, ChatModel chatModel) {
        this.evaluator = evaluator;
        this.chatModel = chatModel;
    }

    /** 计划打印（对应 --plan）。 */
    public void plan() {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("mode", "baseline|merge|solo|team");
        plan.put("model_call_cap", 48);
        plan.put("max_output_tokens_per_call", 2200);
        plan.put("member_turn_cap", 18);
        plan.put("test_timeout_seconds", 4);
        plan.put("network_retries", 0);
        System.out.println(Json.pretty(plan));
    }

    /** 检查一个已有工作副本（对应 --check-work）。 */
    public boolean checkWork(Path folder, boolean acceptance) {
        Map<String, Object> report = evaluator.evaluate(folder, "all", acceptance);
        if (!report.containsKey("count")) {
            throw new IllegalStateException("检查未完成：" + report);
        }
        int count = (Integer) report.get("count");
        List<Map<String, Object>> failures = (List<Map<String, Object>>) report.getOrDefault("failures", List.of());
        System.out.println(folder + " · 通过 " + (count - failures.size()) + "/" + count);
        for (Map<String, Object> failure : failures) {
            System.out.println("  " + failure.get("group") + " / " + failure.get("name"));
            System.out.println("    实际 " + failure.get("actual") + "，预期 " + failure.get("expected"));
        }
        return Boolean.TRUE.equals(report.get("passed"));
    }

    /** merge 模式：从预置的团队交付恢复三份文件并在本地检查（对应 Python 版 restore_merge）。 */
    public void restoreMerge(Path output) {
        if (Files.exists(output)) {
            throw new IllegalArgumentException("请选择新目录，以保留已有工作");
        }
        try {
            Files.createDirectories(output);
            // 交接回执：hashes 是 文件名 → SHA-256 的嵌套映射（对应 Python 版 after_merge.json）。
            Map<String, Object> receipt = new LinkedHashMap<>();
            receipt.put("hashes", new LinkedHashMap<String, String>());
            for (String name : Evaluator.FILES) {
                String content = Json.readResource(RECORDED_RESOURCE + "/" + name);
                Path target = output.resolve(name);
                Files.writeString(target, content, StandardCharsets.UTF_8);
                @SuppressWarnings("unchecked")
                Map<String, String> hashes = (Map<String, String>) receipt.get("hashes");
                hashes.put(name, Evaluator.digest(target));
            }
            Files.writeString(output.resolve("CONTRACT.md"),
                    Json.readResource(Evaluator.CONTRACT_RESOURCE), StandardCharsets.UTF_8);
            Json.save(output.resolve("after_merge.json"), receipt);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("恢复合并交付失败：" + e.getMessage(), e);
        }
        checkWork(output, false);
    }

    /** 主执行流程（对应 Python 版 lab.execute）。 */
    public Map<String, Object> execute(String mode, boolean injectStale, Path output, boolean live) {
        if (Files.exists(output)) {
            throw new IllegalArgumentException("请选择新目录，以保留已有工作：" + output);
        }
        try {
            Files.createDirectories(output);
            Files.createDirectories(output.resolve("source"));
            // 留存本次运行的评估器输入（约定 + 三个候选初稿）。
            Files.writeString(output.resolve("source/CONTRACT.md"),
                    Json.readResource(Evaluator.CONTRACT_RESOURCE), StandardCharsets.UTF_8);
            for (String name : Evaluator.FILES) {
                Files.writeString(output.resolve("source/" + name),
                        Json.readResource("data/exp65/fixtures/" + name), StandardCharsets.UTF_8);
            }
            Files.writeString(output.resolve("CONTRACT.md"),
                    Json.readResource(Evaluator.CONTRACT_RESOURCE), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("输出目录初始化失败：" + e.getMessage(), e);
        }

        Trace trace = new Trace();
        CallBudget budget = new CallBudget(48);
        boolean soloStale = injectStale && "solo".equals(mode);
        RepairWorkspace finalWs = new RepairWorkspace(output, "final", Evaluator.FILES,
                trace, evaluator, soloStale, "all");

        Map<String, Object> baseline = evaluator.evaluate(finalWs.folder(), "all", false);
        Json.save(output.resolve("baseline.json"), baseline);

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("mode", mode);
        record.put("inject_stale", injectStale);
        record.put("baseline", baseline);
        record.put("workflow_completed", false);
        record.put("members", new LinkedHashMap<String, Object>());

        long start = System.nanoTime();
        try {
            if ("solo".equals(mode)) {
                CodingAgent agent = new CodingAgent(finalWs, chatModel, "all", budget);
                @SuppressWarnings("unchecked")
                Map<String, Object> members = (Map<String, Object>) record.get("members");
                members.put("final", agent.run());
            } else if ("team".equals(mode)) {
                RepairWorkspace normalizerWs = new RepairWorkspace(output, "normalizer",
                        List.of("Normalizer.java"), trace, evaluator, injectStale, "normalizer");
                RepairWorkspace ledgerWs = new RepairWorkspace(output, "ledger",
                        List.of("Ledger.java"), trace, evaluator, false, "ledger");
                ExecutorService pool = Executors.newFixedThreadPool(2);
                try {
                    Future<Map<String, Object>> f1 = pool.submit(
                            () -> runMember(normalizerWs, "normalizer", budget));
                    Future<Map<String, Object>> f2 = pool.submit(
                            () -> runMember(ledgerWs, "ledger", budget));
                    @SuppressWarnings("unchecked")
                    Map<String, Object> members = (Map<String, Object>) record.get("members");
                    members.put("normalizer", f1.get());
                    members.put("ledger", f2.get());
                } finally {
                    pool.shutdownNow();
                }
                for (RepairWorkspace w : List.of(normalizerWs, ledgerWs)) {
                    if (!w.isSubmitted()) {
                        throw new IllegalStateException("local_member_did_not_submit:" + w.name());
                    }
                }
                RepairWorkspace.merge(normalizerWs, finalWs, List.of("Normalizer.java"));
                RepairWorkspace.merge(ledgerWs, finalWs, List.of("Ledger.java"));
                // 有意记录：局部通过是否意味着整体通过。
                Map<String, Object> afterMerge = evaluator.evaluate(finalWs.folder(), "all", false);
                Json.save(output.resolve("after_merge.json"), afterMerge);

                CodingAgent agent = new CodingAgent(finalWs, chatModel, "all", budget);
                agent.appendUserMessage("前置成员交接：" + Json.compact(record.get("members")));
                @SuppressWarnings("unchecked")
                Map<String, Object> members = (Map<String, Object>) record.get("members");
                members.put("final", agent.run());
            }
            record.put("workflow_completed", !"baseline".equals(mode));
        } catch (Exception error) {
            record.put("error_type", error.getClass().getSimpleName());
            record.put("error", error.getMessage());
        } finally {
            Map<String, Object> acceptance = evaluator.evaluate(finalWs.folder(), "all", true);
            Json.save(output.resolve("acceptance.json"), acceptance);
            record.put("final_passed", acceptance.get("passed"));
            record.put("final_test_count", acceptance.get("count"));
            record.put("public_test_count", baseline.get("count"));
            record.put("model_requests", budget.used());
            record.put("elapsed_seconds", Math.round((System.nanoTime() - start) / 1_000_000_000.0 * 1000.0) / 1000.0);
            record.put("stale_patch_rejections", trace.count("stale_patch_rejected"));
            record.put("applied_patches", trace.count("patch_applied"));
            Json.save(output.resolve("summary.json"), record);
            Json.save(output.resolve("events.json"), trace.events());
            writeChangesDiff(output, finalWs.folder());
        }
        return record;
    }

    /** 并行运行单个成员（team 模式），捕获错误并返回。 */
    private Map<String, Object> runMember(RepairWorkspace workspace, String group, CallBudget budget) {
        try {
            CodingAgent agent = new CodingAgent(workspace, chatModel, group, budget);
            return agent.run();
        } catch (Exception error) {
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("error_type", error.getClass().getSimpleName());
            failure.put("error", error.getMessage());
            return failure;
        }
    }

    /** 生成 changes.diff（对应 Python 版 difflib.unified_diff）。 */
    private void writeChangesDiff(Path output, Path finalFolder) {
        StringBuilder diff = new StringBuilder();
        for (String name : Evaluator.FILES) {
            try {
                String before = Json.readResource("data/exp65/fixtures/" + name);
                String after = Files.readString(finalFolder.resolve(name), StandardCharsets.UTF_8);
                List<String> beforeLines = List.of(before.split("\n", -1));
                List<String> afterLines = List.of(after.split("\n", -1));
                diff.append("--- before/").append(name).append('\n');
                diff.append("+++ after/").append(name).append('\n');
                diff.append(unifiedDiff(beforeLines, afterLines)).append('\n');
            } catch (java.io.IOException e) {
                throw new IllegalStateException("diff 生成失败：" + name + "：" + e.getMessage(), e);
            }
        }
        try {
            Files.writeString(output.resolve("changes.diff"), diff.toString(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("changes.diff 写入失败：" + e.getMessage(), e);
        }
    }

    /** 简易 unified diff（按行比较，不计算最小编辑距离；仅供阅读）。 */
    private static String unifiedDiff(List<String> before, List<String> after) {
        StringBuilder sb = new StringBuilder();
        int max = Math.max(before.size(), after.size());
        List<String> removed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (int i = 0; i < max; i++) {
            String b = i < before.size() ? before.get(i) : null;
            String a = i < after.size() ? after.get(i) : null;
            if (java.util.Objects.equals(b, a)) {
                flushDiff(sb, removed, added);
            } else {
                if (b != null) {
                    removed.add(b);
                }
                if (a != null) {
                    added.add(a);
                }
            }
        }
        flushDiff(sb, removed, added);
        return sb.toString();
    }

    private static void flushDiff(StringBuilder sb, List<String> removed, List<String> added) {
        for (String line : removed) {
            sb.append('-').append(line).append('\n');
        }
        for (String line : added) {
            sb.append('+').append(line).append('\n');
        }
        removed.clear();
        added.clear();
    }
}
