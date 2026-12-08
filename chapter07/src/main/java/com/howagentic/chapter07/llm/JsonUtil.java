package com.howagentic.chapter07.llm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 极简 JSON / 文本工具，对应 Python 版 llm.py 的 {@code write_json}、lab_core.py 的
 * {@code read / digest / text_file} 与 {@code object()} 里的反引号清理逻辑。
 *
 * <p>所有写入都采用「临时文件 + 原子替换」，与 Python 版 {@code write_json} 保持一致：
 * 先写 {@code .tmp} 再 {@code move}，避免半截文件被当成有效记录。
 */
public final class JsonUtil {

    /** 全局共享的 Jackson ObjectMapper（线程安全）。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonUtil() {
    }

    /** 返回共享的 ObjectMapper。 */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /** 紧凑 JSON 序列化。 */
    public static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 带缩进的 JSON 序列化（用于展示）。 */
    public static String pretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 原子写 JSON 文件（对应 Python 版 write_json）。 */
    public static void writeJson(Path path, Object value) {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (Exception e) {
                throw new IllegalStateException("无法创建目录：" + parent, e);
            }
        }
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.writeString(temporary, pretty(value), StandardCharsets.UTF_8);
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 落盘失败：" + path, e);
        }
    }

    /** 读取 JSON 文件为 Map（对应 Python 版 read）。 */
    public static Map<String, Object> readMap(Path path) {
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            // utf-8-sig：去掉可能的 BOM
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            return MAPPER.readValue(text, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("JSON 读取失败：" + path, e);
        }
    }

    /** 读取 JSON 文件为 Map 列表。 */
    public static List<Map<String, Object>> readMapList(Path path) {
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            Object value = MAPPER.readValue(text, Object.class);
            return castMapList(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 读取失败：" + path, e);
        }
    }

    /**
     * 解析模型返回的 JSON 对象文本（对应 Python 版 object() 的反引号清理 + json.loads）。
     * 若文本被 ``` 代码围栏包裹，先去首尾围栏再解析。
     */
    public static Map<String, Object> parseObject(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.trim();
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline >= 0) {
                cleaned = cleaned.substring(firstNewline + 1, cleaned.length() - 3).trim();
            }
        }
        try {
            Object value = MAPPER.readValue(cleaned, Object.class);
            if (value instanceof Map<?, ?> map) {
                return castMap(map);
            }
            return null;
        } catch (Exception e) {
            throw new IllegalStateException("模型返回内容无法解析为 JSON 对象：" + e.getMessage(), e);
        }
    }

    /** 把任意对象递归转换为 LinkedHashMap&lt;String,Object&gt;（非 Map 时返回空 Map）。 */
    public static Map<String, Object> castMap(Object source) {
        if (!(source instanceof Map<?, ?> map)) {
            return Map.of();
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) {
                result.put(String.valueOf(entry.getKey()), castMap(nested));
            } else if (value instanceof List<?> list) {
                List<Object> converted = new ArrayList<>();
                for (Object item : list) {
                    if (item instanceof Map<?, ?> nestedMap) {
                        converted.add(castMap(nestedMap));
                    } else {
                        converted.add(item);
                    }
                }
                result.put(String.valueOf(entry.getKey()), converted);
            } else {
                result.put(String.valueOf(entry.getKey()), value);
            }
        }
        return result;
    }

    /** 把任意 List 转换为 List&lt;Map&lt;String,Object&gt;&gt;（元素非 Map 时跳过）。 */
    public static List<Map<String, Object>> castMapList(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    result.add(castMap(map));
                }
            }
        }
        return result;
    }

    /** 深拷贝（对应 Python 版 copy.deepcopy），基于 Jackson 递归转换。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> deepCopy(Object value) {
        try {
            return MAPPER.convertValue(value, LinkedHashMap.class);
        } catch (Exception e) {
            throw new IllegalStateException("深拷贝失败：" + e.getMessage(), e);
        }
    }

    /**
     * 规范 JSON：递归转成 TreeMap 后紧凑序列化，用于「按值比较」两个方案/事件
     * （对应 Python 版 json.dumps(obj, sort_keys=True)）。
     */
    public static String canonical(Object value) {
        try {
            return MAPPER.writeValueAsString(sortDeep(value));
        } catch (Exception e) {
            throw new IllegalStateException("规范序列化失败：" + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object sortDeep(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), sortDeep(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> sorted = new ArrayList<>();
            for (Object item : list) {
                sorted.add(sortDeep(item));
            }
            return sorted;
        }
        return value;
    }

    /** SHA-256 十六进制摘要（对应 Python 版 hashlib.sha256(...).hexdigest()）。 */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败：" + e.getMessage(), e);
        }
    }

    /** 读取文本文件并做非空与长度校验（对应 Python 版 lab_core.text_file）。 */
    public static String textFile(Path path) {
        try {
            String value = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (value.isEmpty() || value.length() > 18000) {
                throw new IllegalArgumentException("文本不能为空，且最多 18000 字符");
            }
            return value;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("文本文件读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 当前 Unix 时间戳（秒，double，对应 Python 版 time.time()）。 */
    public static double now() {
        return System.currentTimeMillis() / 1000.0;
    }
}
