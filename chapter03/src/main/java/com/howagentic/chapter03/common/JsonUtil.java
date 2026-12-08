package com.howagentic.chapter03.common;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 极简 JSON 工具（Jackson）。
 * 与第 1 章模板保持一致：网络调用、结果落盘、上下文估算都经由这里。
 */
public final class JsonUtil {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonUtil() {
    }

    /** 紧凑序列化（字段值为 null 时也正常输出）。 */
    public static String compact(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    /** 美化序列化，用于落盘便于人工查看。 */
    public static String pretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败：" + e.getMessage(), e);
        }
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }
}
