package com.howagentic.chapter03.context;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

/**
 * 长工具正文的归档存储。对应 Python 版 context.py 的 {@code Archive}。
 *
 * <p>内容按 SHA-256 命名去重保存（相同内容只存一份），回读时校验完整性；
 * 供 {@code read_archive} 工具按标识取回完整原文。压缩回读机制的核心：
 * 旧轮次中的长工具正文归档为"预览 + 标识"，需要细节时再按标识回读。
 */
public class Archive {

    private final Path directory;

    public Archive(Path directory) {
        this.directory = directory;
        try {
            Files.createDirectories(directory);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建归档目录：" + e.getMessage(), e);
        }
    }

    /** 保存一段正文，返回 SHA-256 归档标识；相同内容只存一次。 */
    public String save(String content) {
        String key = sha256(content);
        Path path = directory.resolve(key + ".txt");
        try {
            if (!Files.exists(path)) {
                Files.writeString(path, content, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            throw new IllegalStateException("归档写入失败：" + e.getMessage(), e);
        }
        return key;
    }

    /** 按标识回读完整正文；标识无效、缺失或内容被改动都会返回失败。 */
    public Map<String, Object> read(String key) {
        if (key == null || key.length() != 64 || !key.matches("[0-9a-f]{64}")) {
            return Map.of("ok", false, "error", "invalid_key", "key", String.valueOf(key));
        }
        Path path = directory.resolve(key + ".txt");
        if (!Files.isRegularFile(path)) {
            return Map.of("ok", false, "error", "archive_not_found", "key", key);
        }
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            if (!sha256(content).equals(key)) {
                return Map.of("ok", false, "error", "archive_changed", "key", key);
            }
            return Map.of("ok", true, "key", key, "text", content);
        } catch (Exception e) {
            return Map.of("ok", false, "error", "read_failed", "key", key);
        }
    }

    public Path directory() {
        return directory;
    }

    /** SHA-256 十六进制摘要。 */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
