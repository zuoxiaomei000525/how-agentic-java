package com.howagentic.chapter10.infra;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * JSON 读写与原子落盘工具（基于 Jackson）。
 *
 * <p>Python 版使用 SQLite 保证状态原子性；Java 版采用「写临时文件 + 原子移动」的
 * 方式将任务、事件、操作账本序列化到磁盘，配合 {@link Store} 内的单写锁达到
 * 单机多线程下等价的原子语义。真正多进程部署时应换用数据库事务。
 */
public final class Json {

    /** 全局共享 ObjectMapper（线程安全）。 */
    public static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Map<String, Object>>> LIST_MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Object>> LIST_TYPE = new TypeReference<>() {
    };

    private Json() {
    }

    /** 对象 → 缩进 JSON 字符串。 */
    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    /** 对象 → 紧凑 JSON 字符串（用于摘要、指纹等）。 */
    public static String toCompactJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    /** JSON 字符串 → Map。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseMap(String json) {
        try {
            Object value = MAPPER.readValue(json, MAP_TYPE);
            return (Map<String, Object>) value;
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON 解析失败", e);
        }
    }

    /** JSON 字符串 → Map 列表。 */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> parseMapList(String json) {
        try {
            Object value = MAPPER.readValue(json, LIST_MAP_TYPE);
            return (List<Map<String, Object>>) value;
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON 解析失败", e);
        }
    }

    /** JSON 字符串 → 任意值列表。 */
    public static List<Object> parseList(String json) {
        try {
            return MAPPER.readValue(json, LIST_TYPE);
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON 解析失败", e);
        }
    }

    /** 读取文件为 Map（文件不存在返回 null）。 */
    public static Map<String, Object> readMap(Path path) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            return parseMap(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("读取 " + path + " 失败", e);
        }
    }

    /** 读取文件为 Map 列表（文件不存在返回空列表）。 */
    public static List<Map<String, Object>> readMapList(Path path) {
        if (!Files.isRegularFile(path)) {
            return new java.util.ArrayList<>();
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return text.isBlank() ? new java.util.ArrayList<>() : parseMapList(text);
        } catch (IOException e) {
            throw new IllegalStateException("读取 " + path + " 失败", e);
        }
    }

    /** 原子写入：先写临时文件再移动（失败时回退为普通覆盖写）。 */
    public static void write(Path path, Object value) {
        try {
            Files.createDirectories(path.getParent());
            String text = toJson(value);
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("写入 " + path + " 失败", e);
        }
    }
}
