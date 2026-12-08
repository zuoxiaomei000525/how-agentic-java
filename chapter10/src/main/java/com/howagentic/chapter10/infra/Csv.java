package com.howagentic.chapter10.infra;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 CSV 读写工具（支持引号字段），对应 Python 标准库 csv 的常用子集。
 * 用于结算任务（settlement）的订单材料生成与汇总核对。
 */
public final class Csv {

    private Csv() {
    }

    /** 解析 CSV 文本为行记录列表（首行作为列名）。 */
    public static List<Map<String, String>> read(String text, boolean firstRowIsHeader) {
        List<List<String>> rows = parse(text);
        List<Map<String, String>> result = new ArrayList<>();
        if (rows.isEmpty()) {
            return result;
        }
        List<String> headers = firstRowIsHeader ? rows.get(0) : null;
        int start = firstRowIsHeader ? 1 : 0;
        for (int i = start; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            if (firstRowIsHeader) {
                Map<String, String> record = new LinkedHashMap<>();
                for (int c = 0; c < headers.size(); c++) {
                    record.put(headers.get(c), c < row.size() ? row.get(c) : "");
                }
                result.add(record);
            } else {
                result.add(rowToMap(row));
            }
        }
        return result;
    }

    private static Map<String, String> rowToMap(List<String> row) {
        Map<String, String> record = new LinkedHashMap<>();
        for (int i = 0; i < row.size(); i++) {
            record.put("col" + i, row.get(i));
        }
        return record;
    }

    /** 逐行解析 CSV（处理双引号包裹、转义引号与换行）。 */
    public static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else {
                switch (c) {
                    case '"' -> inQuotes = true;
                    case ',' -> {
                        row.add(field.toString());
                        field.setLength(0);
                    }
                    case '\n' -> {
                        row.add(field.toString());
                        field.setLength(0);
                        rows.add(row);
                        row = new ArrayList<>();
                    }
                    case '\r' -> {
                        // 忽略回车（配合 \n 使用）
                    }
                    default -> field.append(c);
                }
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    /** 生成 CSV 文本。 */
    public static String write(List<Map<String, String>> records, List<String> columns) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", columns)).append('\n');
        for (Map<String, String> record : records) {
            List<String> values = new ArrayList<>();
            for (String column : columns) {
                String value = record.getOrDefault(column, "");
                values.add(quote(value));
            }
            sb.append(String.join(",", values)).append('\n');
        }
        return sb.toString();
    }

    private static String quote(String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
