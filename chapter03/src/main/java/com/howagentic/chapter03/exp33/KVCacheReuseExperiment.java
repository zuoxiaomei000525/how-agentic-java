package com.howagentic.chapter03.exp33;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.howagentic.chapter03.common.JsonUtil;
import com.howagentic.chapter03.common.ResultView;
import com.howagentic.chapter03.common.SimpleTokenizer;

import org.springframework.stereotype.Component;

/**
 * 实验 3-3：KV 复用是否保持计算结果。
 *
 * <p>对应 Python 版 3-3_kv_reuse/experiment.py。Python 版在本地 CPU 上运行
 * 真实小型语言模型（SmolLM2 135M），对比「复用 KV 缓存」与「每步从头重算完整序列」
 * 两条路径在相同 token 路径上的词表得分（logits）误差与耗时。
 *
 * <p>Java 版不引入 PyTorch 等重型依赖，用 {@link LinearLanguageModel} 这一确定性
 * 线性模型演示同一机制：两条路径喂入完全相同的后续 token，逐位对比 logits
 * 是否在容差内一致，并记录两阶段的耗时。关键观察点：
 * <ul>
 *   <li>缓存复用的是同一前缀的中间计算，不会让模型多获取任何额外信息；</li>
 *   <li>预填充建立缓存，后续每步只处理 1 个新 token，而全量重算每步都要处理整个前缀；</li>
 *   <li>耗时受运行环境影响，单次波动不代表稳定收益，先核验数值等价性再比耗时。</li>
 * </ul>
 */
@Component
public class KVCacheReuseExperiment {

    /** 每步测量重复次数（取最小值以降低计时波动）。 */
    private static final int MEASURE_REPEATS = 3;

