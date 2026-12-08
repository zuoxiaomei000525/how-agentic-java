package com.howagentic.chapter04.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 行程文件工具：读取与保存本次运行的 itinerary.md，写入前检查内容版本。
 * 对应 Python 版 plan_tools.py 的 read_plan / save_plan（带乐观锁与原子写入）。
 *
 * <p>本类不是 Spring 单例：输出目录按本次运行创建（runs/&lt;时间戳&gt;/），
 * 由实验在启动时 new 一个实例；@Tool 注解在普通对象上同样生效。
 */
public class PlanTools {

    private final Path outputDir;

    public PlanTools(Path outputDir) {
        this.outputDir = outputDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.outputDir);
        } catch (Exception e) {
            throw new IllegalStateException("输出目录创建失败：" + e.getMessage(), e);
        }
    }

    /** 只允许操作 itinerary.md（对应 Python plan_tools.path_for）。 */
    private Path pathFor(String name) {
        if (!"itinerary.md".equals(name)) {
            throw new IllegalArgumentException("本次仅操作 itinerary.md");
        }
        Path path = outputDir.resolve(name);
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("不能操作符号链接");
        }
        return path;
    }

    /** 行程快照：不存在时版本为 missing（对应 Python plan_tools.snapshot）。 */
    private Map<String, Object> snapshot(Path path) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        if (!Files.exists(path)) {
            result.put("exists", false);
            result.put("version", "missing");
            result.put("text", "");
            return result;
        }
        try {
            byte[] content = Files.readAllBytes(path);
            result.put("exists", true);
            result.put("version", sha256(content));
            result.put("text", new String(content, StandardCharsets.UTF_8));
            return result;
        } catch (Exception e) {
            result.put("ok", false);
            result.put("error", "行程读取失败：" + e.getMessage());
            return result;
        }
    }

    @Tool(description = "读取本次行程及内容版本；不存在时版本为 missing。")
    public Map<String, Object> readPlan(
            @ToolParam(description = "文件名（本次仅 itinerary.md）") String name) {
        try {
            return snapshot(pathFor(name));
        } catch (Exception e) {
            return Map.of("ok", false, "error", e.getMessage());
        }
    }

    @Tool(description = "保存本次行程。先读取版本，再传 expected_version；新建传 missing。")
    public Map<String, Object> savePlan(
            @ToolParam(description = "文件名（本次仅 itinerary.md）") String name,
            @ToolParam(description = "行程正文") String text,
            @ToolParam(description = "期望的当前版本（由 read_plan 返回）") String expectedVersion) {
        try {
            Path path = pathFor(name);
            Map<String, Object> current = snapshot(path);
            if (!expectedVersion.equals(current.get("version"))) {
                Map<String, Object> conflict = new LinkedHashMap<>();
                conflict.put("ok", false);
                conflict.put("error", "version_conflict");
                conflict.put("message", "行程已变化，请重新读取后修改。");
                return conflict;
            }
            // 先完整写入临时文件，再替换目标，避免留下半个文件（对应 Python 原子写入）。
            Path temporary = Files.createTempFile(outputDir, "itinerary", ".tmp");
            try {
                Files.writeString(temporary, text == null ? "" : text, StandardCharsets.UTF_8);
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("name", name);
            result.put("version", snapshot(path).get("version"));
            return result;
        } catch (Exception e) {
            return Map.of("ok", false, "error", "行程保存失败：" + e.getMessage());
        }
    }

    private static String sha256(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(content);
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }
}
