package com.howagentic.chapter03.tools;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.howagentic.chapter03.context.Archive;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 旅行助手的"手和脚"（第 3 章版）。
 *
 * <p>对应 Python 版 travel_tools.py / plan_tools.py / harness.py 中登记的工具：
 * <ul>
 *   <li>{@link #readDocument}：读取资料目录内的 UTF-8 文件（含路径越界防护）；</li>
 *   <li>{@link #searchWeb}：调用 Tavily 搜索；</li>
 *   <li>{@link #readPlan} / {@link #savePlan}：行程文件的读取与版本化保存；</li>
 *   <li>{@link #readArchive}：按归档标识回读长工具正文（配合 ContextBuilder 的压缩）。</li>
 * </ul>
 * 每个 {@code @Tool} 方法会被 Spring AI 自动转成函数调用定义随请求发给模型。
 */
@Component
public class TravelPlanTools {

    private final Path documentsDir;
    private final String tavilyApiKey;
    private final Path planDir;
    private final Archive archive;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TravelPlanTools(@Value("${howagentic.chapter03.documents-dir:./documents}") String documentsDir,
                           @Value("${tavily.api-key:}") String tavilyApiKey,
                           @Value("${howagentic.chapter03.output-dir:./runs}") String outputDir) {
        this.documentsDir = Path.of(documentsDir).toAbsolutePath().normalize();
        this.tavilyApiKey = tavilyApiKey;
        this.planDir = Path.of(outputDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.planDir);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建输出目录：" + e.getMessage(), e);
        }
        this.archive = new Archive(this.planDir.resolve("archive"));
    }

    /** 上下文组装器与 read_archive 工具共用同一份归档存储。 */
    public Archive archive() {
        return archive;
    }

    @Tool(description = "按相对路径读取旅行资料目录中的 UTF-8 文件，返回文件名和正文。")
    public Map<String, Object> readDocument(@ToolParam(description = "资料目录内的相对文件路径，例如 A.md") String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name 必须是非空的相对文件路径");
        }
        Path relative = Path.of(name);
        Path path = documentsDir.resolve(relative).normalize();
        // 文件必须位于资料目录内，不能通过上级路径越界读取。
        if (!path.startsWith(documentsDir)) {
            throw new IllegalArgumentException("只允许读取资料目录内的文件");
        }
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("文件不存在");
        }
        try {
            return Map.of("ok", true, "name", name, "text", Files.readString(path));
        } catch (Exception e) {
            throw new IllegalArgumentException("文件无法读取：" + e.getMessage());
        }
    }

    @Tool(description = "搜索网页，返回标题、链接和摘要。")
    public Map<String, Object> searchWeb(@ToolParam(description = "1 到 200 个字符的查询文本") String query) {
        if (query == null || query.isBlank() || query.length() > 200) {
            throw new IllegalArgumentException("query 必须为 1 到 200 个字符的查询文本");
        }
        if (tavilyApiKey.isBlank()) {
            throw new IllegalArgumentException("未配置 TAVILY_API_KEY，无法搜索网页");
        }
        try {
            Map<String, Object> body = Map.of(
                    "api_key", tavilyApiKey,
                    "query", query,
                    "search_depth", "basic",
                    "max_results", 3,
                    "include_answer", false,
                    "include_raw_content", false,
                    "timeout", 30
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.tavily.com/search"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Tavily 返回 HTTP " + response.statusCode());
            }
            TavilyResponse parsed = objectMapper.readValue(response.body(), TavilyResponse.class);
            List<Map<String, Object>> results = parsed.results().stream()
                    .map(r -> Map.<String, Object>of(
                            "title", r.title(),
                            "url", r.url(),
                            "content", r.content().length() > 1500 ? r.content().substring(0, 1500) : r.content()))
                    .toList();
            return Map.of("ok", true, "query", query, "results", results);
        } catch (Exception e) {
            throw new IllegalStateException("搜索服务请求失败，请检查配置、网络或额度：" + e.getMessage());
        }
    }

    @Tool(description = "读取本次行程文件及内容版本；文件不存在时版本为 missing。")
    public Map<String, Object> readPlan(@ToolParam(description = "行程文件名，仅支持 itinerary.md") String name) {
        Path path = pathFor(name);
        if (!Files.isRegularFile(path)) {
            return Map.of("ok", true, "exists", false, "version", "missing", "text", "");
        }
        try {
            byte[] bytes = Files.readAllBytes(path);
            return Map.of("ok", true, "exists", true,
                    "version", Archive.sha256(new String(bytes, StandardCharsets.UTF_8)),
                    "text", new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalArgumentException("行程文件无法读取：" + e.getMessage());
        }
    }

    @Tool(description = "保存本次行程。先读取版本，再传 expected_version；新建传 missing。")
    public Map<String, Object> savePlan(@ToolParam(description = "行程文件名，仅支持 itinerary.md") String name,
                                        @ToolParam(description = "要保存的行程正文") String text,
                                        @ToolParam(description = "读取到的当前版本（SHA-256），用于冲突检测") String expectedVersion) {
        Path path = pathFor(name);
        // 版本冲突检测：行程在读取后被别的调用改过则拒绝保存
        String current;
        try {
            current = Files.isRegularFile(path)
                    ? Archive.sha256(Files.readString(path, StandardCharsets.UTF_8))
                    : "missing";
        } catch (Exception e) {
            throw new IllegalArgumentException("行程文件无法读取：" + e.getMessage());
        }
        if (expectedVersion == null || !current.equals(expectedVersion)) {
            return Map.of("ok", false, "error", "version_conflict",
                    "message", "行程已变化，请重新读取后修改。");
        }
        try {
            // 先完整写入临时文件，再替换目标，避免留下半个文件
            Path temporary = Files.createTempFile(planDir, "plan-", ".tmp");
            try {
                Files.writeString(temporary, text, StandardCharsets.UTF_8);
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return Map.of("ok", true, "name", name,
                    "version", Archive.sha256(Files.readString(path, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("行程保存失败：" + e.getMessage());
        }
    }

    @Tool(description = "按归档标识回读先前工具返回的完整内容。")
    public Map<String, Object> readArchive(@ToolParam(description = "64 位十六进制归档标识") String key) {
        return archive.read(key);
    }

    /** 行程文件路径校验：本次仅操作 itinerary.md，且不允许符号链接。 */
    private Path pathFor(String name) {
        if (!"itinerary.md".equals(name)) {
            throw new IllegalArgumentException("本次仅操作 itinerary.md");
        }
        Path path = planDir.resolve(name);
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("不能操作符号链接");
        }
        return path;
    }

    /** Tavily /search 响应（只取用到的字段）。 */
    record TavilyResponse(List<Result> results) {
        record Result(String title, String url, String content) {
        }
    }
}
