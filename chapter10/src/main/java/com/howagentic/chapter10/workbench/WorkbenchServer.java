package com.howagentic.chapter10.workbench;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter10.infra.Controller;
import com.howagentic.chapter10.infra.Json;
import com.howagentic.chapter10.infra.Materials;
import com.howagentic.chapter10.infra.ModelClient;
import com.howagentic.chapter10.infra.SandboxRuntime;
import com.howagentic.chapter10.infra.Store;
import com.howagentic.chapter10.tasks.TaskKinds;
import com.howagentic.chapter10.tasks.Settlement;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 智能体工作台（对应 Python 版 {@code workbench/server.py} + {@code web/}）。
 *
 * <p>仅监听 {@code 127.0.0.1}，两个端口分工：
 * <ul>
 *   <li>主端口（默认 18780）：控制接口 {@code /api/...} + 工作台界面；</li>
 *   <li>预览端口（默认 18781）：只读展示任务产物 ZIP 中的文件，带 iframe sandbox
 *       + CSP（禁止外连外部服务），模拟 Python 版的作品预览隔离。</li>
 * </ul>
 * 由于 Java 版沙盒为「受限执行器模拟」（无真实桌面），「Agent 电脑」标签以
 * {@code /api/tasks/<id>/session} 提供的沙盒活动日志呈现（模拟终端滚动），
 * 这是对 Python 版 noVNC 桌面的等价教学替代。
 * <p>实现使用 JDK 内置 {@code com.sun.net.httpserver}，不引入 Web 框架依赖。
 */
public class WorkbenchServer {

    private final Path dataDir;
    private final int port;
    private final int previewPort;
    private final int slots;
    private final int maxCalls;

    private Store store;
    private SandboxRuntime runtime;
    private Controller controller;
    private HttpServer mainServer;
    private HttpServer previewServer;
    private FileLock leaseLock;
    private FileChannel leaseChannel;

    public WorkbenchServer(Path dataDir, int port, int previewPort, int slots, int maxCalls) {
        this.dataDir = dataDir;
        this.port = port;
        this.previewPort = previewPort;
        this.slots = slots;
        this.maxCalls = maxCalls;
    }

    public Controller controller() {
        return controller;
    }

