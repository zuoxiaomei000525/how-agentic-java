package com.howagentic.chapter06.exp66;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter06.util.Json;

/**
 * 审阅版本与局部返工（对应 Python 版 {@code reference_materials/runtime/06_review.py}）：
 * 审阅报告绑定内容指纹（版本），文件名不变时依然需要核对被检查的内容版本；
 * 只允许返工报告中指出的页面，返工后必须再次检查。不调用模型。
 */
public class ReviewLedger {

    /** 内容指纹（对应 Python 版 version()）。 */
    public static String version(Map<String, Object> pages) {
        return Json.sha256Sorted(pages);
    }

    /** 审阅：返回版本与超长页面列表。 */
    public Map<String, Object> review(Map<String, Object> pages) {
        List<String> issues = new ArrayList<>();
        for (Map.Entry<String, Object> entry : pages.entrySet()) {
            if (entry.getValue() instanceof String s && s.length() > 12) {
                issues.add(entry.getKey());
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", version(pages));
        report.put("issues", issues);
        return report;
    }

    /** 合并返工：报告过时则拒绝；只能替换报告中指出的页面。 */
    public Map<String, Object> merge(Map<String, Object> pages, Map<String, Object> report,
                                     Map<String, Object> replacements) {
        if (!report.get("version").equals(version(pages))) {
            throw new IllegalArgumentException("stale_review");
        }
        if (!replacements.keySet().equals(new java.util.LinkedHashSet<>(
                (List<?>) report.get("issues")))) {
            throw new IllegalArgumentException("repair_only_reported_pages");
        }
        Map<String, Object> result = new LinkedHashMap<>(pages);
        result.putAll(replacements);
        return result;
    }

    /** 运行确定性状态实验（对应 Python 版 run()）。 */
    public Map<String, Object> run() {
        Map<String, Object> pages = new LinkedHashMap<>();
        pages.put("p1", "产品简介");
        pages.put("p2", "这一页文字过长，需要缩短之后再交付");
        Map<String, Object> first = review(pages);
        Map<String, Object> replacements = new LinkedHashMap<>();
        replacements.put("p2", "整理资料并保留来源");
        Map<String, Object> revised = merge(pages, first, replacements);
        Map<String, Object> finalReport = review(revised);
        if (!revised.get("p1").equals(pages.get("p1")) || !((List<?>) finalReport.get("issues")).isEmpty()) {
            throw new IllegalStateException("局部返工断言失败");
        }
        if (first.get("version").equals(finalReport.get("version"))) {
            throw new IllegalStateException("返工后版本应变化");
        }
        // 内容被改后再用旧报告 → 过时拒绝
        Map<String, Object> tampered = new LinkedHashMap<>(pages);
        tampered.put("p1", "改过的第一页");
        try {
            merge(tampered, first, replacements);
            throw new IllegalStateException("stale_review 应被拒绝");
        } catch (IllegalArgumentException expected) {
            // 符合预期
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("before", pages);
        result.put("review", first);
        result.put("after", revised);
        result.put("recheck", finalReport);
        return result;
    }
}
