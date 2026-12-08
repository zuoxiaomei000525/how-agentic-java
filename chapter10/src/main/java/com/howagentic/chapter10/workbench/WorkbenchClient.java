package com.howagentic.chapter10.workbench;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.howagentic.chapter10.infra.Json;
import com.howagentic.chapter10.infra.Materials;

/**
 * 本机工作台 SDK（对应 Python 版 {@code workbench/client.py}）。
 * 通过 HTTP 接口提交任务、查询状态与执行操作；不接触模型密钥。
 * 重试同一次提交时沿用相同 request_key 与完全一致的材料，避免重复创建任务。
 */
public class WorkbenchClient {

    private final String url;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    public WorkbenchClient(String url) {
        this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        if (!(this.url.startsWith("http://127.0.0.1") || this.url.startsWith("http://localhost"))) {
            throw new IllegalArgumentException("此 SDK 连接本机工作台，请使用 http://127.0.0.1:端口");
        }
    }

    /** 提交任务；request_key 缺省时自动生成（网络中断重试请沿用同一标识）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> submit(String title, String prompt, String kind, String requestKey,
                                      List<Path> files, Map<String, Object> budget) throws IOException, InterruptedException {
        List<Map<String, Object>> attachments = new ArrayList<>();
        for (Path file : files) {
            byte[] content = Files.readAllBytes(file);
            if (content.length > Materials.MAX_FILE_BYTES) {
                throw new IllegalArgumentException("单份材料不能超过 2 MB");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", file.getFileName().toString());
            item.put("data", Materials.encode(content));
            attachments.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("prompt", prompt);
        body.put("kind", kind == null ? "general" : kind);
        body.put("request_key", requestKey == null
                ? UUID.randomUUID().toString().replace("-", "") : requestKey);
        body.put("attachments", Materials.normalize(attachments));
        body.put("budget", budget);
        return request("/api/tasks", body, 201);
    }

    public Map<String, Object> task(String ident) throws IOException, InterruptedException {
        return request("/api/tasks/" + ident, null, 200);
    }

    public Map<String, Object> action(String ident, String action) throws IOException, InterruptedException {
        if (!List.of("pause", "resume", "cancel", "review").contains(action)) {
            throw new IllegalArgumentException("未知操作");
        }
        return request("/api/tasks/" + ident + "/" + action, Map.of(), 200);
    }

    /** 等待任务进入终态（Python wait）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> wait(String ident, int timeoutSeconds)
            throws IOException, InterruptedException, java.util.concurrent.TimeoutException {
        double deadline = System.nanoTime() / 1e9 + timeoutSeconds;
        while (System.nanoTime() / 1e9 < deadline) {
            Map<String, Object> detail = task(ident);
            String status = (String) ((Map<String, Object>) detail.get("task")).get("status");
            if (List.of("completed", "cancelled", "failed", "paused", "needs_review").contains(status)) {
                return detail;
            }
            Thread.sleep(1000);
        }
        throw new java.util.concurrent.TimeoutException("等待超时，任务没有取消；可以用同一任务 ID 继续查看");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> request(String path, Map<String, Object> body, int expectedStatus)
            throws IOException, InterruptedException {
        byte[] payload = body == null ? new byte[0]
                : Json.toCompactJson(body).getBytes(StandardCharsets.UTF_8);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Origin", url);
        if (body == null) {
            builder.GET();
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        }
        HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != expectedStatus) {
            try {
                Map<String, Object> error = Json.parseMap(response.body());
                throw new IllegalArgumentException(String.valueOf(error.getOrDefault("error", "请求失败")));
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("请求失败，HTTP " + response.statusCode());
            }
        }
        return Json.parseMap(response.body());
    }
}