    /** 启动工作台：获取数据目录租约、打开状态库、启动控制器与两个 HTTP 服务。 */
    public void start(ModelClient modelClient) throws IOException {
        // 进程级文件锁：同一数据目录只允许一个控制器实例（对应 Python Lease）。
        Files.createDirectories(dataDir);
        leaseChannel = FileChannel.open(dataDir.resolve("controller.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        leaseLock = leaseChannel.tryLock();
        if (leaseLock == null) {
            throw new IllegalStateException("此工作目录已有控制器运行，请使用原窗口");
        }
        store = new Store(dataDir);
        runtime = new SandboxRuntime(dataDir.resolve("workspaces"));
        controller = new Controller(store, runtime, slots, maxCalls);
        // 若启动环境已配置模型（LLM_* / BOOK_*），自动连接；否则由界面引导。
        if (modelClient != null && !String.valueOf(modelClient.identity().getOrDefault("base", "")).isBlank()
                && !String.valueOf(modelClient.identity().getOrDefault("model", "")).isBlank()) {
            controller.configure(modelClient);
        }
        controller.start();

        mainServer = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", port), 0);
        mainServer.createContext("/", new Handler(port, previewPort, false));
        mainServer.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "workbench-api");
            t.setDaemon(true);
            return t;
        }));
        mainServer.start();

        previewServer = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", previewPort), 0);
        previewServer.createContext("/", new Handler(port, previewPort, true));
        previewServer.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "workbench-preview");
            t.setDaemon(true);
            return t;
        }));
        previewServer.start();
        System.out.println("智能体工作台 http://127.0.0.1:" + port + "/");
    }

    /** 阻塞直到进程退出（Ctrl+C 触发 Spring 关闭钩子）。 */
    public void await() throws InterruptedException {
        Thread.currentThread().join();
    }

    /** 优雅关闭。 */
    public void stop() {
        if (controller != null) {
            controller.shutdown();
        }
        if (runtime != null) {
            runtime.close();
        }
        if (previewServer != null) {
            previewServer.stop(0);
        }
        if (mainServer != null) {
            mainServer.stop(0);
        }
        if (leaseLock != null && leaseLock.isValid()) {
            try {
                leaseLock.release();
            } catch (IOException ignored) {
            }
        }
        if (leaseChannel != null) {
            try {
                leaseChannel.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 请求处理

    /** HTTP 处理器：主端口与预览端口共用一套逻辑（preview 标记区分）。 */
    private class Handler implements com.sun.net.httpserver.HttpHandler {

        private final int port;
        private final int previewPort;
        private final boolean preview;

        Handler(int port, int previewPort, boolean preview) {
            this.port = port;
            this.previewPort = previewPort;
            this.preview = preview;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                String method = exchange.getRequestMethod();
                if ("GET".equals(method)) {
                    handleGet(exchange);
                } else if ("POST".equals(method)) {
                    handlePost(exchange);
                } else {
                    reply(exchange, 405, Map.of("error", "仅支持 GET/POST"));
                }
            } catch (Exception e) {
                reply(exchange, 400, Map.of("error", truncate(e.getMessage(), 500)));
            }
        }

        private void handleGet(HttpExchange exchange) throws IOException {
            String path = java.net.URLDecoder.decode(exchange.getRequestURI().getPath(), StandardCharsets.UTF_8);
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (!preview && !hostOk(host)) {
                reply(exchange, 403, Map.of("error", "仅接受本机地址"));
                return;
            }
            if (preview) {
                servePreview(exchange, path);
                return;
            }
            if ("/api/state".equals(path)) {
                Map<String, Object> state = new LinkedHashMap<>();
                List<Map<String, Object>> tasks = store.tasks().stream().map(this::publicTask).toList();
                state.put("tasks", tasks);
                state.put("runtime", runtime.health());
                state.put("model", controller.model() == null ? null : controller.model().identity());
                state.put("slots", controller.slots());
                state.put("max_calls", controller.maxCalls());
                state.put("active", controller.activeCount());
                state.put("preview_port", previewPort);
                state.put("task_kinds", TaskKinds.KINDS);
                state.put("repair_brief", TaskKinds.REPAIR_BRIEF);
                state.put("inspections", controller.inspectionCount());
                reply(exchange, 200, state);
                return;
            }
            if (path.startsWith("/api/tasks/")) {
                serveTaskApi(exchange, path);
                return;
            }
            String query = exchange.getRequestURI().getQuery() == null ? "" : exchange.getRequestURI().getQuery();
            Map<String, String> staticFiles = Map.of("/", "web/index.html",
                    "/index.html", "web/index.html", "/app.js", "web/app.js", "/style.css", "web/style.css");
            String resource = staticFiles.get(path);
            if (resource == null) {
                reply(exchange, 404, Map.of("error", "页面不存在"));
                return;
            }
            byte[] data = readResource(resource);
            String ctype = resource.endsWith(".js") ? "application/javascript"
                    : resource.endsWith(".css") ? "text/css" : "text/html";
            reply(exchange, 200, data, ctype + "; charset=utf-8",
                    "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; "
                            + "img-src 'self' data:; frame-src http://127.0.0.1:*; frame-ancestors 'none'; "
                            + "base-uri 'none'; form-action 'self'");
        }

        private void serveTaskApi(HttpExchange exchange, String path) throws IOException {
            String[] parts = path.split("/");
            if (parts.length < 4) {
                reply(exchange, 404, Map.of("error", "接口不存在"));
                return;
            }
            String ident = parts[3];
            runtime.name(ident);
            Map<String, Object> task = store.get(ident);
            if (parts.length == 5 && "download".equals(parts[4])) {
                Path zip = store.root().resolve("artifacts").resolve(ident + ".zip");
                if (!Files.isRegularFile(zip)) {
                    reply(exchange, 404, Map.of("error", "尚无可读取的产物"));
                    return;
                }
                byte[] data = Files.readAllBytes(zip);
                exchange.getResponseHeaders().set("Content-Disposition",
                        "attachment; filename=\"workbench-" + ident + ".zip\"");
                reply(exchange, 200, data, "application/zip", null);
                return;
            }
            if (parts.length == 5 && "file".equals(parts[4])) {
                serveTaskFile(exchange, ident, task);
                return;
            }
            if (parts.length == 5 && "session".equals(parts[4])) {
                // Java 模拟「Agent 电脑」：沙盒活动日志（终端滚动）。
                reply(exchange, 200, Map.of("session", runtime.sessionLog(ident)));
                return;
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("task", publicTask(task));
            detail.put("events", store.events(ident));
            detail.put("timeline", store.timeline(ident));
            detail.put("endpoints", controller.endpoint(ident));
            detail.put("desktop_expires", controller.inspectionExpiry(ident));
            detail.put("pending", store.pending(ident).stream()
                    .map(op -> Map.of("name", op.get("name"), "args", op.get("args"))).toList());
            reply(exchange, 200, detail);
        }

        @SuppressWarnings("unchecked")
        private void serveTaskFile(HttpExchange exchange, String ident, Map<String, Object> task) throws IOException {
            String query = exchange.getRequestURI().getQuery() == null ? "" : exchange.getRequestURI().getQuery();
            String filename = java.net.URLDecoder.decode(
                    query.replace("path=", ""), StandardCharsets.UTF_8);
            List<Map<String, Object>> files = (List<Map<String, Object>>)
                    ((Map<String, Object>) task.getOrDefault("artifact", Map.of())).getOrDefault("files", List.of());
            boolean exists = files.stream().anyMatch(f -> filename.equals(f.get("path"))) || filename.isEmpty();
            if (!exists) {
                reply(exchange, 404, Map.of("error", "未找到文件"));
                return;
            }
            Map<String, byte[]> entries = Settlement.readZip(
                    Files.readAllBytes(store.root().resolve("artifacts").resolve(ident + ".zip")));
            byte[] data = entries.get(filename);
            if (data == null) {
                reply(exchange, 404, Map.of("error", "未找到文件"));
                return;
            }
            if (data.length > 200_000) {
                reply(exchange, 400, Map.of("error", "文件较大，请下载后查看"));
                return;
            }
            String content;
            try {
                content = new String(data, StandardCharsets.UTF_8);
            } catch (Exception e) {
                reply(exchange, 400, Map.of("error", "此文件不是 UTF-8 文本，请下载后查看"));
                return;
            }
            reply(exchange, 200, Map.of("path", filename, "content", content));
        }

        private void servePreview(HttpExchange exchange, String path) throws IOException {
            String[] parts = path.strip().split("/", 3);
            if (parts.length < 3 || !"task".equals(parts[1])) {
                reply(exchange, 404, Map.of("error", "未找到作品"));
                return;
            }
            String ident = parts[2].split("/", 2)[0];
            String filename = parts[2].split("/", 2).length > 1 ? parts[2].split("/", 2)[1] : "";
            runtime.name(ident);
            if (filename.contains("..")) {
                reply(exchange, 400, Map.of("error", "无效文件路径"));
                return;
            }
            Map<String, byte[]> entries = Settlement.readZip(
                    Files.readAllBytes(store.root().resolve("artifacts").resolve(ident + ".zip")));
            byte[] data = entries.get(filename);
            if (data == null) {
                reply(exchange, 404, Map.of("error", "未找到文件"));
                return;
            }
            String ctype = guessContentType(filename);
            reply(exchange, 200, data, ctype,
                    "sandbox allow-scripts allow-forms; default-src 'none'; script-src 'unsafe-inline'; "
                            + "style-src 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; "
                            + "frame-ancestors http://127.0.0.1:" + port + " http://localhost:" + port);
        }

        private void handlePost(HttpExchange exchange) throws IOException {
            if (preview || !hostOk(exchange.getRequestHeaders().getFirst("Host"))) {
                reply(exchange, 403, Map.of("error", "禁止访问"));
                return;
            }
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin == null || (!origin.equals("http://127.0.0.1:" + port)
                    && !origin.equals("http://localhost:" + port))) {
                reply(exchange, 403, Map.of("error", "请求必须来自本机工作台"));
                return;
            }
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.split(";")[0].trim().equals("application/json")) {
                reply(exchange, 415, Map.of("error", "需要 JSON 请求"));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            int length = exchange.getRequestHeaders().getFirst("Content-Length") == null
                    ? 0 : Integer.parseInt(exchange.getRequestHeaders().getFirst("Content-Length"));
            if (length <= 0 || length > ("/api/tasks".equals(path) ? 8_000_000 : 50_000)) {
                reply(exchange, 400, Map.of("error", "请求大小不合适"));
                return;
            }
            byte[] body = exchange.getRequestBody().readNBytes(length);
            Map<String, Object> data = Json.parseMap(new String(body, StandardCharsets.UTF_8));
            if ("/api/model".equals(path)) {
                String base = String.valueOf(data.getOrDefault("base", "")).trim();
                String model = String.valueOf(data.getOrDefault("model", "")).trim();
                String key = String.valueOf(data.getOrDefault("key", "")).trim();
                if (base.isBlank() || model.isBlank() || key.isBlank()) {
                    throw new IllegalArgumentException("请填写 API 地址、模型 ID 和密钥");
                }
                controller.configure(new ModelClient(base, model, key));
                reply(exchange, 200, Map.of("ok", true));
                return;
            }
            if ("/api/tasks".equals(path)) {
                String title = String.valueOf(data.getOrDefault("title", "")).strip();
                String prompt = String.valueOf(data.getOrDefault("prompt", "")).strip();
                if (title.isBlank() || prompt.isBlank() || title.length() > 80 || prompt.length() > 16000) {
                    throw new IllegalArgumentException("请填写任务名和任务说明，任务名不超过 80 字");
                }
                if (controller.model() == null) {
                    throw new IllegalArgumentException("先连接模型，再提交任务");
                }
                String kind = String.valueOf(data.getOrDefault("kind", "general"));
                String requestKey = data.get("request_key") == null ? null : String.valueOf(data.get("request_key"));
                List<Map<String, Object>> attachments = (List<Map<String, Object>>) data.getOrDefault("attachments", List.of());
                Map<String, Object> budget = (Map<String, Object>) data.get("budget");
                Map<String, Object> task = controller.create(title, prompt, kind, requestKey, attachments, budget);
                reply(exchange, 201, publicTask(task));
                return;
            }
            if (path.startsWith("/api/tasks/")) {
                String[] parts = path.split("/");
                if (parts.length != 5) {
                    throw new IllegalArgumentException("无效操作");
                }
                Map<String, Object> task = controller.action(parts[3], parts[4]);
                reply(exchange, 200, publicTask(task));
                return;
            }
            reply(exchange, 404, Map.of("error", "接口不存在"));
        }

        /** 公开任务视图：去掉消息与附件原始字节，附加预算状态。 */
        @SuppressWarnings("unchecked")
        private Map<String, Object> publicTask(Map<String, Object> task) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : task.entrySet()) {
                if (!"messages".equals(e.getKey()) && !"attachments".equals(e.getKey())) {
                    copy.put(e.getKey(), e.getValue());
                }
            }
            List<Map<String, Object>> attachments = (List<Map<String, Object>>) task.getOrDefault("attachments", List.of());
            copy.put("attachments", Materials.manifest(attachments));
            copy.put("budget", store.budgetState((String) task.get("id")));
            return copy;
        }

        private boolean hostOk(String host) {
            if (host == null) {
                return false;
            }
            String portPart = "127.0.0.1:" + port;
            return host.equals(portPart) || host.equals("localhost:" + port);
        }

        private void reply(HttpExchange exchange, int status, Object value) throws IOException {
            byte[] data = Json.toJson(value).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        }

        private void reply(HttpExchange exchange, int status, byte[] data, String contentType, String csp)
                throws IOException {
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            if (csp != null) {
                exchange.getResponseHeaders().set("Content-Security-Policy", csp);
            }
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        }

        private static String truncate(String value, int max) {
            if (value == null) {
                return "";
            }
            return value.length() > max ? value.substring(0, max) : value;
        }

        private static String guessContentType(String filename) {
            if (filename.endsWith(".html")) {
                return "text/html; charset=utf-8";
            }
            if (filename.endsWith(".js")) {
                return "application/javascript; charset=utf-8";
            }
            if (filename.endsWith(".css")) {
                return "text/css; charset=utf-8";
            }
            if (filename.endsWith(".png")) {
                return "image/png";
            }
            if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) {
                return "image/jpeg";
            }
            if (filename.endsWith(".svg")) {
                return "image/svg+xml";
            }
            return "application/octet-stream";
        }

        private byte[] readResource(String resource) throws IOException {
            InputStream in = getClass().getClassLoader().getResourceAsStream(resource);
            if (in == null) {
                throw new IOException("资源不存在：" + resource);
            }
            try (in) {
                return in.readAllBytes();
            }
        }
    }
}
