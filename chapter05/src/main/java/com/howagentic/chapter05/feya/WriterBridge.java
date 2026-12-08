package com.howagentic.chapter05.feya;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.howagentic.chapter05.model.Memory;
import com.howagentic.chapter05.model.Message;
import com.howagentic.chapter05.model.Proposal;
import com.howagentic.chapter05.model.Snapshot;

/**
 * 本地整理模型选择与隔离对比，对应 Python 版 writer_bridge.py。
 *
 * <p>实验 5-5 训练的记忆整理模型通过本机服务接入（FEYA_WRITER_URL / FEYA_WRITER_TOKEN），
 * Java 侧只保留「候选提取环节由本地模型接管」的接入点；训练本身仍是 Python 实验。
 * 本地模型只允许连接回环地址，远程 GPU 须先建立 SSH 隧道。
 */
public final class WriterBridge {

    private WriterBridge() {
    }

    /** 观察室对比用的起始记忆示例（对应 EXAMPLE）。 */
    public static final Map<String, Object> EXAMPLE = Map.of(
            "scope", "读书计划",
            "initial", List.of(Map.of(
                    "key", "reading_plan",
                    "title", "读书安排",
                    "value", "工作日读书20分钟；周末读书40分钟；晚上；使用纸质书",
                    "kind", "preference",
                    "scope", "读书计划",
                    "quote", "工作日读书20分钟；周末读书40分钟；晚上；使用纸质书")),
            "text", "读书的工作日改成10分钟，周末、时间和书的类型都保持原样。",
            "pending_text", "我在想改到早上读书会不会更好，还没决定，晚上的安排先保留。",
            "question", "周末读多久？什么时候读，用什么书？");

    /**
     * 构造本地整理模型的 Provider，对应 local_writer()。
     *
     * @param mode base（训练前）或 trained（训练后）
     */
    public static ModelProvider localWriter(Store store, String mode, String writerUrl, String writerToken) {
        if (!("base".equals(mode) || "trained".equals(mode))) {
            throw new IllegalArgumentException("未知整理模型");
        }
        String url = (writerUrl == null || writerUrl.isBlank())
                ? "http://127.0.0.1:18791/v1" : writerUrl;
        String host = hostOf(url);
        if (!"http".equals(schemeOf(url))
                || !(host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1"))) {
            throw new IllegalArgumentException("本地整理模型只连接回环地址；远程 GPU 请先建立 SSH 隧道。");
        }
        if (writerToken == null || writerToken.isBlank()) {
            throw new ModelError("请先启动实验 5-5 的本地整理服务，并设置 FEYA_WRITER_TOKEN。");
        }
        ModelSettings settings = new ModelSettings(url, "feya-" + mode, false, false, mode, "local_model");
        return new ModelProvider(store, settings, writerToken);
    }

    /**
     * 在同一份起始记忆上，用训练前/训练后的本地模型分别提出候选并保存到隔离副本，
     * 可选地再问一个问题比较回答，对应 compare_writers()。不改变主记忆库。
     */
    public static Map<String, Object> compareWriters(Store mainStore, String runId, List<Map<String, Object>> initial,
                                                     String scope, String text, String question,
                                                     ModelProvider answerProvider, ReadSourceTool readSourceTool) {
        List<Map<String, Object>> results = new ArrayList<>();
        for (String mode : List.of("base", "trained")) {
            Store branch = new Store();
            SessionHolder session = createBranch(branch, scope, initial);
            Message source = branch.addMessage(session.sessionId(), "user", text, null);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("mode", mode);
            result.put("before", initial);
            try {
                ModelProvider writer = localWriter(mainStore, mode, null, System.getenv("FEYA_WRITER_TOKEN"));
                Engine engine = new Engine(branch, answerProvider, writer, readSourceTool);
                result.put("update", engine.extract(runId, source, scope, true));
                result.put("after", branch.active(scope));
                if (question != null && !question.isBlank() && answerProvider != null) {
                    Snapshot snap = engine.snapshot(scope, question, null);
                    result.put("answer", engine.respond(runId, question, snap, "memory", List.of(), "chat").text());
                }
            } catch (IllegalArgumentException | ModelError e) {
                result.put("error", e.getMessage());
            }
            results.add(result);
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("branches", results);
        output.put("scope", scope);
        output.put("text", text);
        output.put("question", question);
        output.put("read_only", true);
        output.put("comparison_mode", "本轮候选在隔离副本中确认，问答仅读取保存后的记忆，不改变你的记忆抽屉。");
        return output;
    }

    /** 在隔离副本中建立会话并写入起始记忆（与 Python 的临时分支一致）。 */
    private static SessionHolder createBranch(Store branch, String scope, List<Map<String, Object>> initial) {
        com.howagentic.chapter05.model.Session session = branch.newSession("比较", scope);
        int index = 0;
        for (Map<String, Object> m : initial) {
            Map<String, Object> data = new LinkedHashMap<>(m);
            data.put("source_id", null);
            data.put("event_time", String.format("2026-01-01T00:00:%02d+00:00", index++));
            Proposal p = branch.propose(data);
            branch.decide(p.id(), true);
        }
        return new SessionHolder(session.id());
    }

    private record SessionHolder(String sessionId) {
    }

    private static String schemeOf(String url) {
        int colon = url.indexOf("://");
        return colon < 0 ? "" : url.substring(0, colon);
    }

    private static String hostOf(String url) {
        int colon = url.indexOf("://");
        String rest = colon < 0 ? url : url.substring(colon + 3);
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        int at = authority.indexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        int port = authority.indexOf(':');
        return port < 0 ? authority : authority.substring(0, port);
    }
}
