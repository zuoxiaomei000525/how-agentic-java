package com.howagentic.chapter10.tasks;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.howagentic.chapter10.infra.Csv;
import com.howagentic.chapter10.infra.Materials;

/**
 * 可复用的 CSV 结算任务契约（对应 Python 版 {@code workbench/settlement.py}）。
 * 验收程序在宿主侧基于原始材料核对，不采信沙盒内可能被改动的文件。
 */
public final class Settlement {

    /** 结算任务说明（与 Python 版 BRIEF 一致）。 */
    public static final String BRIEF = """
            根据 input/materials/orders.csv 生成放映室的收入汇总。
            每行是一个唯一订单。只统计 paid 状态；cancelled、pending 不参与收入。
            按 screening 分组，amount 是人民币十进制金额，使用 Decimal，不能用浮点近似。
            交付 output/summary.csv（列名 screening,paid_orders,revenue，金额两位小数），
            output/report.md（解释规则与排除的订单），output/summarize.py（可重新运行）。
            脚本用法：python summarize.py 输入CSV 输出CSV；只能使用 Python 标准库。
            先读取材料，实际运行生成的脚本并核对总额，再完成交付。""";

    private Settlement() {
    }

    /** 构造订单材料（缺省为工作日批次）。 */
    public static Map<String, Object> material() {
        return material("weekday");
    }

    /** 构造订单材料（weekday / weekend 两批，与 Python 版一致）。 */
    public static Map<String, Object> material(String session) {
        List<String[]> rows;
        if ("weekend".equals(session)) {
            rows = List.of(
                    new String[]{"B01", "家庭场", "paid", "120.00"},
                    new String[]{"B02", "家庭场", "paid", "80.50"},
                    new String[]{"B03", "午夜场", "pending", "45.00"},
                    new String[]{"B04", "午夜场", "paid", "45.00"},
                    new String[]{"B05", "家庭场", "cancelled", "120.00"},
                    new String[]{"B06", "午夜场", "paid", "0.05"});
        } else {
            rows = List.of(
                    new String[]{"A01", "午后场", "paid", "39.90"},
                    new String[]{"A02", "午后场", "cancelled", "39.90"},
                    new String[]{"A03", "晚间场", "paid", "59.80"},
                    new String[]{"A04", "晚间场", "pending", "29.90"},
                    new String[]{"A05", "午后场", "paid", "0.10"},
                    new String[]{"A06", "午后场", "paid", "0.20"});
        }
        StringBuilder csv = new StringBuilder();
        csv.append("order_id,screening,status,amount\n");
        for (String[] row : rows) {
            csv.append(String.join(",", row)).append('\n');
        }
        return Map.of(
                "name", "orders.csv",
                "data", Materials.encode(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /** 按原始材料计算期望汇总：{screening: [订单数, 金额(两位小数)]}。 */
    public static Map<String, List<Object>> expected(String source) {
        Map<String, List<Object>> totals = new LinkedHashMap<>();
        for (Map<String, String> row : Csv.read(source, true)) {
            if (!"paid".equals(row.get("status"))) {
                continue;
            }
            String screening = row.get("screening");
            List<Object> entry = totals.computeIfAbsent(screening,
                    k -> new ArrayList<>(List.of(0, new BigDecimal("0"))));
            entry.set(0, ((Number) entry.get(0)).intValue() + 1);
            entry.set(1, ((BigDecimal) entry.get(1)).add(new BigDecimal(row.get("amount"))));
        }
        Map<String, List<Object>> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<Object>> e : totals.entrySet()) {
            List<Object> value = new ArrayList<>();
            value.add(((Number) e.getValue().get(0)).intValue());
            value.add(((BigDecimal) e.getValue().get(1)).setScale(2).toPlainString());
            result.put(e.getKey(), value);
        }
        return result;
    }

    /** 从任务附件中取出 orders.csv 的原始文本。 */
    @SuppressWarnings("unchecked")
    public static String originalOrdersCsv(Map<String, Object> task) {
        List<Map<String, Object>> attachments = (List<Map<String, Object>>) task.getOrDefault("attachments", List.of());
        for (Map<String, Object> item : attachments) {
            if ("orders.csv".equals(item.get("name"))) {
                byte[] data = Materials.decode((String) item.get("data"));
                String text = new String(data, StandardCharsets.UTF_8);
                // Python 用 utf-8-sig 解码，去除可能的 BOM。
                return text.startsWith("\uFEFF") ? text.substring(1) : text;
            }
        }
        throw new IllegalArgumentException("任务缺少 orders.csv 材料");
    }

    /** 核对交付 ZIP：分组、订单数、金额与交付文件（Python check_archive）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> checkArchive(Map<String, Object> task, byte[] zipData) {
        Map<String, List<Object>> wanted;
        try {
            wanted = expected(originalOrdersCsv(task));
        } catch (Exception e) {
            return errorCheck("原始材料不可读：" + e.getMessage());
        }
        try {
            Map<String, byte[]> entries = readZip(zipData);
            String summaryText = new String(entries.get("summary.csv"), StandardCharsets.UTF_8);
            if (summaryText.startsWith("\uFEFF")) {
                summaryText = summaryText.substring(1);
            }
            List<Map<String, String>> rows = Csv.read(summaryText, true);
            Map<String, List<Object>> actual = new LinkedHashMap<>();
            for (Map<String, String> row : rows) {
                String screening = row.get("screening");
                List<Object> value = new ArrayList<>();
                value.add(Integer.parseInt(row.get("paid_orders").trim()));
                value.add(new BigDecimal(row.get("revenue").trim()).setScale(2).toPlainString());
                actual.put(screening, value);
            }
            boolean filesPresent = hasNonEmpty(entries.get("report.md")) && hasNonEmpty(entries.get("summarize.py"));
            boolean passed = actual.equals(wanted) && rows.size() == actual.size() && filesPresent;
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("passed", passed);
            result.put("scope", "CSV 分组、订单数、金额及交付文件检查");
            result.put("expected", wanted);
            result.put("actual", actual);
            result.put("files_present", filesPresent);
            return result;
        } catch (Exception e) {
            return errorCheck(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** 核对失败结果（Python 捕获 KeyError/ValueError 等后的返回形态）。 */
    private static Map<String, Object> errorCheck(String detail) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("passed", false);
        result.put("scope", "CSV 交付检查");
        result.put("error", detail);
        return result;
    }

    private static boolean hasNonEmpty(byte[] content) {
        return content != null && content.length > 0;
    }

    /** 读取 ZIP 全部条目到内存 Map。 */
    public static Map<String, byte[]> readZip(byte[] data) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                byte[] content = zip.readAllBytes();
                entries.put(entry.getName(), content);
            }
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("ZIP 读取失败：" + e.getMessage(), e);
        }
        return entries;
    }
}
