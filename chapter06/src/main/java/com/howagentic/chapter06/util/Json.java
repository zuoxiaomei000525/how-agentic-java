package com.howagentic.chapter06.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * JSON 与摘要工具，对应 Python 版 {@code shared/chat.py} 中的
 * {@code save / parse_object} 以及各处用到的
 * {@code json.dumps(..., sort_keys=True)} + SHA-256 指纹。
 */
public final class Json {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {
    }

    /** 格式化输出（对应 json.dumps(value, ensure_ascii=False, indent=2)）。 */
    public static String pretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 序列化（对应 json.dumps(value, ensure_ascii=False)）。 */
    public static String compact(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /**
     * 解析一个 JSON 对象（对应 {@code parse_object}）：接受单个 JSON 对象，
     * 可包裹一层 Markdown 代码块；混入额外说明或多对象时抛错。
     */
    public static Map<String, Object> parseObject(String text) {
        String content = text == null ? "" : text.strip();
        Pattern fence = Pattern.compile("```(?:json)?\\s*\\n(.*?)\\n```", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = fence.matcher(content);
        if (matcher.matches()) {
            content = matcher.group(1);
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(content);
        } catch (IOException e) {
            throw new IllegalArgumentException("内容不是合法 JSON：" + e.getMessage(), e);
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        return Json.toMap(node);
    }

    /** 读取 JSON 树。 */
    public static JsonNode readTree(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new IllegalArgumentException("内容不是合法 JSON：" + e.getMessage(), e);
        }
    }

    /** 把 JsonNode 转换为 LinkedHashMap（保留字段顺序）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toMap(JsonNode node) {
        return (Map<String, Object>) toJava(node);
    }

    /** 把 JsonNode 转换为普通 Java 对象（Map / List / 标量）。 */
    public static Object toJava(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> map.put(e.getKey(), toJava(e.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(n -> list.add(toJava(n)));
            return list;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isIntegralNumber()) {
            // JSON 整数统一映射为 Integer：与 Python json.loads 的 int 语义一致，
            // 各实验（如 6-4 的分钟数、6-2 的 choice）均按 (Integer) 强转使用。
            return node.intValue();
        }
        if (node.isNumber()) {
            return node.doubleValue();
        }
        return node.asText();
    }

    /** 新建可修改的对象节点。 */
    public static ObjectNode newObject() {
        return MAPPER.createObjectNode();
    }

    /** 深拷贝（对应 Python 版 deepcopy）。 */
    public static <T> T deepCopy(Object value) {
        if (value == null) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            T copy = (T) MAPPER.readValue(MAPPER.writeValueAsBytes(value), value.getClass());
            return copy;
        } catch (IOException e) {
            throw new IllegalStateException("深拷贝失败：" + e.getMessage(), e);
        }
    }

    /**
     * 对应 Python 版 {@code hashlib.sha256(json.dumps(value, sort_keys=True, ensure_ascii=False))}：
     * 先按键排序再序列化，用于内容指纹（如实验 6-1 的 plan_sha256）。
     */
    public static String sha256Sorted(Object value) {
        Object sorted = sortKeys(value);
        try {
            byte[] bytes = MAPPER.writeValueAsBytes(sorted);
            return sha256(bytes);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("指纹序列化失败：" + e.getMessage(), e);
        }
    }

    /** 递归把 Map 换成 TreeMap、List 保序，使序列化结果与 sort_keys=True 一致。 */
    private static Object sortKeys(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), sortKeys(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            list.forEach(v -> out.add(sortKeys(v)));
            return out;
        }
        return value;
    }

    /** SHA-256 十六进制摘要。 */
    public static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用：" + e.getMessage(), e);
        }
    }

    /** 读取 classpath 资源文本（UTF-8）。 */
    public static String readResource(String path) {
        try (InputStream in = Json.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("资源不存在：" + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("资源读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 读取 classpath 资源字节。 */
    public static byte[] readResourceBytes(String path) {
        try (InputStream in = Json.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("资源不存在：" + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("资源读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 把对象写入文件（自动建目录），对应 Python 版 save()。 */
    public static void save(Path path, Object value) {
        try {
            Files.createDirectories(path.getParent() == null ? Path.of(".") : path.getParent());
            Files.writeString(path, pretty(value), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("文件写入失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 读取 JSON 文件为 Map。 */
    public static Map<String, Object> readMapFile(Path path) {
        try {
            return parseObject(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("文件读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 读取 JSON 文件为 JsonNode。 */
    public static JsonNode readNodeFile(Path path) {
        try {
            return MAPPER.readTree(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("文件读取失败：" + path + "：" + e.getMessage(), e);
        }
    }

    /** 读取 JSON 资源为 JsonNode。 */
    public static JsonNode readNodeResource(String path) {
        return readTree(readResource(path));
    }
}