    public Path run() throws Exception {
        JsonNode casesNode = readJson("/chapter03/exp33/cases.json");
        JsonNode protocol = readJson("/chapter03/exp33/protocol.json");
        int continuationSteps = protocol.get("continuation_steps").asInt();
        double atol = protocol.get("atol").asDouble();
        double rtol = protocol.get("rtol").asDouble();

        Path output = Path.of("runs").resolve("exp33-kv-reuse-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(output);

        LinearLanguageModel model = new LinearLanguageModel();
        SimpleTokenizer tokenizer = new SimpleTokenizer(SimpleTokenizer.Profile.SMOLLM2_SIM);

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> inputs = new LinkedHashMap<>();

        // 收集用例：development 组 + test 组（入门演示每组重复 1 次）
        List<JsonNode> cases = new ArrayList<>();
        casesNode.get("development").forEach(cases::add);
        casesNode.get("test").forEach(cases::add);

        for (JsonNode caseNode : cases) {
            String caseId = caseNode.get("id").asText();
            int prefixTokens = caseNode.get("prefix_tokens").asInt();
            String text = caseNode.get("text").asText();
            int[] ids = tokenPath(tokenizer, text, prefixTokens, continuationSteps);
            inputs.put(caseId, Map.of(
                    "token_ids", ids,
                    "decoded", idsToText(ids),
                    "prefix_tokens", prefixTokens));

            for (int repeat = 1; repeat <= 1; repeat++) {
                // 预填充建立缓存：cache = 前缀 ids[0..prefix) 的状态
                double[] cache = model.prefill(slice(ids, 0, prefixTokens));
                for (int step = 0; step <= continuationSteps; step++) {
                    int n = prefixTokens + step;
                    boolean prefill = step == 0;
                    String stage = prefill ? "prefill" : "continuation";

                    ForwardResult full = timedFull(model, ids, n, MEASURE_REPEATS);
                    ForwardResult cached;
                    if (prefill) {
                        // 预填充对比：两条路径都处理整个前缀，缓存路径由已建立的状态直接出 logits
                        cached = timedStateLogits(model, cache, MEASURE_REPEATS);
                    } else {
                        // 继续处理：缓存路径只喂入最后一个新 token，并推进真实缓存
                        cached = timedCached(model, new int[]{ids[n - 1]}, cache, MEASURE_REPEATS);
                        cache = cached.state(); // 提交：cache += embed(ids[n-1])
                    }

                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("key", caseId + "_r" + repeat + "_s" + step);
                    row.put("case_id", caseId);
                    row.put("repeat", repeat);
                    row.put("step", step);
                    row.put("stage", stage);
                    row.put("processed_tokens_full", n);
                    row.put("processed_tokens_cached", prefill ? n : 1);
                    row.put("next_prescribed_token", n < ids.length ? ids[n] : null);
                    row.put("full_ms", full.ms());
                    row.put("cached_ms", cached.ms());
                    row.putAll(compare(full.logits(), cached.logits(), atol, rtol));
                    rows.add(row);
                }
            }
        }

        Files.writeString(output.resolve("inputs.json"), JsonUtil.pretty(inputs), StandardCharsets.UTF_8);
        Files.writeString(output.resolve("measurements.json"), JsonUtil.pretty(rows), StandardCharsets.UTF_8);
        renderHtml(output, rows);
        System.out.println("实验 3-3 完成：KV 复用是否保持计算结果（模拟模型演示）");
        return output;
    }

    /** 构造规定 token 路径：BOS + 正文重复至 prefix+steps 长度（对应 Python 版 token_path）。 */
    private int[] tokenPath(SimpleTokenizer tokenizer, String text, int prefixTokens, int steps) {
        List<Integer> body = tokenizer.encode(text);
        if (body.isEmpty()) {
            throw new IllegalArgumentException("空的分词结果");
        }
        int needed = prefixTokens + steps;
        List<Integer> ids = new ArrayList<>();
        ids.add(0); // 模拟 BOS（对应 Python 版 bos_token_id）
        while (ids.size() < needed) {
            ids.addAll(body);
        }
        int[] result = new int[needed];
        for (int i = 0; i < needed; i++) {
            result[i] = ids.get(i);
        }
        return result;
    }

    private int[] slice(int[] ids, int from, int to) {
        int[] out = new int[to - from];
        System.arraycopy(ids, from, out, 0, to - from);
        return out;
    }

    private String idsToText(int[] ids) {
        StringBuilder sb = new StringBuilder();
        for (int id : ids) {
            sb.append(id).append(' ');
        }
        return sb.toString().trim();
    }

    /** 一次正向计算结果（logits + 耗时毫秒 + 推进后的缓存状态）。 */
    private record ForwardResult(double[] logits, double ms, double[] state) {
        ForwardResult(double[] logits, double ms) {
            this(logits, ms, null);
        }
    }

    /** 全量重算路径计时（重复取最小）。 */
    private ForwardResult timedFull(LinearLanguageModel model, int[] ids, int n, int repeats) {
        double[] result = null;
        long best = Long.MAX_VALUE;
        for (int r = 0; r < repeats; r++) {
            long start = System.nanoTime();
            double[] logits = model.fullForward(slice(ids, 0, n));
            long elapsed = System.nanoTime() - start;
            if (elapsed < best) {
                best = elapsed;
                result = logits;
            }
        }
        return new ForwardResult(result, best / 1_000_000.0);
    }

    /** 带缓存路径计时：从缓存状态出发只处理新 token（重复取最小），并返回推进后的状态。 */
    private ForwardResult timedCached(LinearLanguageModel model, int[] feed, double[] cache, int repeats) {
        double[] result = null;
        double[] state = null;
        long best = Long.MAX_VALUE;
        for (int r = 0; r < repeats; r++) {
            double[] s = cache.clone(); // 每次从同一缓存起点，保证可比
            long start = System.nanoTime();
            double[] logits = null;
            for (int id : feed) {
                logits = model.cachedForward(s, id);
            }
            long elapsed = System.nanoTime() - start;
            if (elapsed < best) {
                best = elapsed;
                result = logits;
                state = s;
            }
        }
        return new ForwardResult(result, best / 1_000_000.0, state);
    }

    /** 预填充后由缓存状态直接出 logits 的计时（不累加新 token）。 */
    private ForwardResult timedStateLogits(LinearLanguageModel model, double[] cache, int repeats) {
        double[] result = null;
        long best = Long.MAX_VALUE;
        for (int r = 0; r < repeats; r++) {
            long start = System.nanoTime();
            double[] logits = model.logitsFromState(cache);
            long elapsed = System.nanoTime() - start;
            if (elapsed < best) {
                best = elapsed;
                result = logits;
            }
        }
        return new ForwardResult(result, best / 1_000_000.0);
    }

    /** 逐位对比整组词表得分（对应 Python 版 compare）。 */
    private Map<String, Object> compare(double[] full, double[] cached, double atol, double rtol) {
        double maxAbs = 0;
        double sqSum = 0;
        double maxRatio = 0;
        int violations = 0;
        for (int i = 0; i < full.length; i++) {
            double diff = Math.abs(full[i] - cached[i]);
            double bound = atol + rtol * Math.abs(full[i]);
            maxAbs = Math.max(maxAbs, diff);
            sqSum += (full[i] - cached[i]) * (full[i] - cached[i]);
            maxRatio = Math.max(maxRatio, diff / bound);
            if (diff > bound) {
                violations++;
            }
        }
        boolean finite = true;
        for (int i = 0; i < full.length; i++) {
            if (!Double.isFinite(full[i]) || !Double.isFinite(cached[i])) {
                finite = false;
                break;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("allclose", finite && violations == 0);
        out.put("finite", finite);
        out.put("max_absolute_error", maxAbs);
        out.put("root_mean_square_error", Math.sqrt(sqSum / full.length));
        out.put("max_tolerance_ratio", maxRatio);
        out.put("violations", violations);
        out.put("full_top1", argmax(full));
        out.put("cached_top1", argmax(cached));
        out.put("top1_equal", argmax(full) == argmax(cached));
        return out;
    }

    private static int argmax(double[] values) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best]) {
                best = i;
            }
        }
        return best;
    }

    private static JsonNode readJson(String classpath) throws Exception {
        try (var in = KVCacheReuseExperiment.class.getResourceAsStream(classpath)) {
            if (in == null) {
                throw new IllegalStateException("缺少资源文件：" + classpath);
            }
            return JsonUtil.mapper().readTree(in);
        }
    }

    /** 渲染 experience.html。 */
    private void renderHtml(Path output, List<Map<String, Object>> rows) throws Exception {
        List<String> headers = List.of("条件", "重复", "阶段 / 位置", "容差检查", "全量重算（毫秒）", "缓存路径（毫秒）", "处理 token（全量/缓存）");
        List<List<String>> table = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            table.add(List.of(
                    String.valueOf(row.get("case_id")),
                    String.valueOf(row.get("repeat")),
                    ("prefill".equals(row.get("stage")) ? "预填充" : "继续处理") + " / " + row.get("step"),
                    Boolean.TRUE.equals(row.get("allclose")) ? "通过" : "未通过",
                    String.format("%.4f", row.get("full_ms")),
                    String.format("%.4f", row.get("cached_ms")),
                    row.get("processed_tokens_full") + " / " + row.get("processed_tokens_cached")));
        }
        ResultView.write(output,
                "KV 复用的计算结果",
                "先看两条路径是否在设定容差内一致（模拟模型下应为逐位一致），再比较耗时。"
                        + "预填充建立缓存，后续计算复用缓存；全量重算每步处理整个前缀，缓存路径每步只处理 1 个新 token。"
                        + "本页为确定性线性模型演示，耗时仅作示意，不等同于真实模型服务。",
                ResultView.section("逐位置测量", ResultView.table(headers, table)));
    }
}
