package com.howagentic.chapter05.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * 极简 JSON 工具，对应 Python 版散落在各文件的 read/write/json.dumps 等助手。
 *
 * <ul>
 *   <li>默认 {@link ObjectMapper} 用于序列化（pretty / compact）；</li>
 *   <li>{@link #strict()} 开启「重复键检测」的严格解析器，
 *       对应 5-3 linking.py 的 strict_json（重复键整体拒绝，绝不静默修补模型决定）；</li>
 *   <li>{@link #sha256} 对应 hashlib.sha256(...).hexdigest()。</li>
 * </ul>
 */
public final class JsonUtil {

    private JsonUtil() {
    }

    /** 通用序列化器：记录类带 @JsonProperty 蛇形命名，保证送入模型的 JSON 与 Python 版字段一致。 */
    public static final ObjectMapper MAPPER = new ObjectMapper();

    /** 严格解析器：拒绝重复键与非法数字常量（NaN / Infinity）。 */
    private static final ObjectMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public static ObjectMapper strict() {
        return STRICT;
    }

    /** 序列化为紧凑 JSON 字符串。 */
    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 序列化为缩进 JSON 字符串。 */
    public static String pretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 用严格解析器解析 JSON 字符串为 Map（要求顶层为对象，对应 parse_object）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        try {
            Object value = STRICT.readValue(text, Object.class);
            if (!(value instanceof Map)) {
                throw new IllegalArgumentException("模型未返回对象");
            }
            return (Map<String, Object>) value;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 解析失败：" + e.getMessage(), e);
        }
    }

    /** 剥离 Markdown 代码围栏（对应 Python 的 re.sub(r'^```(?:json)?\s*|\s*```$','')）。 */
    public static String stripFences(String text) {
        String trimmed = text == null ? "" : text.trim();
        return trimmed.replaceAll("^```(?:json)?\\s*|\\s*```$", "");
    }

    /** 计算字符串的 SHA-256 十六进制摘要（对应 hashlib.sha256(...).hexdigest()）。 */
    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 计算字节数组的 SHA-256 十六进制摘要。 */
    public static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败：" + e.getMessage(), e);
        }
    }
}
