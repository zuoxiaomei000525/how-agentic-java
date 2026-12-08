package com.howagentic.chapter02.tools;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 基础工具：本地资料读取与网页搜索。
 *
 * <p>对应 Python 版 travel_assistant/travel_tools.py 的 {@code read_document}
 * 与 {@code search_web}（实现与第 1 章 TravelTools 一致）。
 * 这两个函数不直接作为 {@code @Tool} 暴露，而是登记进 {@link com.howagentic.chapter02.core.ToolRegistry}
 * 由统一执行器调用，网页搜索还套一层次数预算（见 Harness）。
 */
@Component
public class TravelTools {

    private final Path documentsDir;
    private final String tavilyApiKey;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TravelTools(@Value("${howagentic.chapter02.documents-dir:./documents}") String documentsDir,
                       @Value("${tavily.api-key:}") String tavilyApiKey) {
        this.documentsDir = Path.of(documentsDir).toAbsolutePath().normalize();
        this.tavilyApiKey = tavilyApiKey;
    }

    /** 读取资料目录内的 UTF-8 文本文件（含路径越界防护）。 */
    public Map<String, Object> readDocument(String name) {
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

    /** 调用 Tavily 搜索，返回标题、链接和摘要（与第 1 章 searchWeb 一致）。 */
    public Map<String, Object> searchWeb(String query) {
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

    /** Tavily /search 响应（只取用到的字段）。 */
    record TavilyResponse(List<Result> results) {
        record Result(String title, String url, String content) {
        }
    }
}
