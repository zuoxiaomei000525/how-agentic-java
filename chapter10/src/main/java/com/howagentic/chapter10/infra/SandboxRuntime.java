package com.howagentic.chapter10.infra;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 受限沙盒运行时（Java 版「受限执行器模拟沙盒」）。
 *
 * <p>对应 Python 版 {@code workbench/runtime.py}（真实 Docker 桌面沙盒）。
 * Java 版不依赖 Docker，改用每任务一个独立工作目录 + {@link ProcessBuilder}
 * 隔离子进程来演示执行隔离机制：
 * <ul>
 *   <li>每项任务拥有独立的 {@code <根>/<taskId>/} 工作目录（模拟独立持久卷
 *       {@code /workspace}），文件操作严格限制在该目录内（含路径越界与符号链接防护）；</li>
 *   <li>shell 命令通过 {@code sh -lc} 在受限工作目录内执行，35 秒超时（超时记
 *       exit_code=124），输出截断保存；</li>
 *   <li>桌面/浏览器为模拟形态：真实的活动记录写入 {@code home/agent-session.log}，
 *       供工作台界面以「沙盒终端日志」形式可见；{@link #check} 用文件 + 基础
 *       HTML 标记模拟 Chromium 载入检查。</li>
 * </ul>
 * 需要说明：真实沙盒的「无外网、只读根文件系统、资源配额」依赖 Docker 层实现，
 * Java 模拟版仅保证工作目录边界与命令超时，进程仍共享宿主机网络——这是教学
 * 简化，生产部署应回到容器方案（见 README 对照说明）。
 */
public class SandboxRuntime {

    /** 命令最长长度（Python 版同值）。 */
    private static final int MAX_COMMAND_LENGTH = 6000;
    /** 单文件上限（Python 版同值）。 */
    private static final int MAX_FILE_BYTES = 1_000_000;
    /** 导出总量上限（Python 版同值）。 */
    private static final int MAX_EXPORT_BYTES = 20_000_000;
    /** shell 超时（秒）。 */
    private static final int SHELL_TIMEOUT_SECONDS = 35;
    /** stdout 保留尾长。 */
    private static final int STDOUT_TAIL = 16_000;
    /** stderr 保留尾长。 */
    private static final int STDERR_TAIL = 8_000;

    private final Path rootDir;

    /** 导出结果：ZIP 字节 + 文件清单（不含 data 字段）。 */
    public record ExportResult(byte[] data, List<Map<String, Object>> files) {
    }

    public SandboxRuntime(Path rootDir) {
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    public Path rootDir() {
        return rootDir;
    }

    /** 任务工作目录（模拟 /workspace）。 */
    public Path workspace(String ident) {
        return rootDir.resolve(ident);
    }

    /** 校验任务 ID 格式并返回沙盒容器名（模拟）。 */
    public String name(String ident) {
        if (!ident.matches("[a-f0-9]{16}")) {
            throw new IllegalArgumentException("Invalid task ID");
        }
        return "awb-" + ident;
    }

    /** 环境健康检查（模拟：目录可用即视为就绪）。 */
    public Map<String, Object> health() {
        return Map.of("available", true, "version", "simulated",
                "image_ready", true, "backend", "Java 受限执行器（模拟沙盒）");
    }

    /** 创建/恢复任务工作空间，返回端点信息（模拟）。 */
    public Map<String, Object> provision(String ident) {
        Path workspace = workspace(ident);
        try {
            Files.createDirectories(workspace.resolve("input/materials"));
            Files.createDirectories(workspace.resolve("output"));
            Files.createDirectories(workspace.resolve("home"));
        } catch (IOException e) {
            throw new IllegalStateException("创建工作空间失败：" + e.getMessage(), e);
        }
        activity(ident, "工作空间就绪", "独立目录、文件与终端日志已就绪（模拟沙盒）");
        return endpoints(ident);
    }

    /** 端点信息（模拟：无真实桌面/预览通道）。 */
    public Map<String, Object> endpoints(String ident) {
        return Map.of("running", true);
    }

    /** 容器检查信息（模拟：独立卷、网络 none）。用于 10-1 隔离边界观测。 */
    public Map<String, Object> inspect(String ident) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("Running", true);
        state.put("Paused", false);
        Map<String, Object> mount = new LinkedHashMap<>();
        mount.put("Name", name(ident) + "-workspace");
        mount.put("Destination", "/workspace");
        mount.put("Type", "volume");
        Map<String, Object> hostConfig = new LinkedHashMap<>();
        hostConfig.put("NetworkMode", "none");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("State", state);
        result.put("Mounts", List.of(mount));
        result.put("HostConfig", hostConfig);
        return result;
    }

    /** 停止沙盒（模拟：目录即工作卷，无需停止进程）。 */
    public void stop(String ident) {
        // 模拟版无独立容器进程；目录与文件按设计保留（与 Python 版「释放仅指停止容器」一致）。
    }

    /** 释放运行时（模拟：无隧道、无锚点进程）。 */
    public void close() {
    }

    // ------------------------------------------------------------------ 文件操作

    /** 路径越界与符号链接防护：解析到任务工作目录内。 */
    private Path confine(String ident, String name) {
        Path workspace = workspace(ident);
        Path target = workspace.resolve(name == null || name.isBlank() ? "." : name).normalize();
        if (!target.startsWith(workspace)) {
            throw new IllegalArgumentException("Path is outside this task workspace");
        }
        // 拒绝符号链接逃逸：从目标逐级向上，任一父目录是符号链接即拒绝。
        for (Path p = target; p != null && p.startsWith(workspace); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) {
                throw new IllegalArgumentException("Path is outside this task workspace");
            }
        }
        return target;
    }

    /** 沙盒文件接口：write / read / list / export（模拟 file_tool.py）。 */
    public Object file(String ident, String op, String path, String content) {
        switch (op) {
            case "write" -> {
                if (content == null) {
                    throw new IllegalArgumentException("write 需要 content");
                }
                byte[] data = content.getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_FILE_BYTES) {
                    throw new IllegalArgumentException("File too large");
                }
                Path target = confine(ident, path);
                try {
                    Files.createDirectories(target.getParent());
                    Files.write(target, data);
                } catch (IOException e) {
                    throw new IllegalArgumentException("写入失败：" + e.getMessage());
                }
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("path", relative(ident, target));
                result.put("bytes", data.length);
                result.put("sha256", Materials.sha256Hex(data));
                activity(ident, "写入文件 " + path, content.length() > 700 ? content.substring(0, 700) : content);
                return result;
            }
            case "read" -> {
                Path target = confine(ident, path);
                if (!Files.isRegularFile(target)) {
                    throw new IllegalArgumentException("文件不存在");
                }
                try {
                    if (Files.size(target) > MAX_FILE_BYTES) {
                        throw new IllegalArgumentException("File too large");
                    }
                    byte[] data = Files.readAllBytes(target);
                    if (data.length > MAX_FILE_BYTES) {
                        throw new IllegalArgumentException("File too large");
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("path", relative(ident, target));
                    result.put("content", new String(data, StandardCharsets.UTF_8));
                    result.put("sha256", Materials.sha256Hex(data));
                    return result;
                } catch (IOException e) {
                    throw new IllegalArgumentException("读取失败：" + e.getMessage());
                }
            }
            case "list" -> {
                Path target = confine(ident, path);
                if (!Files.isDirectory(target)) {
                    throw new IllegalArgumentException("目录不存在");
                }
                List<Map<String, Object>> entries = new ArrayList<>();
                try (var stream = Files.list(target)) {
                    stream.sorted().limit(100).forEach(p -> {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("name", p.getFileName().toString());
                        entry.put("directory", Files.isDirectory(p));
                        entries.add(entry);
                    });
                } catch (IOException e) {
                    throw new IllegalArgumentException("列目录失败：" + e.getMessage());
                }
                return entries;
            }
            case "export" -> {
                return export(ident).files();
            }
            default -> throw new IllegalArgumentException("Unknown operation");
        }
    }

    private String relative(String ident, Path target) {
        return workspace(ident).relativize(target).toString();
    }

    /** 导出 output/ 目录：ZIP 字节 + 文件清单（跳过 __pycache__、pyc/pyo）。 */
    public ExportResult export(String ident) {
        Path output = workspace(ident).resolve("output");
        List<Map<String, Object>> files = new ArrayList<>();
        long total = 0;
        try {
            if (!Files.isDirectory(output)) {
                return new ExportResult(new ByteArrayOutputStream().toByteArray(), files);
            }
            List<Path> all = new ArrayList<>();
            Files.walk(output).filter(Files::isRegularFile).forEach(all::add);
            all.sort(Comparator.naturalOrder());
            for (Path p : all) {
                if (Files.isSymbolicLink(p)) {
                    continue;
                }
                String rel = output.relativize(p).toString();
                if (rel.contains("__pycache__") || rel.endsWith(".pyc") || rel.endsWith(".pyo")) {
                    continue;
                }
                byte[] data = Files.readAllBytes(p);
                total += data.length;
                if (total > MAX_EXPORT_BYTES) {
                    throw new IllegalArgumentException("Output exceeds 20 MB");
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("path", rel);
                item.put("size", data.length);
                item.put("sha256", Materials.sha256Hex(data));
                files.add(item);
            }
        } catch (IOException e) {
            throw new IllegalStateException("导出失败：" + e.getMessage(), e);
        }
        // 用 ZipOutputStream 打包。
        ByteArrayOutputStream zipBuffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipBuffer)) {
            for (Map<String, Object> item : files) {
                String rel = (String) item.get("path");
                byte[] data = Files.readAllBytes(output.resolve(rel));
                zip.putNextEntry(new ZipEntry(rel));
                zip.write(data);
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException("打包失败：" + e.getMessage(), e);
        }
        return new ExportResult(zipBuffer.toByteArray(), files);
    }

    // ------------------------------------------------------------------ 命令执行

    /** 在沙盒执行 shell 命令：35 秒超时、输出截断、写入终端日志。 */
    public Map<String, Object> shell(String ident, String command) {
        if (command == null || command.length() > MAX_COMMAND_LENGTH) {
            throw new IllegalArgumentException("Command too long");
        }
        activity(ident, "$ " + (command.length() <= 220
                ? command : command.substring(0, 220) + "\n…完整命令见工作台执行过程"));
        Map<String, Object> result = new LinkedHashMap<>();
        Process process = null;
        try {
            process = new ProcessBuilder("sh", "-lc", command)
                    .directory(workspace(ident).toFile())
                    .redirectErrorStream(false)
                    .start();
            boolean finished = process.waitFor(SHELL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            byte[] out = readAll(process.getInputStream());
            byte[] err = readAll(process.getErrorStream());
            int exitCode;
            if (finished) {
                exitCode = process.exitValue();
            } else {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
                exitCode = 124; // 与 Python command_tool.py 超时一致
            }
            String stdout = tail(new String(out, StandardCharsets.UTF_8), STDOUT_TAIL);
            String stderr = tail(new String(err, StandardCharsets.UTF_8), STDERR_TAIL);
            result.put("exit_code", exitCode);
            result.put("stdout", stdout);
            result.put("stderr", stderr);
            activity(ident, "命令结束", "exit_code=" + exitCode);
        } catch (IOException e) {
            result.put("exit_code", 1);
            result.put("stdout", "");
            result.put("stderr", "无法启动命令进程：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.put("exit_code", 1);
            result.put("stdout", "");
            result.put("stderr", "命令执行被中断");
        }
        return result;
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, n);
        }
        return buffer.toByteArray();
    }

    private static String tail(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        return text.substring(text.length() - max);
    }

    // ------------------------------------------------------------------ 材料上传

    /** 将材料写入沙盒 input/materials/（模拟 runtime.upload）。 */
    @SuppressWarnings("unchecked")
    public String upload(String ident, Map<String, Object> item) {
        List<Map<String, Object>> normalized = Materials.normalize(List.of(item));
        Map<String, Object> material = normalized.get(0);
        String name = (String) material.get("name");
        byte[] data = Materials.decode((String) material.get("data"));
        Path root = confine(ident, "input/materials");
        Path target = root.resolve(name).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("Invalid material path");
        }
        if (Files.isSymbolicLink(target)) {
            throw new IllegalArgumentException("Invalid material path");
        }
        String outcome;
        try {
            Files.createDirectories(root);
            if (Files.exists(target)) {
                if (!Files.isRegularFile(target)) {
                    throw new IllegalArgumentException("Material path is not a file");
                }
                outcome = "preserved";
            } else {
                Files.write(target, data, java.nio.file.StandardOpenOption.CREATE_NEW);
                outcome = "created";
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("材料写入失败：" + e.getMessage());
        }
        activity(ident, "准备用户材料", name);
        return outcome;
    }

    // ------------------------------------------------------------------ 页面检查

    /**
     * 页面载入检查（模拟 check_page.py）。
     * Python 版用 Chromium headless 检查 DOM；Java 模拟版以「文件存在、体积>100
     * 字节、包含 &lt;body 且无 main-frame-error」作为可载入判据，避免引入浏览器依赖。
     */
    public Map<String, Object> check(String ident) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("passed", false);
        result.put("scope", "文件存在、HTML 结构可载入；内容质量与交互仍需查看（Java 模拟浏览器检查）");
        try {
            Path page = confine(ident, "output/index.html");
            if (!Files.isRegularFile(page) || Files.size(page) <= 100) {
                throw new IllegalArgumentException("缺少完整的 output/index.html");
            }
            String dom = Files.readString(page, StandardCharsets.UTF_8);
            boolean passed = dom.toLowerCase().contains("<body")
                    && !dom.contains("id=\"main-frame-error\"");
            result.put("passed", passed);
            result.put("exit_code", passed ? 0 : 1);
            result.put("dom_bytes", dom.getBytes(StandardCharsets.UTF_8).length);
            result.put("dom_excerpt", dom.substring(0, Math.min(1500, dom.length())));
            if (!passed) {
                result.put("error", "页面缺少 <body 结构或包含浏览器错误页标记");
            }
        } catch (Exception e) {
            result.put("error", e.getMessage());
        }
        return result;
    }

    // ------------------------------------------------------------------ 活动日志

    /** 记录沙盒活动（content 缺省为空）。 */
    public void activity(String ident, String label) {
        activity(ident, label, "");
    }

    /**
     * 记录沙盒活动到 home/agent-session.log（模拟 activity.py）。
     * 这是「浏览器可见的沙盒电脑」的模拟形态：工作台界面读取该日志呈现终端滚动。
     */
    public void activity(String ident, String label, String content) {
        try {
            Path log = confine(ident, "home/agent-session.log");
            Files.createDirectories(log.getParent());
            String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            String text = "\n[" + time + "] " + label + "\n"
                    + (content == null ? "" : content.substring(0, Math.min(24000, content.length()))) + "\n";
            // 去除 ANSI 转义与控制字符（Python activity.py 同逻辑）。
            text = text.replaceAll("\u001B\\[[0-9?]*[ -/]*[@-~]", "");
            text = text.chars().filter(c -> c == '\n' || c == '\t' || c >= 32)
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
            // 限制日志长度：超过 512 KB 时只保留末尾 64 KB。
            if (Files.exists(log) && Files.size(log) > 512_000) {
                String existing = Files.readString(log, StandardCharsets.UTF_8);
                String tailText = existing.substring(Math.max(0, existing.length() - 64_000));
                Files.writeString(log, tailText, StandardCharsets.UTF_8);
            }
            Files.writeString(log, text, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception e) {
            // 活动记录仅用于过程观察，失败不影响工具执行（Python 版同样吞掉异常）。
        }
    }

    /** 读取任务的活动日志（供工作台界面展示）。 */
    public String sessionLog(String ident) {
        try {
            Path log = confine(ident, "home/agent-session.log");
            if (!Files.isRegularFile(log)) {
                return "";
            }
            String text = Files.readString(log, StandardCharsets.UTF_8);
            return text.length() > 200_000 ? text.substring(text.length() - 200_000) : text;
        } catch (Exception e) {
            return "";
        }
    }
}
