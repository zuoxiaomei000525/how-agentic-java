package com.howagentic.chapter10.infra;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 任务附件（材料）校验与规范化。
 *
 * <p>对应 Python 版 {@code workbench/materials.py}。材料以 base64 编码字节随任务
 * 保存在状态库中，限制最多 10 份、单份不超过 2 MB、合计不超过 5 MB；
 * 文件名必须是「不含路径分隔符、最长 120 字符」的普通文件名，且不重复。
 */
public final class Materials {

    public static final int MAX_FILES = 10;
    public static final int MAX_FILE_BYTES = 2_000_000;
    public static final int MAX_TOTAL_BYTES = 5_000_000;

    /** base64 文本长度上限：2 MB 字节 ≈ 2_666_668 字符（Python 版同值）。 */
    private static final int MAX_BASE64_LENGTH = 2_666_668;

    private Materials() {
    }

    /**
     * 规范化材料列表：校验并补充 {@code size}/{@code sha256} 字段，按文件名排序。
     * 输入项结构：{@code name}（文件名）+ {@code data}（base64 编码的原始字节）。
     */
    public static List<Map<String, Object>> normalize(List<Map<String, Object>> items) {
        if (items == null) {
            items = List.of();
        }
        if (items.size() > MAX_FILES) {
            throw new IllegalArgumentException("最多添加 10 份材料");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        long total = 0;
        for (Map<String, Object> item : items) {
            Object nameValue = item.get("name");
            String name = nameValue instanceof String s ? s : "";
            if (name.isBlank() || name.length() > 120 || name.equals(".") || name.equals("..")
                    || name.chars().anyMatch(c -> c == '/' || c == '\\' || c == ':')
                    || name.chars().anyMatch(c -> c < 32 || c == 127)) {
                throw new IllegalArgumentException("材料请使用不含路径的文件名，最长 120 字符");
            }
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("材料文件名不能重复");
            }
            Object dataValue = item.get("data");
            if (!(dataValue instanceof String data) || data.length() > MAX_BASE64_LENGTH) {
                throw new IllegalArgumentException("单份材料不能超过 2 MB");
            }
            byte[] content;
            try {
                content = Base64.getDecoder().decode(data);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("材料编码无效");
            }
            total += content.length;
            if (content.length > MAX_FILE_BYTES || total > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("单份材料上限 2 MB，合计上限 5 MB");
            }
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("name", name);
            normalized.put("data", Base64.getEncoder().encodeToString(content));
            normalized.put("size", content.length);
            normalized.put("sha256", sha256Hex(content));
            result.add(normalized);
        }
        result.sort(Comparator.comparing(m -> (String) m.get("name")));
        return result;
    }

    /** 去除材料中的原始字节，只保留元数据（文件名、大小、摘要）。 */
    public static List<Map<String, Object>> manifest(List<Map<String, Object>> items) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Map<String, Object> copy = new LinkedHashMap<>(item);
            copy.remove("data");
            result.add(copy);
        }
        return result;
    }

    /** base64 解码为字节数组。 */
    public static byte[] decode(String data) {
        return Base64.getDecoder().decode(data);
    }

    /** 字节数组编码为 base64 字符串。 */
    public static String encode(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    /** SHA-256 十六进制摘要。 */
    public static String sha256Hex(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 字符串的 SHA-256 十六进制摘要。 */
    public static String sha256Hex(String content) {
        return sha256Hex(content.getBytes(StandardCharsets.UTF_8));
    }
}
