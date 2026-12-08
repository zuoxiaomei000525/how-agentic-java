package com.howagentic.chapter02.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.howagentic.chapter02.core.ToolRegistry;

/**
 * 行程文件工具：只操作本次运行的 itinerary.md，写入前检查内容版本。
 *
 * <p>对应 Python 版 travel_assistant/plan_tools.py：
 * <ul>
 *   <li>{@code read_plan}：读取行程正文与 SHA-256 版本；文件不存在时版本为 missing；</li>
 *   <li>{@code save_plan}：校验 expected_version 与当前版本一致后才写入
 *       （version_conflict 拒绝依据过期内容覆盖），先写临时文件再原子替换。</li>
 * </ul>
 * 与 Python 版同样使用进程内锁保护「核对版本 + 替换文件」两步；
 * 该机制不提供跨进程并发写入的事务保证。
 */
public class PlanTools {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 只允许操作这一个文件名（对应 Python 版 path_for 的约束）。 */
    private static final String ONLY_FILE = "itinerary.md";

    public static void register(ToolRegistry registry, Path output) {
        Path root = output.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建输出目录：" + root, e);
        }
        ReentrantLock lock = new ReentrantLock();

        registry.add("read_plan", "读取本次行程及内容版本；不存在时版本为 missing。",
                schema(nameSchema()), args -> readPlan(root, lock, (String) args.get("name")));

        registry.add("save_plan", "保存本次行程。先读取版本，再传 expected_version；新建传 missing。",
                schema(nameSchema(), textSchema(), expectedVersionSchema()),
                args -> savePlan(root, lock, (String) args.get("name"),
                        (String) args.get("text"), (String) args.get("expected_version")));
    }

    /** read_plan：加锁读取快照，返回结构化结果。 */
    private static Map<String, Object> readPlan(Path root, ReentrantLock lock, String name) {
        lock.lock();
        try {
            return snapshot(pathFor(root, name));
        } finally {
            lock.unlock();
        }
    }

    /** save_plan：版本一致才写入，先写临时文件再原子替换。 */
    private static Map<String, Object> savePlan(Path root, ReentrantLock lock,
                                                String name, String text, String expectedVersion) {
        Path path = pathFor(root, name);
        lock.lock();
        try {
            Map<String, Object> current = snapshot(path);
            if (!String.valueOf(current.get("version")).equals(expectedVersion)) {
                return Map.of("ok", false, "error", "version_conflict",
                        "message", "行程已变化，请重新读取后修改。");
            }
            // 先完整写入临时文件，再替换目标，避免留下半个文件。
            Path temporary = null;
            try {
                temporary = Files.createTempFile(root, "plan-", ".tmp");
                Files.writeString(temporary, text == null ? "" : text, StandardCharsets.UTF_8);
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                temporary = null;
            } catch (Exception e) {
                throw new IllegalStateException("行程写入失败", e);
            } finally {
                if (temporary != null) {
                    try {
                        Files.deleteIfExists(temporary);
                    } catch (Exception ignored) {
                        // 临时文件清理失败不影响主流程。
                    }
                }
            }
            return Map.of("ok", true, "name", name, "version", snapshot(path).get("version"));
        } finally {
            lock.unlock();
        }
    }

    /** 只允许操作 itinerary.md，且拒绝符号链接。 */
    private static Path pathFor(Path root, String name) {
        if (!ONLY_FILE.equals(name)) {
            throw new IllegalArgumentException("本次仅操作 " + ONLY_FILE);
        }
        Path path = root.resolve(name);
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("不能操作符号链接");
        }
        return path;
    }

    /** 文件快照：存在时返回 SHA-256 版本与正文；不存在时版本为 missing。 */
    private static Map<String, Object> snapshot(Path path) {
        if (!Files.exists(path)) {
            return Map.of("ok", true, "exists", false, "version", "missing", "text", "");
        }
        try {
            byte[] content = Files.readAllBytes(path);
            return Map.of("ok", true, "exists", true,
                    "version", sha256(content),
                    "text", new String(content, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("文件读取失败：" + path, e);
        }
    }

    /** SHA-256 十六进制摘要（对应 Python 版 hashlib.sha256().hexdigest()）。 */
    private static String sha256(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    private static ObjectNode schema(ObjectNode... properties) {
        ObjectNode object = MAPPER.createObjectNode();
        object.put("type", "object");
        ObjectNode props = MAPPER.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode required = MAPPER.createArrayNode();
        for (ObjectNode property : properties) {
            String key = property.fieldNames().next();
            props.set(key, property.get(key));
            required.add(key);
        }
        object.set("properties", props);
        object.set("required", required);
        object.put("additionalProperties", false);
        return object;
    }

    /** name 参数：枚举只允许 itinerary.md。 */
    private static ObjectNode nameSchema() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "string");
        node.putArray("enum").add(ONLY_FILE);
        ObjectNode wrapper = MAPPER.createObjectNode();
        wrapper.set("name", node);
        return wrapper;
    }

    /** text 参数：非空字符串（minLength 1，实验 2-1 中传数值会被校验拒绝）。 */
    private static ObjectNode textSchema() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "string");
        node.put("minLength", 1);
        ObjectNode wrapper = MAPPER.createObjectNode();
        wrapper.set("text", node);
        return wrapper;
    }

    /** expected_version 参数：非空字符串。 */
    private static ObjectNode expectedVersionSchema() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "string");
        node.put("minLength", 1);
        ObjectNode wrapper = MAPPER.createObjectNode();
        wrapper.set("expected_version", node);
        return wrapper;
    }
}
