package com.howagentic.chapter04.tools;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.howagentic.chapter04.config.Chapter04Properties;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 基础旅行工具：读取旅行资料文件与网页搜索。
 *
 * <p>对应 Python 版 travel_tools.py 的 read_document / search_web（第 1 章已有实现，
 * 本章沿用）。网络调用使用 JDK HttpClient + Jackson，遵循转换规则第 3 条。
 */
@Component
public class TravelTools {

    private final Path documentsDir;
    private final String tavilyApiKey;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TravelTools(Chapter04Properties properties,
                       @Value("${tavily.api-key:}") String tavilyApiKey) {
        this.documentsDir = Path.of(properties.getDocumentsDir()).toAbsolutePath().normalize();
        this.tavilyApiKey = tavilyApiKey;
    }

    @Tool(description = "按相对路径读取旅行资料目录中的 UTF-8 文件，返回文件名和正文。")
    public Map<String, Object> readDocument(
            @ToolParam(description = "资料目录内的相对文件路径，例如 A.md") String name) {
        if (name == null || name.isBlank()) {
            return Map.of("ok", false, "error", "name 必须是非空的相对文件路径");
        }
        Path relative = Path.of(name);
        Path path = documentsDir.resolve(relative).normalize();
        // 只允许读取资料目录内的文件，不能通过上级路径越界读取。
        if (!path.startsWith(documentsDir)) {
            return Map.of("ok", false, "error", "只允许读取资料目录内的文件");
        }
        if (!Files.isRegularFile(path)) {
            return Map.of("ok", false, "error", "文件不存在或路径不是文件");
        }
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("name", relative.toString().replace('\\', '/'));
            result.put("text", Files.readString(path));
            return result;
        } catch (Exception e) {
            return Map.of("ok", false, "error", "文件无法读取：" + e.getMessage());
        }
    }

    @Tool(description = "搜索网页，返回标题、链接与摘要。")
    public Map<String, Object> searchWeb(
            @ToolParam(description = "1 到 200 个字符的查询文本") String query) {
        if (query == null || query.isBlank() || query.length() > 200) {
            return Map.of("ok", false, "error", "query 必须为 1 到 200 个字符的非空文本");
        }
        if (tavilyApiKey.isBlank()) {
            return Map.of("ok", false, "error", "未配置搜索服务，不能声称取得了网页资料。");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("api_key", tavilyApiKey);
            body.put("query", query);
            body.put("search_depth", "basic");
            body.put("max_results", 3);
            body.put("include_answer", false);
            body.put("include_raw_content", false);
            body.put("timeout", 30);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.tavily.com/search"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Map.of("ok", false, "error", "Tavily 返回 HTTP " + response.statusCode());
            }
            TavilyResponse parsed = objectMapper.readValue(response.body(), TavilyResponse.class);
            List<Map<String, Object>> results = parsed.results().stream()
                    .map(r -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("title", r.title());
                        item.put("url", r.url());
                        String content = r.content();
                        item.put("content", content.length() > 1500 ? content.substring(0, 1500) : content);
                        return item;
                    })
                    .toList();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("query", query);
            result.put("results", results);
            return result;
        } catch (Exception e) {
            return Map.of("ok", false, "error", "搜索服务请求失败，请检查配置、网络或额度：" + e.getMessage());
        }
    }

    /** Tavily /search 响应（只取用到的字段）。 */
    record TavilyResponse(List<Result> results) {
        record Result(String title, String url, String content) {
        }
    }
}
